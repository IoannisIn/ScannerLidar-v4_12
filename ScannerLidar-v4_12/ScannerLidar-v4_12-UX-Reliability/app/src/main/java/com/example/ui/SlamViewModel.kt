package com.example.ui

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.arcore.ARCorePoseManager
import com.example.export.MapExporter
import com.example.model.AppConfig
import com.example.model.ExtrinsicOffsets
import com.example.model.LidarFrame360
import com.example.model.PointColorScheme
import com.example.model.UdpPacketProtocol
import com.example.model.SlamTelemetry
import com.example.model.ScanQualityLevel
import com.example.model.ScanSessionSummary
import com.example.model.TrackingAndConnectionStatus
import com.example.model.WorldPoint3D
import com.example.network.SensorFusionEngine
import com.example.localization.HybridPoseEstimator
import com.example.localization.ImuPoseTracker
import com.example.localization.LidarScanMatcher
import com.example.localization.LocalizationMode
import com.example.network.TimeSyncManager
import com.example.network.UdpLidarReceiver
import com.example.session.ScanSessionStore
import com.example.session.AppConfigStore
import com.example.ux.ScanQualityEngine
import com.example.ux.ScanQualityResult
import com.example.ux.ScannerHaptics
import com.google.ar.core.TrackingState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import java.util.Collections
import java.util.ArrayDeque
import kotlin.math.sqrt

/**
 * Main ViewModel driving 3D Mobile Mapping / SLAM logic, UDP stream, ARCore Pose fusion, and map exporting.
 */
class SlamViewModel(application: Application) : AndroidViewModel(application) {

    val timeSyncManager = TimeSyncManager()
    val udpReceiver = UdpLidarReceiver(timeSyncManager)
    val sensorFusionEngine = SensorFusionEngine()
    val hybridPoseEstimator = HybridPoseEstimator(sensorFusionEngine)
    val imuPoseTracker = ImuPoseTracker(application)
    val lidarScanMatcher = LidarScanMatcher()
    val arCorePoseManager = ARCorePoseManager(sensorFusionEngine, hybridPoseEstimator)
    val mapExporter = MapExporter(application)
    private val sessionStore = ScanSessionStore(application)
    private val configStore = AppConfigStore(application)
    private val haptics = ScannerHaptics(application)

    private val _appConfig = MutableStateFlow(configStore.load())
    val appConfig: StateFlow<AppConfig> = _appConfig.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _isPaused = MutableStateFlow(false)
    val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()

    private val _scanSummary = MutableStateFlow<ScanSessionSummary?>(null)
    val scanSummary: StateFlow<ScanSessionSummary?> = _scanSummary.asStateFlow()

    private val _recoveryAvailable = MutableStateFlow(sessionStore.hasRecovery())
    val recoveryAvailable: StateFlow<Boolean> = _recoveryAvailable.asStateFlow()

    private val _pointCloudList = MutableStateFlow<List<WorldPoint3D>>(emptyList())
    val pointCloudList: StateFlow<List<WorldPoint3D>> = _pointCloudList.asStateFlow()

    // Lightweight real-time overlay: only the newest fused LiDAR revolution.
    // This is published immediately and is intentionally independent from the
    // much larger accumulated map snapshot used by the background renderer.
    private val _livePointList = MutableStateFlow<List<WorldPoint3D>>(emptyList())
    val livePointList: StateFlow<List<WorldPoint3D>> = _livePointList.asStateFlow()

    private val internalPoints = Collections.synchronizedList(ArrayList<WorldPoint3D>())
    private val pendingAutosavePoints = Collections.synchronizedList(ArrayList<WorldPoint3D>())

    private data class MotionSegment(val timestampNs: Long, val distanceMeters: Float)
    private val recentMotionSegments = ArrayDeque<MotionSegment>()

    private var lastMapPublishNs = 0L
    @Volatile private var sessionJournalActive = false
    private var recoveredMapLoaded = false
    private var sessionStartElapsedNs = 0L
    private var sessionStartedWallMs = 0L
    private var sessionPauseStartedNs = 0L
    private var sessionPausedAccumNs = 0L
    private var sessionDistanceMeters = 0f
    private var sessionPointsAdded = 0
    private var qualityScoreSum = 0L
    private var qualitySampleCount = 0
    private var sliceSpacingSumMeters = 0f
    private var sliceSpacingSamples = 0
    private var maxSessionSpeedMps = 0f
    private var trackingLossCount = 0
    private var poorQualityDurationNs = 0L
    private var lastScanPose: FloatArray? = null
    private var lastScanTimestampNs = 0L
    private var lastQualityTimestampNs = 0L
    private var lastLocalizationMode = LocalizationMode.INITIALIZING
    @Volatile private var currentQuality = ScanQualityResult()
    @Volatile private var currentSliceSpacingMeters = Float.NaN
    @Volatile private var smoothedScannerSpeedMps = 0f
    @Volatile private var lastProcessingLatencyMs = 0f
    @Volatile private var lastAutosaveElapsedNs = 0L

    companion object {
        // The stored/exported map can remain large, but Compose should not receive
        // a new 500k-object list every LiDAR revolution.
        private const val MAP_PUBLISH_INTERVAL_NS = 250_000_000L // 4 Hz
        private const val MAX_RENDER_MAP_POINTS = 30_000
    }

    private val _telemetry = MutableStateFlow(SlamTelemetry())
    val telemetry: StateFlow<SlamTelemetry> = _telemetry.asStateFlow()

    private val _statusDotState = MutableStateFlow(TrackingAndConnectionStatus.ORANGE)
    val statusDotState: StateFlow<TrackingAndConnectionStatus> = _statusDotState.asStateFlow()

    private val _exportResult = MutableStateFlow<MapExporter.ExportResult?>(null)
    val exportResult: StateFlow<MapExporter.ExportResult?> = _exportResult.asStateFlow()

    // Visual calibration capture. The UDP receiver already reconstructs complete
    // 360° revolutions, so the wizard can freeze exactly one raw revolution
    // without changing the ESP32 protocol or the normal SLAM pipeline.
    private val _calibrationFrame = MutableStateFlow<LidarFrame360?>(null)
    val calibrationFrame: StateFlow<LidarFrame360?> = _calibrationFrame.asStateFlow()

    private val _calibrationCapturePending = MutableStateFlow(false)
    val calibrationCapturePending: StateFlow<Boolean> = _calibrationCapturePending.asStateFlow()

    @Volatile
    private var calibrationCaptureRequested = false

    private var frameProcessingJob: Job? = null
    private var telemetryJob: Job? = null
    private var timeSyncJob: Job? = null
    private var autosaveJob: Job? = null

    init {
        imuPoseTracker.onOrientation = { timestampNs, q ->
            hybridPoseEstimator.onImuOrientation(timestampNs, q)
        }

        // Collect reassembled 360° frames from UDP receiver and feed through Hybrid Localization + Sensor Fusion.
        frameProcessingJob = viewModelScope.launch(Dispatchers.Default) {
            udpReceiver.reassembledFrames
                .conflate()
                .collect { frame360 ->
                    if (!_isScanning.value) return@collect

                    // Calibration is allowed even while map accumulation is paused.
                    if (calibrationCaptureRequested) {
                        _calibrationFrame.value = frame360.copy(rawPoints = ArrayList(frame360.rawPoints))
                        calibrationCaptureRequested = false
                        _calibrationCapturePending.value = false
                    }

                    if (_isPaused.value) return@collect

                    val processingStartNs = SystemClock.elapsedRealtimeNanos()
                    val cfg = _appConfig.value

                    val odom = lidarScanMatcher.update(
                        frame360,
                        minDistance = cfg.minDistanceMeters.coerceAtLeast(0.20f),
                        maxDistance = cfg.maxDistanceMeters.coerceAtMost(8.0f)
                    )
                    hybridPoseEstimator.onLidarOdometry(odom, cfg.extrinsics)

                    updateMotionMetrics(frame360.endTimestampNs)
                    updateScanQuality(
                        frameTimestampNs = frame360.endTimestampNs,
                        lidarMatched = odom.isMatched,
                        confidence = odom.confidence,
                        rmseMeters = odom.rmseMeters
                    )

                    val newWorldPoints = sensorFusionEngine.processFrame(
                        frame = frame360,
                        extrinsics = cfg.extrinsics,
                        minDistMeters = cfg.minDistanceMeters,
                        maxDistMeters = cfg.maxDistanceMeters
                    )

                    if (newWorldPoints.isNotEmpty()) {
                        _livePointList.value = newWorldPoints
                        sessionPointsAdded += newWorldPoints.size

                        if (cfg.autosaveEnabled && sessionJournalActive) {
                            synchronized(pendingAutosavePoints) {
                                pendingAutosavePoints.addAll(newWorldPoints)
                            }
                        }

                        val nowNs = SystemClock.elapsedRealtimeNanos()
                        var publishMap = false
                        synchronized(internalPoints) {
                            internalPoints.addAll(newWorldPoints)

                            if (internalPoints.size > cfg.maxPointCloudCapacity) {
                                val overage = internalPoints.size - cfg.maxPointCloudCapacity
                                if (overage > 0 && overage < internalPoints.size) {
                                    internalPoints.subList(0, overage).clear()
                                }
                            }

                            publishMap = lastMapPublishNs == 0L ||
                                nowNs - lastMapPublishNs >= MAP_PUBLISH_INTERVAL_NS
                        }

                        if (publishMap) {
                            val snapshot = synchronized(internalPoints) {
                                buildRenderSnapshotLocked(internalPoints, MAX_RENDER_MAP_POINTS)
                            }
                            _pointCloudList.value = snapshot
                            lastMapPublishNs = nowNs
                        }
                    }

                    lastProcessingLatencyMs =
                        (SystemClock.elapsedRealtimeNanos() - processingStartNs) / 1_000_000f
                }
        }

        // Autosave journal flush. The scan loop only appends to an in-memory pending
        // buffer; disk I/O stays on Dispatchers.IO and is bounded to one flush/5 s.
        autosaveJob = viewModelScope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(5_000L)
                if (_appConfig.value.autosaveEnabled && sessionJournalActive) {
                    flushAutosavePendingBlocking()
                }
            }
        }

        // Periodic telemetry monitor loop (10 Hz)
        telemetryJob = viewModelScope.launch(Dispatchers.Default) {
            var frameCount = 0

            while (true) {
                if (!_isScanning.value) {
                    _statusDotState.value = TrackingAndConnectionStatus.ORANGE
                    _telemetry.value = SlamTelemetry(
                        fps = 0,
                        totalPoints = internalPoints.size,
                        totalFrames = frameCount,
                        udpPacketRateHz = 0,
                        timeSyncOffsetMs = timeSyncManager.getOffsetMs(),
                        timeSyncRttMs = timeSyncManager.getBestRttMs(),
                        timeSyncDriftPpm = timeSyncManager.getDriftPpm(),
                        isTimeSynced = timeSyncManager.isSynced,
                        timeSyncStatusText = if (timeSyncManager.isSynced) "SYNCHRONIZED" else "SYNC PENDING...",
                        trackingStateName = "IDLE",
                        statusText = "IDLE - Tap START SCAN to begin",
                        detectedFloorPlanes = sensorFusionEngine.surfacePlaneCounts.floors,
                        detectedWallPlanes = sensorFusionEngine.surfacePlaneCounts.walls,
                        detectedCeilingPlanes = sensorFusionEngine.surfacePlaneCounts.ceilings,
                        detectedFloorY = sensorFusionEngine.detectedFloorY,
                        imuRateHz = imuPoseTracker.state.value.rateHz,
                        imuOrientationAvailable = imuPoseTracker.isOrientationAvailable,
                        lidarOdometryRateHz = lidarScanMatcher.matchRateHz,
                        lidarMatchConfidence = lidarScanMatcher.lastResult.confidence,
                        lidarMatchRmseCm = lidarScanMatcher.lastResult.rmseMeters * 100f,
                        localizationMode = hybridPoseEstimator.mode.value.label,
                        arTrackingFailureReason = arCorePoseManager.trackingFailureReason.value,
                        scanQualityLevel = ScanQualityLevel.IDLE,
                        scanQualityScore = 0,
                        scanGuidance = if (_recoveryAvailable.value) "Previous scan recovery is available" else "Ready to scan",
                        scannerSpeedMps = 0f,
                        sliceSpacingCm = Float.NaN,
                        isPaused = false,
                        sessionDurationSec = 0L,
                        trackingLossCount = trackingLossCount,
                        processingLatencyMs = lastProcessingLatencyMs,
                        autosaveStatusText = autosaveStatusText()
                    )
                } else {
                    val pos = hybridPoseEstimator.currentPosition.value
                    val euler = hybridPoseEstimator.eulerDeg()
                    val arState = arCorePoseManager.trackingState.value
                    val localizationMode = hybridPoseEstimator.mode.value
                    val isUdpConnected = udpReceiver.isReceivingPackets

                    val isSynced = timeSyncManager.isSynced
                    val paused = _isPaused.value
                    val quality = if (paused) {
                        ScanQualityResult(100, ScanQualityLevel.PAUSED, "Paused — inspect the map, then resume")
                    } else currentQuality
                    val status = if (
                        isUdpConnected && isSynced &&
                        localizationMode != LocalizationMode.INITIALIZING &&
                        localizationMode != LocalizationMode.LOST &&
                        quality.level != ScanQualityLevel.POOR
                    ) TrackingAndConnectionStatus.GREEN else TrackingAndConnectionStatus.ORANGE
                    _statusDotState.value = status

                    val statusMessage = when {
                        paused -> "SCAN PAUSED - localization remains active"
                        !_appConfig.value.isDemoMode && !isSynced -> "Synchronizing ESP32 monotonic timer..."
                        !isUdpConnected -> "Waiting for ESP32 UDP Packets (${_appConfig.value.esp32IpAddress}:${_appConfig.value.udpPort})"
                        localizationMode == LocalizationMode.LIDAR_IMU -> "CAMERA DEGRADED - LiDAR + IMU FALLBACK ACTIVE"
                        localizationMode == LocalizationMode.IMU_ONLY -> "CAMERA LOST - IMU ONLY; move slowly until LiDAR/ARCore recovers"
                        localizationMode == LocalizationMode.LOST -> "POSE LOST - restore camera view / LiDAR geometry"
                        arState == TrackingState.TRACKING -> "HYBRID TRACKING ACTIVE - ARCore + IMU + LiDAR"
                        else -> "Initializing Hybrid Localization..."
                    }

                    val offsetMs = timeSyncManager.getOffsetMs()
                    val rttMs = timeSyncManager.getBestRttMs()
                    val driftPpm = timeSyncManager.getDriftPpm()
                    val syncText = if (isSynced) {
                        "SYNCHRONIZED (RTT ${String.format(java.util.Locale.US, "%.2f", rttMs)} ms, drift ${String.format(java.util.Locale.US, "%.1f", driftPpm)} ppm)"
                    } else {
                        "SYNC PENDING..."
                    }

                    _telemetry.value = SlamTelemetry(
                        fps = arCorePoseManager.poseRateHz,
                        totalPoints = internalPoints.size,
                        totalFrames = frameCount++,
                        udpPacketRateHz = udpReceiver.packetRateHz,
                        timeSyncOffsetMs = offsetMs,
                        timeSyncRttMs = rttMs,
                        timeSyncDriftPpm = driftPpm,
                        isTimeSynced = isSynced,
                        timeSyncStatusText = syncText,
                        currentPositionX = pos[0],
                        currentPositionY = pos[1],
                        currentPositionZ = pos[2],
                        currentRollDeg = euler[0],
                        currentPitchDeg = euler[1],
                        currentYawDeg = euler[2],
                        trackingStateName = arState.name,
                        statusText = statusMessage,
                        detectedFloorPlanes = sensorFusionEngine.surfacePlaneCounts.floors,
                        detectedWallPlanes = sensorFusionEngine.surfacePlaneCounts.walls,
                        detectedCeilingPlanes = sensorFusionEngine.surfacePlaneCounts.ceilings,
                        detectedFloorY = sensorFusionEngine.detectedFloorY,
                        imuRateHz = imuPoseTracker.state.value.rateHz,
                        imuOrientationAvailable = imuPoseTracker.isOrientationAvailable,
                        lidarOdometryRateHz = lidarScanMatcher.matchRateHz,
                        lidarMatchConfidence = lidarScanMatcher.lastResult.confidence,
                        lidarMatchRmseCm = lidarScanMatcher.lastResult.rmseMeters * 100f,
                        localizationMode = localizationMode.label,
                        arTrackingFailureReason = arCorePoseManager.trackingFailureReason.value,
                        scanQualityLevel = quality.level,
                        scanQualityScore = quality.score,
                        scanGuidance = quality.guidance,
                        scannerSpeedMps = smoothedScannerSpeedMps,
                        sliceSpacingCm = if (currentSliceSpacingMeters.isFinite()) currentSliceSpacingMeters * 100f else Float.NaN,
                        isPaused = paused,
                        sessionDurationSec = activeSessionDurationNs() / 1_000_000_000L,
                        trackingLossCount = trackingLossCount,
                        processingLatencyMs = lastProcessingLatencyMs,
                        autosaveStatusText = autosaveStatusText()
                    )
                }

                kotlinx.coroutines.delay(100)
            }
        }

        // App starts in IDLE state. User taps START SCAN to begin scanning/simulation.
    }

    private fun resetSessionMetrics() {
        sessionStartElapsedNs = SystemClock.elapsedRealtimeNanos()
        sessionStartedWallMs = System.currentTimeMillis()
        sessionPauseStartedNs = 0L
        sessionPausedAccumNs = 0L
        sessionDistanceMeters = 0f
        sessionPointsAdded = 0
        qualityScoreSum = 0L
        qualitySampleCount = 0
        sliceSpacingSumMeters = 0f
        sliceSpacingSamples = 0
        maxSessionSpeedMps = 0f
        trackingLossCount = 0
        poorQualityDurationNs = 0L
        lastScanPose = null
        lastScanTimestampNs = 0L
        lastQualityTimestampNs = 0L
        lastLocalizationMode = LocalizationMode.INITIALIZING
        currentQuality = ScanQualityResult(0, ScanQualityLevel.INITIALIZING, "Initializing scanner")
        currentSliceSpacingMeters = Float.NaN
        smoothedScannerSpeedMps = 0f
        lastProcessingLatencyMs = 0f
        recentMotionSegments.clear()
    }

    private fun beginScanSession() {
        if (recoveredMapLoaded) {
            synchronized(internalPoints) { internalPoints.clear() }
            _pointCloudList.value = emptyList()
            _livePointList.value = emptyList()
            recoveredMapLoaded = false
        }
        resetSessionMetrics()
        _scanSummary.value = null
        _isPaused.value = false

        synchronized(pendingAutosavePoints) { pendingAutosavePoints.clear() }
        if (_appConfig.value.autosaveEnabled) {
            sessionStore.startNewSession(sessionStartedWallMs)
            sessionJournalActive = true
            _recoveryAvailable.value = false

            // Preserve an already-loaded map if the user deliberately starts scanning again.
            val existing = synchronized(internalPoints) { ArrayList(internalPoints) }
            if (existing.isNotEmpty()) {
                viewModelScope.launch(Dispatchers.IO) {
                    sessionStore.appendPoints(existing)
                    lastAutosaveElapsedNs = SystemClock.elapsedRealtimeNanos()
                }
            }
        } else {
            sessionJournalActive = false
        }

        if (_appConfig.value.hapticsEnabled) haptics.action()
    }

    private fun updateMotionMetrics(frameTimestampNs: Long) {
        val pos = hybridPoseEstimator.currentPosition.value
        val current = floatArrayOf(pos[0], pos[1], pos[2])
        val previous = lastScanPose
        val previousTs = lastScanTimestampNs

        if (previous != null && previousTs > 0L && frameTimestampNs > previousTs) {
            val dx = current[0] - previous[0]
            val dy = current[1] - previous[1]
            val dz = current[2] - previous[2]
            val spacing = sqrt(dx * dx + dy * dy + dz * dz)
            val dt = (frameTimestampNs - previousTs) / 1_000_000_000f

            if (dt in 0.02f..1.0f && spacing.isFinite() && spacing < 1.5f) {
                currentSliceSpacingMeters = spacing
                val instantSpeed = spacing / dt
                smoothedScannerSpeedMps = if (smoothedScannerSpeedMps <= 0f) {
                    instantSpeed
                } else {
                    0.72f * smoothedScannerSpeedMps + 0.28f * instantSpeed
                }
                maxSessionSpeedMps = maxOf(maxSessionSpeedMps, instantSpeed)

                if (spacing >= 0.010f) {
                    sessionDistanceMeters += spacing
                    sliceSpacingSumMeters += spacing
                    sliceSpacingSamples++
                    recentMotionSegments.addLast(MotionSegment(frameTimestampNs, spacing))
                }
            }
        }

        lastScanPose = current
        lastScanTimestampNs = frameTimestampNs
    }

    private fun updateScanQuality(
        frameTimestampNs: Long,
        lidarMatched: Boolean,
        confidence: Float,
        rmseMeters: Float
    ) {
        val mode = hybridPoseEstimator.mode.value
        if (mode == LocalizationMode.LOST && lastLocalizationMode != LocalizationMode.LOST) {
            trackingLossCount++
        }
        lastLocalizationMode = mode

        val result = ScanQualityEngine.evaluate(
            isScanning = _isScanning.value,
            isPaused = _isPaused.value,
            isTimeSynced = timeSyncManager.isSynced || _appConfig.value.isDemoMode,
            udpRateHz = udpReceiver.packetRateHz,
            localizationMode = mode,
            lidarMatched = lidarMatched,
            lidarConfidence = confidence,
            lidarRmseMeters = rmseMeters,
            sliceSpacingMeters = currentSliceSpacingMeters,
            scannerSpeedMps = smoothedScannerSpeedMps,
            arFailureReason = arCorePoseManager.trackingFailureReason.value
        )

        val previousLevel = currentQuality.level
        currentQuality = result
        qualityScoreSum += result.score.toLong()
        qualitySampleCount++

        if (lastQualityTimestampNs > 0L && frameTimestampNs > lastQualityTimestampNs && result.level == ScanQualityLevel.POOR) {
            poorQualityDurationNs += (frameTimestampNs - lastQualityTimestampNs).coerceAtMost(1_000_000_000L)
        }
        lastQualityTimestampNs = frameTimestampNs

        if (_appConfig.value.hapticsEnabled && activeSessionDurationNs() > 2_000_000_000L) {
            if (result.level == ScanQualityLevel.POOR && previousLevel != ScanQualityLevel.POOR) {
                haptics.warning()
            } else if (previousLevel == ScanQualityLevel.POOR &&
                (result.level == ScanQualityLevel.GOOD || result.level == ScanQualityLevel.EXCELLENT)) {
                haptics.action()
            }
        }
    }

    private fun activeSessionDurationNs(nowNs: Long = SystemClock.elapsedRealtimeNanos()): Long {
        if (sessionStartElapsedNs <= 0L) return 0L
        val livePause = if (_isPaused.value && sessionPauseStartedNs > 0L) nowNs - sessionPauseStartedNs else 0L
        return (nowNs - sessionStartElapsedNs - sessionPausedAccumNs - livePause).coerceAtLeast(0L)
    }

    private fun buildSessionSummary(): ScanSessionSummary {
        val avgQuality = if (qualitySampleCount > 0) (qualityScoreSum / qualitySampleCount).toInt() else 0
        val avgSpacingCm = if (sliceSpacingSamples > 0) {
            (sliceSpacingSumMeters / sliceSpacingSamples) * 100f
        } else Float.NaN

        return ScanSessionSummary(
            durationMs = activeSessionDurationNs() / 1_000_000L,
            distanceMeters = sessionDistanceMeters,
            pointsAdded = sessionPointsAdded,
            averageQualityScore = avgQuality,
            averageSliceSpacingCm = avgSpacingCm,
            maxSpeedMps = maxSessionSpeedMps,
            trackingLossCount = trackingLossCount,
            poorQualityDurationMs = poorQualityDurationNs / 1_000_000L
        )
    }

    private fun autosaveStatusText(): String {
        if (!_appConfig.value.autosaveEnabled) return "OFF"
        if (!sessionJournalActive) return if (_recoveryAvailable.value) "RECOVERY AVAILABLE" else "READY"
        if (lastAutosaveElapsedNs <= 0L) return "ARMED"
        val ageSec = ((SystemClock.elapsedRealtimeNanos() - lastAutosaveElapsedNs) / 1_000_000_000L).coerceAtLeast(0L)
        return if (ageSec <= 1L) "SAVED NOW" else "SAVED ${ageSec}s AGO"
    }

    private fun flushAutosavePendingBlocking() {
        if (!sessionJournalActive) return
        val batch = synchronized(pendingAutosavePoints) {
            if (pendingAutosavePoints.isEmpty()) emptyList()
            else ArrayList(pendingAutosavePoints).also { pendingAutosavePoints.clear() }
        }
        if (batch.isNotEmpty()) {
            sessionStore.appendPoints(batch)
            lastAutosaveElapsedNs = SystemClock.elapsedRealtimeNanos()
        }
    }

    fun togglePause() {
        if (!_isScanning.value) return
        val now = SystemClock.elapsedRealtimeNanos()
        if (!_isPaused.value) {
            _isPaused.value = true
            sessionPauseStartedNs = now
            currentQuality = ScanQualityResult(100, ScanQualityLevel.PAUSED, "Paused — inspect the map, then resume")
            if (_appConfig.value.hapticsEnabled) haptics.action()
            viewModelScope.launch(Dispatchers.IO) { flushAutosavePendingBlocking() }
        } else {
            _isPaused.value = false
            if (sessionPauseStartedNs > 0L) sessionPausedAccumNs += now - sessionPauseStartedNs
            sessionPauseStartedNs = 0L
            // Never match the first resumed scan against a scan captured before the pause.
            lidarScanMatcher.reset()
            lastScanPose = null
            lastScanTimestampNs = 0L
            lastQualityTimestampNs = 0L
            currentSliceSpacingMeters = Float.NaN
            smoothedScannerSpeedMps = 0f
            if (_appConfig.value.hapticsEnabled) haptics.action()
        }
    }

    /** Remove the most recently mapped five seconds without disturbing the current pose estimator. */
    fun undoRecentSection(seconds: Int = 5): Int {
        val latestTimestamp = synchronized(internalPoints) {
            internalPoints.maxOfOrNull { it.timestampNs } ?: 0L
        }
        if (latestTimestamp <= 0L) return 0
        val cutoff = latestTimestamp - seconds.coerceAtLeast(1) * 1_000_000_000L

        val removed = synchronized(internalPoints) {
            val before = internalPoints.size
            internalPoints.removeAll { it.timestampNs > cutoff }
            before - internalPoints.size
        }
        if (removed <= 0) return 0

        synchronized(pendingAutosavePoints) {
            pendingAutosavePoints.removeAll { it.timestampNs > cutoff }
        }

        while (recentMotionSegments.isNotEmpty() && recentMotionSegments.peekLast().timestampNs > cutoff) {
            sessionDistanceMeters = (sessionDistanceMeters - recentMotionSegments.removeLast().distanceMeters).coerceAtLeast(0f)
        }
        sessionPointsAdded = (sessionPointsAdded - removed).coerceAtLeast(0)
        lastScanPose = null
        lastScanTimestampNs = 0L
        lidarScanMatcher.reset()
        _livePointList.value = emptyList()
        _pointCloudList.value = synchronized(internalPoints) {
            buildRenderSnapshotLocked(internalPoints, MAX_RENDER_MAP_POINTS)
        }
        lastMapPublishNs = SystemClock.elapsedRealtimeNanos()

        if (_appConfig.value.autosaveEnabled && sessionJournalActive) {
            viewModelScope.launch(Dispatchers.IO) {
                flushAutosavePendingBlocking()
                if (synchronized(internalPoints) { internalPoints.isEmpty() }) {
                    sessionStore.startNewSession(sessionStartedWallMs.takeIf { it > 0L } ?: System.currentTimeMillis())
                } else {
                    sessionStore.truncateAfter(cutoff)
                }
            }
        }
        if (_appConfig.value.hapticsEnabled) haptics.action()
        return removed
    }

    fun recoverAutosavedSession() {
        viewModelScope.launch(Dispatchers.IO) {
            val recovery = sessionStore.readSnapshot(_appConfig.value.maxPointCloudCapacity)
            if (recovery == null) {
                _recoveryAvailable.value = false
                return@launch
            }
            synchronized(internalPoints) {
                internalPoints.clear()
                internalPoints.addAll(recovery.points)
            }
            _pointCloudList.value = synchronized(internalPoints) {
                buildRenderSnapshotLocked(internalPoints, MAX_RENDER_MAP_POINTS)
            }
            _livePointList.value = emptyList()
            lastMapPublishNs = SystemClock.elapsedRealtimeNanos()
            sessionJournalActive = true
            recoveredMapLoaded = true
            sessionStartedWallMs = recovery.startedAtWallMs
            _recoveryAvailable.value = false
            if (_appConfig.value.hapticsEnabled) haptics.success()
        }
    }

    fun discardAutosavedSession() {
        sessionStore.delete()
        synchronized(pendingAutosavePoints) { pendingAutosavePoints.clear() }
        sessionJournalActive = false
        recoveredMapLoaded = false
        _recoveryAvailable.value = false
    }

    fun clearScanSummary() {
        _scanSummary.value = null
    }

    fun toggleScanning(enable: Boolean? = null) {
        val newState = enable ?: !_isScanning.value
        if (newState == _isScanning.value) return

        if (newState) {
            beginScanSession()
            _isScanning.value = true
            hybridPoseEstimator.reset()
            lidarScanMatcher.reset()
            imuPoseTracker.reset()
            if (!_appConfig.value.isDemoMode) imuPoseTracker.start()
            arCorePoseManager.setupARCore(getApplication(), viewModelScope, _appConfig.value.isDemoMode)

            udpReceiver.start(
                scope = viewModelScope,
                port = _appConfig.value.udpPort,
                isDemoMode = _appConfig.value.isDemoMode
            )
            startTimeSyncLoop(resetModel = true)
        } else {
            // Finalize pause accounting before computing the summary.
            if (_isPaused.value && sessionPauseStartedNs > 0L) {
                sessionPausedAccumNs += SystemClock.elapsedRealtimeNanos() - sessionPauseStartedNs
            }
            _isPaused.value = false
            sessionPauseStartedNs = 0L
            _scanSummary.value = buildSessionSummary()
            _isScanning.value = false

            calibrationCaptureRequested = false
            _calibrationCapturePending.value = false
            timeSyncJob?.cancel()
            timeSyncJob = null
            udpReceiver.stop()
            timeSyncManager.reset()
            imuPoseTracker.stop()
            lidarScanMatcher.reset()
            viewModelScope.launch(Dispatchers.IO) { flushAutosavePendingBlocking() }
            if (_appConfig.value.hapticsEnabled) haptics.success()
        }
    }

    private fun startTimeSyncLoop(resetModel: Boolean = false) {
        timeSyncJob?.cancel()

        if (_appConfig.value.isDemoMode) {
            timeSyncManager.setDemoSynchronized()
            return
        }

        if (resetModel) {
            timeSyncManager.reset()
        }

        timeSyncJob = viewModelScope.launch(Dispatchers.IO) {
            while (isActive && _isScanning.value && !_appConfig.value.isDemoMode) {
                val initial = !timeSyncManager.isSynced
                val result = timeSyncManager.performUdpHandshake(
                    esp32IpAddress = _appConfig.value.esp32IpAddress,
                    syncPort = TimeSyncManager.DEFAULT_SYNC_PORT,
                    requestedSamples = if (initial) {
                        TimeSyncManager.INITIAL_SAMPLE_COUNT
                    } else {
                        TimeSyncManager.RESYNC_SAMPLE_COUNT
                    }
                )

                val text = if (result.success) {
                    "SYNCHRONIZED (RTT ${String.format(java.util.Locale.US, "%.2f", result.bestRttMs)} ms, drift ${String.format(java.util.Locale.US, "%.1f", result.driftPpm)} ppm)"
                } else if (timeSyncManager.isSynced) {
                    "SYNC HOLD - periodic update missed; previous clock model retained"
                } else {
                    "SYNC PENDING - retrying ESP32 ${_appConfig.value.esp32IpAddress}:${TimeSyncManager.DEFAULT_SYNC_PORT}"
                }

                _telemetry.value = _telemetry.value.copy(
                    timeSyncOffsetMs = timeSyncManager.getOffsetMs(),
                    timeSyncRttMs = timeSyncManager.getBestRttMs(),
                    timeSyncDriftPpm = timeSyncManager.getDriftPpm(),
                    isTimeSynced = timeSyncManager.isSynced,
                    timeSyncStatusText = text
                )

                delay(
                    if (result.success) TimeSyncManager.PERIODIC_RESYNC_MS
                    else 1000L
                )
            }
        }
    }

    fun toggleDemoMode(enable: Boolean? = null) {
        val newDemoState = enable ?: !_appConfig.value.isDemoMode
        updateConfig(isDemoMode = newDemoState)
        if (_isScanning.value) {
            if (newDemoState) imuPoseTracker.stop() else imuPoseTracker.start()
            arCorePoseManager.setupARCore(getApplication(), viewModelScope, newDemoState)
        }
    }

    fun triggerTimeSyncHandshake() {
        if (!_isScanning.value) return

        if (_appConfig.value.isDemoMode) {
            timeSyncManager.setDemoSynchronized()
            return
        }

        // Restart the sync loop so the next handshake happens immediately.
        // The TimeSyncManager serializes handshakes internally with a Mutex.
        startTimeSyncLoop(resetModel = false)
    }

    /**
     * Ask the normal UDP pipeline to freeze the next fully reassembled 360° scan.
     * Returns false when scanning is not active, because no complete frame can arrive.
     */
    fun requestLidarCalibrationScan(): Boolean {
        if (!_isScanning.value) {
            _calibrationCapturePending.value = false
            return false
        }
        _calibrationFrame.value = null
        _calibrationCapturePending.value = true
        calibrationCaptureRequested = true
        return true
    }

    fun clearLidarCalibrationScan() {
        calibrationCaptureRequested = false
        _calibrationCapturePending.value = false
        _calibrationFrame.value = null
    }

    fun updateConfig(
        udpPort: Int? = null,
        ipAddress: String? = null,
        isDemoMode: Boolean? = null,
        extrinsics: ExtrinsicOffsets? = null,
        pointSizeDp: Float? = null,
        colorScheme: PointColorScheme? = null,
        udpProtocol: UdpPacketProtocol? = null,
        customProtocolConfig: com.example.model.CustomUdpProtocolConfig? = null,
        autoHideHudEnabled: Boolean? = null,
        hapticsEnabled: Boolean? = null,
        autosaveEnabled: Boolean? = null,
        showFloorGrid: Boolean? = null,
        showScannerCursor: Boolean? = null,
        showLiveScan: Boolean? = null,
        showLidarPlane: Boolean? = null,
        showCoordinateAxes: Boolean? = null
    ) {
        val current = _appConfig.value
        val updated = current.copy(
            udpPort = udpPort ?: current.udpPort,
            esp32IpAddress = ipAddress ?: current.esp32IpAddress,
            isDemoMode = isDemoMode ?: current.isDemoMode,
            extrinsics = extrinsics ?: current.extrinsics,
            pointSizeDp = pointSizeDp ?: current.pointSizeDp,
            colorScheme = colorScheme ?: current.colorScheme,
            udpProtocol = udpProtocol ?: current.udpProtocol,
            customProtocolConfig = customProtocolConfig ?: current.customProtocolConfig,
            autoHideHudEnabled = autoHideHudEnabled ?: current.autoHideHudEnabled,
            hapticsEnabled = hapticsEnabled ?: current.hapticsEnabled,
            autosaveEnabled = autosaveEnabled ?: current.autosaveEnabled,
            showFloorGrid = showFloorGrid ?: current.showFloorGrid,
            showScannerCursor = showScannerCursor ?: current.showScannerCursor,
            showLiveScan = showLiveScan ?: current.showLiveScan,
            showLidarPlane = showLidarPlane ?: current.showLidarPlane,
            showCoordinateAxes = showCoordinateAxes ?: current.showCoordinateAxes
        )

        val networkChanged =
            updated.udpPort != current.udpPort ||
            updated.esp32IpAddress != current.esp32IpAddress ||
            updated.isDemoMode != current.isDemoMode
        val mountingChanged = updated.extrinsics != current.extrinsics

        _appConfig.value = updated
        configStore.save(updated)

        if (_isScanning.value && updated.autosaveEnabled != current.autosaveEnabled) {
            if (updated.autosaveEnabled) {
                sessionStore.startNewSession(sessionStartedWallMs.takeIf { it > 0L } ?: System.currentTimeMillis())
                sessionJournalActive = true
                val existing = synchronized(internalPoints) { ArrayList(internalPoints) }
                if (existing.isNotEmpty()) {
                    viewModelScope.launch(Dispatchers.IO) {
                        sessionStore.appendPoints(existing)
                        lastAutosaveElapsedNs = SystemClock.elapsedRealtimeNanos()
                    }
                }
            } else {
                viewModelScope.launch(Dispatchers.IO) {
                    flushAutosavePendingBlocking()
                    sessionJournalActive = false
                }
            }
        }

        // Never mix points transformed with two different LiDAR mounting calibrations.
        if (mountingChanged) {
            synchronized(internalPoints) { internalPoints.clear() }
            _pointCloudList.value = emptyList()
            _livePointList.value = emptyList()
            lastMapPublishNs = 0L
            lidarScanMatcher.reset()
            hybridPoseEstimator.reset()
            // Re-anchor immediately from the next healthy ARCore pose using the new rigid transform.
            sensorFusionEngine.clearHistory()
            synchronized(pendingAutosavePoints) { pendingAutosavePoints.clear() }
            if (updated.autosaveEnabled && sessionJournalActive) {
                viewModelScope.launch(Dispatchers.IO) {
                    sessionStore.startNewSession(System.currentTimeMillis())
                    _recoveryAvailable.value = false
                }
            }
        }

        // Visual/mounting settings do not require tearing down a healthy UDP/ARCore session.
        // Restart only when the actual network/demo source changes.
        if (_isScanning.value && networkChanged) {
            udpReceiver.start(viewModelScope, updated.udpPort, updated.isDemoMode)
            arCorePoseManager.setupARCore(getApplication(), viewModelScope, updated.isDemoMode)
            startTimeSyncLoop(resetModel = true)
        }
    }

    fun clearPointCloud() {
        recoveredMapLoaded = false
        synchronized(internalPoints) { internalPoints.clear() }
        synchronized(pendingAutosavePoints) { pendingAutosavePoints.clear() }
        _pointCloudList.value = emptyList()
        _livePointList.value = emptyList()
        lastMapPublishNs = 0L
        sessionPointsAdded = 0
        sessionDistanceMeters = 0f
        sliceSpacingSumMeters = 0f
        sliceSpacingSamples = 0
        recentMotionSegments.clear()
        sensorFusionEngine.clearHistory()
        if (_appConfig.value.autosaveEnabled) {
            viewModelScope.launch(Dispatchers.IO) {
                sessionStore.startNewSession(System.currentTimeMillis())
                sessionJournalActive = _isScanning.value
                _recoveryAvailable.value = false
            }
        } else {
            sessionStore.delete()
            _recoveryAvailable.value = false
        }
    }

    /**
     * Build a bounded, evenly sampled snapshot for rendering while retaining the
     * full internal point cloud for export. Must be called while internalPoints is locked.
     */
    private fun buildRenderSnapshotLocked(
        source: List<WorldPoint3D>,
        maxPoints: Int
    ): List<WorldPoint3D> {
        if (source.size <= maxPoints) return ArrayList(source)
        val result = ArrayList<WorldPoint3D>(maxPoints)
        val stride = source.size.toDouble() / maxPoints.toDouble()
        var cursor = 0.0
        repeat(maxPoints) {
            val index = cursor.toInt().coerceIn(0, source.lastIndex)
            result.add(source[index])
            cursor += stride
        }
        return result
    }

    fun exportMap(format: MapExporter.ExportFormat) {
        viewModelScope.launch {
            val snapshot = synchronized(internalPoints) { ArrayList(internalPoints) }
            val result = mapExporter.exportPointCloud(
                points = snapshot,
                format = format
            )
            _exportResult.value = result
        }
    }

    fun clearExportResult() {
        _exportResult.value = null
    }

    fun shareExportedFile() {
        _exportResult.value?.let { result ->
            mapExporter.shareExportedFile(result)
        }
    }

    override fun onCleared() {
        timeSyncJob?.cancel()
        frameProcessingJob?.cancel()
        telemetryJob?.cancel()
        autosaveJob?.cancel()
        if (_appConfig.value.autosaveEnabled && sessionJournalActive) {
            flushAutosavePendingBlocking()
        }
        udpReceiver.stop()
        timeSyncManager.reset()
        imuPoseTracker.stop()
        lidarScanMatcher.reset()
        arCorePoseManager.close()
        super.onCleared()
    }

}

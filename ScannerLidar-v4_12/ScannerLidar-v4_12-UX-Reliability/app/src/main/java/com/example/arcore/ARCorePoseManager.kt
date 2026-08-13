package com.example.arcore

import android.content.Context
import android.util.Log
import android.os.SystemClock
import com.example.model.SurfaceClass
import com.example.model.TrackingAndConnectionStatus
import com.example.network.DetectedPlaneInfo
import com.example.network.SensorFusionEngine
import com.example.localization.HybridPoseEstimator
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.Frame
import com.google.ar.core.Plane
import com.google.ar.core.Pose
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Owns ARCore and feeds two kinds of data to SensorFusionEngine:
 *  1) timestamped physical-camera 6-DoF poses
 *  2) tracked plane snapshots used to classify LiDAR points as floor/wall/ceiling
 */
class ARCorePoseManager(
    private val sensorFusionEngine: SensorFusionEngine,
    private val hybridPoseEstimator: HybridPoseEstimator
) {
    private val TAG = "ARCorePoseManager"

    @Volatile private var arSession: Session? = null

    private val _trackingState = MutableStateFlow(TrackingState.STOPPED)
    val trackingState: StateFlow<TrackingState> = _trackingState.asStateFlow()

    private val _isArCoreAvailable = MutableStateFlow(false)
    val isArCoreAvailable: StateFlow<Boolean> = _isArCoreAvailable.asStateFlow()

    private val _trackingFailureReason = MutableStateFlow("NONE")
    val trackingFailureReason: StateFlow<String> = _trackingFailureReason.asStateFlow()

    private val _currentPosePosition = MutableStateFlow(floatArrayOf(0f, 0f, 0f))
    val currentPosePosition: StateFlow<FloatArray> = _currentPosePosition.asStateFlow()

    private val _currentPoseEuler = MutableStateFlow(floatArrayOf(0f, 0f, 0f))
    val currentPoseEuler: StateFlow<FloatArray> = _currentPoseEuler.asStateFlow()

    // v4.2: the 3D viewport uses the quaternion directly. Euler values are kept only for HUD text.
    private val _currentPoseQuaternion = MutableStateFlow(floatArrayOf(0f, 0f, 0f, 1f))
    val currentPoseQuaternion: StateFlow<FloatArray> = _currentPoseQuaternion.asStateFlow()

    @Volatile var poseRateHz: Int = 0
        private set

    private var simulatedPoseJob: Job? = null
    private var isArCoreSupportedOnDevice: Boolean? = null

    // GL-thread state
    private var textureBoundSession: Session? = null
    private var textureBoundId: Int = -1
    private var lastArFrameTimestampNs: Long = -1L
    private var poseRateWindowStartNs: Long = 0L
    private var poseRateCounter: Int = 0
    private var lastPlaneSnapshotNs: Long = 0L

    fun setupARCore(context: Context, scope: CoroutineScope, isDemoMode: Boolean) {
        if (isDemoMode) {
            _isArCoreAvailable.value = false
            try { arSession?.pause() } catch (_: Exception) {}
            startSimulatedPoseLoop(scope)
            return
        }

        simulatedPoseJob?.cancel()
        simulatedPoseJob = null

        arSession?.let {
            try {
                it.resume()
                _isArCoreAvailable.value = true
                return
            } catch (e: Exception) {
                Log.w(TAG, "Existing ARCore session could not resume: ${e.message}")
            }
        }

        if (isArCoreSupportedOnDevice == false) {
            _isArCoreAvailable.value = false
            startSimulatedPoseLoop(scope)
            return
        }

        val isArCorePackageInstalled = try {
            context.packageManager.getPackageInfo("com.google.ar.core", 0)
            true
        } catch (_: Exception) {
            false
        }

        if (!isArCorePackageInstalled) {
            Log.w(TAG, "Google Play Services for AR is not installed. Using simulated pose.")
            isArCoreSupportedOnDevice = false
            _isArCoreAvailable.value = false
            startSimulatedPoseLoop(scope)
            return
        }

        try {
            val availability = ArCoreApk.getInstance().checkAvailability(context)
            Log.i(TAG, "ARCore availability: $availability")

            if (availability == ArCoreApk.Availability.SUPPORTED_INSTALLED) {
                val session = Session(context)
                val config = Config(session).apply {
                    updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
                    focusMode = Config.FocusMode.AUTO
                    // Explicitly request both horizontal and vertical planes.
                    planeFindingMode = Config.PlaneFindingMode.HORIZONTAL_AND_VERTICAL
                }
                session.configure(config)
                session.resume()

                arSession = session
                textureBoundSession = null
                textureBoundId = -1
                lastArFrameTimestampNs = -1L
                poseRateWindowStartNs = 0L
                poseRateCounter = 0
                poseRateHz = 0
                lastPlaneSnapshotNs = 0L
                sensorFusionEngine.updateDetectedPlanes(emptyList())

                isArCoreSupportedOnDevice = true
                _isArCoreAvailable.value = true
                _trackingState.value = TrackingState.PAUSED
                _trackingFailureReason.value = "NONE"
                hybridPoseEstimator.onArCoreTrackingState(false, "NONE")
                Log.i(TAG, "ARCore session created; horizontal+vertical plane finding enabled")
            } else {
                Log.w(TAG, "ARCore unsupported/not installed ($availability). Using simulated pose.")
                isArCoreSupportedOnDevice = false
                _isArCoreAvailable.value = false
                startSimulatedPoseLoop(scope)
            }
        } catch (se: SecurityException) {
            Log.e(TAG, "Camera permission missing for ARCore: ${se.message}")
            _isArCoreAvailable.value = false
            _trackingState.value = TrackingState.STOPPED
            hybridPoseEstimator.onArCoreTrackingState(false, "CAMERA_PERMISSION")
        } catch (e: Exception) {
            Log.e(TAG, "ARCore setup exception: ${e.message}", e)
            _isArCoreAvailable.value = false
            _trackingState.value = TrackingState.STOPPED
            _trackingFailureReason.value = "ARCORE_SETUP_ERROR"
            hybridPoseEstimator.onArCoreTrackingState(false, "ARCORE_SETUP_ERROR")
        }
    }

    /** Called by ARCoreFramePump.Renderer.onDrawFrame() with a valid GL context. */
    fun onGlFrame(cameraTextureId: Int) {
        val session = arSession ?: return
        try {
            if (textureBoundSession !== session || textureBoundId != cameraTextureId) {
                session.setCameraTextureName(cameraTextureId)
                textureBoundSession = session
                textureBoundId = cameraTextureId
                Log.i(TAG, "ARCore camera OES texture attached: $cameraTextureId")
            }

            val frame = session.update()
            updateFrame(session, frame)
        } catch (_: com.google.ar.core.exceptions.SessionPausedException) {
        } catch (e: com.google.ar.core.exceptions.CameraNotAvailableException) {
            Log.e(TAG, "ARCore camera unavailable: ${e.message}")
            _trackingState.value = TrackingState.STOPPED
            _trackingFailureReason.value = "CAMERA_UNAVAILABLE"
            hybridPoseEstimator.onArCoreTrackingState(false, "CAMERA_UNAVAILABLE")
        } catch (e: com.google.ar.core.exceptions.MissingGlContextException) {
            Log.e(TAG, "ARCore update without GL context: ${e.message}")
        } catch (e: Exception) {
            Log.e(TAG, "ARCore frame update failed: ${e.message}", e)
        }
    }

    fun onGlSurfaceChanged(displayRotation: Int, width: Int, height: Int) {
        try {
            arSession?.setDisplayGeometry(displayRotation, width.coerceAtLeast(1), height.coerceAtLeast(1))
        } catch (e: Exception) {
            Log.w(TAG, "setDisplayGeometry failed: ${e.message}")
        }
    }

    /**
     * Normalize ARCore's explicitly-unspecified Frame.timestamp time base into
     * SystemClock.elapsedRealtimeNanos(), which is also used by SensorEvent.timestamp
     * and by the LiDAR ESP->Android clock model.
     *
     * Current ARCore implementations are commonly BOOTTIME based, but some devices /
     * versions may be closer to Android uptime. We compare the raw frame timestamp to
     * both clocks at the same instant and, only when uptime is clearly the closer domain,
     * add the measured BOOTTIME-uptime offset. This preserves camera capture timing
     * instead of replacing it with processing time.
     */
    private fun arFrameTimestampInElapsedDomain(rawTimestampNs: Long): Long {
        if (rawTimestampNs <= 0L) return SystemClock.elapsedRealtimeNanos()

        val elapsedNow = SystemClock.elapsedRealtimeNanos()
        val uptimeNow = System.nanoTime()
        val distToElapsed = kotlin.math.abs(elapsedNow - rawTimestampNs)
        val distToUptime = kotlin.math.abs(uptimeNow - rawTimestampNs)

        // 100 ms hysteresis avoids switching domains due only to normal camera latency
        // on a freshly booted device where BOOTTIME and uptime are still almost equal.
        return if (distToUptime + 100_000_000L < distToElapsed) {
            rawTimestampNs + (elapsedNow - uptimeNow)
        } else {
            rawTimestampNs
        }
    }

    private fun updateFrame(session: Session, frame: Frame) {
        val camera = frame.camera
        val state = camera.trackingState
        _trackingState.value = state
        val failure = if (state == TrackingState.TRACKING) "NONE" else camera.trackingFailureReason.name
        _trackingFailureReason.value = failure
        hybridPoseEstimator.onArCoreTrackingState(state == TrackingState.TRACKING, failure)

        // Convert ARCore's unspecified capture-time domain into our common BOOTTIME domain.
        val timestampNs = arFrameTimestampInElapsedDomain(frame.timestamp)
        if (timestampNs <= 0L || timestampNs == lastArFrameTimestampNs) return
        lastArFrameTimestampNs = timestampNs

        if (state == TrackingState.TRACKING) {
            // Use the Android DEVICE sensor frame, not the camera image frame. This coordinate
            // system is tied to the phone body/native orientation and is unaffected by display
            // rotation, which makes it the correct reference for a LiDAR rigidly mounted to the phone.
            val pose = frame.androidSensorPose
            val translation = pose.translation
            val quat = pose.rotationQuaternion

            _currentPosePosition.value = translation.clone()
            _currentPoseQuaternion.value = quat.clone()
            _currentPoseEuler.value = extractEulerAngles(quat)
            hybridPoseEstimator.onArCorePose(timestampNs, translation, quat)

            val now = System.nanoTime()
            if (poseRateWindowStartNs == 0L) poseRateWindowStartNs = now
            poseRateCounter++
            if (now - poseRateWindowStartNs >= 1_000_000_000L) {
                poseRateHz = poseRateCounter
                poseRateCounter = 0
                poseRateWindowStartNs = now
            }

            // Plane snapshots are slower-changing than the camera pose; ~5 Hz is sufficient and
            // avoids allocating Plane collections at render-frame rate.
            if (now - lastPlaneSnapshotNs >= 200_000_000L) {
                updatePlaneSnapshot(session, pose)
                lastPlaneSnapshotNs = now
            }
        }
    }

    private data class RawPlane(
        val plane: Plane,
        val centerPose: Pose,
        val normal: FloatArray,
        val cameraSignedDistance: Float
    )

    private fun updatePlaneSnapshot(session: Session, cameraPose: Pose) {
        try {
            val cameraPos = cameraPose.translation
            val raw = session.getAllTrackables(Plane::class.java)
                .asSequence()
                .filter { it.trackingState == TrackingState.TRACKING && it.subsumedBy == null }
                .map { plane ->
                    val centerPose = plane.centerPose
                    val normal = centerPose.getTransformedAxis(1, 1.0f)
                    val center = centerPose.translation
                    val cameraDelta = floatArrayOf(
                        cameraPos[0] - center[0],
                        cameraPos[1] - center[1],
                        cameraPos[2] - center[2]
                    )
                    val signed = dot(cameraDelta, normal)
                    RawPlane(plane, centerPose, normal, signed)
                }
                .toList()

            // ARCore calls any upward horizontal surface the same type (floor/table/etc.).
            // The likely floor is the tracked upward plane farthest below the camera, within a
            // realistic indoor range. Other upward planes remain HORIZONTAL_SURFACE.
            val floorCandidate = raw
                .filter {
                    it.plane.type == Plane.Type.HORIZONTAL_UPWARD_FACING &&
                        it.cameraSignedDistance in 0.25f..3.0f
                }
                .maxByOrNull { it.cameraSignedDistance }

            val snapshots = raw.map { rp ->
                val semantic = when (rp.plane.type) {
                    Plane.Type.VERTICAL -> SurfaceClass.WALL
                    Plane.Type.HORIZONTAL_DOWNWARD_FACING -> SurfaceClass.CEILING
                    Plane.Type.HORIZONTAL_UPWARD_FACING -> {
                        if (rp === floorCandidate) SurfaceClass.FLOOR
                        else SurfaceClass.HORIZONTAL_SURFACE
                    }
                    else -> SurfaceClass.UNKNOWN
                }

                DetectedPlaneInfo(
                    surfaceClass = semantic,
                    center = rp.centerPose.translation.clone(),
                    centerRotation = rp.centerPose.rotationQuaternion.clone(),
                    extentX = rp.plane.extentX,
                    extentZ = rp.plane.extentZ
                )
            }

            sensorFusionEngine.updateDetectedPlanes(snapshots)
        } catch (e: Exception) {
            Log.w(TAG, "Plane snapshot update failed: ${e.message}")
        }
    }

    private fun dot(a: FloatArray, b: FloatArray): Float =
        a[0] * b[0] + a[1] * b[1] + a[2] * b[2]

    private fun startSimulatedPoseLoop(scope: CoroutineScope) {
        simulatedPoseJob?.cancel()
        simulatedPoseJob = scope.launch(Dispatchers.Default) {
            _trackingState.value = TrackingState.TRACKING
            _trackingFailureReason.value = "NONE"
            hybridPoseEstimator.onArCoreTrackingState(true, "NONE")
            sensorFusionEngine.updateDetectedPlanes(emptyList())
            Log.i(TAG, "Simulated 6-DoF trajectory active")

            var counter = 0
            var rateStart = SystemClock.elapsedRealtimeNanos()
            while (isActive) {
                val nowNs = SystemClock.elapsedRealtimeNanos()
                val timeSec = nowNs / 1_000_000_000.0
                val simulatedPose = com.example.model.House3DSimulator.getPhonePoseAtTime(timeSec)

                _currentPosePosition.value = simulatedPose.position.clone()
                _currentPoseQuaternion.value = simulatedPose.rotationQuaternion.clone()
                _currentPoseEuler.value = extractEulerAngles(simulatedPose.rotationQuaternion)
                hybridPoseEstimator.onArCorePose(nowNs, simulatedPose.position, simulatedPose.rotationQuaternion)

                counter++
                if (nowNs - rateStart >= 1_000_000_000L) {
                    poseRateHz = counter
                    counter = 0
                    rateStart = nowNs
                }
                delay(33)
            }
        }
    }

    fun pause() {
        simulatedPoseJob?.cancel()
        hybridPoseEstimator.onArCoreTrackingState(false, "SESSION_PAUSED")
        try { arSession?.pause() } catch (e: Exception) {
            Log.e(TAG, "Error pausing ARCore session: ${e.message}")
        }
    }

    fun resume() {
        try { arSession?.resume() } catch (e: Exception) {
            Log.e(TAG, "Error resuming ARCore session: ${e.message}")
        }
    }

    fun close() {
        simulatedPoseJob?.cancel()
        simulatedPoseJob = null
        val session = arSession
        arSession = null
        textureBoundSession = null
        textureBoundId = -1
        sensorFusionEngine.updateDetectedPlanes(emptyList())
        hybridPoseEstimator.onArCoreTrackingState(false, "SESSION_CLOSED")
        try { session?.pause() } catch (_: Exception) {}
        try { session?.close() } catch (_: Exception) {}
    }

    fun getStatusDotState(isUdpActive: Boolean): TrackingAndConnectionStatus {
        val arTracking = _trackingState.value == TrackingState.TRACKING
        return if (arTracking && isUdpActive) TrackingAndConnectionStatus.GREEN
        else TrackingAndConnectionStatus.ORANGE
    }

    private fun extractEulerAngles(q: FloatArray): FloatArray {
        val qx = q[0]; val qy = q[1]; val qz = q[2]; val qw = q[3]
        val sinrCosp = 2.0f * (qw * qx + qy * qz)
        val cosrCosp = 1.0f - 2.0f * (qx * qx + qy * qy)
        val roll = Math.toDegrees(Math.atan2(sinrCosp.toDouble(), cosrCosp.toDouble())).toFloat()

        val sinp = 2.0f * (qw * qy - qz * qx)
        val pitch = if (Math.abs(sinp) >= 1.0f) {
            Math.toDegrees(Math.copySign(Math.PI / 2.0, sinp.toDouble())).toFloat()
        } else {
            Math.toDegrees(Math.asin(sinp.toDouble())).toFloat()
        }

        val sinyCosp = 2.0f * (qw * qz + qx * qy)
        val cosyCosp = 1.0f - 2.0f * (qy * qy + qz * qz)
        val yaw = Math.toDegrees(Math.atan2(sinyCosp.toDouble(), cosyCosp.toDouble())).toFloat()
        return floatArrayOf(roll, pitch, yaw)
    }
}

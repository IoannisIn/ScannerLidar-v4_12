package com.example.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Undo
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.material3.Button
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.AlertDialog
import com.example.model.WorldPoint3D
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.export.MapExporter
import com.example.model.AppConfig
import com.example.model.ScanQualityLevel
import com.example.model.ScanSessionSummary
import com.example.model.TrackingAndConnectionStatus
import java.util.Locale

/**
 * LiDAR HUD Aesthetic UI Container.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SlamHudUi(
    viewModel: SlamViewModel,
    modifier: Modifier = Modifier
) {
    val pointCloud by viewModel.pointCloudList.collectAsState()
    val isScanning by viewModel.isScanning.collectAsState()
    val isPaused by viewModel.isPaused.collectAsState()
    val scanSummary by viewModel.scanSummary.collectAsState()
    val recoveryAvailable by viewModel.recoveryAvailable.collectAsState()
    val telemetry by viewModel.telemetry.collectAsState()
    val statusDotState by viewModel.statusDotState.collectAsState()
    val config by viewModel.appConfig.collectAsState()
    val exportResult by viewModel.exportResult.collectAsState()
    val calibrationFrame by viewModel.calibrationFrame.collectAsState()
    val calibrationCapturePending by viewModel.calibrationCapturePending.collectAsState()

    var showSettingsSheet by remember { mutableStateOf(false) }
    var showLidarCalibration by remember { mutableStateOf(false) }
    var showManualLidarCalibration by remember { mutableStateOf(false) }
    var showExportDialog by remember { mutableStateOf(false) }
    var showStatsDialog by remember { mutableStateOf(false) }
    var showStatusInfoTooltip by remember { mutableStateOf(false) }
    var showDiagnosticHud by remember { mutableStateOf(false) }
    var showViewSheet by remember { mutableStateOf(false) }
    var recenterSignal by remember { mutableIntStateOf(0) }
    var isHudVisible by remember { mutableStateOf(true) }
    var lastTouchTimeMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    // Auto-hide HUD after 7 seconds of inactivity if enabled in settings
    LaunchedEffect(isHudVisible, config.autoHideHudEnabled, lastTouchTimeMs) {
        if (config.autoHideHudEnabled && isHudVisible) {
            kotlinx.coroutines.delay(7000L)
            isHudVisible = false
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        // 1. Fullscreen 3D Viewport (Pitch Black + Neon Green Points)
        RealtimeLidarViewport(
            viewModel = viewModel,
            points = pointCloud,
            config = config,
            floorY = telemetry.detectedFloorY,
            recenterSignal = recenterSignal,
            onViewportSingleTap = {
                isHudVisible = !isHudVisible
                lastTouchTimeMs = System.currentTimeMillis()
            },
            modifier = Modifier.fillMaxSize()
        )

        // ARCore needs Session.update() to run on a thread with a valid OpenGL context.
        // This tiny GL surface is only a frame pump; the visible LiDAR viewport remains Compose Canvas.
        if (!config.isDemoMode) {
            ARCoreFramePump(
                poseManager = viewModel.arCorePoseManager,
                active = isScanning,
                modifier = Modifier
                    .size(2.dp)
                    .align(Alignment.BottomEnd)
            )
        }

        // 2. Floating "TAP TO SHOW HUD" pill when HUD is auto-hidden
        AnimatedVisibility(
            visible = !isHudVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 10.dp)
        ) {
            Surface(
                onClick = {
                    isHudVisible = true
                    lastTouchTimeMs = System.currentTimeMillis()
                },
                color = Color(0xDD09120C),
                shape = RoundedCornerShape(20.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF00FF66))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Visibility,
                        contentDescription = "Show HUD",
                        tint = Color(0xFF00FF66),
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "TAP SCREEN TO SHOW HUD",
                        color = Color(0xFF00FF66),
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }

        // 3. Compact operator HUD. Daily scanning shows only decision-relevant
        // information; engineering telemetry is one tap away under DETAILS.
        AnimatedVisibility(
            visible = isHudVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopStart)
        ) {
            Box(
                modifier = Modifier
                    .statusBarsPadding()
                    .padding(top = 10.dp, start = 10.dp, end = 72.dp)
            ) {
                Surface(
                    color = Color(0xD908120C),
                    shape = RoundedCornerShape(14.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0x4400FF66)),
                    modifier = Modifier.widthIn(max = 290.dp)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text(
                                    text = if (config.isDemoMode) "DELTA-2G DEMO" else "DELTA-2G SCANNER",
                                    color = if (config.isDemoMode) Color(0xFFFFB300) else Color(0xFF00FF66),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                                Text(
                                    text = String.format(Locale.US, "%,d points", telemetry.totalPoints),
                                    color = Color.White,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                            Surface(
                                onClick = { showDiagnosticHud = !showDiagnosticHud },
                                color = Color(0x2200E5FF),
                                shape = RoundedCornerShape(8.dp),
                                border = androidx.compose.foundation.BorderStroke(1.dp, Color(0x5500E5FF))
                            ) {
                                Text(
                                    text = if (showDiagnosticHud) "LESS" else "DETAILS",
                                    color = Color(0xFF00E5FF),
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)
                                )
                            }
                        }

                        Spacer(Modifier.height(7.dp))
                        val qualityColor = when (telemetry.scanQualityLevel) {
                            ScanQualityLevel.EXCELLENT -> Color(0xFF00FF66)
                            ScanQualityLevel.GOOD -> Color(0xFF80FF72)
                            ScanQualityLevel.FAIR -> Color(0xFFFFB300)
                            ScanQualityLevel.POOR -> Color(0xFFFF5252)
                            ScanQualityLevel.PAUSED -> Color(0xFF00E5FF)
                            ScanQualityLevel.INITIALIZING -> Color(0xFF00E5FF)
                            ScanQualityLevel.IDLE -> Color.Gray
                        }
                        Surface(
                            color = qualityColor.copy(alpha = 0.10f),
                            shape = RoundedCornerShape(8.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, qualityColor.copy(alpha = 0.45f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "SCAN ${telemetry.scanQualityLevel.label} · ${telemetry.scanQualityScore}",
                                    color = qualityColor,
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                        Text(
                            text = telemetry.scanGuidance,
                            color = if (telemetry.scanQualityLevel == ScanQualityLevel.POOR) Color(0xFFFF8A80) else Color.LightGray,
                            fontSize = 9.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                        if (isScanning && !isPaused) {
                            Text(
                                text = buildString {
                                    append(String.format(Locale.US, "%.2f m/s", telemetry.scannerSpeedMps))
                                    if (telemetry.sliceSpacingCm.isFinite()) {
                                        append(String.format(Locale.US, "  ·  slices %.1f cm", telemetry.sliceSpacingCm))
                                    }
                                },
                                color = Color(0xFFB0BEC5),
                                fontSize = 8.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }

                        Spacer(Modifier.height(7.dp))
                        Text(
                            text = telemetry.localizationMode,
                            color = if (telemetry.localizationMode.contains("IMU Only", ignoreCase = true)) Color(0xFFFFB300) else Color(0xFF00E5FF),
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace
                        )
                        Text(
                            text = "FLOOR ${telemetry.detectedFloorPlanes}  ·  WALL ${telemetry.detectedWallPlanes}  ·  CEIL ${telemetry.detectedCeilingPlanes}",
                            color = Color(0xFFFFB300),
                            fontSize = 9.sp,
                            fontFamily = FontFamily.Monospace
                        )

                        AnimatedVisibility(showDiagnosticHud) {
                            Column(modifier = Modifier.padding(top = 8.dp)) {
                                HudDivider()
                                Text("MOUNT: ${config.extrinsics.mountPreset.label}", color = Color.LightGray, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                                Text("UDP: ${telemetry.udpPacketRateHz} Hz  ·  ${config.udpProtocol.label}", color = if (telemetry.udpPacketRateHz > 0) Color(0xFF00FF66) else Color.Gray, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                                Text(
                                    text = if (telemetry.isTimeSynced) String.format(Locale.US, "SYNC: %.2f ms  ·  drift %.1f ppm", telemetry.timeSyncRttMs, telemetry.timeSyncDriftPpm) else "SYNC: PENDING",
                                    color = if (telemetry.isTimeSynced) Color.LightGray else Color(0xFFFFB300),
                                    fontSize = 9.sp, fontFamily = FontFamily.Monospace
                                )
                                Text(String.format(Locale.US, "IMU %d Hz  ·  ODOM %d Hz  ·  C %.2f  ·  RMSE %.1f cm", telemetry.imuRateHz, telemetry.lidarOdometryRateHz, telemetry.lidarMatchConfidence, telemetry.lidarMatchRmseCm), color = Color.LightGray, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                                Text(String.format(Locale.US, "PIPE %.1f ms  ·  AUTOSAVE %s  ·  LOSSES %d", telemetry.processingLatencyMs, telemetry.autosaveStatusText, telemetry.trackingLossCount), color = Color.LightGray, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                                Text(String.format(Locale.US, "POS X %.2f  Y %.2f  Z %.2f", telemetry.currentPositionX, telemetry.currentPositionY, telemetry.currentPositionZ), color = Color(0xFF00E5FF), fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                                Text(String.format(Locale.US, "ATT R %.1f°  P %.1f°  Y %.1f°", telemetry.currentRollDeg, telemetry.currentPitchDeg, telemetry.currentYawDeg), color = Color(0xFF00E5FF), fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                                if (telemetry.arTrackingFailureReason != "NONE") {
                                    Text("ARCORE: ${telemetry.arTrackingFailureReason}", color = Color(0xFFFF9800), fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                                }
                                Spacer(Modifier.height(6.dp))
                                Surface(
                                    onClick = { showStatsDialog = true },
                                    color = Color(0x1800FF66),
                                    shape = RoundedCornerShape(7.dp),
                                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0x4400FF66))
                                ) {
                                    Text("MAP STATISTICS", color = Color(0xFF00FF66), fontSize = 8.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp))
                                }
                            }
                        }
                    }
                }
            }
        }

        // 4. Top-Right Status Dot (Tracking & Connection Indicator)
        AnimatedVisibility(
            visible = isHudVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopEnd)
        ) {
            Box(
                modifier = Modifier
                    .statusBarsPadding()
                    .padding(16.dp)
            ) {
                Column(horizontalAlignment = Alignment.End) {
                    StatusDotIndicator(
                        status = statusDotState,
                        onClick = { showStatusInfoTooltip = !showStatusInfoTooltip }
                    )

                    AnimatedVisibility(visible = showStatusInfoTooltip) {
                        Card(
                            modifier = Modifier
                                .padding(top = 8.dp)
                                .width(220.dp),
                            colors = CardDefaults.cardColors(containerColor = Color(0xEE0D1912)),
                            border = androidx.compose.foundation.BorderStroke(1.dp, Color(0x6600FF66))
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text(
                                    text = if (statusDotState == TrackingAndConnectionStatus.GREEN)
                                        "● GREEN STATUS" else "● ORANGE STATUS",
                                    color = if (statusDotState == TrackingAndConnectionStatus.GREEN)
                                        Color(0xFF00FF66) else Color(0xFFFF9800),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = telemetry.statusText,
                                    color = Color.White,
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                    }
                }
            }
        }

        // 5. v4.8 operator toolbar: six deliberate actions, no duplicate debug
        // controls and no accidental Demo/Hardware switching during a scan.
        AnimatedVisibility(
            visible = isHudVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            Box(
                modifier = Modifier
                    .navigationBarsPadding()
                    .padding(bottom = 10.dp, start = 10.dp, end = 10.dp)
            ) {
                Surface(
                    color = Color(0xF209120C),
                    shape = RoundedCornerShape(18.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0x5500FF66))
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (isScanning) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OperatorButton(
                                    label = if (isPaused) "RESUME" else "PAUSE",
                                    icon = if (isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                                    accent = Color(0xFFFFB300),
                                    onClick = { viewModel.togglePause() }
                                )
                                OperatorButton(
                                    label = "UNDO 5s",
                                    icon = Icons.Default.Undo,
                                    accent = Color(0xFF00E5FF),
                                    onClick = { viewModel.undoRecentSection(5) }
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            OperatorButton(
                                label = if (isScanning) "STOP" else "SCAN",
                                icon = if (isScanning) Icons.Default.Stop else Icons.Default.PlayArrow,
                                accent = if (isScanning) Color(0xFFFF5252) else Color(0xFF00FF66),
                                filled = true,
                                onClick = { viewModel.toggleScanning() }
                            )
                            OperatorButton("RESET", Icons.Default.CenterFocusStrong, Color(0xFF00E5FF)) { recenterSignal++ }
                            OperatorButton("VIEW", Icons.Default.Palette, Color(0xFF00E5FF)) { showViewSheet = true }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            OperatorButton("CLEAR", Icons.Default.Delete, Color(0xFFFF5252)) { viewModel.clearPointCloud() }
                            OperatorButton("EXPORT", Icons.Default.Download, Color(0xFF00E5FF)) { showExportDialog = true }
                            OperatorButton("SETUP", Icons.Default.Settings, Color(0xFF00FF66)) { showSettingsSheet = true }
                        }
                    }
                }
            }
        }

        // Point Cloud Stats Dialog
        if (showStatsDialog) {
            PointCloudStatsDialog(
                points = pointCloud,
                config = config,
                telemetry = telemetry,
                onDismiss = { showStatsDialog = false }
            )
        }

        // Settings Bottom Sheet
        if (showSettingsSheet) {
            SettingsV48BottomSheet(
                config = config,
                telemetry = telemetry,
                onDismiss = { showSettingsSheet = false },
                onTriggerTimeSyncHandshake = { viewModel.triggerTimeSyncHandshake() },
                onOpenLidarCalibration = { updated ->
                    viewModel.updateConfig(
                        udpPort = updated.udpPort,
                        ipAddress = updated.esp32IpAddress,
                        isDemoMode = updated.isDemoMode,
                        extrinsics = updated.extrinsics,
                        pointSizeDp = updated.pointSizeDp,
                        colorScheme = updated.colorScheme,
                        udpProtocol = updated.udpProtocol,
                        customProtocolConfig = updated.customProtocolConfig,
                        autoHideHudEnabled = updated.autoHideHudEnabled,
                        hapticsEnabled = updated.hapticsEnabled,
                        autosaveEnabled = updated.autosaveEnabled,
                        showFloorGrid = updated.showFloorGrid,
                        showScannerCursor = updated.showScannerCursor,
                        showLiveScan = updated.showLiveScan,
                        showLidarPlane = updated.showLidarPlane,
                        showCoordinateAxes = updated.showCoordinateAxes
                    )
                    showSettingsSheet = false
                    showLidarCalibration = true
                    viewModel.clearLidarCalibrationScan()
                },
                onSaveConfig = { updated ->
                    viewModel.updateConfig(
                        udpPort = updated.udpPort,
                        ipAddress = updated.esp32IpAddress,
                        isDemoMode = updated.isDemoMode,
                        extrinsics = updated.extrinsics,
                        pointSizeDp = updated.pointSizeDp,
                        colorScheme = updated.colorScheme,
                        udpProtocol = updated.udpProtocol,
                        customProtocolConfig = updated.customProtocolConfig,
                        autoHideHudEnabled = updated.autoHideHudEnabled,
                        hapticsEnabled = updated.hapticsEnabled,
                        autosaveEnabled = updated.autosaveEnabled,
                        showFloorGrid = updated.showFloorGrid,
                        showScannerCursor = updated.showScannerCursor,
                        showLiveScan = updated.showLiveScan,
                        showLidarPlane = updated.showLidarPlane,
                        showCoordinateAxes = updated.showCoordinateAxes
                    )
                    showSettingsSheet = false
                }
            )
        }

        if (showViewSheet) {
            ViewModeBottomSheet(
                config = config,
                onDismiss = { showViewSheet = false },
                onUpdate = { scheme -> viewModel.updateConfig(colorScheme = scheme) }
            )
        }

        // Visual LiDAR calibration wizard. It freezes one complete raw 360° frame
        // from the existing receiver and edits only scan-plane mirror / angle offset.
        if (showLidarCalibration) {
            val expectedFloorDistance = if (
                telemetry.detectedFloorY.isFinite() &&
                telemetry.currentPositionY.isFinite() &&
                telemetry.currentPositionY > telemetry.detectedFloorY
            ) {
                telemetry.currentPositionY - telemetry.detectedFloorY
            } else {
                Float.NaN
            }

            LidarCalibrationDialog(
                frame = calibrationFrame,
                capturePending = calibrationCapturePending,
                isScanning = isScanning,
                currentExtrinsics = config.extrinsics,
                gravityDevice = viewModel.imuPoseTracker.getLatestGravityVector(),
                expectedFloorDistanceMeters = expectedFloorDistance,
                onCaptureNextRevolution = { viewModel.requestLidarCalibrationScan() },
                onApply = { calibratedExtrinsics ->
                    viewModel.updateConfig(extrinsics = calibratedExtrinsics)
                    viewModel.clearLidarCalibrationScan()
                    showLidarCalibration = false
                },
                onOpenManual = {
                    showLidarCalibration = false
                    showManualLidarCalibration = true
                },
                onDismiss = {
                    viewModel.clearLidarCalibrationScan()
                    showLidarCalibration = false
                }
            )
        }

        if (showManualLidarCalibration) {
            ManualLidarCalibrationDialog(
                frame = calibrationFrame,
                capturePending = calibrationCapturePending,
                isScanning = isScanning,
                currentExtrinsics = config.extrinsics,
                onCaptureNextRevolution = { viewModel.requestLidarCalibrationScan() },
                onApply = { calibratedExtrinsics ->
                    viewModel.updateConfig(extrinsics = calibratedExtrinsics)
                    viewModel.clearLidarCalibrationScan()
                    showManualLidarCalibration = false
                },
                onDismiss = {
                    viewModel.clearLidarCalibrationScan()
                    showManualLidarCalibration = false
                }
            )
        }

        if (recoveryAvailable && !isScanning) {
            RecoveryDialog(
                onRecover = { viewModel.recoverAutosavedSession() },
                onDiscard = { viewModel.discardAutosavedSession() }
            )
        }

        if (scanSummary != null) {
            ScanSummaryDialog(
                summary = scanSummary!!,
                onDismiss = { viewModel.clearScanSummary() },
                onExport = {
                    viewModel.clearScanSummary()
                    showExportDialog = true
                }
            )
        }

        // Export Dialog
        if (showExportDialog) {
            ExportDialog(
                pointCount = telemetry.totalPoints,
                exportResult = exportResult,
                onDismiss = {
                    showExportDialog = false
                    viewModel.clearExportResult()
                },
                onExportFormat = { format ->
                    viewModel.exportMap(format)
                },
                onShare = {
                    viewModel.shareExportedFile()
                }
            )
        }
    }
}


@Composable
private fun HudDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(Color.White.copy(alpha = 0.08f))
    )
    Spacer(Modifier.height(7.dp))
}

@Composable
private fun OperatorButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    accent: Color,
    filled: Boolean = false,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        color = if (filled) accent.copy(alpha = 0.92f) else accent.copy(alpha = 0.10f),
        shape = RoundedCornerShape(10.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, accent.copy(alpha = if (filled) 0.95f else 0.45f)),
        modifier = Modifier.widthIn(min = 78.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(icon, null, tint = if (filled && accent != Color(0xFFFF5252)) Color.Black else accent, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(4.dp))
            Text(
                label,
                color = if (filled && accent != Color(0xFFFF5252)) Color.Black else if (filled) Color.White else accent,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}

/**
 * Top-Right Status Dot Indicator Component with Pulsing Glow Effect.
 */
@Composable
fun StatusDotIndicator(
    status: TrackingAndConnectionStatus,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val infiniteTransition = rememberInfiniteTransition(label = "pulse")
    val alphaPulse by infiniteTransition.animateFloat(
        initialValue = 0.4f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(800),
            repeatMode = RepeatMode.Reverse
        ),
        label = "alpha"
    )

    val dotColor = when (status) {
        TrackingAndConnectionStatus.GREEN -> Color(0xFF00FF66)
        TrackingAndConnectionStatus.ORANGE -> Color(0xFFFF9800)
    }

    val statusText = when (status) {
        TrackingAndConnectionStatus.GREEN -> "TRACKING"
        TrackingAndConnectionStatus.ORANGE -> "RELOCALIZING"
    }

    Surface(
        color = Color(0xDD0A140F),
        shape = RoundedCornerShape(20.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, dotColor.copy(alpha = 0.6f)),
        modifier = modifier
            .clickable { onClick() }
            .testTag("status_dot_indicator")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(dotColor)
                    .alpha(alphaPulse)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = statusText,
                color = dotColor,
                fontWeight = FontWeight.Bold,
                fontSize = 9.sp,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}


@Composable
private fun RecoveryDialog(
    onRecover: () -> Unit,
    onDiscard: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { /* Require an explicit choice so a new scan cannot silently overwrite recovery. */ },
        containerColor = Color(0xFF0D1B14),
        title = {
            Text("RECOVER PREVIOUS SCAN?", color = Color(0xFF00FF66), fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
        },
        text = {
            Text(
                "Autosaved point-cloud data from the previous session was found. Recovery restores the map for review/export; localization restarts fresh if you scan again.",
                color = Color.LightGray,
                fontSize = 12.sp
            )
        },
        confirmButton = {
            Button(onClick = onRecover, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00C853))) {
                Text("RECOVER", color = Color.Black, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDiscard) {
                Text("DISCARD", color = Color(0xFFFF8A80), fontWeight = FontWeight.Bold)
            }
        }
    )
}

@Composable
private fun ScanSummaryDialog(
    summary: ScanSessionSummary,
    onDismiss: () -> Unit,
    onExport: () -> Unit
) {
    val totalSec = summary.durationMs / 1000L
    val min = totalSec / 60L
    val sec = totalSec % 60L
    val poorSec = summary.poorQualityDurationMs / 1000f
    val qualityColor = when {
        summary.averageQualityScore >= 88 -> Color(0xFF00FF66)
        summary.averageQualityScore >= 72 -> Color(0xFF80FF72)
        summary.averageQualityScore >= 52 -> Color(0xFFFFB300)
        else -> Color(0xFFFF5252)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF0D1B14),
        title = {
            Text("SCAN COMPLETE", color = Color(0xFF00FF66), fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SummaryLine("Duration", String.format(Locale.US, "%02d:%02d", min, sec), Color.White)
                SummaryLine("Distance", String.format(Locale.US, "%.1f m", summary.distanceMeters), Color.White)
                SummaryLine("New points", String.format(Locale.US, "%,d", summary.pointsAdded), Color.White)
                SummaryLine("Average quality", "${summary.averageQualityScore}/100", qualityColor)
                SummaryLine(
                    "Average slice spacing",
                    if (summary.averageSliceSpacingCm.isFinite()) String.format(Locale.US, "%.1f cm", summary.averageSliceSpacingCm) else "—",
                    Color.White
                )
                SummaryLine("Max speed", String.format(Locale.US, "%.2f m/s", summary.maxSpeedMps), Color.White)
                SummaryLine("Tracking losses", summary.trackingLossCount.toString(), if (summary.trackingLossCount == 0) Color(0xFF00FF66) else Color(0xFFFFB300))
                SummaryLine("Poor-quality time", String.format(Locale.US, "%.1f s", poorSec), if (poorSec < 1f) Color(0xFF00FF66) else Color(0xFFFFB300))
            }
        },
        confirmButton = {
            Button(onClick = onExport, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E5FF))) {
                Text("EXPORT", color = Color.Black, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("CLOSE", color = Color.LightGray) }
        }
    )
}

@Composable
private fun SummaryLine(label: String, value: String, valueColor: Color) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = Color.Gray, fontSize = 11.sp)
        Text(value, color = valueColor, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
    }
}

/** Export point cloud dialog. */
@Composable
fun ExportDialog(
    pointCount: Int,
    exportResult: MapExporter.ExportResult?,
    onDismiss: () -> Unit,
    onExportFormat: (MapExporter.ExportFormat) -> Unit,
    onShare: () -> Unit
) {
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF0D1B14)),
            shape = RoundedCornerShape(16.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF00FF66))
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Text(
                    text = "EXPORT 3D POINT CLOUD MAP",
                    color = Color(0xFF00FF66),
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    fontFamily = FontFamily.Monospace
                )

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = "Total Collected Points: ${String.format(Locale.US, "%,d", pointCount)}",
                    color = Color.White,
                    fontSize = 13.sp
                )

                Spacer(modifier = Modifier.height(16.dp))

                if (exportResult == null) {
                    Text(
                        text = "Choose Export Format:",
                        color = Color.Gray,
                        fontSize = 12.sp
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = { onExportFormat(MapExporter.ExportFormat.PLY_ASCII) },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00C853)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(".PLY Format", fontWeight = FontWeight.Bold)
                        }

                        Button(
                            onClick = { onExportFormat(MapExporter.ExportFormat.PCD_ASCII) },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00B0FF)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(".PCD Format", fontWeight = FontWeight.Bold)
                        }
                    }
                } else {
                    if (exportResult.isSuccess) {
                        Text(
                            text = "✓ EXPORT SUCCESSFUL",
                            color = Color(0xFF00FF66),
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Saved to:\n${exportResult.filePath}",
                            color = Color.LightGray,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )

                        Spacer(modifier = Modifier.height(16.dp))

                        Button(
                            onClick = onShare,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E5FF)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.Share, contentDescription = "Share", tint = Color.Black)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("SHARE FILE", color = Color.Black, fontWeight = FontWeight.Bold)
                        }
                    } else {
                        Text(
                            text = "❌ Export Error: ${exportResult.errorMessage}",
                            color = Color(0xFFFF5252),
                            fontSize = 12.sp
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Text("CLOSE", color = Color.Gray)
                }
            }
        }
    }
}

/**
 * Real-time Point Cloud Statistics and Spatial Bounding Box Modal.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PointCloudStatsDialog(
    points: List<WorldPoint3D>,
    config: com.example.model.AppConfig,
    telemetry: com.example.model.SlamTelemetry,
    onDismiss: () -> Unit
) {
    val renderSnapshotCount = points.size
    val totalCount = telemetry.totalPoints.coerceAtLeast(renderSnapshotCount)
    var minX = Float.MAX_VALUE
    var maxX = -Float.MAX_VALUE
    var minY = Float.MAX_VALUE
    var maxY = -Float.MAX_VALUE
    var minZ = Float.MAX_VALUE
    var maxZ = -Float.MAX_VALUE

    if (renderSnapshotCount > 0) {
        val step = (renderSnapshotCount / 2000).coerceAtLeast(1)
        for (i in 0 until renderSnapshotCount step step) {
            val p = points[i]
            if (p.x < minX) minX = p.x
            if (p.x > maxX) maxX = p.x
            if (p.y < minY) minY = p.y
            if (p.y > maxY) maxY = p.y
            if (p.z < minZ) minZ = p.z
            if (p.z > maxZ) maxZ = p.z
        }
    } else {
        minX = 0f; maxX = 0f; minY = 0f; maxY = 0f; minZ = 0f; maxZ = 0f
    }

    val spanX = if (renderSnapshotCount > 0) (maxX - minX) else 0f
    val spanY = if (renderSnapshotCount > 0) (maxY - minY) else 0f
    val spanZ = if (renderSnapshotCount > 0) (maxZ - minZ) else 0f
    // Payload-only estimate; JVM object overhead is device/runtime dependent.
    val estimatedPayloadKb = (totalCount * 28L) / 1024L
    val activeRenderBatch = renderSnapshotCount.coerceAtMost(30000)

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xF20B150E),
        titleContentColor = Color(0xFF00FF66),
        shape = RoundedCornerShape(20.dp),
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Analytics,
                    contentDescription = null,
                    tint = Color(0xFF00FF66),
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "POINT CLOUD STATS",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    color = Color(0xFF132219),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, Color(0x4400FF66)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text("DENSITY & CAPACITY", color = Color(0xFF00E5FF), fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                        Spacer(modifier = Modifier.height(6.dp))
                        StatRow("Total Registered Points", String.format(Locale.US, "%,d pts", totalCount), Color(0xFF00FF66))
                        StatRow("Map UI Snapshot", String.format(Locale.US, "%,d / 30,000 pts", activeRenderBatch), Color.White)
                        StatRow("Max Buffer Capacity", String.format(Locale.US, "%,d pts", config.maxPointCloudCapacity), Color.Gray)
                        StatRow("Point Payload Estimate", if (estimatedPayloadKb > 1024) String.format(Locale.US, "%.2f MB", estimatedPayloadKb / 1024f) else "$estimatedPayloadKb KB", Color.LightGray)
                    }
                }

                Surface(
                    color = Color(0xFF132219),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, Color(0x4400E5FF)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text("SPATIAL BOUNDING BOX", color = Color(0xFF00E5FF), fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                        Spacer(modifier = Modifier.height(6.dp))
                        StatRow("X Span (Width)", String.format(Locale.US, "%.2f m (%.2f to %.2f)", spanX, minX, maxX), Color.White)
                        StatRow("Y Span (Height)", String.format(Locale.US, "%.2f m (%.2f to %.2f)", spanY, minY, maxY), Color.White)
                        StatRow("Z Span (Depth)", String.format(Locale.US, "%.2f m (%.2f to %.2f)", spanZ, minZ, maxZ), Color.White)
                    }
                }

                Surface(
                    color = Color(0xFF132219),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, Color(0x33FFFFFF)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text("STREAM & VISUAL METRICS", color = Color(0xFF00E5FF), fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                        Spacer(modifier = Modifier.height(6.dp))
                        StatRow("UDP Packet Stream Rate", "${telemetry.udpPacketRateHz} Hz", Color(0xFF00FF66))
                        StatRow("Time Alignment Sync", telemetry.timeSyncStatusText, Color(0xFF00FF66))
                        StatRow("Color Palette", config.colorScheme.label, Color.White)
                        StatRow("Dot Size Diameter", "${String.format(Locale.US, "%.1f", config.pointSizeDp)} dp", Color.White)
                        StatRow("UDP Data Protocol", config.udpProtocol.label, Color(0xFFFFCC00))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("close_stats_button")
            ) {
                Text("CLOSE", color = Color(0xFF00FF66), fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            }
        }
    )
}

@Composable
private fun RealtimeLidarViewport(
    viewModel: SlamViewModel,
    points: List<WorldPoint3D>,
    config: AppConfig,
    floorY: Float,
    recenterSignal: Int,
    onViewportSingleTap: () -> Unit,
    modifier: Modifier = Modifier
) {
    // Keep 30-60 Hz pose/live-scan state inside this small composition scope instead
    // of invalidating the entire 2000-line HUD on every ARCore frame.
    val posePos by viewModel.hybridPoseEstimator.currentPosition.collectAsState()
    val poseQuat by viewModel.hybridPoseEstimator.currentQuaternion.collectAsState()
    val livePoints by viewModel.livePointList.collectAsState()

    Lidar3DViewport(
        points = points,
        livePoints = livePoints,
        phonePosition = posePos,
        phoneQuaternion = poseQuat,
        extrinsics = config.extrinsics,
        floorY = floorY,
        pointSizeDp = config.pointSizeDp,
        colorScheme = config.colorScheme,
        showFloorGrid = config.showFloorGrid,
        showScannerCursor = config.showScannerCursor,
        showLiveScan = config.showLiveScan,
        showLidarPlane = config.showLidarPlane,
        showCoordinateAxes = config.showCoordinateAxes,
        recenterSignal = recenterSignal,
        onSingleTap = onViewportSingleTap,
        modifier = modifier
    )
}

@Composable
fun StatRow(label: String, value: String, valueColor: Color) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = label, color = Color.Gray, fontSize = 11.sp)
        Text(text = value, color = valueColor, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
    }
}

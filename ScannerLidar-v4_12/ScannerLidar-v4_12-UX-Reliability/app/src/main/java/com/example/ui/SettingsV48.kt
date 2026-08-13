package com.example.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DisplaySettings
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.AppConfig
import com.example.model.CustomUdpProtocolConfig
import com.example.model.ExtrinsicOffsets
import com.example.model.LidarMountPreset
import com.example.model.PacketChecksumType
import com.example.model.PointColorScheme
import com.example.model.PointDataLayout
import com.example.model.SlamTelemetry
import com.example.model.TimestampFormat
import com.example.model.UdpPacketProtocol
import java.util.Locale

private val UiGreen = Color(0xFF00FF66)
private val UiCyan = Color(0xFF00E5FF)
private val UiAmber = Color(0xFFFFB300)
private val UiRed = Color(0xFFFF5252)
private val UiPanel = Color(0xFF101C16)
private val UiCard = Color(0xFF132219)
private val UiCard2 = Color(0xFF17271E)

enum class SettingsSection(val label: String) {
    SCANNER("SCANNER"), DISPLAY("DISPLAY"), SYSTEM("SYSTEM")
}

/**
 * v4.8 reorganized settings: common scanner controls stay visible, engineering/network
 * details remain available under Advanced so no previous capability is removed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsV48BottomSheet(
    config: AppConfig,
    telemetry: SlamTelemetry,
    onDismiss: () -> Unit,
    onSaveConfig: (AppConfig) -> Unit,
    onTriggerTimeSyncHandshake: () -> Unit,
    onOpenLidarCalibration: (AppConfig) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    var section by remember { mutableStateOf(SettingsSection.SCANNER) }

    var isDemoMode by remember { mutableStateOf(config.isDemoMode) }
    var ipAddress by remember { mutableStateOf(config.esp32IpAddress) }
    var udpPortText by remember { mutableStateOf(config.udpPort.toString()) }
    var selectedProtocol by remember { mutableStateOf(config.udpProtocol) }
    var autoHideEnabled by remember { mutableStateOf(config.autoHideHudEnabled) }
    var hapticsEnabled by remember { mutableStateOf(config.hapticsEnabled) }
    var autosaveEnabled by remember { mutableStateOf(config.autosaveEnabled) }

    var selectedColorScheme by remember { mutableStateOf(config.colorScheme) }
    var pointSizeVal by remember { mutableFloatStateOf(config.pointSizeDp) }
    var showFloorGrid by remember { mutableStateOf(config.showFloorGrid) }
    var showScannerCursor by remember { mutableStateOf(config.showScannerCursor) }
    var showLiveScan by remember { mutableStateOf(config.showLiveScan) }
    var showLidarPlane by remember { mutableStateOf(config.showLidarPlane) }
    var showCoordinateAxes by remember { mutableStateOf(config.showCoordinateAxes) }

    var xOffset by remember { mutableStateOf(config.extrinsics.xOffset.toString()) }
    var yOffset by remember { mutableStateOf(config.extrinsics.yOffset.toString()) }
    var zOffset by remember { mutableStateOf(config.extrinsics.zOffset.toString()) }
    var rollDeg by remember { mutableStateOf(config.extrinsics.rollDeg.toString()) }
    var pitchDeg by remember { mutableStateOf(config.extrinsics.pitchDeg.toString()) }
    var yawDeg by remember { mutableStateOf(config.extrinsics.yawDeg.toString()) }
    var angleOffsetDeg by remember { mutableStateOf(config.extrinsics.angleOffsetDeg.toString()) }
    var invertLidarAngle by remember { mutableStateOf(config.extrinsics.invertAngle) }
    var mountPreset by remember { mutableStateOf(config.extrinsics.mountPreset) }
    var showAdvancedMount by remember { mutableStateOf(false) }
    var showAdvancedSystem by remember { mutableStateOf(false) }

    var customMagicHex by remember { mutableStateOf(config.customProtocolConfig.headerMagicHex) }
    var customTimestampFormat by remember { mutableStateOf(config.customProtocolConfig.timestampFormat) }
    var customPointLayout by remember { mutableStateOf(config.customProtocolConfig.pointLayout) }
    var customPayloadBytes by remember { mutableIntStateOf(config.customProtocolConfig.framePayloadBytes) }
    var customChecksumType by remember { mutableStateOf(config.customProtocolConfig.checksumType) }

    fun buildConfig(): AppConfig {
        val ext = ExtrinsicOffsets(
            xOffset = xOffset.toFloatOrNull() ?: config.extrinsics.xOffset,
            yOffset = yOffset.toFloatOrNull() ?: config.extrinsics.yOffset,
            zOffset = zOffset.toFloatOrNull() ?: config.extrinsics.zOffset,
            rollDeg = rollDeg.toFloatOrNull() ?: mountPreset.rollDeg,
            pitchDeg = pitchDeg.toFloatOrNull() ?: mountPreset.pitchDeg,
            yawDeg = yawDeg.toFloatOrNull() ?: mountPreset.yawDeg,
            angleOffsetDeg = angleOffsetDeg.toFloatOrNull() ?: config.extrinsics.angleOffsetDeg,
            invertAngle = invertLidarAngle,
            mountPreset = mountPreset
        )
        return config.copy(
            udpPort = udpPortText.toIntOrNull() ?: config.udpPort,
            esp32IpAddress = ipAddress,
            isDemoMode = isDemoMode,
            extrinsics = ext,
            pointSizeDp = pointSizeVal,
            colorScheme = selectedColorScheme,
            udpProtocol = selectedProtocol,
            customProtocolConfig = CustomUdpProtocolConfig(
                headerMagicHex = customMagicHex,
                timestampFormat = customTimestampFormat,
                pointLayout = customPointLayout,
                framePayloadBytes = customPayloadBytes,
                checksumType = customChecksumType
            ),
            autoHideHudEnabled = autoHideEnabled,
            hapticsEnabled = hapticsEnabled,
            autosaveEnabled = autosaveEnabled,
            showFloorGrid = showFloorGrid,
            showScannerCursor = showScannerCursor,
            showLiveScan = showLiveScan,
            showLidarPlane = showLidarPlane,
            showCoordinateAxes = showCoordinateAxes
        )
    }

    // Settings are intentionally not dismissed by the Android Back button.
    // If the software keyboard is open, Back only hides it and clears focus.
    // Leaving this screen is explicit: SAVE & CLOSE or the X button.
    BackHandler(enabled = true) {
        keyboardController?.hide()
        focusManager.clearFocus(force = true)
    }

    ModalBottomSheet(
        onDismissRequest = { /* Explicit close only: X or SAVE & CLOSE. */ },
        sheetState = sheetState,
        containerColor = UiPanel,
        contentColor = Color.White
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.94f)
                .navigationBarsPadding()
        ) {
            // Fixed header: always visible, including while the settings body scrolls.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("SCANNER SETUP", color = UiGreen, fontWeight = FontWeight.Bold, fontSize = 17.sp, fontFamily = FontFamily.Monospace)
                    Text("Hardware, display and system settings", color = Color.Gray, fontSize = 10.sp)
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close settings without saving",
                        tint = Color.White
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
            Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                SettingsTabs(section = section, onSelect = { section = it })
            }
            Spacer(Modifier.height(10.dp))

            // Only the settings body scrolls. The SAVE button below is a fixed footer.
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 16.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                when (section) {
                SettingsSection.SCANNER -> ScannerSettingsPage(
                    config = config,
                    mountPreset = mountPreset,
                    onMountPreset = { preset ->
                        mountPreset = preset
                        if (preset != LidarMountPreset.CUSTOM) {
                            rollDeg = preset.rollDeg.toString()
                            pitchDeg = preset.pitchDeg.toString()
                            yawDeg = preset.yawDeg.toString()
                        }
                    },
                    showAdvanced = showAdvancedMount,
                    onToggleAdvanced = { showAdvancedMount = !showAdvancedMount },
                    xOffset = xOffset, onXOffset = { xOffset = it },
                    yOffset = yOffset, onYOffset = { yOffset = it },
                    zOffset = zOffset, onZOffset = { zOffset = it },
                    rollDeg = rollDeg, onRollDeg = { rollDeg = it; mountPreset = LidarMountPreset.CUSTOM },
                    pitchDeg = pitchDeg, onPitchDeg = { pitchDeg = it; mountPreset = LidarMountPreset.CUSTOM },
                    yawDeg = yawDeg, onYawDeg = { yawDeg = it; mountPreset = LidarMountPreset.CUSTOM },
                    angleOffsetDeg = angleOffsetDeg, onAngleOffsetDeg = { angleOffsetDeg = it },
                    invertLidarAngle = invertLidarAngle, onInvertAngle = { invertLidarAngle = it },
                    onOpenLidarCalibration = { onOpenLidarCalibration(buildConfig()) }
                )

                SettingsSection.DISPLAY -> DisplaySettingsPage(
                    selectedColorScheme = selectedColorScheme,
                    onColorScheme = { selectedColorScheme = it },
                    pointSizeVal = pointSizeVal,
                    onPointSize = { pointSizeVal = it },
                    showFloorGrid = showFloorGrid, onFloorGrid = { showFloorGrid = it },
                    showScannerCursor = showScannerCursor, onScannerCursor = { showScannerCursor = it },
                    showLiveScan = showLiveScan, onLiveScan = { showLiveScan = it },
                    showLidarPlane = showLidarPlane, onLidarPlane = { showLidarPlane = it },
                    showCoordinateAxes = showCoordinateAxes, onCoordinateAxes = { showCoordinateAxes = it },
                    autoHideEnabled = autoHideEnabled, onAutoHide = { autoHideEnabled = it }
                )

                SettingsSection.SYSTEM -> SystemSettingsPage(
                    config = config,
                    telemetry = telemetry,
                    isDemoMode = isDemoMode, onDemoMode = { isDemoMode = it },
                    ipAddress = ipAddress, onIpAddress = { ipAddress = it },
                    udpPortText = udpPortText, onUdpPort = { udpPortText = it },
                    selectedProtocol = selectedProtocol, onProtocol = { selectedProtocol = it },
                    hapticsEnabled = hapticsEnabled, onHaptics = { hapticsEnabled = it },
                    autosaveEnabled = autosaveEnabled, onAutosave = { autosaveEnabled = it },
                    showAdvanced = showAdvancedSystem, onToggleAdvanced = { showAdvancedSystem = !showAdvancedSystem },
                    onResync = onTriggerTimeSyncHandshake,
                    customMagicHex = customMagicHex, onCustomMagic = { customMagicHex = it },
                    customTimestampFormat = customTimestampFormat, onTimestampFormat = { customTimestampFormat = it },
                    customPointLayout = customPointLayout, onPointLayout = { customPointLayout = it },
                    customPayloadBytes = customPayloadBytes, onPayloadBytes = { customPayloadBytes = it },
                    customChecksumType = customChecksumType, onChecksum = { customChecksumType = it }
                )
                }

                Spacer(Modifier.height(18.dp))
            }

            // Fixed footer. It stays fully visible above the system navigation area
            // and is never clipped by the scrollable settings content.
            Surface(
                color = UiPanel,
                tonalElevation = 4.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Button(
                    onClick = {
                        keyboardController?.hide()
                        focusManager.clearFocus(force = true)
                        onSaveConfig(buildConfig())
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = UiGreen),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                        .height(50.dp),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("SAVE & CLOSE", color = Color.Black, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}

@Composable
private fun SettingsTabs(section: SettingsSection, onSelect: (SettingsSection) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().background(Color(0xFF0B1510), RoundedCornerShape(12.dp)).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        SettingsSection.values().forEach { item ->
            val selected = item == section
            Surface(
                onClick = { onSelect(item) },
                color = if (selected) Color(0xFF183526) else Color.Transparent,
                shape = RoundedCornerShape(9.dp),
                border = if (selected) BorderStroke(1.dp, UiGreen.copy(alpha = 0.7f)) else null,
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    item.label,
                    modifier = Modifier.padding(vertical = 9.dp),
                    color = if (selected) UiGreen else Color.Gray,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
            }
        }
    }
}

@Composable
private fun ScannerSettingsPage(
    config: AppConfig,
    mountPreset: LidarMountPreset,
    onMountPreset: (LidarMountPreset) -> Unit,
    showAdvanced: Boolean,
    onToggleAdvanced: () -> Unit,
    xOffset: String, onXOffset: (String) -> Unit,
    yOffset: String, onYOffset: (String) -> Unit,
    zOffset: String, onZOffset: (String) -> Unit,
    rollDeg: String, onRollDeg: (String) -> Unit,
    pitchDeg: String, onPitchDeg: (String) -> Unit,
    yawDeg: String, onYawDeg: (String) -> Unit,
    angleOffsetDeg: String, onAngleOffsetDeg: (String) -> Unit,
    invertLidarAngle: Boolean, onInvertAngle: (Boolean) -> Unit,
    onOpenLidarCalibration: () -> Unit
) {
    val recommendedMount = LidarMountPreset.VERTICAL_PARALLEL_PHONE
    val usingRecommended = mountPreset == recommendedMount

    SettingsCard(title = "SCANNER CALIBRATION", accent = UiGreen) {
        Text("Hardware preset", color = Color.Gray, fontSize = 10.sp)
        Text("Back-mounted vertical Delta-2G", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        Spacer(Modifier.height(7.dp))
        StatusLine("Mount geometry", if (usingRecommended) "READY" else "NEEDS GUIDED SETUP", if (usingRecommended) UiGreen else UiAmber)
        StatusLine("Floor / down", if (angleOffsetDeg.toFloatOrNull() != null) "CALIBRATABLE" else "UNKNOWN", UiCyan)
        StatusLine("Left / right", "AUTO IN WIZARD", UiCyan)
        Spacer(Modifier.height(10.dp))
        Text(
            "The guided wizard detects the floor and resolves left/right automatically. No angles or mirror settings are required.",
            color = Color.LightGray,
            fontSize = 9.sp
        )
        Spacer(Modifier.height(9.dp))
        Button(
            onClick = onOpenLidarCalibration,
            colors = ButtonDefaults.buttonColors(containerColor = UiGreen),
            modifier = Modifier.fillMaxWidth().height(44.dp),
            shape = RoundedCornerShape(9.dp)
        ) {
            Icon(Icons.Default.Tune, null, tint = Color.Black, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("GUIDED CALIBRATION", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 11.sp)
        }
    }

    Spacer(Modifier.height(12.dp))
    AdvancedHeader("ADVANCED / CUSTOM MOUNTING", showAdvanced, onToggleAdvanced)
    AnimatedVisibility(showAdvanced) {
        Column(modifier = Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Only change these values for a different mechanical mount. Guided calibration is recommended for the scanner shown in the hardware photo.", color = UiAmber, fontSize = 9.sp)
            LidarMountPreset.values().forEach { preset ->
                SelectionRow(
                    title = preset.label,
                    subtitle = preset.description,
                    selected = preset == mountPreset,
                    onClick = { onMountPreset(preset) }
                )
            }
            Spacer(Modifier.height(4.dp))
            TripleField("X (m)", xOffset, onXOffset, "Y (m)", yOffset, onYOffset, "Z (m)", zOffset, onZOffset)
            TripleField("Roll °", rollDeg, onRollDeg, "Pitch °", pitchDeg, onPitchDeg, "Yaw °", yawDeg, onYawDeg)
            CompactField("Raw scan angle offset (°)", angleOffsetDeg, onAngleOffsetDeg)
            SettingSwitch("Mirror / reverse scan direction", "Normally resolved automatically by Guided Calibration.", invertLidarAngle, onInvertAngle)
        }
    }
}

@Composable
private fun DisplaySettingsPage(
    selectedColorScheme: PointColorScheme,
    onColorScheme: (PointColorScheme) -> Unit,
    pointSizeVal: Float,
    onPointSize: (Float) -> Unit,
    showFloorGrid: Boolean, onFloorGrid: (Boolean) -> Unit,
    showScannerCursor: Boolean, onScannerCursor: (Boolean) -> Unit,
    showLiveScan: Boolean, onLiveScan: (Boolean) -> Unit,
    showLidarPlane: Boolean, onLidarPlane: (Boolean) -> Unit,
    showCoordinateAxes: Boolean, onCoordinateAxes: (Boolean) -> Unit,
    autoHideEnabled: Boolean, onAutoHide: (Boolean) -> Unit
) {
    SectionTitle("POINT CLOUD")
    Text("Color mode", color = Color.Gray, fontSize = 10.sp)
    Spacer(Modifier.height(6.dp))
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        PointColorScheme.values().forEach { scheme ->
            ColorSchemeRow(scheme, selectedColorScheme == scheme) { onColorScheme(scheme) }
        }
    }

    Spacer(Modifier.height(14.dp))
    SettingsCard(title = "POINT SIZE", accent = UiCyan) {
        Text(String.format(Locale.US, "%.1f dp", pointSizeVal), color = Color.White, fontWeight = FontWeight.Bold)
        Slider(value = pointSizeVal, onValueChange = onPointSize, valueRange = 0.8f..4.0f)
    }

    Spacer(Modifier.height(12.dp))
    SectionTitle("VIEW OVERLAYS")
    SettingSwitch("Floor grid", "Reference grid at the detected floor height.", showFloorGrid, onFloorGrid)
    SettingSwitch("Scanner cursor", "Phone/scanner position and orientation indicator.", showScannerCursor, onScannerCursor)
    SettingSwitch("Live scan", "Amber low-latency latest revolution overlay.", showLiveScan, onLiveScan)
    SettingSwitch("LiDAR scan plane", "Diagnostic ring showing the physical scan plane.", showLidarPlane, onLidarPlane)
    SettingSwitch("Coordinate axes", "World X/Y/Z origin axes.", showCoordinateAxes, onCoordinateAxes)

    Spacer(Modifier.height(12.dp))
    SectionTitle("INTERFACE")
    SettingSwitch("Auto-hide controls", "Hide HUD after 7 seconds of inactivity.", autoHideEnabled, onAutoHide)
}

@Composable
private fun SystemSettingsPage(
    config: AppConfig,
    telemetry: SlamTelemetry,
    isDemoMode: Boolean, onDemoMode: (Boolean) -> Unit,
    ipAddress: String, onIpAddress: (String) -> Unit,
    udpPortText: String, onUdpPort: (String) -> Unit,
    selectedProtocol: UdpPacketProtocol, onProtocol: (UdpPacketProtocol) -> Unit,
    hapticsEnabled: Boolean, onHaptics: (Boolean) -> Unit,
    autosaveEnabled: Boolean, onAutosave: (Boolean) -> Unit,
    showAdvanced: Boolean, onToggleAdvanced: () -> Unit,
    onResync: () -> Unit,
    customMagicHex: String, onCustomMagic: (String) -> Unit,
    customTimestampFormat: TimestampFormat, onTimestampFormat: (TimestampFormat) -> Unit,
    customPointLayout: PointDataLayout, onPointLayout: (PointDataLayout) -> Unit,
    customPayloadBytes: Int, onPayloadBytes: (Int) -> Unit,
    customChecksumType: PacketChecksumType, onChecksum: (PacketChecksumType) -> Unit
) {
    SettingsCard(title = "CONNECTION", accent = if (telemetry.udpPacketRateHz > 0 || isDemoMode) UiGreen else UiAmber) {
        StatusLine("Source", if (isDemoMode) "DEMO" else "ESP32 ${config.esp32IpAddress}", if (isDemoMode) UiAmber else Color.White)
        StatusLine("UDP", "${telemetry.udpPacketRateHz} Hz", if (telemetry.udpPacketRateHz > 0) UiGreen else UiAmber)
        StatusLine("Time sync", if (telemetry.isTimeSynced) String.format(Locale.US, "OK · %.2f ms", telemetry.timeSyncRttMs) else "PENDING", if (telemetry.isTimeSynced) UiGreen else UiAmber)
        StatusLine("IMU", "${telemetry.imuRateHz} Hz", if (telemetry.imuRateHz > 0) UiGreen else Color.Gray)
        StatusLine("LiDAR odometry", "${telemetry.lidarOdometryRateHz} Hz", if (telemetry.lidarOdometryRateHz > 0) UiGreen else Color.Gray)
        StatusLine("Localization", telemetry.localizationMode, UiCyan)
    }

    Spacer(Modifier.height(12.dp))
    SettingsCard(title = "TRACKING", accent = UiCyan) {
        StatusLine("ARCore", telemetry.trackingStateName, if (telemetry.trackingStateName == "TRACKING") UiGreen else UiAmber)
        if (telemetry.arTrackingFailureReason != "NONE") StatusLine("Reason", telemetry.arTrackingFailureReason, UiAmber)
        StatusLine("Floor planes", telemetry.detectedFloorPlanes.toString(), Color.White)
        StatusLine("Walls", telemetry.detectedWallPlanes.toString(), Color.White)
        StatusLine("Ceilings", telemetry.detectedCeilingPlanes.toString(), Color.White)
    }

    Spacer(Modifier.height(12.dp))
    SectionTitle("OPERATOR ASSIST")
    SettingSwitch("Haptic guidance", "Short vibration for start/stop, poor scan quality and recovery.", hapticsEnabled, onHaptics)
    SettingSwitch("Autosave & recovery", "Journal new map points every few seconds so an interrupted scan can be recovered.", autosaveEnabled, onAutosave)

    Spacer(Modifier.height(12.dp))
    AdvancedHeader("ADVANCED", showAdvanced, onToggleAdvanced)
    AnimatedVisibility(showAdvanced) {
        Column(modifier = Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Surface(color = Color(0xFF2A220C), shape = RoundedCornerShape(9.dp), border = BorderStroke(1.dp, UiAmber.copy(alpha = 0.45f))) {
                Text("⚠ Advanced settings can affect network connectivity and packet decoding.", color = UiAmber, fontSize = 9.sp, modifier = Modifier.padding(9.dp))
            }

            SettingSwitch("Demo mode", "Use the synthetic house trajectory instead of hardware.", isDemoMode, onDemoMode)
            CompactField("ESP32 IP address", ipAddress, onIpAddress)
            CompactField("UDP receive port", udpPortText, onUdpPort)

            Text("UDP protocol", color = Color.Gray, fontSize = 10.sp)
            UdpPacketProtocol.values().forEach { proto ->
                SelectionRow(proto.label, proto.description, proto == selectedProtocol) { onProtocol(proto) }
            }

            Button(
                onClick = onResync,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF183526)),
                border = BorderStroke(1.dp, UiGreen.copy(alpha = 0.6f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Sync, null, tint = UiGreen, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("RESYNC TIME", color = UiGreen, fontWeight = FontWeight.Bold, fontSize = 10.sp)
            }

            if (selectedProtocol == UdpPacketProtocol.CUSTOM_USER_DEFINED) {
                SettingsCard(title = "CUSTOM UDP PACKET", accent = UiAmber) {
                    CompactField("Header magic", customMagicHex, onCustomMagic)
                    Spacer(Modifier.height(8.dp))
                    CompactEnumPicker("Timestamp", TimestampFormat.values().toList(), customTimestampFormat, { it.label }, onTimestampFormat)
                    Spacer(Modifier.height(8.dp))
                    CompactEnumPicker("Point layout", PointDataLayout.values().toList(), customPointLayout, { it.label }, onPointLayout)
                    Spacer(Modifier.height(8.dp))
                    CompactField("Frame payload bytes", customPayloadBytes.toString(), { onPayloadBytes(it.toIntOrNull() ?: customPayloadBytes) })
                    Spacer(Modifier.height(8.dp))
                    CompactEnumPicker("Checksum", PacketChecksumType.values().toList(), customChecksumType, { it.label }, onChecksum)
                }
            }

            SettingsCard(title = "ABOUT", accent = Color.Gray) {
                StatusLine("App", "v4.12 UX & RELIABILITY", UiGreen)
                StatusLine("LiDAR", "Delta-2G + ESP32 UDP", Color.White)
                StatusLine("Renderer", "Jetpack Compose Canvas", Color.White)
                StatusLine("Export", "PCD / ASCII PLY", Color.White)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ViewModeBottomSheet(
    config: AppConfig,
    onDismiss: () -> Unit,
    onUpdate: (PointColorScheme) -> Unit
) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = state, containerColor = UiPanel) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text("VIEW MODE", color = UiCyan, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            Text("Choose how the point cloud is visualized.", color = Color.Gray, fontSize = 10.sp)
            Spacer(Modifier.height(10.dp))

            SettingsCard(title = "3D NAVIGATION", accent = UiCyan) {
                StatusLine("1 finger drag", "Orbit / tilt", Color.White)
                StatusLine("2 finger drag", "Pan", Color.White)
                StatusLine("Pinch", "Zoom at fingers", Color.White)
                StatusLine("Double tap point", "Set orbit pivot", Color.White)
                StatusLine("RESET button", "Fit complete map", Color.White)
            }

            Spacer(Modifier.height(10.dp))
            PointColorScheme.values().forEach { scheme ->
                ColorSchemeRow(scheme, config.colorScheme == scheme) {
                    onUpdate(scheme)
                    onDismiss()
                }
                Spacer(Modifier.height(6.dp))
            }
            Spacer(Modifier.height(14.dp))
        }
    }
}

@Composable
private fun SettingsCard(title: String, accent: Color, content: @Composable ColumnScope.() -> Unit) {
    Surface(color = UiCard, shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, accent.copy(alpha = 0.28f)), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(title, color = accent, fontWeight = FontWeight.Bold, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, color = UiCyan, fontWeight = FontWeight.Bold, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
    Spacer(Modifier.height(7.dp))
}

@Composable
private fun StatusLine(label: String, value: String, valueColor: Color) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Color.Gray, fontSize = 10.sp)
        Text(value, color = valueColor, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
    }
}

@Composable
private fun SelectionRow(title: String, subtitle: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        color = if (selected) Color(0xFF173524) else UiCard,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, if (selected) UiGreen.copy(alpha = 0.75f) else Color.White.copy(alpha = 0.08f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(modifier = Modifier.size(10.dp).background(if (selected) UiGreen else Color.Gray, CircleShape))
            Spacer(Modifier.width(9.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, color = if (selected) UiGreen else Color.White, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                Text(subtitle, color = Color.Gray, fontSize = 8.sp)
            }
        }
    }
}

@Composable
private fun ColorSchemeRow(scheme: PointColorScheme, selected: Boolean, onClick: () -> Unit) {
    val badge = when (scheme) {
        PointColorScheme.NEON_GREEN -> UiGreen
        PointColorScheme.CYAN_GLOW -> UiCyan
        PointColorScheme.CYBER_MAGENTA -> Color(0xFFFF007F)
        PointColorScheme.AMBER_GOLD -> UiAmber
        PointColorScheme.PURE_WHITE -> Color.White
        PointColorScheme.ELEVATION_MAP -> Color(0xFFFF5722)
        PointColorScheme.INTENSITY_MAP -> Color(0xFF8BC34A)
        PointColorScheme.SURFACE_CLASSIFICATION -> Color(0xFF9C27B0)
    }
    Surface(onClick = onClick, color = if (selected) Color(0xFF173524) else UiCard, shape = RoundedCornerShape(9.dp), border = BorderStroke(1.dp, if (selected) badge else Color.White.copy(alpha = 0.07f))) {
        Row(modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).background(badge, CircleShape))
            Spacer(Modifier.width(8.dp))
            Text(scheme.label, color = if (selected) Color.White else Color.LightGray, fontSize = 10.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
            Spacer(Modifier.weight(1f))
            if (selected) Icon(Icons.Default.CheckCircle, null, tint = UiGreen, modifier = Modifier.size(15.dp))
        }
    }
}

@Composable
private fun SettingSwitch(title: String, subtitle: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Text(subtitle, color = Color.Gray, fontSize = 8.sp)
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(checkedThumbColor = UiGreen, checkedTrackColor = Color(0xFF1B3D2B))
        )
    }
}

@Composable
private fun AdvancedHeader(title: String, expanded: Boolean, onClick: () -> Unit) {
    Surface(onClick = onClick, color = Color(0xFF0E1913), shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, Color.White.copy(alpha = 0.09f)), modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.padding(11.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Build, null, tint = Color.Gray, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(7.dp))
                Text(title, color = Color.LightGray, fontWeight = FontWeight.Bold, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            }
            Text(if (expanded) "▲" else "▼", color = UiGreen, fontSize = 10.sp)
        }
    }
}

@Composable
private fun CompactField(label: String, value: String, onValueChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label, color = Color.Gray, fontSize = 9.sp) },
        singleLine = true,
        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = UiGreen, unfocusedBorderColor = Color.White.copy(alpha = 0.15f), focusedTextColor = Color.White, unfocusedTextColor = Color.White),
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun TripleField(
    l1: String, v1: String, c1: (String) -> Unit,
    l2: String, v2: String, c2: (String) -> Unit,
    l3: String, v3: String, c3: (String) -> Unit
) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.weight(1f)) { CompactField(l1, v1, c1) }
        Box(Modifier.weight(1f)) { CompactField(l2, v2, c2) }
        Box(Modifier.weight(1f)) { CompactField(l3, v3, c3) }
    }
}

@Composable
private fun <T> CompactEnumPicker(label: String, values: List<T>, selected: T, text: (T) -> String, onSelected: (T) -> Unit) {
    Text(label, color = Color.Gray, fontSize = 9.sp)
    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        values.forEach { item ->
            val active = item == selected
            Surface(onClick = { onSelected(item) }, color = if (active) Color(0xFF173524) else Color(0xFF0E1913), shape = RoundedCornerShape(8.dp), border = BorderStroke(1.dp, if (active) UiGreen else Color.White.copy(alpha = 0.08f))) {
                Text(text(item), color = if (active) UiGreen else Color.LightGray, fontSize = 8.sp, modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp))
            }
        }
    }
}

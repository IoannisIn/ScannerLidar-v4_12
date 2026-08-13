package com.example.session

import android.content.Context
import com.example.model.AppConfig
import com.example.model.CustomUdpProtocolConfig
import com.example.model.ExtrinsicOffsets
import com.example.model.LidarMountPreset
import com.example.model.PacketChecksumType
import com.example.model.PointColorScheme
import com.example.model.PointDataLayout
import com.example.model.TimestampFormat
import com.example.model.UdpPacketProtocol

/** Persistent local settings. Calibration and operator preferences survive app restarts. */
class AppConfigStore(context: Context) {
    private val prefs = context.getSharedPreferences("scanner_config_v1", Context.MODE_PRIVATE)

    fun load(): AppConfig {
        val defaults = AppConfig()
        val ext0 = defaults.extrinsics
        val custom0 = defaults.customProtocolConfig

        fun <T : Enum<T>> enumValue(name: String?, values: Array<T>, fallback: T): T =
            values.firstOrNull { it.name == name } ?: fallback

        val ext = ExtrinsicOffsets(
            xOffset = prefs.getFloat("ext_x", ext0.xOffset),
            yOffset = prefs.getFloat("ext_y", ext0.yOffset),
            zOffset = prefs.getFloat("ext_z", ext0.zOffset),
            rollDeg = prefs.getFloat("ext_roll", ext0.rollDeg),
            pitchDeg = prefs.getFloat("ext_pitch", ext0.pitchDeg),
            yawDeg = prefs.getFloat("ext_yaw", ext0.yawDeg),
            angleOffsetDeg = prefs.getFloat("ext_angle", ext0.angleOffsetDeg),
            invertAngle = prefs.getBoolean("ext_invert", ext0.invertAngle),
            mountPreset = enumValue(
                prefs.getString("ext_preset", null),
                LidarMountPreset.values(),
                ext0.mountPreset
            )
        )

        val custom = CustomUdpProtocolConfig(
            headerMagicHex = prefs.getString("custom_magic", custom0.headerMagicHex) ?: custom0.headerMagicHex,
            timestampFormat = enumValue(
                prefs.getString("custom_ts", null),
                TimestampFormat.values(),
                custom0.timestampFormat
            ),
            pointLayout = enumValue(
                prefs.getString("custom_layout", null),
                PointDataLayout.values(),
                custom0.pointLayout
            ),
            framePayloadBytes = prefs.getInt("custom_payload", custom0.framePayloadBytes),
            checksumType = enumValue(
                prefs.getString("custom_checksum", null),
                PacketChecksumType.values(),
                custom0.checksumType
            )
        )

        return defaults.copy(
            udpPort = prefs.getInt("udp_port", defaults.udpPort),
            esp32IpAddress = prefs.getString("esp_ip", defaults.esp32IpAddress) ?: defaults.esp32IpAddress,
            isDemoMode = prefs.getBoolean("demo", defaults.isDemoMode),
            maxPointCloudCapacity = prefs.getInt("max_points", defaults.maxPointCloudCapacity),
            pointSizeDp = prefs.getFloat("point_size", defaults.pointSizeDp),
            colorScheme = enumValue(prefs.getString("color", null), PointColorScheme.values(), defaults.colorScheme),
            udpProtocol = enumValue(prefs.getString("protocol", null), UdpPacketProtocol.values(), defaults.udpProtocol),
            customProtocolConfig = custom,
            autoHideHudEnabled = prefs.getBoolean("auto_hide", defaults.autoHideHudEnabled),
            hapticsEnabled = prefs.getBoolean("haptics", defaults.hapticsEnabled),
            autosaveEnabled = prefs.getBoolean("autosave", defaults.autosaveEnabled),
            showFloorGrid = prefs.getBoolean("show_floor", defaults.showFloorGrid),
            showScannerCursor = prefs.getBoolean("show_cursor", defaults.showScannerCursor),
            showLiveScan = prefs.getBoolean("show_live", defaults.showLiveScan),
            showLidarPlane = prefs.getBoolean("show_plane", defaults.showLidarPlane),
            showCoordinateAxes = prefs.getBoolean("show_axes", defaults.showCoordinateAxes),
            extrinsics = ext,
            minDistanceMeters = prefs.getFloat("min_dist", defaults.minDistanceMeters),
            maxDistanceMeters = prefs.getFloat("max_dist", defaults.maxDistanceMeters)
        )
    }

    fun save(config: AppConfig) {
        val e = config.extrinsics
        val c = config.customProtocolConfig
        prefs.edit()
            .putInt("udp_port", config.udpPort)
            .putString("esp_ip", config.esp32IpAddress)
            .putBoolean("demo", config.isDemoMode)
            .putInt("max_points", config.maxPointCloudCapacity)
            .putFloat("point_size", config.pointSizeDp)
            .putString("color", config.colorScheme.name)
            .putString("protocol", config.udpProtocol.name)
            .putBoolean("auto_hide", config.autoHideHudEnabled)
            .putBoolean("haptics", config.hapticsEnabled)
            .putBoolean("autosave", config.autosaveEnabled)
            .putBoolean("show_floor", config.showFloorGrid)
            .putBoolean("show_cursor", config.showScannerCursor)
            .putBoolean("show_live", config.showLiveScan)
            .putBoolean("show_plane", config.showLidarPlane)
            .putBoolean("show_axes", config.showCoordinateAxes)
            .putFloat("min_dist", config.minDistanceMeters)
            .putFloat("max_dist", config.maxDistanceMeters)
            .putFloat("ext_x", e.xOffset)
            .putFloat("ext_y", e.yOffset)
            .putFloat("ext_z", e.zOffset)
            .putFloat("ext_roll", e.rollDeg)
            .putFloat("ext_pitch", e.pitchDeg)
            .putFloat("ext_yaw", e.yawDeg)
            .putFloat("ext_angle", e.angleOffsetDeg)
            .putBoolean("ext_invert", e.invertAngle)
            .putString("ext_preset", e.mountPreset.name)
            .putString("custom_magic", c.headerMagicHex)
            .putString("custom_ts", c.timestampFormat.name)
            .putString("custom_layout", c.pointLayout.name)
            .putInt("custom_payload", c.framePayloadBytes)
            .putString("custom_checksum", c.checksumType.name)
            .apply()
    }
}

package com.example.model

/**
 * Single 2D point measured by Delta-2G LiDAR in polar coordinates.
 */
data class LidarPoint2D(
    val angleDeg: Float,
    val distanceMeters: Float,
    val intensity: Float = 1.0f,
    // Android-aligned monotonic acquisition time for this individual LiDAR point.
    // 0L means "use the frame timestamp" for backward compatibility/demo data.
    val timestampNs: Long = 0L
)

/**
 * Incoming UDP Packet Chunk containing a fragment of a 360° LiDAR rotation scan.
 */
data class LidarChunkPacket(
    val timestampNs: Long,
    val frameId: Int,
    val chunkIndex: Int,
    val totalChunks: Int,
    val points: List<LidarPoint2D>
)

/**
 * Fully reassembled 360° LiDAR Scan Frame.
 */
data class LidarFrame360(
    val frameId: Int,
    val startTimestampNs: Long,
    val endTimestampNs: Long,
    val rawPoints: List<LidarPoint2D>
)

/**
 * Transformed 3D point in ARCore World Space.
 */
enum class SurfaceClass(val label: String) {
    UNKNOWN("Unknown"),
    FLOOR("Floor"),
    WALL("Wall"),
    CEILING("Ceiling"),
    HORIZONTAL_SURFACE("Horizontal surface")
}

/**
 * Transformed LiDAR point in the ARCore world frame.
 * surfaceClass is populated from ARCore plane detection when a point lies close to a tracked plane.
 */
data class WorldPoint3D(
    val x: Float,
    val y: Float,
    val z: Float,
    val intensity: Float = 1.0f,
    val frameId: Int = 0,
    val timestampNs: Long = 0L,
    val heightColorRatio: Float = 0.5f,
    val surfaceClass: SurfaceClass = SurfaceClass.UNKNOWN
)

/**
 * Common physical mounting arrangements.
 * The Delta-2G scan plane in SensorFusionEngine is X-Z before the extrinsic rotation.
 */
enum class LidarMountPreset(
    val label: String,
    val description: String,
    val rollDeg: Float,
    val pitchDeg: Float,
    val yawDeg: Float
) {
    VERTICAL_PARALLEL_PHONE(
        "Back-mounted vertical LiDAR",
        "Recommended for this scanner: LiDAR is mounted on the phone back and scans a vertical slice parallel to the phone.",
        -90.0f, 0.0f, 0.0f
    ),
    VERTICAL_PERPENDICULAR_PHONE(
        "Vertical - perpendicular to phone",
        "LiDAR scan plane is vertical and cuts forward/back through the phone.",
        0.0f, 0.0f, 90.0f
    ),
    HORIZONTAL_PHONE_UPRIGHT(
        "Horizontal LiDAR / upright phone",
        "LiDAR lies flat while the phone is mounted upright at about 90 degrees to it.",
        0.0f, 0.0f, 0.0f
    ),
    CUSTOM(
        "Custom",
        "Use the manual roll, pitch and yaw values below.",
        0.0f, 0.0f, 0.0f
    )
}

/**
 * Rigid transform from Delta-2G sensor frame to ARCore physical-camera frame.
 * angleOffsetDeg and invertAngle calibrate the LiDAR zero direction / rotation direction
 * without abusing the mechanical roll/pitch/yaw fields.
 */
data class ExtrinsicOffsets(
    val xOffset: Float = 0.0f,
    val yOffset: Float = -0.08f,
    val zOffset: Float = -0.04f,
    val rollDeg: Float = -90.0f,
    val pitchDeg: Float = 0.0f,
    val yawDeg: Float = 0.0f,
    val angleOffsetDeg: Float = 0.0f,
    val invertAngle: Boolean = false,
    val mountPreset: LidarMountPreset = LidarMountPreset.VERTICAL_PARALLEL_PHONE
)


/** Operator-facing scan quality. This is guidance only and never changes SLAM state. */
enum class ScanQualityLevel(val label: String) {
    IDLE("IDLE"),
    PAUSED("PAUSED"),
    INITIALIZING("STARTING"),
    EXCELLENT("EXCELLENT"),
    GOOD("GOOD"),
    FAIR("FAIR"),
    POOR("POOR")
}

/** Summary generated when an active scan is stopped. */
data class ScanSessionSummary(
    val durationMs: Long,
    val distanceMeters: Float,
    val pointsAdded: Int,
    val averageQualityScore: Int,
    val averageSliceSpacingCm: Float,
    val maxSpeedMps: Float,
    val trackingLossCount: Int,
    val poorQualityDurationMs: Long
)

/**
 * Status Dot State for top-right HUD indicator.
 */
enum class TrackingAndConnectionStatus {
    GREEN,   // ARCore TRACKING + UDP Connected/Demo + Time Sync Ready
    ORANGE   // ARCore Relocalizing/Initializing or Waiting for UDP/ESP32
}

/**
 * Point cloud visual color scheme.
 */
enum class PointColorScheme(val label: String) {
    NEON_GREEN("Neon Green"),
    CYAN_GLOW("Cyan Glow"),
    CYBER_MAGENTA("Cyber Magenta"),
    AMBER_GOLD("Amber Gold"),
    PURE_WHITE("Pure White"),
    ELEVATION_MAP("Height Map"),
    INTENSITY_MAP("Intensity Map"),
    SURFACE_CLASSIFICATION("Surface Type")
}

/**
 * UDP Packet Data Protocol / Format for incoming LiDAR stream.
 */
enum class UdpPacketProtocol(val label: String, val description: String) {
    DELTA_2G_RAW(
        "Delta-2G Binary UDP",
        "Raw binary packet frame header with 16-bit angle & 16-bit distance samples"
    ),
    STANDARD_CSV(
        "ASCII CSV (Angle, Dist, Int)",
        "Comma-separated text stream: angle_deg, dist_m, intensity"
    ),
    JSON_PACKETS(
        "Structured JSON Stream",
        "JSON payload with timestamp, frame_id, and array of 2D/3D points"
    ),
    NMEA_LIDAR(
        "NMEA-L LiDAR Stream",
        "\$PLIDAR sentence stream with CRC checksums and polar coordinate tuples"
    ),
    CUSTOM_USER_DEFINED(
        "Custom User Protocol",
        "Configurable UDP packet with custom header magic, timestamp field & data layout"
    )
}

/**
 * Custom UDP Protocol Configurator definitions.
 */
enum class TimestampFormat(val label: String) {
    UINT32_MILLIS("32-bit uint32 Epoch (ms)"),
    UINT64_MICROS("64-bit uint64 Epoch (us)"),
    UNIX_SEC_FLOAT("32-bit Float Sec"),
    NONE_NO_TIMESTAMP("No Timestamp (Local arrival time)")
}

enum class PointDataLayout(val label: String) {
    POLAR_DEG_MM("Polar: Angle(Deg), Dist(mm), Intensity(8-bit)"),
    POLAR_RAD_CM("Polar: Angle(Rad), Dist(cm), Intensity(8-bit)"),
    CARTESIAN_XYZ_FLOAT("Cartesian: X, Y, Z (Float32 meters)"),
    ASCII_CSV_TUPLES("ASCII CSV Text Tuples")
}

enum class PacketChecksumType(val label: String) {
    NONE("None"),
    CRC16_CCITT("CRC16-CCITT"),
    SUM_8BIT("8-bit Byte Sum"),
    XOR_BYTE("XOR Byte Checksum")
}

data class CustomUdpProtocolConfig(
    val headerMagicHex: String = "0xAA55",
    val timestampFormat: TimestampFormat = TimestampFormat.UINT32_MILLIS,
    val pointLayout: PointDataLayout = PointDataLayout.POLAR_DEG_MM,
    val framePayloadBytes: Int = 128,
    val checksumType: PacketChecksumType = PacketChecksumType.CRC16_CCITT
)

/**
 * Application Settings state.
 */
data class AppConfig(
    val udpPort: Int = 8888,
    val esp32IpAddress: String = "192.168.4.1",
    val isDemoMode: Boolean = false,
    val maxPointCloudCapacity: Int = 500_000,
    val pointSizeDp: Float = 1.8f,
    val colorScheme: PointColorScheme = PointColorScheme.NEON_GREEN,
    val udpProtocol: UdpPacketProtocol = UdpPacketProtocol.DELTA_2G_RAW,
    val customProtocolConfig: CustomUdpProtocolConfig = CustomUdpProtocolConfig(),
    val autoHideHudEnabled: Boolean = false,
    // v4.12 operator-assistance / reliability settings.
    val hapticsEnabled: Boolean = true,
    val autosaveEnabled: Boolean = true,
    // v4.8: display-only switches. They never alter stored map geometry or localization.
    val showFloorGrid: Boolean = true,
    val showScannerCursor: Boolean = true,
    val showLiveScan: Boolean = true,
    val showLidarPlane: Boolean = false,
    val showCoordinateAxes: Boolean = false,
    val extrinsics: ExtrinsicOffsets = ExtrinsicOffsets(),
    val minDistanceMeters: Float = 0.15f,
    val maxDistanceMeters: Float = 12.0f
)

/**
 * Telemetry metrics for real-time HUD view.
 */
data class SlamTelemetry(
    val fps: Int = 0,
    val totalPoints: Int = 0,
    val totalFrames: Int = 0,
    val udpPacketRateHz: Int = 0,
    val timeSyncOffsetMs: Long = 0L,
    val timeSyncRttMs: Double = Double.NaN,
    val timeSyncDriftPpm: Double = 0.0,
    val isTimeSynced: Boolean = false,
    val timeSyncStatusText: String = "SYNC PENDING...",
    val currentPositionX: Float = 0.0f,
    val currentPositionY: Float = 0.0f,
    val currentPositionZ: Float = 0.0f,
    val currentRollDeg: Float = 0.0f,
    val currentPitchDeg: Float = 0.0f,
    val currentYawDeg: Float = 0.0f,
    val trackingStateName: String = "INITIALIZING",
    val statusText: String = "Initializing ARCore & Network...",
    val detectedFloorPlanes: Int = 0,
    val detectedWallPlanes: Int = 0,
    val detectedCeilingPlanes: Int = 0,
    val detectedFloorY: Float = Float.NaN,
    val imuRateHz: Int = 0,
    val imuOrientationAvailable: Boolean = false,
    val lidarOdometryRateHz: Int = 0,
    val lidarMatchConfidence: Float = 0.0f,
    val lidarMatchRmseCm: Float = Float.NaN,
    val localizationMode: String = "INITIALIZING",
    val arTrackingFailureReason: String = "NONE",
    // v4.12 user guidance / performance diagnostics
    val scanQualityLevel: ScanQualityLevel = ScanQualityLevel.IDLE,
    val scanQualityScore: Int = 0,
    val scanGuidance: String = "Ready to scan",
    val scannerSpeedMps: Float = 0.0f,
    val sliceSpacingCm: Float = Float.NaN,
    val isPaused: Boolean = false,
    val sessionDurationSec: Long = 0L,
    val trackingLossCount: Int = 0,
    val processingLatencyMs: Float = 0.0f,
    val autosaveStatusText: String = "OFF"
)

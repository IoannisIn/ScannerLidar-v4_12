package com.example.localization

enum class LocalizationMode(val label: String) {
    INITIALIZING("Initializing"),
    ARCORE_FULL("ARCore 6-DoF"),
    LIDAR_IMU("LiDAR + IMU Odometry"),
    IMU_ONLY("IMU Only (Fallback)"),
    LOST("Pose Lost")
}

data class LidarScanMatchResult(
    val timestampNs: Long = 0L,
    val dx: Float = 0f,
    val dz: Float = 0f,
    val dyawRad: Float = 0f,
    val confidence: Float = 0f,
    val rmseMeters: Float = 0f,
    val isMatched: Boolean = false
)

package com.example.ux

import com.example.localization.LocalizationMode
import com.example.model.ScanQualityLevel

/**
 * Lightweight operator-facing scan quality heuristic.
 *
 * This does not alter localization. It translates existing health signals into a
 * simple quality score and one actionable instruction for the person scanning.
 */
data class ScanQualityResult(
    val score: Int = 0,
    val level: ScanQualityLevel = ScanQualityLevel.IDLE,
    val guidance: String = "Ready to scan"
)

object ScanQualityEngine {
    fun evaluate(
        isScanning: Boolean,
        isPaused: Boolean,
        isTimeSynced: Boolean,
        udpRateHz: Int,
        localizationMode: LocalizationMode,
        lidarMatched: Boolean,
        lidarConfidence: Float,
        lidarRmseMeters: Float,
        sliceSpacingMeters: Float,
        scannerSpeedMps: Float,
        arFailureReason: String
    ): ScanQualityResult {
        if (!isScanning) return ScanQualityResult()
        if (isPaused) return ScanQualityResult(100, ScanQualityLevel.PAUSED, "Paused — inspect the map, then resume")

        var score = 100

        if (!isTimeSynced) score -= 40
        if (udpRateHz <= 0) score -= 45

        score -= when (localizationMode) {
            LocalizationMode.ARCORE_FULL -> 0
            LocalizationMode.LIDAR_IMU -> 8
            LocalizationMode.IMU_ONLY -> 35
            LocalizationMode.INITIALIZING -> 25
            LocalizationMode.LOST -> 70
        }

        if (lidarMatched) {
            score -= when {
                lidarConfidence >= 0.65f -> 0
                lidarConfidence >= 0.45f -> 4
                lidarConfidence >= 0.28f -> 10
                else -> 20
            }
            if (lidarRmseMeters.isFinite()) {
                score -= when {
                    lidarRmseMeters <= 0.05f -> 0
                    lidarRmseMeters <= 0.10f -> 4
                    lidarRmseMeters <= 0.15f -> 10
                    else -> 20
                }
            }
        } else if (localizationMode != LocalizationMode.ARCORE_FULL) {
            score -= 18
        }

        if (sliceSpacingMeters.isFinite()) {
            score -= when {
                sliceSpacingMeters > 0.18f -> 30
                sliceSpacingMeters > 0.12f -> 16
                sliceSpacingMeters > 0.09f -> 7
                else -> 0
            }
        }

        if (scannerSpeedMps.isFinite()) {
            score -= when {
                scannerSpeedMps > 1.0f -> 25
                scannerSpeedMps > 0.75f -> 14
                scannerSpeedMps > 0.55f -> 6
                else -> 0
            }
        }

        if (arFailureReason != "NONE" && localizationMode == LocalizationMode.ARCORE_FULL) {
            score -= 8
        }

        score = score.coerceIn(0, 100)
        val level = when {
            score >= 88 -> ScanQualityLevel.EXCELLENT
            score >= 72 -> ScanQualityLevel.GOOD
            score >= 52 -> ScanQualityLevel.FAIR
            else -> ScanQualityLevel.POOR
        }

        val guidance = when {
            !isTimeSynced -> "Waiting for ESP32 time synchronization"
            udpRateHz <= 0 -> "Waiting for LiDAR data"
            localizationMode == LocalizationMode.LOST -> "Stop moving and restore camera/LiDAR tracking"
            localizationMode == LocalizationMode.IMU_ONLY -> "Point the camera at textured surfaces and move slowly"
            scannerSpeedMps.isFinite() && scannerSpeedMps > 0.75f -> "Move slower for denser scan slices"
            sliceSpacingMeters.isFinite() && sliceSpacingMeters > 0.12f -> "Move slower — scan slices are too far apart"
            localizationMode == LocalizationMode.LIDAR_IMU && (!lidarMatched || lidarConfidence < 0.28f) ->
                "Include corners or nearby geometry for LiDAR odometry"
            level == ScanQualityLevel.EXCELLENT -> "Scanning well — keep a steady pace"
            level == ScanQualityLevel.GOOD -> "Good scan — keep the scanner steady"
            level == ScanQualityLevel.FAIR -> "Slow down slightly and keep useful geometry in view"
            else -> "Quality poor — slow down or retrace the last section"
        }

        return ScanQualityResult(score, level, guidance)
    }
}

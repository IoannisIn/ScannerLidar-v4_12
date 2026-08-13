package com.example.localization

import com.example.model.LidarFrame360
import com.example.model.LidarPoint2D
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin helpers for the guided calibration flow used by the back-mounted
 * vertical Delta-2G scanner.
 *
 * No Android/UI dependencies are kept here so the geometry can be unit-tested
 * independently from Compose.
 */
object GuidedCalibrationMath {

    data class FloorDetection(
        val rawDirectionDeg: Float,
        val lineNormalDeg: Float,
        val signedDistanceMeters: Float,
        val distanceMeters: Float,
        val spanMeters: Float,
        val inlierCount: Int,
        val confidence: Float,
        val inlierRawAnglesDeg: List<Float>
    )

    data class HandDetection(
        val rawDirectionDeg: Float,
        val candidateCount: Int,
        val confidence: Float
    )

    data class CalibrationSolution(
        val angleOffsetDeg: Float,
        val mirrored: Boolean,
        val floorRawDirectionDeg: Float,
        val floorCorrectedDirectionDeg: Float,
        val handRawDirectionDeg: Float? = null,
        val handCorrectedDirectionDeg: Float? = null,
        val confidence: Float = 0f
    )

    private data class CartesianPoint(
        val x: Float,
        val y: Float,
        val rawAngleDeg: Float
    )

    /**
     * Finds the most plausible long straight floor intersection in one raw 360° scan.
     *
     * The dominant-line search is a compact Hough-style normal/distance accumulator.
     * ARCore floor height, when available, is used as a strong distance prior. Without
     * it, chest-height (~1.15 m) is only a weak prior and the UI still asks the user to
     * confirm the highlighted floor candidate.
     */
    fun detectFloor(
        frame: LidarFrame360,
        expectedFloorDistanceMeters: Float = Float.NaN,
        minDistanceMeters: Float = 0.20f,
        maxDistanceMeters: Float = 6.0f
    ): FloorDetection? {
        val points = frame.rawPoints.asSequence()
            .filter { p ->
                p.distanceMeters.isFinite() &&
                    p.distanceMeters in minDistanceMeters..maxDistanceMeters
            }
            .map { p ->
                val a = Math.toRadians(p.angleDeg.toDouble())
                CartesianPoint(
                    x = (p.distanceMeters * cos(a)).toFloat(),
                    y = (p.distanceMeters * sin(a)).toFloat(),
                    rawAngleDeg = normalize360(p.angleDeg)
                )
            }
            .toList()

        if (points.size < 24) return null

        val binSize = 0.055f
        val inlierThreshold = 0.075f
        val normalStepDeg = 2
        var best: FloorDetection? = null
        var bestScore = Float.NEGATIVE_INFINITY
        var secondBestScore = Float.NEGATIVE_INFINITY

        for (normalDegInt in 0 until 180 step normalStepDeg) {
            val phi = Math.toRadians(normalDegInt.toDouble())
            val nx = cos(phi).toFloat()
            val ny = sin(phi).toFloat()
            val tx = -ny
            val ty = nx

            val bins = HashMap<Int, Int>()
            for (p in points) {
                val d = p.x * nx + p.y * ny
                val key = (d / binSize).roundToInt()
                bins[key] = (bins[key] ?: 0) + 1
            }

            val peakBins = bins.entries
                .sortedByDescending { it.value }
                .take(3)

            for (entry in peakBins) {
                val initialD = entry.key * binSize
                val rough = points.filter { p -> abs(p.x * nx + p.y * ny - initialD) <= inlierThreshold }
                if (rough.size < 8) continue

                val meanD = rough.sumOf { (it.x * nx + it.y * ny).toDouble() }.toFloat() / rough.size
                val inliers = points.filter { p -> abs(p.x * nx + p.y * ny - meanD) <= inlierThreshold }
                if (inliers.size < 8) continue

                var minT = Float.POSITIVE_INFINITY
                var maxT = Float.NEGATIVE_INFINITY
                for (p in inliers) {
                    val t = p.x * tx + p.y * ty
                    if (t < minT) minT = t
                    if (t > maxT) maxT = t
                }
                val span = (maxT - minT).coerceAtLeast(0f)
                if (span < 0.35f) continue

                val distance = abs(meanD)
                val target = if (expectedFloorDistanceMeters.isFinite() && expectedFloorDistanceMeters in 0.25f..3.0f) {
                    expectedFloorDistanceMeters
                } else {
                    1.15f
                }
                val sigma = if (expectedFloorDistanceMeters.isFinite()) 0.38f else 0.85f
                val distancePrior = exp(-abs(distance - target) / sigma)
                val spanScore = min(span, 3.5f) / 3.5f
                val inlierScore = min(inliers.size / 45.0f, 1.0f)
                val plausibleHeight = when {
                    distance in 0.45f..2.2f -> 1.0f
                    distance in 0.30f..2.8f -> 0.55f
                    else -> 0.18f
                }

                // Long lines matter most, then point support, then the floor-height prior.
                val score =
                    2.2f * spanScore +
                    1.7f * inlierScore +
                    2.1f * distancePrior * plausibleHeight

                val rawDirection = normalize360(
                    normalDegInt.toFloat() + if (meanD < 0f) 180f else 0f
                )

                val detection = FloorDetection(
                    rawDirectionDeg = rawDirection,
                    lineNormalDeg = normalDegInt.toFloat(),
                    signedDistanceMeters = meanD,
                    distanceMeters = distance,
                    spanMeters = span,
                    inlierCount = inliers.size,
                    confidence = 0f,
                    inlierRawAnglesDeg = inliers.map { it.rawAngleDeg }
                )

                if (score > bestScore) {
                    secondBestScore = bestScore
                    bestScore = score
                    best = detection
                } else if (score > secondBestScore) {
                    secondBestScore = score
                }
            }
        }

        val chosen = best ?: return null
        val dominance = if (bestScore.isFinite() && secondBestScore.isFinite()) {
            ((bestScore - secondBestScore) / max(abs(bestScore), 0.001f)).coerceIn(0f, 1f)
        } else 0.45f
        val support = min(chosen.inlierCount / 36.0f, 1.0f)
        val spanConfidence = min(chosen.spanMeters / 1.6f, 1.0f)
        val confidence = (0.38f * support + 0.37f * spanConfidence + 0.25f * dominance)
            .coerceIn(0f, 1f)

        return chosen.copy(confidence = confidence)
    }

    /**
     * Detects a close object deliberately inserted on the user's LEFT by comparing
     * the post-floor baseline scan with a second scan. It looks for newly-near returns
     * rather than relying on absolute scene geometry.
     */
    fun detectInsertedLeftObject(
        baseline: LidarFrame360,
        withObject: LidarFrame360,
        maxObjectDistanceMeters: Float = 1.6f
    ): HandDetection? {
        val base = baseline.rawPoints
            .filter { it.distanceMeters.isFinite() && it.distanceMeters in 0.15f..6.0f }
        val current = withObject.rawPoints
            .filter { it.distanceMeters.isFinite() && it.distanceMeters in 0.15f..maxObjectDistanceMeters }

        if (base.size < 20 || current.size < 5) return null

        data class Candidate(val angle: Float, val strength: Float)
        val candidates = ArrayList<Candidate>()

        for (p in current) {
            var nearest: LidarPoint2D? = null
            var nearestAngle = Float.MAX_VALUE
            for (b in base) {
                val da = abs(shortestAngleDelta(p.angleDeg, b.angleDeg))
                if (da < nearestAngle) {
                    nearestAngle = da
                    nearest = b
                }
            }
            if (nearestAngle > 3.5f) continue
            val baselineDistance = nearest?.distanceMeters ?: continue
            val delta = baselineDistance - p.distanceMeters
            if (delta >= 0.18f) {
                candidates.add(Candidate(normalize360(p.angleDeg), delta.coerceAtMost(1.5f)))
            }
        }

        if (candidates.size < 4) return null

        // Robust circular cluster: pick the candidate having the most neighbours in ±14°.
        var bestCenter = candidates.first().angle
        var bestCluster: List<Candidate> = emptyList()
        for (seed in candidates) {
            val cluster = candidates.filter { abs(shortestAngleDelta(seed.angle, it.angle)) <= 14f }
            if (cluster.size > bestCluster.size) {
                bestCluster = cluster
                bestCenter = seed.angle
            }
        }
        if (bestCluster.size < 4) return null

        var sx = 0.0
        var sy = 0.0
        var weightSum = 0.0
        for (c in bestCluster) {
            val w = (0.35f + c.strength).toDouble()
            val a = Math.toRadians(c.angle.toDouble())
            sx += cos(a) * w
            sy += sin(a) * w
            weightSum += w
        }
        val mean = if (weightSum > 0.0) {
            normalize360(Math.toDegrees(atan2(sy, sx)).toFloat())
        } else bestCenter

        val clusterFraction = bestCluster.size.toFloat() / candidates.size.toFloat()
        val countScore = min(bestCluster.size / 14.0f, 1.0f)
        val confidence = (0.55f * countScore + 0.45f * clusterFraction).coerceIn(0f, 1f)
        return HandDetection(mean, bestCluster.size, confidence)
    }

    /**
     * Corrected LiDAR angle that should point along gravity after the mechanical
     * roll/pitch/yaw mount transform.
     */
    fun correctedAngleForDeviceVector(
        deviceVector: FloatArray,
        rollDeg: Float,
        pitchDeg: Float,
        yawDeg: Float
    ): Float {
        if (deviceVector.size < 3) return -90f
        val g = normalize3(deviceVector) ?: return -90f
        val q = eulerToQuaternion(
            Math.toRadians(rollDeg.toDouble()).toFloat(),
            Math.toRadians(pitchDeg.toDouble()).toFloat(),
            Math.toRadians(yawDeg.toDouble()).toFloat()
        )
        val basis0 = rotate(floatArrayOf(1f, 0f, 0f), q)
        val basis90 = rotate(floatArrayOf(0f, 0f, 1f), q)
        val a = dot(g, basis0)
        val b = dot(g, basis90)
        if (sqrt(a * a + b * b) < 0.12f) return -90f
        return normalize360(Math.toDegrees(atan2(b.toDouble(), a.toDouble())).toFloat())
    }

    fun solveFloorOnly(
        floorRawDirectionDeg: Float,
        gravityDevice: FloatArray?,
        rollDeg: Float,
        pitchDeg: Float,
        yawDeg: Float,
        mirrored: Boolean = false,
        confidence: Float = 0f
    ): CalibrationSolution {
        val floorCorrected = correctedAngleForDeviceVector(
            gravityDevice ?: floatArrayOf(0f, -1f, 0f),
            rollDeg,
            pitchDeg,
            yawDeg
        )
        val sign = if (mirrored) -1f else 1f
        val offset = normalizeSigned(floorCorrected - sign * floorRawDirectionDeg)
        return CalibrationSolution(
            angleOffsetDeg = offset,
            mirrored = mirrored,
            floorRawDirectionDeg = normalize360(floorRawDirectionDeg),
            floorCorrectedDirectionDeg = floorCorrected,
            confidence = confidence
        )
    }

    /**
     * Resolves the remaining mirror ambiguity by choosing the handedness that maps the
     * newly inserted LEFT-side object closest to device -X (corrected angle 180° for
     * the back-mounted vertical scan plane).
     */
    fun solveWithLeftObject(
        floorRawDirectionDeg: Float,
        handRawDirectionDeg: Float,
        gravityDevice: FloatArray?,
        rollDeg: Float,
        pitchDeg: Float,
        yawDeg: Float,
        floorConfidence: Float,
        handConfidence: Float
    ): CalibrationSolution {
        val floorCorrected = correctedAngleForDeviceVector(
            gravityDevice ?: floatArrayOf(0f, -1f, 0f),
            rollDeg,
            pitchDeg,
            yawDeg
        )

        fun candidate(mirror: Boolean): CalibrationSolution {
            val sign = if (mirror) -1f else 1f
            val offset = normalizeSigned(floorCorrected - sign * floorRawDirectionDeg)
            val handCorrected = normalize360(sign * handRawDirectionDeg + offset)
            val errorToLeft = abs(shortestAngleDelta(handCorrected, 180f))
            val orientationConfidence = (1f - (errorToLeft / 90f)).coerceIn(0f, 1f)
            return CalibrationSolution(
                angleOffsetDeg = offset,
                mirrored = mirror,
                floorRawDirectionDeg = normalize360(floorRawDirectionDeg),
                floorCorrectedDirectionDeg = floorCorrected,
                handRawDirectionDeg = normalize360(handRawDirectionDeg),
                handCorrectedDirectionDeg = handCorrected,
                confidence = (0.35f * floorConfidence + 0.35f * handConfidence + 0.30f * orientationConfidence)
                    .coerceIn(0f, 1f)
            )
        }

        val normal = candidate(false)
        val mirror = candidate(true)
        val normalErr = abs(shortestAngleDelta(normal.handCorrectedDirectionDeg ?: 0f, 180f))
        val mirrorErr = abs(shortestAngleDelta(mirror.handCorrectedDirectionDeg ?: 0f, 180f))
        return if (mirrorErr + 2f < normalErr) mirror else normal
    }

    fun normalize360(deg: Float): Float {
        var v = deg % 360f
        if (v < 0f) v += 360f
        return v
    }

    fun normalizeSigned(deg: Float): Float {
        var v = normalize360(deg)
        if (v > 180f) v -= 360f
        return v
    }

    fun shortestAngleDelta(fromDeg: Float, toDeg: Float): Float =
        normalizeSigned(toDeg - fromDeg)

    private fun normalize3(v: FloatArray): FloatArray? {
        val n = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
        if (n < 1e-5f) return null
        return floatArrayOf(v[0] / n, v[1] / n, v[2] / n)
    }

    private fun dot(a: FloatArray, b: FloatArray): Float =
        a[0] * b[0] + a[1] * b[1] + a[2] * b[2]

    private fun eulerToQuaternion(roll: Float, pitch: Float, yaw: Float): FloatArray {
        val cr = cos(roll * 0.5f); val sr = sin(roll * 0.5f)
        val cp = cos(pitch * 0.5f); val sp = sin(pitch * 0.5f)
        val cy = cos(yaw * 0.5f); val sy = sin(yaw * 0.5f)
        val qw = cr * cp * cy + sr * sp * sy
        val qx = sr * cp * cy - cr * sp * sy
        val qy = cr * sp * cy + sr * cp * sy
        val qz = cr * cp * sy - sr * sp * cy
        return floatArrayOf(qx, qy, qz, qw)
    }

    private fun rotate(v: FloatArray, q: FloatArray): FloatArray {
        val qx = q[0]; val qy = q[1]; val qz = q[2]; val qw = q[3]
        val vx = v[0]; val vy = v[1]; val vz = v[2]
        val ix = qw * vx + qy * vz - qz * vy
        val iy = qw * vy + qz * vx - qx * vz
        val iz = qw * vz + qx * vy - qy * vx
        val iw = -qx * vx - qy * vy - qz * vz
        return floatArrayOf(
            ix * qw + iw * -qx + iy * -qz - iz * -qy,
            iy * qw + iw * -qy + iz * -qx - ix * -qz,
            iz * qw + iw * -qz + ix * -qy - iy * -qx
        )
    }
}

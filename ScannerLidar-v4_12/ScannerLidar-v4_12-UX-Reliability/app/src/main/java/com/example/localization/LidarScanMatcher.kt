package com.example.localization

import com.example.model.LidarFrame360
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Lightweight 2D scan-to-scan odometry for the Delta-2G.
 *
 * The returned transform maps the CURRENT raw LiDAR scan into the PREVIOUS raw LiDAR
 * scan frame:
 *
 *   p_previous ~= R(dyaw) * p_current + [dx, dz]
 *
 * Therefore dx/dz represent the current LiDAR origin displacement expressed in the
 * previous LiDAR scan frame. HybridPoseEstimator converts this relative transform to
 * the ARCore world frame using the configured rigid LiDAR mounting transform.
 */
class LidarScanMatcher {

    companion object {
        private const val MAX_POINTS = 180
        private const val ANGLE_BINS = 180 // 2 deg/bin
        private const val MAX_COARSE_YAW_DEG = 24f
        private const val MAX_ICP_ITERATIONS = 9
        private const val MAX_PAIR_DISTANCE_M = 0.42f
        private const val MIN_INLIERS = 24
        private const val MAX_ACCEPTED_RMSE_M = 0.20f
        private const val MAX_TRANSLATION_PER_SCAN_M = 0.75f
        private const val MAX_ROTATION_PER_SCAN_DEG = 32f
        private const val MIN_CONFIDENCE = 0.18f
        private const val RATE_WINDOW_NS = 1_000_000_000L
    }

    private data class Pt(val x: Float, val z: Float, val angleDeg: Float, val range: Float)
    private data class Pairing(val p: Pt, val q: Pt, val distance2: Float)

    private var previousScan: List<Pt>? = null
    private var updateCounter = 0
    private var rateWindowStartNs = 0L

    @Volatile
    var matchRateHz: Int = 0
        private set

    @Volatile
    var lastResult: LidarScanMatchResult = LidarScanMatchResult()
        private set

    fun update(
        frame: LidarFrame360,
        minDistance: Float,
        maxDistance: Float
    ): LidarScanMatchResult {
        updateRate()

        val current = preprocess(frame, minDistance, maxDistance)
        val timestampNs = when {
            frame.endTimestampNs > 0L -> frame.endTimestampNs
            frame.rawPoints.any { it.timestampNs > 0L } -> frame.rawPoints.maxOf { it.timestampNs }
            else -> frame.startTimestampNs
        }

        val previous = previousScan
        previousScan = current

        if (previous == null || previous.size < MIN_INLIERS || current.size < MIN_INLIERS) {
            return LidarScanMatchResult(timestampNs = timestampNs).also { lastResult = it }
        }

        var theta = coarseYaw(previous, current)
        var translation = centroidTranslation(previous, current, theta)
        var tx = translation.first
        var tz = translation.second

        repeat(MAX_ICP_ITERATIONS) {
            val pairings = buildPairings(previous, current, theta, tx, tz)
            if (pairings.size < MIN_INLIERS) return@repeat

            val trimmed = trimPairings(pairings)
            if (trimmed.size < MIN_INLIERS) return@repeat

            val delta = rigidFitIncrement(trimmed)
            val dTheta = delta.first
            val dTx = delta.second.first
            val dTz = delta.second.second

            // Compose incremental correction with the current transform.
            val c = cos(dTheta)
            val s = sin(dTheta)
            val composedTx = c * tx - s * tz + dTx
            val composedTz = s * tx + c * tz + dTz
            tx = composedTx
            tz = composedTz
            theta = normalizeRadians(theta + dTheta)

            if (abs(dTheta) < 0.0006f && sqrt(dTx * dTx + dTz * dTz) < 0.0015f) {
                return@repeat
            }
        }

        val finalPairs = trimPairings(buildPairings(previous, current, theta, tx, tz))
        val rmse = if (finalPairs.isNotEmpty()) {
            sqrt(finalPairs.sumOf { it.distance2.toDouble() }.div(finalPairs.size)).toFloat()
        } else {
            Float.POSITIVE_INFINITY
        }

        val inlierRatio = if (current.isNotEmpty()) {
            (finalPairs.size.toFloat() / current.size.toFloat()).coerceIn(0f, 1f)
        } else 0f
        val confidence = if (rmse.isFinite()) {
            (inlierRatio * exp((-rmse / 0.12f).toDouble()).toFloat()).coerceIn(0f, 1f)
        } else 0f

        val translationMagnitude = sqrt(tx * tx + tz * tz)
        val yawDeg = abs(theta) * (180f / PI.toFloat())
        val matched = finalPairs.size >= MIN_INLIERS &&
            rmse <= MAX_ACCEPTED_RMSE_M &&
            translationMagnitude <= MAX_TRANSLATION_PER_SCAN_M &&
            yawDeg <= MAX_ROTATION_PER_SCAN_DEG &&
            confidence >= MIN_CONFIDENCE

        val result = LidarScanMatchResult(
            timestampNs = timestampNs,
            dx = if (matched) tx else 0f,
            dz = if (matched) tz else 0f,
            dyawRad = if (matched) theta else 0f,
            confidence = confidence,
            rmseMeters = if (rmse.isFinite()) rmse else 9.99f,
            isMatched = matched
        )
        lastResult = result
        return result
    }

    fun reset() {
        previousScan = null
        updateCounter = 0
        rateWindowStartNs = 0L
        matchRateHz = 0
        lastResult = LidarScanMatchResult()
    }

    private fun preprocess(frame: LidarFrame360, minDistance: Float, maxDistance: Float): List<Pt> {
        val filtered = frame.rawPoints.asSequence()
            .filter { it.distanceMeters.isFinite() && it.angleDeg.isFinite() }
            .filter { it.distanceMeters in minDistance..maxDistance }
            .map {
                val a = normalizeDegrees(it.angleDeg)
                val r = Math.toRadians(a.toDouble()).toFloat()
                Pt(
                    x = it.distanceMeters * cos(r),
                    z = it.distanceMeters * sin(r),
                    angleDeg = a,
                    range = it.distanceMeters
                )
            }
            .sortedBy { it.angleDeg }
            .toList()

        if (filtered.size <= MAX_POINTS) return filtered

        // Uniform angular subsampling preserves the 360-degree shape better than taking
        // the first N samples and keeps the O(N^2) ICP cost bounded on mobile CPUs.
        val out = ArrayList<Pt>(MAX_POINTS)
        for (i in 0 until MAX_POINTS) {
            val idx = ((i.toLong() * filtered.size) / MAX_POINTS).toInt().coerceAtMost(filtered.lastIndex)
            out.add(filtered[idx])
        }
        return out
    }

    private fun coarseYaw(previous: List<Pt>, current: List<Pt>): Float {
        val prevBins = FloatArray(ANGLE_BINS) { Float.NaN }
        val currBins = FloatArray(ANGLE_BINS) { Float.NaN }

        fun fill(points: List<Pt>, bins: FloatArray) {
            for (p in points) {
                val idx = ((p.angleDeg / 360f) * ANGLE_BINS).toInt()
                    .coerceIn(0, ANGLE_BINS - 1)
                val old = bins[idx]
                if (!old.isFinite() || p.range < old) bins[idx] = p.range
            }
        }
        fill(previous, prevBins)
        fill(current, currBins)

        val degreesPerBin = 360f / ANGLE_BINS
        val maxShift = (MAX_COARSE_YAW_DEG / degreesPerBin).toInt()
        var bestShift = 0
        var bestScore = Float.POSITIVE_INFINITY

        for (shift in -maxShift..maxShift) {
            var sum = 0f
            var count = 0
            for (i in 0 until ANGLE_BINS) {
                val j = floorMod(i + shift, ANGLE_BINS)
                val a = currBins[i]
                val b = prevBins[j]
                if (!a.isFinite() || !b.isFinite()) continue
                val d = abs(a - b)
                // Robust cap: one moving object/open doorway must not dominate the signature.
                sum += min(d, 0.8f)
                count++
            }
            if (count >= 24) {
                val score = sum / count
                if (score < bestScore) {
                    bestScore = score
                    bestShift = shift
                }
            }
        }

        return Math.toRadians((bestShift * degreesPerBin).toDouble()).toFloat()
    }

    private fun centroidTranslation(
        previous: List<Pt>,
        current: List<Pt>,
        theta: Float
    ): Pair<Float, Float> {
        val prevCx = previous.sumOf { it.x.toDouble() }.div(previous.size).toFloat()
        val prevCz = previous.sumOf { it.z.toDouble() }.div(previous.size).toFloat()
        val curCx = current.sumOf { it.x.toDouble() }.div(current.size).toFloat()
        val curCz = current.sumOf { it.z.toDouble() }.div(current.size).toFloat()
        val c = cos(theta)
        val s = sin(theta)
        val rotatedCx = c * curCx - s * curCz
        val rotatedCz = s * curCx + c * curCz
        return Pair(prevCx - rotatedCx, prevCz - rotatedCz)
    }

    private fun buildPairings(
        previous: List<Pt>,
        current: List<Pt>,
        theta: Float,
        tx: Float,
        tz: Float
    ): List<Pairing> {
        val maxD2 = MAX_PAIR_DISTANCE_M * MAX_PAIR_DISTANCE_M
        val c = cos(theta)
        val s = sin(theta)
        val result = ArrayList<Pairing>(current.size)

        for (pRaw in current) {
            val px = c * pRaw.x - s * pRaw.z + tx
            val pz = s * pRaw.x + c * pRaw.z + tz
            var best: Pt? = null
            var bestD2 = maxD2
            for (q in previous) {
                val dx = px - q.x
                val dz = pz - q.z
                val d2 = dx * dx + dz * dz
                if (d2 < bestD2) {
                    bestD2 = d2
                    best = q
                }
            }
            if (best != null) {
                // Store p already transformed by the current estimate; rigidFitIncrement
                // solves only the small correction from this estimate to the matched q.
                result.add(Pairing(Pt(px, pz, 0f, 0f), best, bestD2))
            }
        }
        return result
    }

    private fun trimPairings(pairings: List<Pairing>): List<Pairing> {
        if (pairings.size <= MIN_INLIERS) return pairings
        val sorted = pairings.sortedBy { it.distance2 }
        // Keep the best 78%. This suppresses furniture motion, glass returns, and edge changes.
        val keep = max(MIN_INLIERS, (sorted.size * 0.78f).toInt())
        return sorted.subList(0, min(keep, sorted.size))
    }

    /** Closed-form 2D rigid fit from transformed current points p to previous points q. */
    private fun rigidFitIncrement(pairings: List<Pairing>): Pair<Float, Pair<Float, Float>> {
        val n = pairings.size.toFloat().coerceAtLeast(1f)
        val pcx = pairings.sumOf { it.p.x.toDouble() }.toFloat() / n
        val pcz = pairings.sumOf { it.p.z.toDouble() }.toFloat() / n
        val qcx = pairings.sumOf { it.q.x.toDouble() }.toFloat() / n
        val qcz = pairings.sumOf { it.q.z.toDouble() }.toFloat() / n

        var cross = 0f
        var dot = 0f
        for (pair in pairings) {
            val px = pair.p.x - pcx
            val pz = pair.p.z - pcz
            val qx = pair.q.x - qcx
            val qz = pair.q.z - qcz
            cross += px * qz - pz * qx
            dot += px * qx + pz * qz
        }
        val theta = atan2(cross, dot)
        val c = cos(theta)
        val s = sin(theta)
        val tx = qcx - (c * pcx - s * pcz)
        val tz = qcz - (s * pcx + c * pcz)
        return Pair(theta, Pair(tx, tz))
    }

    private fun updateRate() {
        val now = System.nanoTime()
        if (rateWindowStartNs == 0L) rateWindowStartNs = now
        updateCounter++
        val elapsed = now - rateWindowStartNs
        if (elapsed >= RATE_WINDOW_NS) {
            val seconds = elapsed.toDouble() / 1_000_000_000.0
            matchRateHz = (updateCounter / seconds).toInt()
            updateCounter = 0
            rateWindowStartNs = now
        }
    }

    private fun normalizeDegrees(deg: Float): Float {
        var v = deg % 360f
        if (v < 0f) v += 360f
        return v
    }

    private fun normalizeRadians(rad: Float): Float {
        var v = rad
        val twoPi = (2.0 * PI).toFloat()
        while (v > PI.toFloat()) v -= twoPi
        while (v < -PI.toFloat()) v += twoPi
        return v
    }

    private fun floorMod(a: Int, b: Int): Int {
        val r = a % b
        return if (r < 0) r + b else r
    }
}

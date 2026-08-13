package com.example.localization

import android.os.SystemClock

import com.example.model.ExtrinsicOffsets
import com.example.network.ArCorePoseRecord
import com.example.network.SensorFusionEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import java.util.ArrayDeque

/**
 * Hybrid device-pose estimator.
 *
 * Sources:
 *  - ARCore Android-sensor pose: global 6-DoF reference while TRACKING.
 *  - Android GAME_ROTATION_VECTOR: fast relative orientation during visual loss.
 *  - Delta-2G scan matching: planar relative translation + scan-normal rotation.
 *
 * This is intentionally not an accelerometer double-integration INS. Phone accelerometer
 * bias makes un-aided position drift grow extremely quickly. Translation fallback is instead
 * constrained by LiDAR scan matching, while the IMU supplies high-rate orientation.
 */
class HybridPoseEstimator(
    private val sensorFusionEngine: SensorFusionEngine
) {

    companion object {
        private const val IMU_HISTORY_NS = 2_000_000_000L
        private const val IMU_FALLBACK_PUBLISH_NS = 33_000_000L // ~30 Hz
        private const val LIDAR_RECENT_NS = 450_000_000L
        private const val RECOVERY_FRAMES = 10
    }

    private data class PoseSample(
        val timestampNs: Long,
        val position: FloatArray,
        val quaternion: FloatArray
    )

    private data class ImuSample(
        val timestampNs: Long,
        val rawQuaternion: FloatArray,
        val alignedQuaternion: FloatArray
    )

    private val _currentPosition = MutableStateFlow(floatArrayOf(0f, 0f, 0f))
    val currentPosition: StateFlow<FloatArray> = _currentPosition.asStateFlow()

    private val _currentQuaternion = MutableStateFlow(floatArrayOf(0f, 0f, 0f, 1f))
    val currentQuaternion: StateFlow<FloatArray> = _currentQuaternion.asStateFlow()

    private val _mode = MutableStateFlow(LocalizationMode.INITIALIZING)
    val mode: StateFlow<LocalizationMode> = _mode.asStateFlow()

    private var arTracking = false
    private var hadGlobalLock = false
    private var recoveryFramesRemaining = 0

    // q_world_device = q_worldFromImuWorld * q_imuWorld_device
    private var imuWorldAlignment: FloatArray? = null
    private var latestRawImu: ImuSample? = null
    private val imuHistory = ArrayDeque<ImuSample>()

    // Pose of the device at the previous LiDAR scan endpoint. It is kept updated even
    // during healthy ARCore tracking so fallback can start from a recent global anchor.
    private var lastLidarAnchor: PoseSample? = null
    private var lastAcceptedLidarNs = 0L
    private var lastImuFallbackPoseNs = 0L

    @Synchronized
    fun onArCoreTrackingState(isTracking: Boolean, failureReason: String) {
        if (isTracking) {
            if (!arTracking && hadGlobalLock) recoveryFramesRemaining = RECOVERY_FRAMES
            arTracking = true
            _mode.value = LocalizationMode.ARCORE_FULL
        } else {
            arTracking = false
            if (!hadGlobalLock) {
                _mode.value = LocalizationMode.INITIALIZING
            } else {
                val now = SystemClock.elapsedRealtimeNanos()
                _mode.value = if (lastAcceptedLidarNs > 0L && now - lastAcceptedLidarNs < LIDAR_RECENT_NS) {
                    LocalizationMode.LIDAR_IMU
                } else if (latestRawImu != null) {
                    LocalizationMode.IMU_ONLY
                } else {
                    LocalizationMode.LOST
                }
            }
        }
    }

    @Synchronized
    fun onArCorePose(timestampNs: Long, translation: FloatArray, rotationQuat: FloatArray) {
        if (timestampNs <= 0L) return
        val arQ = normalizeQuat(rotationQuat)

        // Align the magnetometer-free IMU world to ARCore's world. ARCore's
        // Frame.getAndroidSensorPose() and the Android rotation-vector sensor both refer
        // to the native device sensor axes, so only their world-frame offset is unknown.
        latestRawImu?.let { imu ->
            val candidate = multiplyQuat(arQ, inverseQuat(imu.rawQuaternion))
            imuWorldAlignment = imuWorldAlignment?.let {
                slerp(it, candidate, if (arTracking) 0.10f else 1.0f)
            } ?: candidate
        }

        val targetPos = translation.clone()
        val targetQ = arQ
        val fusedPos: FloatArray
        val fusedQ: FloatArray

        if (recoveryFramesRemaining > 0 && hadGlobalLock) {
            // Smooth re-entry after camera occlusion. Normal ARCore tracking remains
            // unsmoothed, so there is no permanent visual pose lag.
            val alpha = 0.22f
            fusedPos = lerpVec(_currentPosition.value, targetPos, alpha)
            fusedQ = slerp(_currentQuaternion.value, targetQ, alpha)
            recoveryFramesRemaining--
        } else {
            fusedPos = targetPos
            fusedQ = targetQ
        }

        hadGlobalLock = true
        arTracking = true
        _currentPosition.value = fusedPos
        _currentQuaternion.value = fusedQ
        _mode.value = LocalizationMode.ARCORE_FULL
        sensorFusionEngine.addPose(timestampNs, fusedPos, fusedQ)
    }

    @Synchronized
    fun onImuOrientation(timestampNs: Long, rotationQuat: FloatArray) {
        if (timestampNs <= 0L) return
        val rawQ = normalizeQuat(rotationQuat)
        val alignment = imuWorldAlignment
        val alignedQ = if (alignment != null) {
            normalizeQuat(multiplyQuat(alignment, rawQ))
        } else {
            rawQ
        }

        val sample = ImuSample(timestampNs, rawQ, alignedQ)
        latestRawImu = sample
        imuHistory.addLast(sample)
        while (imuHistory.isNotEmpty() && timestampNs - imuHistory.first().timestampNs > IMU_HISTORY_NS) {
            imuHistory.removeFirst()
        }

        if (arTracking) return

        _currentQuaternion.value = alignedQ
        val lidarFresh = lastAcceptedLidarNs > 0L && timestampNs - lastAcceptedLidarNs < LIDAR_RECENT_NS
        _mode.value = if (lidarFresh) LocalizationMode.LIDAR_IMU else LocalizationMode.IMU_ONLY

        // When scan matching is temporarily unavailable, still publish orientation with a
        // frozen position so current LiDAR points rotate correctly instead of using a stale
        // ARCore quaternion forever. As soon as scan matching recovers, endpoint poses are
        // again generated from LiDAR translation.
        if (!lidarFresh && timestampNs - lastImuFallbackPoseNs >= IMU_FALLBACK_PUBLISH_NS) {
            sensorFusionEngine.addPose(timestampNs, _currentPosition.value, alignedQ)
            lastImuFallbackPoseNs = timestampNs
        }
    }

    @Synchronized
    fun onLidarOdometry(result: LidarScanMatchResult, extrinsics: ExtrinsicOffsets) {
        if (result.timestampNs <= 0L) return

        // During normal ARCore tracking LiDAR odometry is not allowed to move the global
        // pose. It is still used to maintain a recent scan endpoint anchor for instant fallback.
        if (arTracking) {
            val anchor = sensorFusionEngine.getInterpolatedPose(result.timestampNs)
                ?: ArCorePoseRecord(
                    result.timestampNs,
                    _currentPosition.value.clone(),
                    _currentQuaternion.value.clone()
                )
            lastLidarAnchor = PoseSample(
                anchor.timestampNs,
                anchor.position.clone(),
                anchor.rotationQuaternion.clone()
            )
            if (result.isMatched) lastAcceptedLidarNs = result.timestampNs
            return
        }

        val previousAnchor = lastLidarAnchor
        if (!result.isMatched || previousAnchor == null) {
            // Re-anchor this scan endpoint at the best pose currently available. The next
            // successful scan-to-scan result is then applied to the correct immediate predecessor.
            lastLidarAnchor = PoseSample(
                result.timestampNs,
                _currentPosition.value.clone(),
                _currentQuaternion.value.clone()
            )
            if (!result.isMatched) {
                _mode.value = if (latestRawImu != null) LocalizationMode.IMU_ONLY else LocalizationMode.LOST
            }
            return
        }

        val extQ = eulerToQuaternion(
            Math.toRadians(extrinsics.rollDeg.toDouble()).toFloat(),
            Math.toRadians(extrinsics.pitchDeg.toDouble()).toFloat(),
            Math.toRadians(extrinsics.yawDeg.toDouble()).toFloat()
        )

        // Raw scan matcher frame -> calibrated LiDAR frame. Angle offset rotates the plane;
        // invertAngle mirrors its handedness, which also flips relative scan yaw.
        var dx = result.dx
        var dz = result.dz
        if (extrinsics.invertAngle) dz = -dz
        val offsetRad = Math.toRadians(extrinsics.angleOffsetDeg.toDouble()).toFloat()
        val co = cos(offsetRad)
        val so = sin(offsetRad)
        val calibratedDelta = floatArrayOf(
            co * dx - so * dz,
            0f,
            so * dx + co * dz
        )
        val calibratedDyaw = if (extrinsics.invertAngle) -result.dyawRad else result.dyawRad

        val prevDeviceQ = previousAnchor.quaternion
        val prevDevicePos = previousAnchor.position
        val prevLidarQ = normalizeQuat(multiplyQuat(prevDeviceQ, extQ))

        // LiDAR-derived orientation estimate. This relative rotation is around the normal of
        // the LiDAR scan plane, then conjugated through the mounting transform into device space.
        val qRelLidar = axisAngleQuat(floatArrayOf(0f, 1f, 0f), calibratedDyaw)
        val lidarDeviceEstimate = normalizeQuat(
            multiplyQuat(
                multiplyQuat(
                    multiplyQuat(prevDeviceQ, extQ),
                    qRelLidar
                ),
                inverseQuat(extQ)
            )
        )

        val imuQ = latestRawImu?.alignedQuaternion ?: _currentQuaternion.value
        val lidarOrientationWeight = (0.08f + 0.24f * result.confidence).coerceIn(0.08f, 0.30f)
        val currentDeviceQ = slerp(imuQ, lidarDeviceEstimate, lidarOrientationWeight)

        // Compute current LiDAR origin in AR world, then remove the LiDAR mounting lever arm
        // using the current device orientation. This accounts for translation caused purely by
        // rotating a LiDAR whose optical center is offset from the phone's sensor origin.
        val lidarOffsetDevice = floatArrayOf(extrinsics.xOffset, extrinsics.yOffset, extrinsics.zOffset)
        val prevLidarOriginWorld = addVec(prevDevicePos, rotateVec(lidarOffsetDevice, prevDeviceQ))
        val lidarDeltaWorld = rotateVec(calibratedDelta, prevLidarQ)
        val currentLidarOriginWorld = addVec(prevLidarOriginWorld, lidarDeltaWorld)
        val currentDevicePos = subVec(
            currentLidarOriginWorld,
            rotateVec(lidarOffsetDevice, currentDeviceQ)
        )

        // Backfill pose samples through this scan interval. Position is interpolated between
        // LiDAR endpoints while high-rate IMU samples provide the orientation trajectory.
        publishFallbackInterval(
            previousAnchor,
            PoseSample(result.timestampNs, currentDevicePos, currentDeviceQ)
        )

        _currentPosition.value = currentDevicePos
        _currentQuaternion.value = currentDeviceQ
        _mode.value = LocalizationMode.LIDAR_IMU
        lastAcceptedLidarNs = result.timestampNs
        lastLidarAnchor = PoseSample(result.timestampNs, currentDevicePos, currentDeviceQ)

        // Feed a small LiDAR rotation correction back into the IMU-world alignment so yaw
        // drift does not grow indefinitely while the camera is occluded.
        latestRawImu?.let { imu ->
            val candidateAlignment = multiplyQuat(currentDeviceQ, inverseQuat(imu.rawQuaternion))
            val correctionWeight = (0.03f + 0.10f * result.confidence).coerceIn(0.03f, 0.12f)
            imuWorldAlignment = imuWorldAlignment?.let {
                slerp(it, candidateAlignment, correctionWeight)
            } ?: candidateAlignment
        }
    }

    fun eulerDeg(): FloatArray {
        val q = _currentQuaternion.value
        val qx = q[0]
        val qy = q[1]
        val qz = q[2]
        val qw = q[3]

        val sinrCosp = 2.0f * (qw * qx + qy * qz)
        val cosrCosp = 1.0f - 2.0f * (qx * qx + qy * qy)
        val roll = atan2(sinrCosp, cosrCosp)

        val sinp = 2.0f * (qw * qy - qz * qx)
        val pitch: Float = if (kotlin.math.abs(sinp) >= 1.0f) {
            if (sinp >= 0f) PI.toFloat() / 2.0f else -PI.toFloat() / 2.0f
        } else {
            asin(sinp)
        }

        val sinyCosp = 2.0f * (qw * qz + qx * qy)
        val cosyCosp = 1.0f - 2.0f * (qy * qy + qz * qz)
        val yaw = atan2(sinyCosp, cosyCosp)

        val rad2deg = (180.0 / PI).toFloat()
        return floatArrayOf(roll * rad2deg, pitch * rad2deg, yaw * rad2deg)
    }

    @Synchronized
    fun reset() {
        _currentPosition.value = floatArrayOf(0f, 0f, 0f)
        _currentQuaternion.value = floatArrayOf(0f, 0f, 0f, 1f)
        _mode.value = LocalizationMode.INITIALIZING
        arTracking = false
        hadGlobalLock = false
        recoveryFramesRemaining = 0
        imuWorldAlignment = null
        latestRawImu = null
        imuHistory.clear()
        lastLidarAnchor = null
        lastAcceptedLidarNs = 0L
        lastImuFallbackPoseNs = 0L
        sensorFusionEngine.clearHistory()
    }

    private fun publishFallbackInterval(previous: PoseSample, current: PoseSample) {
        val dt = current.timestampNs - previous.timestampNs
        if (dt <= 0L) {
            sensorFusionEngine.addPose(current.timestampNs, current.position, current.quaternion)
            return
        }

        sensorFusionEngine.addPose(previous.timestampNs, previous.position, previous.quaternion)
        var lastPublished = previous.timestampNs
        for (imu in imuHistory) {
            if (imu.timestampNs <= previous.timestampNs || imu.timestampNs >= current.timestampNs) continue
            if (imu.timestampNs - lastPublished < 20_000_000L) continue // <=50 Hz pose backfill
            val alpha = ((imu.timestampNs - previous.timestampNs).toDouble() / dt.toDouble())
                .coerceIn(0.0, 1.0).toFloat()
            val p = lerpVec(previous.position, current.position, alpha)
            sensorFusionEngine.addPose(imu.timestampNs, p, imu.alignedQuaternion)
            lastPublished = imu.timestampNs
        }
        sensorFusionEngine.addPose(current.timestampNs, current.position, current.quaternion)
    }

    private fun eulerToQuaternion(roll: Float, pitch: Float, yaw: Float): FloatArray {
        val cr = cos(roll * 0.5f); val sr = sin(roll * 0.5f)
        val cp = cos(pitch * 0.5f); val sp = sin(pitch * 0.5f)
        val cy = cos(yaw * 0.5f); val sy = sin(yaw * 0.5f)
        return normalizeQuat(
            floatArrayOf(
                sr * cp * cy - cr * sp * sy,
                cr * sp * cy + sr * cp * sy,
                cr * cp * sy - sr * sp * cy,
                cr * cp * cy + sr * sp * sy
            )
        )
    }

    private fun axisAngleQuat(axis: FloatArray, angle: Float): FloatArray {
        val half = angle * 0.5f
        val s = sin(half)
        return normalizeQuat(floatArrayOf(axis[0] * s, axis[1] * s, axis[2] * s, cos(half)))
    }

    private fun multiplyQuat(a: FloatArray, b: FloatArray): FloatArray {
        val ax = a[0]; val ay = a[1]; val az = a[2]; val aw = a[3]
        val bx = b[0]; val by = b[1]; val bz = b[2]; val bw = b[3]
        return floatArrayOf(
            aw * bx + ax * bw + ay * bz - az * by,
            aw * by - ax * bz + ay * bw + az * bx,
            aw * bz + ax * by - ay * bx + az * bw,
            aw * bw - ax * bx - ay * by - az * bz
        )
    }

    private fun inverseQuat(q: FloatArray): FloatArray {
        val n2 = q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3]
        if (n2 < 1e-8f) return floatArrayOf(0f, 0f, 0f, 1f)
        return floatArrayOf(-q[0] / n2, -q[1] / n2, -q[2] / n2, q[3] / n2)
    }

    private fun normalizeQuat(q: FloatArray): FloatArray {
        val n = sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3])
        if (n < 1e-8f) return floatArrayOf(0f, 0f, 0f, 1f)
        return floatArrayOf(q[0] / n, q[1] / n, q[2] / n, q[3] / n)
    }

    private fun slerp(aIn: FloatArray, bIn: FloatArray, tIn: Float): FloatArray {
        val a = normalizeQuat(aIn)
        var b = normalizeQuat(bIn)
        var d = dotQuat(a, b)
        if (d < 0f) {
            b = floatArrayOf(-b[0], -b[1], -b[2], -b[3])
            d = -d
        }
        val t = tIn.coerceIn(0f, 1f)
        if (d > 0.9995f) {
            return normalizeQuat(
                floatArrayOf(
                    a[0] + t * (b[0] - a[0]),
                    a[1] + t * (b[1] - a[1]),
                    a[2] + t * (b[2] - a[2]),
                    a[3] + t * (b[3] - a[3])
                )
            )
        }
        val theta0 = acos(d.toDouble().coerceIn(-1.0, 1.0)).toFloat()
        val sinTheta0 = sin(theta0)
        if (abs(sinTheta0) < 1e-6f) return a
        val theta = theta0 * t
        val s0 = sin(theta0 - theta) / sinTheta0
        val s1 = sin(theta) / sinTheta0
        return normalizeQuat(
            floatArrayOf(
                s0 * a[0] + s1 * b[0],
                s0 * a[1] + s1 * b[1],
                s0 * a[2] + s1 * b[2],
                s0 * a[3] + s1 * b[3]
            )
        )
    }

    private fun dotQuat(a: FloatArray, b: FloatArray): Float =
        a[0] * b[0] + a[1] * b[1] + a[2] * b[2] + a[3] * b[3]

    private fun rotateVec(v: FloatArray, q: FloatArray): FloatArray {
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

    private fun lerpVec(a: FloatArray, b: FloatArray, t: Float): FloatArray =
        floatArrayOf(
            a[0] + (b[0] - a[0]) * t,
            a[1] + (b[1] - a[1]) * t,
            a[2] + (b[2] - a[2]) * t
        )

    private fun addVec(a: FloatArray, b: FloatArray): FloatArray =
        floatArrayOf(a[0] + b[0], a[1] + b[1], a[2] + b[2])

    private fun subVec(a: FloatArray, b: FloatArray): FloatArray =
        floatArrayOf(a[0] - b[0], a[1] - b[1], a[2] - b[2])
}

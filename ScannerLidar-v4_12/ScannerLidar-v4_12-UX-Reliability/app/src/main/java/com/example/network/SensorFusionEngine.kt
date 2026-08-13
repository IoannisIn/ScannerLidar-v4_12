package com.example.network

import com.example.model.ExtrinsicOffsets
import com.example.model.LidarFrame360
import com.example.model.SurfaceClass
import com.example.model.WorldPoint3D
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** 6-DoF ARCore pose in the Android device sensor coordinate frame. */
data class ArCorePoseRecord(
    val timestampNs: Long,
    val position: FloatArray,
    val rotationQuaternion: FloatArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        other as ArCorePoseRecord
        return timestampNs == other.timestampNs
    }

    override fun hashCode(): Int = timestampNs.hashCode()
}

/**
 * Lightweight immutable ARCore plane snapshot copied off the GL thread.
 * centerRotation describes plane-local -> ARCore-world rotation. Plane local X/Z span
 * the plane and local Y is its normal.
 */
data class DetectedPlaneInfo(
    val surfaceClass: SurfaceClass,
    val center: FloatArray,
    val centerRotation: FloatArray,
    val extentX: Float,
    val extentZ: Float
)

data class SurfacePlaneCounts(
    val floors: Int = 0,
    val walls: Int = 0,
    val ceilings: Int = 0,
    val horizontalSurfaces: Int = 0
)

/**
 * Delta-2G + ARCore fusion.
 *
 * Transformation pipeline:
 *   P_world = T_camera_world(t) * T_lidar_camera * P_lidar
 *
 * Delta-2G sensor frame used by this app:
 *   X = angle 0 deg direction
 *   Z = angle +90 deg direction
 *   Y = normal to the 2D scan plane
 *
 * The mounting preset / roll-pitch-yaw maps that scan plane into the physical ARCore
 * camera frame. angleOffsetDeg and invertAngle handle the sensor's zero ray and rotation
 * direction independently of the rigid mounting transform.
 */
class SensorFusionEngine {

    companion object {
        // A complete Delta-2G revolution is ~160 ms at ~370 RPM. Allow a small amount
        // of pose extrapolation at startup/fallback, but never clamp timestamps that are
        // clearly from a different clock domain to a stale first/last pose.
        private const val MAX_POSE_EXTRAPOLATION_NS = 250_000_000L
    }

    private val poseHistoryMaxCapacity = 1200
    // ArrayList allows a rare out-of-order ARCore sample to be inserted correctly after
    // IMU fallback. This keeps timestamp interpolation valid across relocalization.
    private val poseBuffer = ArrayList<ArCorePoseRecord>(poseHistoryMaxCapacity)

    @Volatile
    private var detectedPlanes: List<DetectedPlaneInfo> = emptyList()

    @Volatile
    var surfacePlaneCounts: SurfacePlaneCounts = SurfacePlaneCounts()
        private set

    @Volatile
    var detectedFloorY: Float = Float.NaN
        private set

    @Synchronized
    fun addPose(timestampNs: Long, position: FloatArray, rotationQuat: FloatArray) {
        if (timestampNs <= 0L) return
        val record = ArCorePoseRecord(timestampNs, position.clone(), rotationQuat.clone())
        if (poseBuffer.isEmpty() || timestampNs >= poseBuffer.last().timestampNs) {
            poseBuffer.add(record)
        } else {
            var lo = 0
            var hi = poseBuffer.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (poseBuffer[mid].timestampNs <= timestampNs) lo = mid + 1 else hi = mid
            }
            poseBuffer.add(lo, record)
        }
        while (poseBuffer.size > poseHistoryMaxCapacity) poseBuffer.removeAt(0)
    }

    fun updateDetectedPlanes(planes: List<DetectedPlaneInfo>) {
        // Defensive copies because ARCore-owned arrays must never leak across threads.
        detectedPlanes = planes.map {
            it.copy(center = it.center.clone(), centerRotation = it.centerRotation.clone())
        }
        surfacePlaneCounts = SurfacePlaneCounts(
            floors = planes.count { it.surfaceClass == SurfaceClass.FLOOR },
            walls = planes.count { it.surfaceClass == SurfaceClass.WALL },
            ceilings = planes.count { it.surfaceClass == SurfaceClass.CEILING },
            horizontalSurfaces = planes.count { it.surfaceClass == SurfaceClass.HORIZONTAL_SURFACE }
        )
        detectedFloorY = planes
            .filter { it.surfaceClass == SurfaceClass.FLOOR }
            .minOfOrNull { it.center[1] } ?: Float.NaN
    }

    @Synchronized
    fun getInterpolatedPose(targetTimestampNs: Long): ArCorePoseRecord? {
        if (poseBuffer.isEmpty()) return null

        val first = poseBuffer.first()
        val last = poseBuffer.last()

        if (targetTimestampNs < first.timestampNs) {
            val gap = first.timestampNs - targetTimestampNs
            return if (gap <= MAX_POSE_EXTRAPOLATION_NS) first else null
        }
        if (targetTimestampNs > last.timestampNs) {
            val gap = targetTimestampNs - last.timestampNs
            return if (gap <= MAX_POSE_EXTRAPOLATION_NS) last else null
        }
        if (targetTimestampNs == first.timestampNs) return first
        if (targetTimestampNs == last.timestampNs) return last

        var prev: ArCorePoseRecord? = null
        var next: ArCorePoseRecord? = null
        for (pose in poseBuffer) {
            if (pose.timestampNs <= targetTimestampNs) prev = pose
            else {
                next = pose
                break
            }
        }

        if (prev == null) return first
        if (next == null) return last
        if (prev.timestampNs == next.timestampNs) return prev

        val alpha = (targetTimestampNs - prev.timestampNs).toDouble() /
            (next.timestampNs - prev.timestampNs).toDouble()
        val t = alpha.coerceIn(0.0, 1.0).toFloat()

        val interpPos = floatArrayOf(
            prev.position[0] + t * (next.position[0] - prev.position[0]),
            prev.position[1] + t * (next.position[1] - prev.position[1]),
            prev.position[2] + t * (next.position[2] - prev.position[2])
        )
        val interpQuat = slerp(prev.rotationQuaternion, next.rotationQuaternion, t)
        return ArCorePoseRecord(targetTimestampNs, interpPos, interpQuat)
    }

    fun processFrame(
        frame: LidarFrame360,
        extrinsics: ExtrinsicOffsets,
        minDistMeters: Float = 0.15f,
        maxDistMeters: Float = 12.0f
    ): List<WorldPoint3D> {
        val worldPoints = ArrayList<WorldPoint3D>(frame.rawPoints.size)

        val extQuat = eulerToQuaternion(
            Math.toRadians(extrinsics.rollDeg.toDouble()).toFloat(),
            Math.toRadians(extrinsics.pitchDeg.toDouble()).toFloat(),
            Math.toRadians(extrinsics.yawDeg.toDouble()).toFloat()
        )

        val planes = detectedPlanes

        for (pt in frame.rawPoints) {
            if (pt.distanceMeters < minDistMeters || pt.distanceMeters > maxDistMeters) continue

            val targetNs = if (pt.timestampNs > 0L) pt.timestampNs else frame.startTimestampNs
            val pose = getInterpolatedPose(targetNs) ?: continue

            // Correct the LiDAR's angular zero and handedness before the rigid mounting transform.
            val signedAngle = if (extrinsics.invertAngle) -pt.angleDeg else pt.angleDeg
            val correctedAngleDeg = normalizeDegrees(signedAngle + extrinsics.angleOffsetDeg)
            val rad = Math.toRadians(correctedAngleDeg.toDouble()).toFloat()

            // Canonical Delta-2G 2D scan plane = X-Z, Y is plane normal.
            val pLidar = floatArrayOf(
                pt.distanceMeters * cos(rad),
                0.0f,
                pt.distanceMeters * sin(rad)
            )

            // LiDAR -> Android device sensor frame.
            val pCameraRot = rotateVectorByQuaternion(pLidar, extQuat)
            val pCamera = floatArrayOf(
                pCameraRot[0] + extrinsics.xOffset,
                pCameraRot[1] + extrinsics.yOffset,
                pCameraRot[2] + extrinsics.zOffset
            )

            // Android device sensor frame -> ARCore world.
            val pWorldRot = rotateVectorByQuaternion(pCamera, pose.rotationQuaternion)
            val xWorld = pWorldRot[0] + pose.position[0]
            val yWorld = pWorldRot[1] + pose.position[1]
            val zWorld = pWorldRot[2] + pose.position[2]

            val surfaceClass = classifyPointAgainstPlanes(xWorld, yWorld, zWorld, planes)
            val heightRatio = computeHeightRatio(yWorld, pose.position[1], planes)

            worldPoints.add(
                WorldPoint3D(
                    x = xWorld,
                    y = yWorld,
                    z = zWorld,
                    intensity = pt.intensity,
                    frameId = frame.frameId,
                    timestampNs = targetNs,
                    heightColorRatio = heightRatio,
                    surfaceClass = surfaceClass
                )
            )
        }

        return worldPoints
    }

    /**
     * Assign a LiDAR point to the closest tracked ARCore plane if it is close to the
     * plane surface and approximately inside the plane's rectangular extent.
     */
    private fun classifyPointAgainstPlanes(
        x: Float,
        y: Float,
        z: Float,
        planes: List<DetectedPlaneInfo>
    ): SurfaceClass {
        if (planes.isEmpty()) return SurfaceClass.UNKNOWN

        val worldPoint = floatArrayOf(x, y, z)
        var bestClass = SurfaceClass.UNKNOWN
        var bestDistance = Float.MAX_VALUE

        val surfaceDistanceThreshold = 0.18f
        val extentMargin = 0.25f

        for (plane in planes) {
            val delta = floatArrayOf(
                worldPoint[0] - plane.center[0],
                worldPoint[1] - plane.center[1],
                worldPoint[2] - plane.center[2]
            )

            // world -> plane-local. In plane local coordinates Y is the plane normal.
            val local = inverseRotateVectorByQuaternion(delta, plane.centerRotation)
            val normalDistance = abs(local[1])
            if (normalDistance > surfaceDistanceThreshold) continue

            val halfX = plane.extentX * 0.5f + extentMargin
            val halfZ = plane.extentZ * 0.5f + extentMargin
            if (abs(local[0]) > halfX || abs(local[2]) > halfZ) continue

            if (normalDistance < bestDistance) {
                bestDistance = normalDistance
                bestClass = plane.surfaceClass
            }
        }

        return bestClass
    }

    private fun computeHeightRatio(
        yWorld: Float,
        cameraY: Float,
        planes: List<DetectedPlaneInfo>
    ): Float {
        val floorY = planes
            .filter { it.surfaceClass == SurfaceClass.FLOOR }
            .minOfOrNull { it.center[1] }
        val ceilingY = planes
            .filter { it.surfaceClass == SurfaceClass.CEILING }
            .maxOfOrNull { it.center[1] }

        if (floorY != null && ceilingY != null && ceilingY > floorY + 0.5f) {
            return ((yWorld - floorY) / (ceilingY - floorY)).coerceIn(0.0f, 1.0f)
        }
        if (floorY != null) {
            return ((yWorld - floorY) / 3.0f).coerceIn(0.0f, 1.0f)
        }
        return ((yWorld - cameraY + 1.0f) / 2.0f).coerceIn(0.0f, 1.0f)
    }

    private fun normalizeDegrees(deg: Float): Float {
        var v = deg % 360.0f
        if (v < 0f) v += 360.0f
        return v
    }

    private fun slerp(q1: FloatArray, q2: FloatArray, t: Float): FloatArray {
        var dot = q1[0] * q2[0] + q1[1] * q2[1] + q1[2] * q2[2] + q1[3] * q2[3]
        var q2Copy = q2
        if (dot < 0.0f) {
            dot = -dot
            q2Copy = floatArrayOf(-q2[0], -q2[1], -q2[2], -q2[3])
        }

        if (dot > 0.9995f) {
            return normalizeQuat(
                floatArrayOf(
                    q1[0] + t * (q2Copy[0] - q1[0]),
                    q1[1] + t * (q2Copy[1] - q1[1]),
                    q1[2] + t * (q2Copy[2] - q1[2]),
                    q1[3] + t * (q2Copy[3] - q1[3])
                )
            )
        }

        val theta0 = acos(dot.toDouble().coerceIn(-1.0, 1.0)).toFloat()
        val theta = theta0 * t
        val sinTheta = sin(theta)
        val sinTheta0 = sin(theta0)
        val s0 = cos(theta) - dot * sinTheta / sinTheta0
        val s1 = sinTheta / sinTheta0

        return normalizeQuat(
            floatArrayOf(
                s0 * q1[0] + s1 * q2Copy[0],
                s0 * q1[1] + s1 * q2Copy[1],
                s0 * q1[2] + s1 * q2Copy[2],
                s0 * q1[3] + s1 * q2Copy[3]
            )
        )
    }

    private fun normalizeQuat(q: FloatArray): FloatArray {
        val len = sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3])
        if (len < 1e-6f) return floatArrayOf(0f, 0f, 0f, 1f)
        return floatArrayOf(q[0] / len, q[1] / len, q[2] / len, q[3] / len)
    }

    fun rotateVectorByQuaternion(v: FloatArray, q: FloatArray): FloatArray {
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

    private fun inverseRotateVectorByQuaternion(v: FloatArray, q: FloatArray): FloatArray {
        return rotateVectorByQuaternion(v, floatArrayOf(-q[0], -q[1], -q[2], q[3]))
    }

    fun eulerToQuaternion(roll: Float, pitch: Float, yaw: Float): FloatArray {
        val cr = cos(roll * 0.5f); val sr = sin(roll * 0.5f)
        val cp = cos(pitch * 0.5f); val sp = sin(pitch * 0.5f)
        val cy = cos(yaw * 0.5f); val sy = sin(yaw * 0.5f)
        val qw = cr * cp * cy + sr * sp * sy
        val qx = sr * cp * cy - cr * sp * sy
        val qy = cr * sp * cy + sr * cp * sy
        val qz = cr * cp * sy - sr * sp * cy
        return floatArrayOf(qx, qy, qz, qw)
    }

    @Synchronized
    fun clearHistory() {
        poseBuffer.clear()
    }
}

package com.example.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import com.example.model.PointColorScheme
import com.example.model.WorldPoint3D
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

import com.example.model.ExtrinsicOffsets

/**
 * High-Contrast Dark 3D Viewport for Delta-2G LiDAR Point Cloud.
 * Features pitch-black viewport background (#000000), glowing neon green 3D points,
 * interactive 3D Orbit / Zoom / Pan camera controls, and floor grid visualization.
 */
@Composable
fun Lidar3DViewport(
    points: List<WorldPoint3D>,
    livePoints: List<WorldPoint3D> = emptyList(),
    phonePosition: FloatArray,
    phoneEuler: FloatArray = floatArrayOf(0f, 0f, 0f),
    phoneQuaternion: FloatArray = floatArrayOf(0f, 0f, 0f, 1f),
    extrinsics: ExtrinsicOffsets = ExtrinsicOffsets(),
    floorY: Float = Float.NaN,
    pointSizeDp: Float = 1.8f,
    colorScheme: PointColorScheme = PointColorScheme.NEON_GREEN,
    showFloorGrid: Boolean = true,
    showScannerCursor: Boolean = true,
    showLiveScan: Boolean = true,
    showLidarPlane: Boolean = false,
    showCoordinateAxes: Boolean = false,
    recenterSignal: Int = 0,
    onSingleTap: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    // 3D Camera Orbit Controls State
    var cameraYawDeg by remember { mutableFloatStateOf(45f) }
    var cameraPitchDeg by remember { mutableFloatStateOf(30f) }
    var cameraDistanceMeters by remember { mutableFloatStateOf(6.0f) }
    var targetOffsetX by remember { mutableFloatStateOf(0.0f) }
    var targetOffsetY by remember { mutableFloatStateOf(0.0f) }
    var targetOffsetZ by remember { mutableFloatStateOf(0.0f) }
    var viewportWidthPx by remember { mutableIntStateOf(1) }
    var viewportHeightPx by remember { mutableIntStateOf(1) }

    val densityScale = LocalDensity.current.density
    val latestPoints = rememberUpdatedState(points)
    val latestPhonePosition = rememberUpdatedState(phonePosition)

    // Recenter camera position when signal updates.
    // RESET now behaves like CAD "Fit All": center on the current map bounds
    // and choose a distance that keeps the full scan visible.
    androidx.compose.runtime.LaunchedEffect(recenterSignal) {
        if (recenterSignal > 0) {
            cameraYawDeg = 45f
            cameraPitchDeg = 30f

            val cloud = points
            if (cloud.isNotEmpty()) {
                var minX = Float.POSITIVE_INFINITY
                var minY = Float.POSITIVE_INFINITY
                var minZ = Float.POSITIVE_INFINITY
                var maxX = Float.NEGATIVE_INFINITY
                var maxY = Float.NEGATIVE_INFINITY
                var maxZ = Float.NEGATIVE_INFINITY

                for (pt in cloud) {
                    if (!pt.x.isFinite() || !pt.y.isFinite() || !pt.z.isFinite()) continue
                    minX = min(minX, pt.x); maxX = max(maxX, pt.x)
                    minY = min(minY, pt.y); maxY = max(maxY, pt.y)
                    minZ = min(minZ, pt.z); maxZ = max(maxZ, pt.z)
                }

                if (minX.isFinite() && minY.isFinite() && minZ.isFinite()) {
                    targetOffsetX = (minX + maxX) * 0.5f
                    targetOffsetY = (minY + maxY) * 0.5f
                    targetOffsetZ = (minZ + maxZ) * 0.5f
                    val span = max(maxX - minX, max(maxY - minY, maxZ - minZ))
                    cameraDistanceMeters = (span * 1.6f).coerceIn(0.8f, 100.0f)
                }
            } else {
                targetOffsetX = phonePosition.getOrElse(0) { 0f }
                targetOffsetY = phonePosition.getOrElse(1) { 0f }
                targetOffsetZ = phonePosition.getOrElse(2) { 0f }
                cameraDistanceMeters = 3.0f
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .onSizeChanged {
                viewportWidthPx = it.width.coerceAtLeast(1)
                viewportHeightPx = it.height.coerceAtLeast(1)
            }
            .pointerInput(densityScale) {
                coroutineScope {
                    var pendingSingleTapJob: Job? = null

                // CAD-style navigation:
                //   1 finger        -> orbit (yaw / pitch)
                //   2 finger drag   -> screen-space pan
                //   pinch           -> zoom around pinch centroid
                //   double tap      -> set orbit pivot to nearest visible cloud point
                var lastTapTimeMs = 0L
                var lastTapPosition = Offset.Zero
                var hasLastTap = false
                val touchSlopPx = 8f * densityScale
                val doubleTapRadiusPx = 64f * densityScale

                fun normalizeDeg(value: Float): Float {
                    var out = value % 360f
                    if (out < 0f) out += 360f
                    return out
                }

                fun cameraBasis(): Pair<FloatArray, FloatArray> {
                    val yaw = Math.toRadians(cameraYawDeg.toDouble()).toFloat()
                    val pitch = Math.toRadians(cameraPitchDeg.toDouble()).toFloat()
                    val cy = cos(yaw); val sy = sin(yaw)
                    val cp = cos(pitch); val sp = sin(pitch)
                    val right = floatArrayOf(cy, 0f, -sy)
                    val up = floatArrayOf(-sp * sy, cp, -sp * cy)
                    return right to up
                }

                fun focusNearestPoint(screenTap: Offset) {
                    val w = viewportWidthPx.toFloat().coerceAtLeast(1f)
                    val h = viewportHeightPx.toFloat().coerceAtLeast(1f)
                    val fovPx = w * 0.9f

                    val yaw = Math.toRadians(cameraYawDeg.toDouble()).toFloat()
                    val pitch = Math.toRadians(cameraPitchDeg.toDouble()).toFloat()
                    val cy = cos(yaw); val sy = sin(yaw)
                    val cp = cos(pitch); val sp = sin(pitch)

                    val camX = targetOffsetX + cameraDistanceMeters * cp * sy
                    val camY = targetOffsetY + cameraDistanceMeters * sp
                    val camZ = targetOffsetZ + cameraDistanceMeters * cp * cy

                    fun projectedDistanceSq(x: Float, y: Float, z: Float): Float {
                        val dx = x - camX
                        val dy = y - camY
                        val dz = z - camZ
                        val rx = dx * cy - dz * sy
                        val rz = dx * sy + dz * cy
                        val ry = dy * cp - rz * sp
                        val depth = -(dy * sp + rz * cp)
                        if (depth <= 0.1f) return Float.POSITIVE_INFINITY
                        val scale = fovPx / depth
                        val sx = w * 0.5f + rx * scale
                        val syScreen = h * 0.5f - ry * scale
                        val ddx = sx - screenTap.x
                        val ddy = syScreen - screenTap.y
                        return ddx * ddx + ddy * ddy
                    }

                    var bestX = Float.NaN
                    var bestY = Float.NaN
                    var bestZ = Float.NaN
                    var bestD2 = doubleTapRadiusPx * doubleTapRadiusPx

                    val cloud = latestPoints.value
                    val sampleStep = if (cloud.size > 8_000) {
                        (cloud.size / 8_000).coerceAtLeast(1)
                    } else 1

                    for (i in cloud.indices step sampleStep) {
                        val pt = cloud[i]
                        val d2 = projectedDistanceSq(pt.x, pt.y, pt.z)
                        if (d2 < bestD2) {
                            bestD2 = d2
                            bestX = pt.x; bestY = pt.y; bestZ = pt.z
                        }
                    }

                    val pp = latestPhonePosition.value
                    if (pp.size >= 3) {
                        val d2 = projectedDistanceSq(pp[0], pp[1], pp[2])
                        if (d2 < bestD2) {
                            bestD2 = d2
                            bestX = pp[0]; bestY = pp[1]; bestZ = pp[2]
                        }
                    }

                    if (bestX.isFinite()) {
                        targetOffsetX = bestX
                        targetOffsetY = bestY
                        targetOffsetZ = bestZ
                    }
                }

                awaitEachGesture {
                    val firstDown = awaitFirstDown(requireUnconsumed = false)
                    firstDown.consume()

                    val downPosition = firstDown.position
                    val downTimeMs = firstDown.uptimeMillis
                    var maxPointerCount = 1
                    var singleFingerOrbitStarted = false
                    var maxMovementPx = 0f
                    var previousCentroid = Offset.Zero
                    var previousPinchDistance = 0f
                    var previousPointerCount = 1
                    var lastEventTimeMs = downTimeMs

                    do {
                        val event = awaitPointerEvent()
                        lastEventTimeMs = event.changes.maxOfOrNull { it.uptimeMillis } ?: lastEventTimeMs
                        val activePointers = event.changes.filter { it.pressed }
                        val count = activePointers.size
                        maxPointerCount = max(maxPointerCount, count)

                        val primary = event.changes.firstOrNull { it.id == firstDown.id }
                            ?: event.changes.firstOrNull()
                        if (primary != null) {
                            val dx = primary.position.x - downPosition.x
                            val dy = primary.position.y - downPosition.y
                            maxMovementPx = max(maxMovementPx, hypot(dx.toDouble(), dy.toDouble()).toFloat())
                        }

                        if (count == 1) {
                            val change = activePointers[0]
                            val drag = change.positionChange()

                            // Once a gesture becomes multi-touch, do not suddenly switch
                            // to orbit when one finger is lifted. Start a fresh gesture.
                            if (maxPointerCount == 1) {
                                if (!singleFingerOrbitStarted && maxMovementPx > touchSlopPx) {
                                    singleFingerOrbitStarted = true
                                }

                                if (singleFingerOrbitStarted && drag != Offset.Zero) {
                                    cameraYawDeg = normalizeDeg(cameraYawDeg - drag.x * 0.18f)
                                    cameraPitchDeg = (cameraPitchDeg + drag.y * 0.18f).coerceIn(-89f, 89f)
                                    change.consume()
                                }
                            } else {
                                change.consume()
                            }

                            previousPinchDistance = 0f
                            previousCentroid = Offset.Zero
                        } else if (count >= 2) {
                            val p1 = activePointers[0].position
                            val p2 = activePointers[1].position
                            val centroid = Offset((p1.x + p2.x) * 0.5f, (p1.y + p2.y) * 0.5f)
                            val pinchDistance = hypot((p1.x - p2.x).toDouble(), (p1.y - p2.y).toDouble()).toFloat()

                            if (previousPointerCount >= 2 &&
                                previousPinchDistance > 1f &&
                                previousCentroid != Offset.Zero
                            ) {
                                val (right, up) = cameraBasis()
                                val fovPx = (viewportWidthPx.toFloat() * 0.9f).coerceAtLeast(1f)

                                val pan = centroid - previousCentroid
                                val worldPerPx = cameraDistanceMeters / fovPx

                                targetOffsetX += (-right[0] * pan.x + up[0] * pan.y) * worldPerPx
                                targetOffsetY += (-right[1] * pan.x + up[1] * pan.y) * worldPerPx
                                targetOffsetZ += (-right[2] * pan.x + up[2] * pan.y) * worldPerPx

                                val zoomRatio = (pinchDistance / previousPinchDistance)
                                    .coerceIn(0.85f, 1.15f)
                                val oldDistance = cameraDistanceMeters
                                val newDistance = (oldDistance / zoomRatio)
                                    .coerceIn(0.20f, 100.0f)

                                if (newDistance != oldDistance) {
                                    val actualZoom = oldDistance / newDistance
                                    val zoomDelta = actualZoom - 1f
                                    val cx = centroid.x - viewportWidthPx * 0.5f
                                    val cy = centroid.y - viewportHeightPx * 0.5f
                                    val zoomWorldPerPx = newDistance / fovPx

                                    targetOffsetX += (right[0] * cx - up[0] * cy) * zoomWorldPerPx * zoomDelta
                                    targetOffsetY += (right[1] * cx - up[1] * cy) * zoomWorldPerPx * zoomDelta
                                    targetOffsetZ += (right[2] * cx - up[2] * cy) * zoomWorldPerPx * zoomDelta
                                    cameraDistanceMeters = newDistance
                                }
                            }

                            previousCentroid = centroid
                            previousPinchDistance = pinchDistance
                            activePointers.forEach { it.consume() }
                            singleFingerOrbitStarted = true
                        }

                        previousPointerCount = count
                    } while (event.changes.any { it.pressed })

                    val isTap = maxPointerCount == 1 &&
                        !singleFingerOrbitStarted &&
                        maxMovementPx <= touchSlopPx * 1.5f &&
                        (lastEventTimeMs - downTimeMs) <= 320L

                    if (isTap) {
                        val isDoubleTap = hasLastTap &&
                            lastTapTimeMs > 0L &&
                            (lastEventTimeMs - lastTapTimeMs) <= 340L &&
                            hypot(
                                (downPosition.x - lastTapPosition.x).toDouble(),
                                (downPosition.y - lastTapPosition.y).toDouble()
                            ).toFloat() <= doubleTapRadiusPx

                        if (isDoubleTap) {
                            pendingSingleTapJob?.cancel()
                            pendingSingleTapJob = null
                            focusNearestPoint(downPosition)
                            lastTapTimeMs = 0L
                            lastTapPosition = Offset.Zero
                            hasLastTap = false
                        } else {
                            lastTapTimeMs = lastEventTimeMs
                            lastTapPosition = downPosition
                            hasLastTap = true

                            val tapStamp = lastEventTimeMs
                            pendingSingleTapJob?.cancel()
                            pendingSingleTapJob = launch {
                                delay(360L)
                                if (hasLastTap && lastTapTimeMs == tapStamp) {
                                    onSingleTap?.invoke()
                                    hasLastTap = false
                                    lastTapTimeMs = 0L
                                    lastTapPosition = Offset.Zero
                                }
                            }
                        }
                    } else {
                        pendingSingleTapJob?.cancel()
                        pendingSingleTapJob = null
                        lastTapTimeMs = 0L
                        lastTapPosition = Offset.Zero
                        hasLastTap = false
                    }
                }
                }
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val canvasWidth = size.width
            val canvasHeight = size.height
            val fovPx = canvasWidth * 0.9f

            val yawRad = Math.toRadians(cameraYawDeg.toDouble()).toFloat()
            val pitchRad = Math.toRadians(cameraPitchDeg.toDouble()).toFloat()

            val cosYaw = cos(yawRad)
            val sinYaw = sin(yawRad)
            val cosPitch = cos(pitchRad)
            val sinPitch = sin(pitchRad)

            // Camera position relative to target
            val camX = targetOffsetX + cameraDistanceMeters * cosPitch * sinYaw
            val camY = targetOffsetY + cameraDistanceMeters * sinPitch
            val camZ = targetOffsetZ + cameraDistanceMeters * cosPitch * cosYaw

            // 3D to 2D perspective projection function
            fun project(x: Float, y: Float, z: Float): Offset? {
                // Translate relative to camera
                val dx = x - camX
                val dy = y - camY
                val dz = z - camZ

                // Rotate around Yaw (Y)
                val rx = dx * cosYaw - dz * sinYaw
                val rz = dx * sinYaw + dz * cosYaw

                // Rotate around Pitch (X)
                val ry = dy * cosPitch - rz * sinPitch
                val depth = -(dy * sinPitch + rz * cosPitch)

                if (depth <= 0.1f) return null // Near plane clipping

                val scale = fovPx / depth
                val screenX = canvasWidth / 2f + rx * scale
                val screenY = canvasHeight / 2f - ry * scale

                return Offset(screenX, screenY)
            }

            // 1. Optional floor grid. When ARCore has detected the floor, render at
            // that world-space height rather than assuming Y=0.
            if (showFloorGrid) {
                val gridY = if (floorY.isFinite()) floorY else 0f
                val gridColor = Color(0x2200FF66)
                for (i in -5..5) {
                    val p1 = project(i.toFloat(), gridY, -5f)
                    val p2 = project(i.toFloat(), gridY, 5f)
                    if (p1 != null && p2 != null) drawLine(gridColor, p1, p2, strokeWidth = 1f)
                    val p3 = project(-5f, gridY, i.toFloat())
                    val p4 = project(5f, gridY, i.toFloat())
                    if (p3 != null && p4 != null) drawLine(gridColor, p3, p4, strokeWidth = 1f)
                }
            }

            // 2. Optional world origin coordinate axes (X=Red, Y=Green, Z=Blue).
            if (showCoordinateAxes) {
                val origin = project(0f, 0f, 0f)
                val xAxis = project(0.5f, 0f, 0f)
                val yAxis = project(0f, 0.5f, 0f)
                val zAxis = project(0f, 0f, 0.5f)
                if (origin != null) {
                    if (xAxis != null) drawLine(Color(0xFFFF3333), origin, xAxis, strokeWidth = 3f)
                    if (yAxis != null) drawLine(Color(0xFF33FF33), origin, yAxis, strokeWidth = 3f)
                    if (zAxis != null) drawLine(Color(0xFF3388FF), origin, zAxis, strokeWidth = 3f)
                }
            }

            // 3. Optional mobile phone / scanner frustum indicator.
            val phonePos = project(phonePosition[0], phonePosition[1], phonePosition[2])
            if (showScannerCursor && phonePos != null) {
                // Draw Phone Origin Node
                drawCircle(Color(0xFF00E5FF), radius = 8f, center = phonePos)

                // Frustum Pyramid edges follow the real phone quaternion instead of
                // remaining fixed in world +Z. Local +Z is kept as the existing visual
                // forward convention so this change only adds orientation.
                fun phoneLocalToWorld(localX: Float, localY: Float, localZ: Float): FloatArray {
                    val qx = phoneQuaternion[0]
                    val qy = phoneQuaternion[1]
                    val qz = phoneQuaternion[2]
                    val qw = phoneQuaternion[3]
                    val tx = 2f * (qy * localZ - qz * localY)
                    val ty = 2f * (qz * localX - qx * localZ)
                    val tz = 2f * (qx * localY - qy * localX)
                    val rx = localX + qw * tx + (qy * tz - qz * ty)
                    val ry = localY + qw * ty + (qz * tx - qx * tz)
                    val rz = localZ + qw * tz + (qx * ty - qy * tx)
                    return floatArrayOf(
                        phonePosition[0] + rx,
                        phonePosition[1] + ry,
                        phonePosition[2] + rz
                    )
                }

                fun projectPhoneLocal(x: Float, y: Float, z: Float): Offset? {
                    val world = phoneLocalToWorld(x, y, z)
                    return project(world[0], world[1], world[2])
                }

                val f1 = projectPhoneLocal(-0.15f, +0.15f, +0.30f)
                val f2 = projectPhoneLocal(+0.15f, +0.15f, +0.30f)
                val f3 = projectPhoneLocal(+0.15f, -0.15f, +0.30f)
                val f4 = projectPhoneLocal(-0.15f, -0.15f, +0.30f)

                val frustumColor = Color(0xAA00E5FF)
                if (f1 != null) drawLine(frustumColor, phonePos, f1, strokeWidth = 2f)
                if (f2 != null) drawLine(frustumColor, phonePos, f2, strokeWidth = 2f)
                if (f3 != null) drawLine(frustumColor, phonePos, f3, strokeWidth = 2f)
                if (f4 != null) drawLine(frustumColor, phonePos, f4, strokeWidth = 2f)

                if (f1 != null && f2 != null && f3 != null && f4 != null) {
                    drawLine(frustumColor, f1, f2, strokeWidth = 2f)
                    drawLine(frustumColor, f2, f3, strokeWidth = 2f)
                    drawLine(frustumColor, f3, f4, strokeWidth = 2f)
                    drawLine(frustumColor, f4, f1, strokeWidth = 2f)
                }
            }

            // Diagnostic LiDAR scan-plane ring. The ring starts in the LiDAR X-Z plane,
            // applies the configured extrinsic roll/pitch/yaw + translation, and finally
            // follows the current phone quaternion. This is display-only.
            if (showLidarPlane) {
                fun rotateExtrinsic(x: Float, y: Float, z: Float): FloatArray {
                    val rr = Math.toRadians(extrinsics.rollDeg.toDouble()).toFloat()
                    val pr = Math.toRadians(extrinsics.pitchDeg.toDouble()).toFloat()
                    val yr = Math.toRadians(extrinsics.yawDeg.toDouble()).toFloat()
                    val cr = cos(rr); val sr = sin(rr)
                    val cp = cos(pr); val sp = sin(pr)
                    val cy = cos(yr); val sy = sin(yr)
                    val x1 = x
                    val y1 = y * cr - z * sr
                    val z1 = y * sr + z * cr
                    val x2 = x1 * cp + z1 * sp
                    val y2 = y1
                    val z2 = -x1 * sp + z1 * cp
                    return floatArrayOf(
                        x2 * cy - y2 * sy,
                        x2 * sy + y2 * cy,
                        z2
                    )
                }
                fun phoneRotate(x: Float, y: Float, z: Float): FloatArray {
                    val qx = phoneQuaternion[0]; val qy = phoneQuaternion[1]
                    val qz = phoneQuaternion[2]; val qw = phoneQuaternion[3]
                    val tx = 2f * (qy * z - qz * y)
                    val ty = 2f * (qz * x - qx * z)
                    val tz = 2f * (qx * y - qy * x)
                    return floatArrayOf(
                        x + qw * tx + (qy * tz - qz * ty),
                        y + qw * ty + (qz * tx - qx * tz),
                        z + qw * tz + (qx * ty - qy * tx)
                    )
                }
                var previous: Offset? = null
                val radiusM = 0.34f
                for (deg in 0..360 step 10) {
                    val a = Math.toRadians(deg.toDouble())
                    val ex = rotateExtrinsic((cos(a) * radiusM).toFloat(), 0f, (sin(a) * radiusM).toFloat())
                    val translated = floatArrayOf(
                        ex[0] + extrinsics.xOffset,
                        ex[1] + extrinsics.yOffset,
                        ex[2] + extrinsics.zOffset
                    )
                    val wr = phoneRotate(translated[0], translated[1], translated[2])
                    val p = project(phonePosition[0] + wr[0], phonePosition[1] + wr[1], phonePosition[2] + wr[2])
                    if (previous != null && p != null) drawLine(Color(0xAAFF9800), previous!!, p, strokeWidth = 2f)
                    previous = p
                }
            }

            // 4. Draw 3D Point Cloud Points (Optimized Batch Rendering)
            val pointSizePx = (pointSizeDp * density).coerceAtLeast(1.0f)
            val solidColor = when (colorScheme) {
                PointColorScheme.NEON_GREEN -> Color(0xFF00FF66)
                PointColorScheme.CYAN_GLOW -> Color(0xFF00E5FF)
                PointColorScheme.CYBER_MAGENTA -> Color(0xFFFF007F)
                PointColorScheme.AMBER_GOLD -> Color(0xFFFFB300)
                PointColorScheme.PURE_WHITE -> Color(0xFFFFFFFF)
                else -> null
            }

            val totalPoints = points.size
            val maxPointsRender = 20_000 // bounded accumulated-map render budget
            val step = if (totalPoints > maxPointsRender) totalPoints / maxPointsRender else 1

            val pointOffsets = java.util.ArrayList<Offset>(Math.min(totalPoints, maxPointsRender))
            val pointColors = if (solidColor == null) java.util.ArrayList<Color>(Math.min(totalPoints, maxPointsRender)) else null

            for (i in 0 until totalPoints step step) {
                val pt = points[i]
                
                // Inline 3D Projection to avoid function call overhead
                val dx = pt.x - camX
                val dy = pt.y - camY
                val dz = pt.z - camZ

                val rx = dx * cosYaw - dz * sinYaw
                val rz = dx * sinYaw + dz * cosYaw

                val ry = dy * cosPitch - rz * sinPitch
                val depth = -(dy * sinPitch + rz * cosPitch)

                if (depth <= 0.1f) continue // Near plane clipping

                val scale = fovPx / depth
                val screenX = canvasWidth / 2f + rx * scale
                val screenY = canvasHeight / 2f - ry * scale

                pointOffsets.add(Offset(screenX, screenY))

                if (solidColor == null && pointColors != null) {
                    val color = when (colorScheme) {
                        PointColorScheme.ELEVATION_MAP -> {
                            val h = pt.heightColorRatio
                            Color(
                                red = h.coerceIn(0f, 1f),
                                green = (1f - Math.abs(h - 0.5f) * 2f).coerceIn(0.2f, 1f),
                                blue = (1f - h).coerceIn(0f, 1f)
                            )
                        }
                        PointColorScheme.INTENSITY_MAP -> {
                            val g = pt.intensity.coerceIn(0.2f, 1.0f)
                            Color(red = 0.1f * g, green = g, blue = 0.4f * g)
                        }
                        PointColorScheme.SURFACE_CLASSIFICATION -> when (pt.surfaceClass) {
                            com.example.model.SurfaceClass.FLOOR -> Color(0xFF00FF66)
                            com.example.model.SurfaceClass.WALL -> Color(0xFF00E5FF)
                            com.example.model.SurfaceClass.CEILING -> Color(0xFFFF00AA)
                            com.example.model.SurfaceClass.HORIZONTAL_SURFACE -> Color(0xFFFFB300)
                            com.example.model.SurfaceClass.UNKNOWN -> Color(0xFF8A9490)
                        }
                        else -> Color(0xFF00FF66)
                    }
                    pointColors.add(color)
                }
            }

            // Fast batch points rendering for solid colors
            if (solidColor != null && pointOffsets.isNotEmpty()) {
                drawPoints(
                    points = pointOffsets,
                    pointMode = PointMode.Points,
                    color = solidColor,
                    strokeWidth = pointSizePx
                )
            } else if (pointColors != null && pointOffsets.isNotEmpty()) {
                // Fallback for multi-color elevation/intensity map rendering
                val radiusPx = (pointSizePx * 0.5f).coerceAtLeast(1.0f)
                for (idx in pointOffsets.indices) {
                    drawCircle(
                        color = pointColors[idx],
                        radius = radiusPx,
                        center = pointOffsets[idx]
                    )
                }
            }

            // 5. Draw the newest fused revolution as a dedicated low-latency overlay.
            // This layer is intentionally small (~300 pts on the Delta-2G) and updates
            // immediately, while the accumulated map is throttled in SlamViewModel.
            if (showLiveScan && livePoints.isNotEmpty()) {
                val maxLivePoints = 2_000
                val liveStep = if (livePoints.size > maxLivePoints) {
                    (livePoints.size / maxLivePoints).coerceAtLeast(1)
                } else 1
                val liveOffsets = java.util.ArrayList<Offset>(Math.min(livePoints.size, maxLivePoints))
                for (i in livePoints.indices step liveStep) {
                    val pt = livePoints[i]
                    val projected = project(pt.x, pt.y, pt.z)
                    if (projected != null) liveOffsets.add(projected)
                }
                if (liveOffsets.isNotEmpty()) {
                    drawPoints(
                        points = liveOffsets,
                        pointMode = PointMode.Points,
                        color = Color(0xFFFFB300),
                        strokeWidth = (pointSizePx * 1.8f).coerceAtLeast(2.0f)
                    )
                }
            }
        }
    }
}

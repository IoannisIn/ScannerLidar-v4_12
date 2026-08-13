package com.example.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.model.ExtrinsicOffsets
import com.example.model.LidarFrame360
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Advanced manual calibration for the LiDAR scan-plane angular transform.
 *
 * It intentionally edits only:
 *  - ExtrinsicOffsets.angleOffsetDeg
 *  - ExtrinsicOffsets.invertAngle
 *
 * The physical scan-plane mounting (roll/pitch/yaw + preset) stays independent.
 * This means the user can first select the correct physical mounting preset and
 * then visually orient/mirror the raw 360° scan without mixing the two concepts.
 */
@Composable
fun ManualLidarCalibrationDialog(
    frame: LidarFrame360?,
    capturePending: Boolean,
    isScanning: Boolean,
    currentExtrinsics: ExtrinsicOffsets,
    onCaptureNextRevolution: () -> Unit,
    onApply: (ExtrinsicOffsets) -> Unit,
    onDismiss: () -> Unit
) {
    var rotationDeg by remember(currentExtrinsics) {
        mutableFloatStateOf(normalizeSignedDegrees(currentExtrinsics.angleOffsetDeg))
    }
    var mirrored by remember(currentExtrinsics) {
        mutableStateOf(currentExtrinsics.invertAngle)
    }
    var selectedDirectionDeg by remember { mutableStateOf<Float?>(null) }

    val previewScaleMeters = remember(frame) {
        frame?.rawPoints
            ?.asSequence()
            ?.map { it.distanceMeters }
            ?.filter { it.isFinite() && it > 0.05f && it < 20.0f }
            ?.sorted()
            ?.toList()
            ?.let { values ->
                if (values.isEmpty()) 5.0f
                else values[((values.size - 1) * 0.92f).toInt()]
                    .coerceIn(0.75f, 12.0f)
            } ?: 5.0f
    }

    fun setRotation(newDeg: Float) {
        rotationDeg = normalizeSignedDegrees(newDeg)
        selectedDirectionDeg = null
    }

    fun alignSelectedTo(targetDisplayDeg: Float) {
        val selected = selectedDirectionDeg ?: return
        setRotation(rotationDeg + shortestAngleDelta(selected, targetDisplayDeg))
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(8.dp),
            color = Color(0xFF07110C),
            shape = RoundedCornerShape(18.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "VISUAL LIDAR CALIBRATION",
                            color = Color(0xFF00FF66),
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp,
                            fontFamily = FontFamily.Monospace
                        )
                        Text(
                            text = "Capture one 360° revolution, then rotate / mirror it visually.",
                            color = Color.LightGray,
                            fontSize = 10.sp
                        )
                        Text(
                            text = "Physical mount: ${currentExtrinsics.mountPreset.label}",
                            color = Color(0xFFFFB300),
                            fontSize = 9.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    TextButton(onClick = onDismiss) {
                        Text("CLOSE", color = Color.White)
                    }
                }

                Spacer(Modifier.height(10.dp))

                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF102018)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "1. CAPTURE A COMPLETE REVOLUTION",
                            color = Color(0xFF00E5FF),
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = if (!isScanning) {
                                "Start scanning first. The wizard captures the next complete 360° frame already produced by the Android receiver."
                            } else if (capturePending) {
                                "Waiting for the next complete 360° revolution…"
                            } else if (frame != null) {
                                "Captured frame ${frame.frameId}: ${frame.rawPoints.size} raw points."
                            } else {
                                "Ready. Keep the scanner still for one revolution and tap CAPTURE."
                            },
                            color = if (frame != null) Color(0xFF00FF66) else Color.LightGray,
                            fontSize = 10.sp
                        )
                        Spacer(Modifier.height(8.dp))
                        Button(
                            onClick = onCaptureNextRevolution,
                            enabled = isScanning && !capturePending,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E5FF))
                        ) {
                            Text(
                                if (capturePending) "CAPTURING…" else "CAPTURE NEXT 360°",
                                color = Color.Black,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))

                Text(
                    text = "2. VISUAL PREVIEW",
                    color = Color(0xFF00E5FF),
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
                Text(
                    text = "Gray = raw scan • Green = corrected scan • Tap any direction to create a reference ray.",
                    color = Color.Gray,
                    fontSize = 9.sp
                )
                Spacer(Modifier.height(6.dp))

                Card(
                    colors = CardDefaults.cardColors(containerColor = Color.Black),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1f)
                            .background(Color.Black)
                    ) {
                        Canvas(
                            modifier = Modifier
                                .fillMaxSize()
                                .pointerInput(frame, rotationDeg, mirrored) {
                                    detectTapGestures { tap ->
                                        val c = Offset(size.width / 2f, size.height / 2f)
                                        val dx = tap.x - c.x
                                        val dy = tap.y - c.y
                                        if (dx * dx + dy * dy > 64f) {
                                            selectedDirectionDeg = normalize360(
                                                Math.toDegrees(
                                                    atan2(dx.toDouble(), (-dy).toDouble())
                                                ).toFloat()
                                            )
                                        }
                                    }
                                }
                        ) {
                            val c = center
                            val radius = min(size.width, size.height) * 0.43f

                            // Range grid.
                            for (i in 1..4) {
                                drawCircle(
                                    color = Color(0x2233FF88),
                                    radius = radius * i / 4f,
                                    center = c,
                                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1f)
                                )
                            }
                            drawLine(Color(0x3344FFAA), Offset(c.x, c.y - radius), Offset(c.x, c.y + radius), 1f)
                            drawLine(Color(0x3344FFAA), Offset(c.x - radius, c.y), Offset(c.x + radius, c.y), 1f)

                            fun polarToCanvas(angleDeg: Float, distanceM: Float): Offset {
                                val a = Math.toRadians(angleDeg.toDouble())
                                val rr = (distanceM / previewScaleMeters).coerceIn(0f, 1f) * radius
                                return Offset(
                                    x = c.x + sin(a).toFloat() * rr,
                                    y = c.y - cos(a).toFloat() * rr
                                )
                            }

                            frame?.rawPoints?.forEach { pt ->
                                if (!pt.distanceMeters.isFinite() || pt.distanceMeters <= 0.05f) return@forEach
                                if (pt.distanceMeters > previewScaleMeters * 1.15f) return@forEach

                                // Raw ghost.
                                drawCircle(
                                    color = Color(0x557A8A80),
                                    radius = 1.6f,
                                    center = polarToCanvas(normalize360(pt.angleDeg), pt.distanceMeters)
                                )

                                // Corrected scan using the exact same handedness + offset model
                                // used by SensorFusionEngine.
                                val signed = if (mirrored) -pt.angleDeg else pt.angleDeg
                                val corrected = normalize360(signed + rotationDeg)
                                drawCircle(
                                    color = Color(0xDD00FF66),
                                    radius = 2.3f,
                                    center = polarToCanvas(corrected, pt.distanceMeters)
                                )
                            }

                            selectedDirectionDeg?.let { selected ->
                                val a = Math.toRadians(selected.toDouble())
                                val end = Offset(
                                    c.x + sin(a).toFloat() * radius,
                                    c.y - cos(a).toFloat() * radius
                                )
                                drawLine(
                                    color = Color(0xFFFFB300),
                                    start = c,
                                    end = end,
                                    strokeWidth = 4f
                                )
                                drawCircle(Color(0xFFFFB300), 6f, end)
                            }

                            drawCircle(Color(0xFFFFFFFF), 5f, c)
                        }

                        Text(
                            "FRONT / CEILING",
                            color = Color(0xFFFFB300),
                            fontSize = 9.sp,
                            modifier = Modifier.align(Alignment.TopCenter).padding(top = 6.dp)
                        )
                        Text(
                            "BACK / FLOOR",
                            color = Color(0xFFFFB300),
                            fontSize = 9.sp,
                            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp)
                        )
                        Text(
                            "LEFT",
                            color = Color(0xFFFFB300),
                            fontSize = 9.sp,
                            modifier = Modifier.align(Alignment.CenterStart).padding(start = 6.dp)
                        )
                        Text(
                            "RIGHT",
                            color = Color(0xFFFFB300),
                            fontSize = 9.sp,
                            modifier = Modifier.align(Alignment.CenterEnd).padding(end = 6.dp)
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))
                Text(
                    text = String.format(
                        Locale.US,
                        "Preview range: %.1f m   |   Rotation: %.1f°   |   Mirror: %s",
                        previewScaleMeters,
                        rotationDeg,
                        if (mirrored) "ON" else "OFF"
                    ),
                    color = Color.LightGray,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace
                )

                Spacer(Modifier.height(14.dp))
                Text(
                    text = "3. MIRROR / ROTATE",
                    color = Color(0xFF00E5FF),
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Mirror scan direction", color = Color.White, fontSize = 11.sp)
                        Text("Equivalent to reversing the LiDAR angular handedness.", color = Color.Gray, fontSize = 9.sp)
                    }
                    Switch(
                        checked = mirrored,
                        onCheckedChange = {
                            mirrored = it
                            selectedDirectionDeg = null
                        }
                    )
                }

                Slider(
                    value = rotationDeg,
                    onValueChange = {
                        rotationDeg = it
                        selectedDirectionDeg = null
                    },
                    valueRange = -180f..180f,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CalibrationSmallButton("-90°", Modifier.weight(1f)) { setRotation(rotationDeg - 90f) }
                    CalibrationSmallButton("-5°", Modifier.weight(1f)) { setRotation(rotationDeg - 5f) }
                    CalibrationSmallButton("+5°", Modifier.weight(1f)) { setRotation(rotationDeg + 5f) }
                    CalibrationSmallButton("+90°", Modifier.weight(1f)) { setRotation(rotationDeg + 90f) }
                }

                Spacer(Modifier.height(12.dp))

                Text(
                    text = "4. OPTIONAL SEMANTIC ALIGNMENT",
                    color = Color(0xFF00E5FF),
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
                Text(
                    text = "Tap the preview in a known physical direction, then choose what that direction is. The wizard rotates the scan automatically.",
                    color = Color.Gray,
                    fontSize = 9.sp
                )

                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CalibrationSmallButton("THIS IS FRONT", Modifier.weight(1f), selectedDirectionDeg != null) {
                        alignSelectedTo(0f)
                    }
                    CalibrationSmallButton("THIS IS FLOOR", Modifier.weight(1f), selectedDirectionDeg != null) {
                        alignSelectedTo(180f)
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CalibrationSmallButton("THIS IS LEFT", Modifier.weight(1f), selectedDirectionDeg != null) {
                        alignSelectedTo(270f)
                    }
                    CalibrationSmallButton("THIS IS RIGHT", Modifier.weight(1f), selectedDirectionDeg != null) {
                        alignSelectedTo(90f)
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CalibrationSmallButton("THIS IS CEILING", Modifier.weight(1f), selectedDirectionDeg != null) {
                        alignSelectedTo(0f)
                    }
                    CalibrationSmallButton("THIS IS BACK", Modifier.weight(1f), selectedDirectionDeg != null) {
                        alignSelectedTo(180f)
                    }
                }

                Spacer(Modifier.height(12.dp))
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF1C1807)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Important: FLOOR/FRONT here calibrate direction inside the 2D LiDAR scan plane. The physical Horizontal / Vertical mounting preset and Roll/Pitch/Yaw remain separate. Applying a new calibration clears the current map so old and new coordinate systems are never mixed.",
                        color = Color(0xFFFFCC66),
                        fontSize = 9.sp,
                        modifier = Modifier.padding(10.dp)
                    )
                }

                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TextButton(
                        onClick = {
                            rotationDeg = 0f
                            mirrored = false
                            selectedDirectionDeg = null
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("RAW RESET", color = Color.LightGray)
                    }
                    TextButton(
                        onClick = {
                            rotationDeg = normalizeSignedDegrees(currentExtrinsics.angleOffsetDeg)
                            mirrored = currentExtrinsics.invertAngle
                            selectedDirectionDeg = null
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("CURRENT", color = Color(0xFF00E5FF))
                    }
                }

                Button(
                    onClick = {
                        onApply(
                            currentExtrinsics.copy(
                                angleOffsetDeg = normalizeSignedDegrees(rotationDeg),
                                invertAngle = mirrored
                            )
                        )
                    },
                    enabled = frame != null,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00FF66)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                ) {
                    Text(
                        "APPLY VISUAL CALIBRATION",
                        color = Color.Black,
                        fontWeight = FontWeight.Bold
                    )
                }

                Spacer(Modifier.height(14.dp))
            }
        }
    }
}

@Composable
private fun CalibrationSmallButton(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.buttonColors(
            containerColor = Color(0xFF173224),
            contentColor = Color.White
        ),
        modifier = modifier
    ) {
        Text(
            text = text,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}

private fun normalize360(deg: Float): Float {
    var x = deg % 360f
    if (x < 0f) x += 360f
    return x
}

private fun normalizeSignedDegrees(deg: Float): Float {
    var x = normalize360(deg)
    if (x > 180f) x -= 360f
    return x
}

/**
 * Returns the signed rotation that should be ADDED to current orientation to
 * move [fromDeg] to [toDeg].
 */
private fun shortestAngleDelta(fromDeg: Float, toDeg: Float): Float {
    return normalizeSignedDegrees(toDeg - fromDeg)
}

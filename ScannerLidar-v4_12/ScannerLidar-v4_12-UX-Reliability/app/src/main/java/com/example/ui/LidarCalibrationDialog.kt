package com.example.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.weight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import com.example.localization.GuidedCalibrationMath
import com.example.model.ExtrinsicOffsets
import com.example.model.LidarFrame360
import com.example.model.LidarMountPreset
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.roundToInt

enum class GuidedCalibrationStage {
    INTRO,
    WAIT_FLOOR,
    FLOOR_RESULT,
    LEFT_INSTRUCTIONS,
    WAIT_LEFT,
    COMPLETE
}

/**
 * v4.9 guided calibration for the real scanner hardware:
 *  - Delta-2G is mounted on the phone back.
 *  - Scan plane is vertical and parallel to the phone back/screen.
 *  - Step 1 aligns DOWN/FLOOR using LiDAR line geometry + Android gravity.
 *  - Step 2 resolves LEFT/RIGHT handedness by detecting a deliberately inserted
 *    close object on the user's left side.
 *
 * No angles or mirror terminology are required in the normal flow.
 */
@Composable
fun LidarCalibrationDialog(
    frame: LidarFrame360?,
    capturePending: Boolean,
    isScanning: Boolean,
    currentExtrinsics: ExtrinsicOffsets,
    gravityDevice: FloatArray?,
    expectedFloorDistanceMeters: Float,
    onCaptureNextRevolution: () -> Unit,
    onApply: (ExtrinsicOffsets) -> Unit,
    onOpenManual: () -> Unit,
    onDismiss: () -> Unit
) {
    val recommended = remember(currentExtrinsics) {
        currentExtrinsics.copy(
            rollDeg = LidarMountPreset.VERTICAL_PARALLEL_PHONE.rollDeg,
            pitchDeg = LidarMountPreset.VERTICAL_PARALLEL_PHONE.pitchDeg,
            yawDeg = LidarMountPreset.VERTICAL_PARALLEL_PHONE.yawDeg,
            mountPreset = LidarMountPreset.VERTICAL_PARALLEL_PHONE
        )
    }

    var stage by remember { mutableStateOf(GuidedCalibrationStage.INTRO) }
    var floorFrame by remember { mutableStateOf<LidarFrame360?>(null) }
    var floorDetection by remember { mutableStateOf<GuidedCalibrationMath.FloorDetection?>(null) }
    var handDetection by remember { mutableStateOf<GuidedCalibrationMath.HandDetection?>(null) }
    var solution by remember { mutableStateOf<GuidedCalibrationMath.CalibrationSolution?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var lastHandledFrameId by remember { mutableStateOf<Int?>(null) }
    var tappedFloorRawDeg by remember { mutableStateOf<Float?>(null) }

    LaunchedEffect(frame?.frameId, stage) {
        val f = frame ?: return@LaunchedEffect
        if (lastHandledFrameId == f.frameId) return@LaunchedEffect

        when (stage) {
            GuidedCalibrationStage.WAIT_FLOOR -> {
                lastHandledFrameId = f.frameId
                floorFrame = f
                val detected = GuidedCalibrationMath.detectFloor(
                    f,
                    expectedFloorDistanceMeters = expectedFloorDistanceMeters
                )
                floorDetection = detected
                if (detected != null) {
                    solution = GuidedCalibrationMath.solveFloorOnly(
                        floorRawDirectionDeg = detected.rawDirectionDeg,
                        gravityDevice = gravityDevice,
                        rollDeg = recommended.rollDeg,
                        pitchDeg = recommended.pitchDeg,
                        yawDeg = recommended.yawDeg,
                        mirrored = false,
                        confidence = detected.confidence
                    )
                    message = null
                } else {
                    solution = null
                    message = "Floor line was not detected confidently. Keep the phone upright and make sure the floor is visible to the LiDAR, then retry."
                }
                stage = GuidedCalibrationStage.FLOOR_RESULT
            }

            GuidedCalibrationStage.WAIT_LEFT -> {
                lastHandledFrameId = f.frameId
                val baseline = floorFrame
                val floorRaw = tappedFloorRawDeg ?: floorDetection?.rawDirectionDeg
                if (baseline != null && floorRaw != null) {
                    val hand = GuidedCalibrationMath.detectInsertedLeftObject(baseline, f)
                    handDetection = hand
                    if (hand != null) {
                        solution = GuidedCalibrationMath.solveWithLeftObject(
                            floorRawDirectionDeg = floorRaw,
                            handRawDirectionDeg = hand.rawDirectionDeg,
                            gravityDevice = gravityDevice,
                            rollDeg = recommended.rollDeg,
                            pitchDeg = recommended.pitchDeg,
                            yawDeg = recommended.yawDeg,
                            floorConfidence = floorDetection?.confidence ?: 0.55f,
                            handConfidence = hand.confidence
                        )
                        message = null
                        stage = GuidedCalibrationStage.COMPLETE
                    } else {
                        message = "Left-side object was not detected. Put your hand or another object 30–100 cm from the LEFT side of the scanner and capture again."
                        stage = GuidedCalibrationStage.LEFT_INSTRUCTIONS
                    }
                } else {
                    message = "Floor calibration is missing. Return to Step 1."
                    stage = GuidedCalibrationStage.FLOOR_RESULT
                }
            }

            else -> Unit
        }
    }

    fun captureFloor() {
        message = null
        tappedFloorRawDeg = null
        floorDetection = null
        handDetection = null
        solution = null
        stage = GuidedCalibrationStage.WAIT_FLOOR
        onCaptureNextRevolution()
    }

    fun captureLeft() {
        message = null
        stage = GuidedCalibrationStage.WAIT_LEFT
        onCaptureNextRevolution()
    }

    fun applyTappedFloor(rawDeg: Float) {
        tappedFloorRawDeg = rawDeg
        val oldConfidence = floorDetection?.confidence ?: 0.55f
        solution = GuidedCalibrationMath.solveFloorOnly(
            floorRawDirectionDeg = rawDeg,
            gravityDevice = gravityDevice,
            rollDeg = recommended.rollDeg,
            pitchDeg = recommended.pitchDeg,
            yawDeg = recommended.yawDeg,
            mirrored = false,
            confidence = oldConfidence
        )
        message = "Floor direction set manually. If the green scan now has the floor at the bottom, continue to LEFT/RIGHT calibration."
    }

    fun applySolution(sol: GuidedCalibrationMath.CalibrationSolution) {
        onApply(
            recommended.copy(
                angleOffsetDeg = sol.angleOffsetDeg,
                invertAngle = sol.mirrored
            )
        )
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize().padding(8.dp),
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
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "GUIDED SCANNER CALIBRATION",
                            color = Color(0xFF00FF66),
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp,
                            fontFamily = FontFamily.Monospace
                        )
                        Text(
                            "Back-mounted vertical Delta-2G · no angle setup required",
                            color = Color.LightGray,
                            fontSize = 10.sp
                        )
                    }
                    TextButton(onClick = onDismiss) { Text("CLOSE", color = Color.White) }
                }

                Spacer(Modifier.height(10.dp))
                CalibrationProgress(stage)
                Spacer(Modifier.height(12.dp))

                when (stage) {
                    GuidedCalibrationStage.INTRO -> IntroStep(
                        isScanning = isScanning,
                        gravityAvailable = gravityDevice != null,
                        expectedFloorDistanceMeters = expectedFloorDistanceMeters,
                        onStart = ::captureFloor,
                        onManual = onOpenManual
                    )

                    GuidedCalibrationStage.WAIT_FLOOR -> WaitingCard(
                        title = "STEP 1 · DETECTING FLOOR",
                        body = if (capturePending) {
                            "Keep the phone upright and still. Capturing the next complete 360° LiDAR slice…"
                        } else {
                            "Waiting for LiDAR data…"
                        }
                    )

                    GuidedCalibrationStage.FLOOR_RESULT -> FloorResultStep(
                        frame = floorFrame,
                        detection = floorDetection,
                        solution = solution,
                        message = message,
                        onTapFloor = ::applyTappedFloor,
                        onRetry = ::captureFloor,
                        onContinue = { stage = GuidedCalibrationStage.LEFT_INSTRUCTIONS },
                        onManual = onOpenManual
                    )

                    GuidedCalibrationStage.LEFT_INSTRUCTIONS -> LeftInstructionStep(
                        message = message,
                        onCapture = ::captureLeft,
                        onBack = { stage = GuidedCalibrationStage.FLOOR_RESULT }
                    )

                    GuidedCalibrationStage.WAIT_LEFT -> WaitingCard(
                        title = "STEP 2 · DETECTING LEFT SIDE",
                        body = if (capturePending) {
                            "Keep your hand/object on the LEFT side and hold still. Capturing one 360° slice…"
                        } else {
                            "Waiting for LiDAR data…"
                        }
                    )

                    GuidedCalibrationStage.COMPLETE -> CompleteStep(
                        floorFrame = floorFrame,
                        solution = solution,
                        floorConfidence = floorDetection?.confidence ?: 0f,
                        handConfidence = handDetection?.confidence ?: 0f,
                        onSwapSides = {
                            val sol = solution
                            val floorRaw = tappedFloorRawDeg ?: floorDetection?.rawDirectionDeg
                            if (sol != null && floorRaw != null) {
                                val flipped = GuidedCalibrationMath.solveFloorOnly(
                                    floorRawDirectionDeg = floorRaw,
                                    gravityDevice = gravityDevice,
                                    rollDeg = recommended.rollDeg,
                                    pitchDeg = recommended.pitchDeg,
                                    yawDeg = recommended.yawDeg,
                                    mirrored = !sol.mirrored,
                                    confidence = sol.confidence
                                )
                                solution = flipped.copy(
                                    handRawDirectionDeg = sol.handRawDirectionDeg,
                                    handCorrectedDirectionDeg = sol.handCorrectedDirectionDeg
                                )
                            }
                        },
                        onApply = { solution?.let(::applySolution) },
                        onRetryLeft = { stage = GuidedCalibrationStage.LEFT_INSTRUCTIONS },
                        onManual = onOpenManual
                    )
                }
            }
        }
    }
}

@Composable
private fun CalibrationProgress(stage: GuidedCalibrationStage) {
    val step = when (stage) {
        GuidedCalibrationStage.INTRO, GuidedCalibrationStage.WAIT_FLOOR, GuidedCalibrationStage.FLOOR_RESULT -> 1
        GuidedCalibrationStage.LEFT_INSTRUCTIONS, GuidedCalibrationStage.WAIT_LEFT -> 2
        GuidedCalibrationStage.COMPLETE -> 3
    }
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("FLOOR", "LEFT / RIGHT", "DONE").forEachIndexed { index, label ->
            val active = index + 1 <= step
            Surface(
                color = if (active) Color(0xFF143624) else Color(0xFF101A15),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    label,
                    color = if (active) Color(0xFF00FF66) else Color.Gray,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(vertical = 7.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
            }
        }
    }
}

@Composable
private fun IntroStep(
    isScanning: Boolean,
    gravityAvailable: Boolean,
    expectedFloorDistanceMeters: Float,
    onStart: () -> Unit,
    onManual: () -> Unit
) {
    GuidedCard("HOW TO HOLD THE SCANNER") {
        Text("1. Hold the phone normally upright.", color = Color.White, fontSize = 12.sp)
        Text("2. Keep the LiDAR vertical on the phone back.", color = Color.White, fontSize = 12.sp)
        Text("3. Make sure the LiDAR slice can see part of the floor.", color = Color.White, fontSize = 12.sp)
        Spacer(Modifier.height(8.dp))
        Text(
            if (gravityAvailable) "✓ Gravity sensor ready" else "Gravity not ready yet — keep phone upright; a safe fallback will be used.",
            color = if (gravityAvailable) Color(0xFF00FF66) else Color(0xFFFFB300),
            fontSize = 10.sp
        )
        if (expectedFloorDistanceMeters.isFinite() && expectedFloorDistanceMeters > 0f) {
            Text(
                String.format(Locale.US, "✓ ARCore floor estimate: %.2f m below scanner", expectedFloorDistanceMeters),
                color = Color(0xFF00E5FF),
                fontSize = 10.sp
            )
        }
    }
    Spacer(Modifier.height(12.dp))
    Button(
        onClick = onStart,
        enabled = isScanning,
        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00FF66)),
        modifier = Modifier.fillMaxWidth().height(48.dp)
    ) {
        Text(if (isScanning) "DETECT FLOOR" else "START SCAN FIRST", color = Color.Black, fontWeight = FontWeight.Bold)
    }
    Spacer(Modifier.height(8.dp))
    TextButton(onClick = onManual) {
        Text("Advanced manual calibration ›", color = Color.Gray, fontSize = 10.sp)
    }
}

@Composable
private fun FloorResultStep(
    frame: LidarFrame360?,
    detection: GuidedCalibrationMath.FloorDetection?,
    solution: GuidedCalibrationMath.CalibrationSolution?,
    message: String?,
    onTapFloor: (Float) -> Unit,
    onRetry: () -> Unit,
    onContinue: () -> Unit,
    onManual: () -> Unit
) {
    GuidedCard("STEP 1 · FLOOR ALIGNMENT") {
        if (detection != null) {
            val good = detection.confidence >= 0.42f
            Text(
                if (good) "✓ Floor candidate detected" else "Floor candidate found — please confirm visually",
                color = if (good) Color(0xFF00FF66) else Color(0xFFFFB300),
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp
            )
            Text(
                String.format(Locale.US, "Distance %.2f m · span %.2f m · confidence %.0f%%", detection.distanceMeters, detection.spanMeters, detection.confidence * 100f),
                color = Color.LightGray,
                fontSize = 9.sp
            )
        } else {
            Text("Floor was not detected automatically.", color = Color(0xFFFFB300), fontWeight = FontWeight.Bold)
        }
        Text("The GREEN scan should now have the floor at the bottom. If not, tap the GREY raw scan in the direction of the floor.", color = Color.LightGray, fontSize = 10.sp)
    }
    Spacer(Modifier.height(8.dp))
    CalibrationPreview(frame, solution, detection, allowFloorTap = true, onTapRawDirection = onTapFloor)
    message?.let {
        Spacer(Modifier.height(6.dp))
        Text(it, color = Color(0xFFFFB300), fontSize = 9.sp)
    }
    Spacer(Modifier.height(10.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        Button(onClick = onRetry, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF243129))) {
            Text("RETRY", color = Color.White)
        }
        Button(onClick = onContinue, enabled = solution != null, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E5FF))) {
            Text("FLOOR IS CORRECT", color = Color.Black, fontWeight = FontWeight.Bold)
        }
    }
    TextButton(onClick = onManual) {
        Text("Advanced manual calibration ›", color = Color.Gray, fontSize = 10.sp)
    }
}

@Composable
private fun LeftInstructionStep(message: String?, onCapture: () -> Unit, onBack: () -> Unit) {
    GuidedCard("STEP 2 · LEFT / RIGHT") {
        Text("Place your hand or another object on the LEFT side of the scanner, about 30–100 cm away.", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text("Do not move the phone. The app compares this scan with Step 1 and determines scan direction automatically.", color = Color.LightGray, fontSize = 10.sp)
        message?.let { Text(it, color = Color(0xFFFFB300), fontSize = 9.sp, modifier = Modifier.padding(top = 6.dp)) }
    }
    Spacer(Modifier.height(12.dp))
    Button(onClick = onCapture, modifier = Modifier.fillMaxWidth().height(48.dp), colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E5FF))) {
        Text("OBJECT IS ON MY LEFT · CAPTURE", color = Color.Black, fontWeight = FontWeight.Bold)
    }
    TextButton(onClick = onBack) { Text("‹ Back to floor", color = Color.Gray) }
}

@Composable
private fun CompleteStep(
    floorFrame: LidarFrame360?,
    solution: GuidedCalibrationMath.CalibrationSolution?,
    floorConfidence: Float,
    handConfidence: Float,
    onSwapSides: () -> Unit,
    onApply: () -> Unit,
    onRetryLeft: () -> Unit,
    onManual: () -> Unit
) {
    val sol = solution
    GuidedCard("CALIBRATION COMPLETE") {
        Text("✓ Floor / down aligned", color = Color(0xFF00FF66), fontWeight = FontWeight.Bold)
        Text("✓ Left / right direction resolved", color = Color(0xFF00FF66), fontWeight = FontWeight.Bold)
        Text("✓ Back-mounted vertical geometry applied", color = Color(0xFF00FF66), fontWeight = FontWeight.Bold)
        if (sol != null) {
            Text(
                String.format(Locale.US, "Overall confidence %.0f%% · floor %.0f%% · side %.0f%%", sol.confidence * 100f, floorConfidence * 100f, handConfidence * 100f),
                color = Color.LightGray,
                fontSize = 9.sp
            )
        }
    }
    Spacer(Modifier.height(8.dp))
    CalibrationPreview(floorFrame, sol, null, allowFloorTap = false, onTapRawDirection = {})
    Spacer(Modifier.height(8.dp))
    Text("Does the green slice match the real scanner? Floor must be DOWN and left/right must not be reversed.", color = Color.LightGray, fontSize = 10.sp)
    Spacer(Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        Button(onClick = onSwapSides, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF243129))) {
            Text("SWAP LEFT / RIGHT", color = Color.White, fontSize = 10.sp)
        }
        Button(onClick = onApply, enabled = sol != null, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00FF66))) {
            Text("SAVE & USE", color = Color.Black, fontWeight = FontWeight.Bold)
        }
    }
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = onRetryLeft) { Text("Retry side detection", color = Color.Gray, fontSize = 9.sp) }
        TextButton(onClick = onManual) { Text("Advanced manual ›", color = Color.Gray, fontSize = 9.sp) }
    }
}

@Composable
private fun WaitingCard(title: String, body: String) {
    GuidedCard(title) {
        Text(body, color = Color.White, fontSize = 11.sp)
        Spacer(Modifier.height(8.dp))
        Text("Keep the scanner still…", color = Color(0xFF00E5FF), fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
    }
}

@Composable
private fun GuidedCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF102018)), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(title, color = Color(0xFF00E5FF), fontWeight = FontWeight.Bold, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
            Spacer(Modifier.height(7.dp))
            content()
        }
    }
}

@Composable
private fun CalibrationPreview(
    frame: LidarFrame360?,
    solution: GuidedCalibrationMath.CalibrationSolution?,
    floorDetection: GuidedCalibrationMath.FloorDetection?,
    allowFloorTap: Boolean,
    onTapRawDirection: (Float) -> Unit
) {
    val scale = remember(frame) {
        frame?.rawPoints?.map { it.distanceMeters }
            ?.filter { it.isFinite() && it in 0.05f..12f }
            ?.sorted()
            ?.let { if (it.isEmpty()) 5f else it[((it.size - 1) * 0.92f).toInt()].coerceIn(0.8f, 8f) }
            ?: 5f
    }
    val inlierBins = remember(floorDetection) {
        floorDetection?.inlierRawAnglesDeg?.map { GuidedCalibrationMath.normalize360(it).roundToInt() }?.toSet() ?: emptySet()
    }

    Card(colors = CardDefaults.cardColors(containerColor = Color.Black), modifier = Modifier.fillMaxWidth()) {
        Box(modifier = Modifier.fillMaxWidth().aspectRatio(1f).background(Color.Black)) {
            Canvas(
                modifier = Modifier.fillMaxSize().pointerInput(frame, allowFloorTap) {
                    if (allowFloorTap) {
                        detectTapGestures { tap ->
                            val c = Offset(size.width / 2f, size.height / 2f)
                            val dx = tap.x - c.x
                            val dy = tap.y - c.y
                            if (dx * dx + dy * dy > 64f) {
                                val raw = GuidedCalibrationMath.normalize360(
                                    Math.toDegrees(atan2((-dy).toDouble(), dx.toDouble())).toFloat()
                                )
                                onTapRawDirection(raw)
                            }
                        }
                    }
                }
            ) {
                val c = center
                val radius = min(size.width, size.height) * 0.43f
                for (i in 1..4) drawCircle(Color(0x2233FF88), radius * i / 4f, c, style = androidx.compose.ui.graphics.drawscope.Stroke(1f))
                drawLine(Color(0x3344FFAA), Offset(c.x, c.y - radius), Offset(c.x, c.y + radius), 1f)
                drawLine(Color(0x3344FFAA), Offset(c.x - radius, c.y), Offset(c.x + radius, c.y), 1f)

                fun point(angleDeg: Float, distance: Float): Offset {
                    val a = Math.toRadians(angleDeg.toDouble())
                    val rr = (distance / scale).coerceIn(0f, 1f) * radius
                    return Offset(c.x + cos(a).toFloat() * rr, c.y - sin(a).toFloat() * rr)
                }

                frame?.rawPoints?.forEach { p ->
                    if (!p.distanceMeters.isFinite() || p.distanceMeters <= 0.05f || p.distanceMeters > scale * 1.15f) return@forEach
                    val raw = GuidedCalibrationMath.normalize360(p.angleDeg)
                    val floorHit = inlierBins.contains(raw.roundToInt())
                    drawCircle(if (floorHit) Color(0xCCFFB300) else Color(0x557A8A80), if (floorHit) 2.6f else 1.5f, point(raw, p.distanceMeters))
                    solution?.let { sol ->
                        val signed = if (sol.mirrored) -p.angleDeg else p.angleDeg
                        val corrected = GuidedCalibrationMath.normalize360(signed + sol.angleOffsetDeg)
                        drawCircle(Color(0xDD00FF66), 2.2f, point(corrected, p.distanceMeters))
                    }
                }
                drawCircle(Color.White, 5f, c)
            }
            Text("UP", color = Color(0xFFFFB300), fontSize = 9.sp, modifier = Modifier.align(Alignment.TopCenter).padding(top = 6.dp))
            Text("FLOOR / DOWN", color = Color(0xFFFFB300), fontSize = 9.sp, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp))
            Text("LEFT", color = Color(0xFFFFB300), fontSize = 9.sp, modifier = Modifier.align(Alignment.CenterStart).padding(start = 6.dp))
            Text("RIGHT", color = Color(0xFFFFB300), fontSize = 9.sp, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 6.dp))
        }
    }
}

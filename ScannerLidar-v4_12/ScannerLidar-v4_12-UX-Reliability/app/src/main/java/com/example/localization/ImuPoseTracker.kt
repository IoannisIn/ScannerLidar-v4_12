package com.example.localization

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.sqrt

/**
 * Live Android-device orientation state.
 *
 * Orientation is intentionally sourced from TYPE_GAME_ROTATION_VECTOR when available:
 * it uses gyro-based fusion without magnetometer heading corrections, which makes it a
 * good relative orientation source around machinery/steel. HybridPoseEstimator aligns
 * this arbitrary IMU world frame to the ARCore world frame whenever ARCore is TRACKING.
 */
data class ImuState(
    val rateHz: Int = 0,
    val source: String = "UNAVAILABLE",
    val gyroRateHz: Int = 0,
    val linearAccelerationMps2: Float = 0f
)

class ImuPoseTracker(context: Context) : SensorEventListener {

    companion object {
        // 5,000 us = 200 Hz. This stays at Android's normal SensorEventListener limit and
        // therefore does not require HIGH_SAMPLING_RATE_SENSORS permission.
        private const val SENSOR_PERIOD_US = 5_000
        private const val RATE_WINDOW_NS = 1_000_000_000L
    }

    private val sensorManager =
        context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as SensorManager

    private val gameRotationSensor =
        sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
    private val fallbackRotationSensor =
        sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val orientationSensor: Sensor? = gameRotationSensor ?: fallbackRotationSensor

    private val gyroSensor =
        sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE_UNCALIBRATED)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val linearAccelerationSensor =
        sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
    private val gravitySensor =
        sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY)

    @Volatile
    private var latestGravityVector: FloatArray? = null

    @Volatile
    var onOrientation: ((Long, FloatArray) -> Unit)? = null

    val isOrientationAvailable: Boolean
        get() = orientationSensor != null

    private val _state = MutableStateFlow(
        ImuState(
            source = orientationSensor?.let(::sensorSourceLabel) ?: "UNAVAILABLE"
        )
    )
    val state: StateFlow<ImuState> = _state.asStateFlow()

    @Volatile
    private var running = false
    private var sensorThread: HandlerThread? = null
    private var sensorHandler: Handler? = null

    private var previousQuaternion: FloatArray? = null
    private var orientationCounter = 0
    private var gyroCounter = 0
    private var rateWindowStartNs = 0L
    private var lastLinearAcceleration = 0f

    @Synchronized
    fun start() {
        if (running || orientationSensor == null) return

        val thread = HandlerThread("Delta2G-IMU").also { it.start() }
        val handler = Handler(thread.looper)
        sensorThread = thread
        sensorHandler = handler

        orientationCounter = 0
        gyroCounter = 0
        rateWindowStartNs = System.nanoTime()
        running = true

        sensorManager.registerListener(
            this,
            orientationSensor,
            SENSOR_PERIOD_US,
            0,
            handler
        )
        gyroSensor?.let {
            sensorManager.registerListener(this, it, SENSOR_PERIOD_US, 0, handler)
        }
        linearAccelerationSensor?.let {
            sensorManager.registerListener(this, it, SENSOR_PERIOD_US, 0, handler)
        }
        gravitySensor?.let {
            sensorManager.registerListener(this, it, SENSOR_PERIOD_US, 0, handler)
        }
    }

    @Synchronized
    fun stop() {
        if (!running && sensorThread == null) return
        running = false
        sensorManager.unregisterListener(this)
        sensorHandler = null
        sensorThread?.quitSafely()
        sensorThread = null
        _state.value = _state.value.copy(rateHz = 0, gyroRateHz = 0)
    }

    @Synchronized
    fun reset() {
        previousQuaternion = null
        orientationCounter = 0
        gyroCounter = 0
        rateWindowStartNs = System.nanoTime()
        lastLinearAcceleration = 0f
        latestGravityVector = null
        _state.value = ImuState(
            source = orientationSensor?.let(::sensorSourceLabel) ?: "UNAVAILABLE"
        )
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!running) return

        when (event.sensor.type) {
            Sensor.TYPE_GAME_ROTATION_VECTOR,
            Sensor.TYPE_ROTATION_VECTOR -> handleRotationVector(event)

            Sensor.TYPE_GYROSCOPE_UNCALIBRATED,
            Sensor.TYPE_GYROSCOPE -> gyroCounter++

            Sensor.TYPE_LINEAR_ACCELERATION -> {
                val x = event.values.getOrElse(0) { 0f }
                val y = event.values.getOrElse(1) { 0f }
                val z = event.values.getOrElse(2) { 0f }
                lastLinearAcceleration = sqrt(x * x + y * y + z * z)
            }

            Sensor.TYPE_GRAVITY -> {
                latestGravityVector = floatArrayOf(
                    event.values.getOrElse(0) { 0f },
                    event.values.getOrElse(1) { 0f },
                    event.values.getOrElse(2) { 0f }
                )
            }
        }

        updateRatesIfNeeded()
    }


    /** Latest Android gravity vector in the native device sensor frame. */
    fun getLatestGravityVector(): FloatArray? = latestGravityVector?.clone()

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun handleRotationVector(event: SensorEvent) {
        // Android returns [w, x, y, z]. The rest of this app uses [x, y, z, w].
        val androidQ = FloatArray(4)
        SensorManager.getQuaternionFromVector(androidQ, event.values)
        var q = normalizeQuaternion(
            floatArrayOf(androidQ[1], androidQ[2], androidQ[3], androidQ[0])
        )

        // q and -q encode the same rotation. Keep the sign continuous so interpolation
        // and ARCore/IMU alignment do not see artificial 360-degree jumps.
        previousQuaternion?.let { previous ->
            if (dot(previous, q) < 0f) {
                q = floatArrayOf(-q[0], -q[1], -q[2], -q[3])
            }
        }
        previousQuaternion = q
        orientationCounter++
        onOrientation?.invoke(event.timestamp, q.clone())
    }

    private fun updateRatesIfNeeded() {
        val now = System.nanoTime()
        if (rateWindowStartNs == 0L) rateWindowStartNs = now
        val elapsed = now - rateWindowStartNs
        if (elapsed < RATE_WINDOW_NS) return

        val seconds = elapsed.toDouble() / 1_000_000_000.0
        _state.value = ImuState(
            rateHz = (orientationCounter / seconds).toInt(),
            source = orientationSensor?.let(::sensorSourceLabel) ?: "UNAVAILABLE",
            gyroRateHz = (gyroCounter / seconds).toInt(),
            linearAccelerationMps2 = lastLinearAcceleration
        )
        orientationCounter = 0
        gyroCounter = 0
        rateWindowStartNs = now
    }

    private fun sensorSourceLabel(sensor: Sensor): String = when (sensor.type) {
        Sensor.TYPE_GAME_ROTATION_VECTOR -> "GAME_ROTATION_VECTOR"
        Sensor.TYPE_ROTATION_VECTOR -> "ROTATION_VECTOR"
        else -> sensor.name
    }

    private fun normalizeQuaternion(q: FloatArray): FloatArray {
        val n = sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3])
        if (n < 1e-8f) return floatArrayOf(0f, 0f, 0f, 1f)
        return floatArrayOf(q[0] / n, q[1] / n, q[2] / n, q[3] / n)
    }

    private fun dot(a: FloatArray, b: FloatArray): Float =
        a[0] * b[0] + a[1] * b[1] + a[2] * b[2] + a[3] * b[3]
}

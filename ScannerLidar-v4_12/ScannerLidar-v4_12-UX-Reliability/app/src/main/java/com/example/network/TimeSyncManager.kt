package com.example.network

import android.os.SystemClock

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Synchronizes the ESP32-S3 monotonic microsecond timer with Android's
 * high-resolution monotonic clock (SystemClock.elapsedRealtimeNanos()).
 *
 * No UTC, RTC, SNTP or Internet NTP server is used.
 *
 * Mapping model:
 *     T_android = anchorAndroid + (T_esp - anchorEsp) * clockScale
 *
 * clockScale is normally extremely close to 1.0. Periodic re-sync estimates
 * slow oscillator drift without resetting or changing either hardware timer.
 */
class TimeSyncManager {

    data class SyncResult(
        val success: Boolean,
        val offsetNs: Long = 0L,
        val bestRttNs: Long = Long.MAX_VALUE,
        val validSamples: Int = 0,
        val driftPpm: Double = 0.0
    ) {
        val offsetMs: Double get() = offsetNs / 1_000_000.0
        val bestRttMs: Double
            get() = if (bestRttNs == Long.MAX_VALUE) Double.NaN else bestRttNs / 1_000_000.0
    }

    private data class SyncSample(
        val offsetNs: Long,
        val rttNs: Long,
        val espMidNs: Long,
        val androidAtEspMidNs: Long
    )

    private data class ClockModel(
        val anchorEspNs: Long,
        val anchorAndroidNs: Long,
        val scale: Double
    )

    companion object {
        const val DEFAULT_SYNC_PORT = 8889
        const val INITIAL_SAMPLE_COUNT = 10
        const val RESYNC_SAMPLE_COUNT = 5
        const val PERIODIC_RESYNC_MS = 15_000L

        private val MAGIC = byteArrayOf(
            'D'.code.toByte(), '2'.code.toByte(), 'T'.code.toByte(), 'S'.code.toByte()
        )

        // Version 2 = monotonic timer sync + drift tracking.
        private const val VERSION = 2
        private const val TYPE_SYNC_REQ = 1
        private const val TYPE_SYNC_RESP = 2
        private const val TYPE_SYNC_DONE = 3
        private const val TYPE_SYNC_DONE_ACK = 4

        private const val REQUEST_SIZE = 16
        private const val RESPONSE_SIZE = 32
        private const val DONE_SIZE = 16
        private const val ACK_SIZE = 16

        private const val SOCKET_TIMEOUT_MS = 180
        private const val MIN_VALID_SAMPLES = 3
        private const val MAX_ACCEPTED_RTT_NS = 50_000_000L // 50 ms local Wi-Fi AP
        private const val MIN_DRIFT_INTERVAL_NS = 5_000_000_000L
        private const val MAX_ABS_DRIFT_PPM = 300.0
        private const val DRIFT_FILTER_ALPHA = 0.20
    }

    private val handshakeMutex = Mutex()

    @Volatile
    private var model: ClockModel? = null

    @Volatile
    var lastHandshakeTimeMs: Long = 0L
        private set

    @Volatile
    var handshakeCount: Int = 0
        private set

    @Volatile
    var bestRttNs: Long = Long.MAX_VALUE
        private set

    @Volatile
    var lastValidSampleCount: Int = 0
        private set

    val isSynced: Boolean
        get() = model != null

    /**
     * Performs a two-way UDP monotonic-timer exchange.
     *
     * t1 = Android send, SystemClock.elapsedRealtimeNanos()
     * t2 = ESP32 receive, esp_timer_get_time()*1000
     * t3 = ESP32 send, esp_timer_get_time()*1000
     * t4 = Android receive, SystemClock.elapsedRealtimeNanos()
     *
     * offset = ((t1-t2) + (t4-t3)) / 2
     * RTT    = (t4-t1) - (t3-t2)
     */
    suspend fun performUdpHandshake(
        esp32IpAddress: String = "192.168.4.1",
        syncPort: Int = DEFAULT_SYNC_PORT,
        requestedSamples: Int = INITIAL_SAMPLE_COUNT
    ): SyncResult = handshakeMutex.withLock {
        withContext(Dispatchers.IO) {
            val previousModel = model
            val sampleCount = requestedSamples.coerceAtLeast(MIN_VALID_SAMPLES)
            val collected = ArrayList<SyncSample>(sampleCount)

            try {
                val espAddress = InetAddress.getByName(esp32IpAddress)

                DatagramSocket().use { socket ->
                    socket.soTimeout = SOCKET_TIMEOUT_MS

                    for (sequence in 0 until sampleCount) {
                        val t1AndroidNs = SystemClock.elapsedRealtimeNanos()
                        val request = ByteBuffer.allocate(REQUEST_SIZE)
                            .order(ByteOrder.LITTLE_ENDIAN)
                            .apply {
                                put(MAGIC)
                                put(VERSION.toByte())
                                put(TYPE_SYNC_REQ.toByte())
                                putShort(sequence.toShort())
                                putLong(t1AndroidNs)
                            }
                            .array()

                        socket.send(DatagramPacket(request, request.size, espAddress, syncPort))

                        val responseBuffer = ByteArray(64)
                        val responsePacket = DatagramPacket(responseBuffer, responseBuffer.size)

                        try {
                            socket.receive(responsePacket)
                            val t4AndroidNs = SystemClock.elapsedRealtimeNanos()

                            // Ignore responses from any unexpected host.
                            if (responsePacket.address != espAddress) continue

                            val sample = parseSyncResponse(
                                data = responsePacket.data,
                                length = responsePacket.length,
                                expectedSequence = sequence,
                                t4AndroidNs = t4AndroidNs
                            )

                            if (sample != null && sample.rttNs in 0..MAX_ACCEPTED_RTT_NS) {
                                collected.add(sample)
                            }
                        } catch (_: SocketTimeoutException) {
                            // UDP loss is allowed; best low-RTT samples are used below.
                        }

                        if (sequence + 1 < sampleCount) delay(6)
                    }

                    if (collected.size < MIN_VALID_SAMPLES) {
                        lastValidSampleCount = collected.size
                        // During a periodic re-sync failure keep the previous model alive.
                        if (previousModel == null) model = null
                        return@withContext SyncResult(
                            success = false,
                            validSamples = collected.size,
                            driftPpm = getDriftPpm()
                        )
                    }

                    // Queueing jitter mainly increases RTT. Keep only the lowest-delay samples.
                    val keepCount = minOf(4, collected.size)
                    val best = collected.sortedBy { it.rttNs }.take(keepCount)

                    val newAnchorEspNs = best.map { it.espMidNs }.average().toLong()
                    val newAnchorAndroidNs = best.map { it.androidAtEspMidNs }.average().toLong()
                    val newOffsetNs = newAnchorAndroidNs - newAnchorEspNs
                    val newBestRttNs = best.minOf { it.rttNs }

                    val newScale = estimateClockScale(
                        previous = previousModel,
                        newAnchorEspNs = newAnchorEspNs,
                        newAnchorAndroidNs = newAnchorAndroidNs
                    )

                    val candidateModel = ClockModel(
                        anchorEspNs = newAnchorEspNs,
                        anchorAndroidNs = newAnchorAndroidNs,
                        scale = newScale
                    )

                    // On first connection pre-arm the mapping before SYNC_DONE. ESP32 still
                    // keeps LiDAR streaming disabled until it sends SYNC_DONE_ACK.
                    if (previousModel == null) model = candidateModel

                    val acked = sendDoneAndWaitForAck(
                        socket = socket,
                        espAddress = espAddress,
                        syncPort = syncPort,
                        chosenOffsetNs = newOffsetNs
                    )

                    if (!acked) {
                        if (previousModel == null) model = null
                        return@withContext SyncResult(
                            success = false,
                            offsetNs = newOffsetNs,
                            bestRttNs = newBestRttNs,
                            validSamples = collected.size,
                            driftPpm = getDriftPpm()
                        )
                    }

                    // Commit the new model only after the ESP32 confirms the lock.
                    model = candidateModel
                    bestRttNs = newBestRttNs
                    lastValidSampleCount = collected.size
                    handshakeCount++
                    lastHandshakeTimeMs = System.currentTimeMillis()

                    SyncResult(
                        success = true,
                        offsetNs = newOffsetNs,
                        bestRttNs = newBestRttNs,
                        validSamples = collected.size,
                        driftPpm = (newScale - 1.0) * 1_000_000.0
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (previousModel == null) model = null
                SyncResult(
                    success = false,
                    validSamples = collected.size,
                    driftPpm = getDriftPpm()
                )
            }
        }
    }

    private fun parseSyncResponse(
        data: ByteArray,
        length: Int,
        expectedSequence: Int,
        t4AndroidNs: Long
    ): SyncSample? {
        if (length < RESPONSE_SIZE || !hasMagic(data)) return null

        val buffer = ByteBuffer.wrap(data, 0, length).order(ByteOrder.LITTLE_ENDIAN)
        buffer.position(4)

        val version = buffer.get().toInt() and 0xFF
        val type = buffer.get().toInt() and 0xFF
        val sequence = buffer.short.toInt() and 0xFFFF

        if (version != VERSION || type != TYPE_SYNC_RESP || sequence != expectedSequence) {
            return null
        }

        val t1EchoAndroidNs = buffer.long
        val t2EspNs = buffer.long
        val t3EspNs = buffer.long

        val rttNs = (t4AndroidNs - t1EchoAndroidNs) - (t3EspNs - t2EspNs)
        if (rttNs < 0L) return null

        val offsetNs = ((t1EchoAndroidNs - t2EspNs) + (t4AndroidNs - t3EspNs)) / 2L
        val espMidNs = t2EspNs + (t3EspNs - t2EspNs) / 2L
        val androidAtEspMidNs = espMidNs + offsetNs

        return SyncSample(
            offsetNs = offsetNs,
            rttNs = rttNs,
            espMidNs = espMidNs,
            androidAtEspMidNs = androidAtEspMidNs
        )
    }

    private fun estimateClockScale(
        previous: ClockModel?,
        newAnchorEspNs: Long,
        newAnchorAndroidNs: Long
    ): Double {
        if (previous == null) return 1.0

        val deltaEsp = newAnchorEspNs - previous.anchorEspNs
        if (deltaEsp < MIN_DRIFT_INTERVAL_NS) return previous.scale

        val deltaAndroid = newAnchorAndroidNs - previous.anchorAndroidNs
        if (deltaAndroid <= 0L) return previous.scale

        val rawScale = deltaAndroid.toDouble() / deltaEsp.toDouble()
        val minScale = 1.0 - MAX_ABS_DRIFT_PPM / 1_000_000.0
        val maxScale = 1.0 + MAX_ABS_DRIFT_PPM / 1_000_000.0
        val clampedScale = rawScale.coerceIn(minScale, maxScale)

        return previous.scale * (1.0 - DRIFT_FILTER_ALPHA) +
            clampedScale * DRIFT_FILTER_ALPHA
    }

    private fun sendDoneAndWaitForAck(
        socket: DatagramSocket,
        espAddress: InetAddress,
        syncPort: Int,
        chosenOffsetNs: Long
    ): Boolean {
        repeat(3) { attempt ->
            val sequence = 0xD000 + attempt
            val done = ByteBuffer.allocate(DONE_SIZE)
                .order(ByteOrder.LITTLE_ENDIAN)
                .apply {
                    put(MAGIC)
                    put(VERSION.toByte())
                    put(TYPE_SYNC_DONE.toByte())
                    putShort(sequence.toShort())
                    putLong(chosenOffsetNs)
                }
                .array()

            socket.send(DatagramPacket(done, done.size, espAddress, syncPort))

            val ackBuffer = ByteArray(32)
            val ackPacket = DatagramPacket(ackBuffer, ackBuffer.size)

            try {
                socket.receive(ackPacket)
                if (ackPacket.address != espAddress || ackPacket.length < ACK_SIZE || !hasMagic(ackPacket.data)) {
                    return@repeat
                }

                val buffer = ByteBuffer.wrap(ackPacket.data, 0, ackPacket.length)
                    .order(ByteOrder.LITTLE_ENDIAN)
                buffer.position(4)

                val version = buffer.get().toInt() and 0xFF
                val type = buffer.get().toInt() and 0xFF
                val ackSequence = buffer.short.toInt() and 0xFFFF

                if (version == VERSION && type == TYPE_SYNC_DONE_ACK && ackSequence == sequence) {
                    return true
                }
            } catch (_: SocketTimeoutException) {
                // Retry lock packet.
            }
        }
        return false
    }

    private fun hasMagic(data: ByteArray): Boolean =
        data.size >= 4 &&
            data[0] == MAGIC[0] && data[1] == MAGIC[1] &&
            data[2] == MAGIC[2] && data[3] == MAGIC[3]

    /** Convert raw ESP32 monotonic nanoseconds to the Android monotonic domain. */
    fun toAndroidTimeNs(esp32TimestampNs: Long): Long {
        val current = model ?: return SystemClock.elapsedRealtimeNanos()
        val deltaEspNs = esp32TimestampNs - current.anchorEspNs
        return current.anchorAndroidNs + (deltaEspNs.toDouble() * current.scale).toLong()
    }

    fun getOffsetNs(): Long {
        val current = model ?: return 0L
        return current.anchorAndroidNs - current.anchorEspNs
    }

    fun getOffsetMs(): Long = getOffsetNs() / 1_000_000L
    fun getOffsetMsPrecise(): Double = getOffsetNs() / 1_000_000.0

    fun getBestRttMs(): Double =
        if (bestRttNs == Long.MAX_VALUE) Double.NaN else bestRttNs / 1_000_000.0

    fun getDriftPpm(): Double = ((model?.scale ?: 1.0) - 1.0) * 1_000_000.0

    /** Demo data is already expressed in Android SystemClock.elapsedRealtimeNanos(). */
    fun setDemoSynchronized() {
        model = ClockModel(anchorEspNs = 0L, anchorAndroidNs = 0L, scale = 1.0)
        bestRttNs = 0L
        lastValidSampleCount = 1
    }

    fun reset() {
        model = null
        bestRttNs = Long.MAX_VALUE
        lastValidSampleCount = 0
    }
}
package com.example.network

import android.os.SystemClock
import android.util.Log
import com.example.model.House3DSimulator
import com.example.model.LidarChunkPacket
import com.example.model.LidarFrame360
import com.example.model.LidarPoint2D
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.cos
import kotlin.math.sin

/**
 * Receives Delta-2G LiDAR UDP chunks and reassembles complete 360-degree frames.
 *
 * V3 packet format keeps the existing 20-byte header but uses header bytes 18..19
 * as flags. When FLAG_POINT_TIME_OFFSETS is present, each point is 16 bytes:
 *   float32 angleDeg
 *   float32 distanceMeters
 *   float32 intensity
 *   uint32  timeOffsetUs   // from the chunk base ESP32 timestamp
 *
 * This allows each LiDAR point to be fused with the ARCore pose at its own
 * acquisition time instead of applying one pose to the whole revolution.
 */
class UdpLidarReceiver(
    private val timeSyncManager: TimeSyncManager
) {
    private val TAG = "UdpLidarReceiver"

    companion object {
        private const val HEADER_SIZE = 20
        private const val LEGACY_POINT_SIZE = 12
        private const val TIMED_POINT_SIZE = 16
        private const val FLAG_POINT_TIME_OFFSETS = 0x0001
    }

    private var socket: DatagramSocket? = null
    private var listeningJob: Job? = null
    private var demoJob: Job? = null

    private val _reassembledFrames = MutableSharedFlow<LidarFrame360>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val reassembledFrames: SharedFlow<LidarFrame360> = _reassembledFrames.asSharedFlow()

    @Volatile
    var packetRateHz: Int = 0
        private set

    @Volatile
    var isReceivingPackets: Boolean = false
        private set

    private val frameAssemblyBuffer = ConcurrentHashMap<Int, FrameAssemblySlot>()
    private val frameTimeoutMs = 700L

    private class FrameAssemblySlot(
        val frameId: Int,
        val totalChunks: Int,
        val creationTimeMs: Long = SystemClock.elapsedRealtime()
    ) {
        val chunkMap = ConcurrentHashMap<Int, LidarChunkPacket>()
    }

    fun start(scope: CoroutineScope, port: Int, isDemoMode: Boolean) {
        stop()
        if (isDemoMode) {
            startDemoSimulation(scope)
        } else {
            startUdpSocketListener(scope, port)
        }
    }

    fun stop() {
        listeningJob?.cancel()
        listeningJob = null
        demoJob?.cancel()
        demoJob = null

        try {
            socket?.close()
        } catch (e: Exception) {
            Log.e(TAG, "Error closing socket: ${e.message}")
        }
        socket = null

        isReceivingPackets = false
        packetRateHz = 0
        frameAssemblyBuffer.clear()
    }

    private fun startUdpSocketListener(scope: CoroutineScope, port: Int) {
        listeningJob = scope.launch(Dispatchers.IO) {
            var packetsInLastSecond = 0
            var lastRateCalcTime = SystemClock.elapsedRealtime()
            var lastValidPacketTime = 0L

            try {
                socket = DatagramSocket(port).apply {
                    soTimeout = 500
                    receiveBufferSize = 128 * 1024
                }
                Log.i(TAG, "UDP LiDAR socket bound on port $port")

                val rxBuffer = ByteArray(1472)

                while (isActive) {
                    val datagramPacket = DatagramPacket(rxBuffer, rxBuffer.size)
                    try {
                        socket?.receive(datagramPacket)

                        val chunk = parsePacket(datagramPacket.data, datagramPacket.length)
                        if (chunk != null) {
                            packetsInLastSecond++
                            lastValidPacketTime = SystemClock.elapsedRealtime()
                            isReceivingPackets = true
                            processIncomingChunk(chunk)
                        }
                    } catch (_: SocketTimeoutException) {
                        val now = SystemClock.elapsedRealtime()
                        if (lastValidPacketTime == 0L || now - lastValidPacketTime > 1500L) {
                            isReceivingPackets = false
                        }
                    } catch (e: Exception) {
                        if (isActive) Log.e(TAG, "UDP receive error: ${e.message}")
                    }

                    val now = SystemClock.elapsedRealtime()
                    if (now - lastRateCalcTime >= 1000L) {
                        packetRateHz = packetsInLastSecond
                        packetsInLastSecond = 0
                        lastRateCalcTime = now
                        cleanupStaleFrames(now)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to bind UDP socket on port $port: ${e.message}")
                isReceivingPackets = false
            }
        }
    }

    private fun parsePacket(data: ByteArray, length: Int): LidarChunkPacket? {
        if (length < HEADER_SIZE || !timeSyncManager.isSynced) return null

        return try {
            val buffer = ByteBuffer.wrap(data, 0, length).order(ByteOrder.LITTLE_ENDIAN)

            val baseEspTimestampNs = buffer.long
            val frameId = buffer.int
            val chunkIndex = buffer.short.toInt() and 0xFFFF
            val totalChunks = buffer.short.toInt() and 0xFFFF
            val pointCount = buffer.short.toInt() and 0xFFFF
            val flags = buffer.short.toInt() and 0xFFFF

            if (totalChunks <= 0 || totalChunks > 64) return null
            if (chunkIndex < 0 || chunkIndex >= totalChunks) return null
            if (pointCount <= 0 || pointCount > 120) return null

            val timedPoints = (flags and FLAG_POINT_TIME_OFFSETS) != 0
            val pointSize = if (timedPoints) TIMED_POINT_SIZE else LEGACY_POINT_SIZE
            val requiredLength = HEADER_SIZE + pointCount * pointSize
            if (length < requiredLength) return null

            val baseAndroidNs = timeSyncManager.toAndroidTimeNs(baseEspTimestampNs)
            val points = ArrayList<LidarPoint2D>(pointCount)

            repeat(pointCount) {
                val angleDeg = buffer.float
                val distanceMeters = buffer.float
                val intensity = buffer.float

                val pointAndroidNs = if (timedPoints) {
                    val offsetUs = buffer.int.toLong() and 0xFFFF_FFFFL
                    timeSyncManager.toAndroidTimeNs(baseEspTimestampNs + offsetUs * 1000L)
                } else {
                    baseAndroidNs
                }

                points.add(
                    LidarPoint2D(
                        angleDeg = angleDeg,
                        distanceMeters = distanceMeters,
                        intensity = intensity,
                        timestampNs = pointAndroidNs
                    )
                )
            }

            LidarChunkPacket(
                timestampNs = points.firstOrNull()?.timestampNs ?: baseAndroidNs,
                frameId = frameId,
                chunkIndex = chunkIndex,
                totalChunks = totalChunks,
                points = points
            )
        } catch (e: Exception) {
            Log.e(TAG, "Malformed UDP packet: ${e.message}")
            null
        }
    }

    private fun processIncomingChunk(chunk: LidarChunkPacket) {
        val slot = frameAssemblyBuffer.compute(chunk.frameId) { _, existing ->
            if (existing == null || existing.totalChunks != chunk.totalChunks) {
                FrameAssemblySlot(chunk.frameId, chunk.totalChunks)
            } else {
                existing
            }
        } ?: return

        slot.chunkMap[chunk.chunkIndex] = chunk

        if (slot.chunkMap.size >= slot.totalChunks) {
            frameAssemblyBuffer.remove(chunk.frameId)

            val allPoints = ArrayList<LidarPoint2D>()
            for (i in 0 until slot.totalChunks) {
                val c = slot.chunkMap[i] ?: return
                allPoints.addAll(c.points)
            }

            if (allPoints.isEmpty()) return

            val validTimestamps = allPoints.asSequence()
                .map { it.timestampNs }
                .filter { it > 0L }
                .toList()

            val startNs = validTimestamps.minOrNull() ?: chunk.timestampNs
            val endNs = validTimestamps.maxOrNull() ?: chunk.timestampNs

            _reassembledFrames.tryEmit(
                LidarFrame360(
                    frameId = chunk.frameId,
                    startTimestampNs = startNs,
                    endTimestampNs = endNs,
                    rawPoints = allPoints
                )
            )
        }
    }

    private fun cleanupStaleFrames(nowMs: Long) {
        val iterator = frameAssemblyBuffer.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (nowMs - entry.value.creationTimeMs > frameTimeoutMs) {
                iterator.remove()
            }
        }
    }

    /** Demo mode stays completely inside the Android SystemClock.elapsedRealtimeNanos() domain. */
    private fun startDemoSimulation(scope: CoroutineScope) {
        demoJob = scope.launch(Dispatchers.Default) {
            var frameCounter = 1
            var packetCounter = 0
            var lastRateCalc = SystemClock.elapsedRealtime()

            timeSyncManager.setDemoSynchronized()
            Log.i(TAG, "Demo Mode House Scan Simulation Started")

            while (isActive) {
                val scanStartNs = SystemClock.elapsedRealtimeNanos()
                val timeSec = scanStartNs / 1_000_000_000.0
                val phonePose = House3DSimulator.getPhonePoseAtTime(timeSec)

                val extRollRad = Math.toRadians(90.0).toFloat()
                val cr = cos(extRollRad * 0.5f)
                val sr = sin(extRollRad * 0.5f)
                val extQuat = floatArrayOf(sr, 0f, 0f, cr)
                val lidarQuat = House3DSimulator.multiplyQuaternions(phonePose.rotationQuaternion, extQuat)

                val extOffset = floatArrayOf(0.0f, -0.08f, -0.04f)
                val lidarRotOffset = House3DSimulator.rotateVectorByQuaternion(extOffset, phonePose.rotationQuaternion)
                val lidarWorldX = phonePose.position[0] + lidarRotOffset[0]
                val lidarWorldY = phonePose.position[1] + lidarRotOffset[1]
                val lidarWorldZ = phonePose.position[2] + lidarRotOffset[2]

                val pointsPerScan = 360
                val chunksPerFrame = 4
                val pointsPerChunk = pointsPerScan / chunksPerFrame
                val simulatedPoints = ArrayList<LidarPoint2D>(pointsPerScan)

                for (angle in 0 until pointsPerScan) {
                    val rad = Math.toRadians(angle.toDouble()).toFloat()
                    val localBeam = floatArrayOf(cos(rad), 0.0f, sin(rad))
                    val worldDir = House3DSimulator.rotateVectorByQuaternion(localBeam, lidarQuat)
                    val ray = House3DSimulator.Ray3D(
                        originX = lidarWorldX,
                        originY = lidarWorldY,
                        originZ = lidarWorldZ,
                        dirX = worldDir[0],
                        dirY = worldDir[1],
                        dirZ = worldDir[2]
                    )

                    val dist = House3DSimulator.raycastHouse(ray)
                    val intensity = (0.7f + 0.3f * sin(angle * 0.05f)).toFloat()
                    val pointTimestampNs = scanStartNs + angle * (100_000_000L / pointsPerScan)

                    simulatedPoints.add(
                        LidarPoint2D(
                            angleDeg = angle.toFloat(),
                            distanceMeters = dist,
                            intensity = intensity,
                            timestampNs = pointTimestampNs
                        )
                    )
                }

                for (chunkIdx in 0 until chunksPerFrame) {
                    val from = chunkIdx * pointsPerChunk
                    val to = from + pointsPerChunk
                    val chunkPoints = simulatedPoints.subList(from, to)

                    processIncomingChunk(
                        LidarChunkPacket(
                            timestampNs = chunkPoints.first().timestampNs,
                            frameId = frameCounter,
                            chunkIndex = chunkIdx,
                            totalChunks = chunksPerFrame,
                            points = chunkPoints
                        )
                    )
                    packetCounter++
                }

                frameCounter++
                isReceivingPackets = true

                val now = SystemClock.elapsedRealtime()
                if (now - lastRateCalc >= 1000L) {
                    packetRateHz = packetCounter
                    packetCounter = 0
                    lastRateCalc = now
                }

                delay(100)
            }
        }
    }
}
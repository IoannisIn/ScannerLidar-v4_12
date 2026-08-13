package com.example.session

import android.content.Context
import com.example.model.SurfaceClass
import com.example.model.WorldPoint3D
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * Crash-recovery journal for the current scan.
 *
 * It is intentionally append-only during normal scanning. CLEAR and TRUNCATE
 * commands keep Undo/Clear consistent without rewriting a large point cloud.
 * Recovery restores world points for review/export; it does not restore an old
 * active ARCore/IMU state.
 */
class ScanSessionStore(context: Context) {
    private val file = File(context.filesDir, "scanner_recovery_v1.bin")

    data class RecoverySnapshot(
        val startedAtWallMs: Long,
        val points: List<WorldPoint3D>
    )

    companion object {
        private const val MAGIC = 0x44534C31 // DSL1
        private const val VERSION = 1
        private const val CMD_POINTS = 1
        private const val CMD_TRUNCATE_AFTER = 2
        private const val CMD_CLEAR = 3
        private const val HEADER_BYTES = 4 + 4 + 8
    }

    @Synchronized
    fun startNewSession(startedAtWallMs: Long) {
        file.parentFile?.mkdirs()
        DataOutputStream(BufferedOutputStream(FileOutputStream(file, false))).use { out ->
            out.writeInt(MAGIC)
            out.writeInt(VERSION)
            out.writeLong(startedAtWallMs)
        }
    }

    @Synchronized
    fun appendPoints(points: List<WorldPoint3D>) {
        if (points.isEmpty() || !isValidFile()) return
        DataOutputStream(BufferedOutputStream(FileOutputStream(file, true))).use { out ->
            out.writeByte(CMD_POINTS)
            out.writeInt(points.size)
            for (p in points) {
                out.writeFloat(p.x)
                out.writeFloat(p.y)
                out.writeFloat(p.z)
                out.writeFloat(p.intensity)
                out.writeInt(p.frameId)
                out.writeLong(p.timestampNs)
                out.writeFloat(p.heightColorRatio)
                out.writeByte(p.surfaceClass.ordinal)
            }
        }
    }

    @Synchronized
    fun truncateAfter(timestampNs: Long) {
        if (!isValidFile()) return
        DataOutputStream(BufferedOutputStream(FileOutputStream(file, true))).use { out ->
            out.writeByte(CMD_TRUNCATE_AFTER)
            out.writeLong(timestampNs)
        }
    }

    @Synchronized
    fun clearPoints() {
        if (!isValidFile()) return
        DataOutputStream(BufferedOutputStream(FileOutputStream(file, true))).use { out ->
            out.writeByte(CMD_CLEAR)
        }
    }

    fun hasRecovery(): Boolean = file.exists() && file.length() > HEADER_BYTES

    @Synchronized
    fun delete() {
        if (file.exists()) file.delete()
    }

    @Synchronized
    fun readSnapshot(maxPoints: Int): RecoverySnapshot? {
        if (!isValidFile()) return null
        val points = ArrayList<WorldPoint3D>()
        var started = 0L

        try {
            DataInputStream(BufferedInputStream(FileInputStream(file))).use { input ->
                if (input.readInt() != MAGIC) return null
                if (input.readInt() != VERSION) return null
                started = input.readLong()

                while (true) {
                    when (input.readUnsignedByte()) {
                        CMD_POINTS -> {
                            val count = input.readInt().coerceIn(0, 1_000_000)
                            repeat(count) {
                                val x = input.readFloat()
                                val y = input.readFloat()
                                val z = input.readFloat()
                                val intensity = input.readFloat()
                                val frameId = input.readInt()
                                val timestampNs = input.readLong()
                                val heightRatio = input.readFloat()
                                val surfaceOrdinal = input.readUnsignedByte()
                                val surface = SurfaceClass.values().getOrElse(surfaceOrdinal) { SurfaceClass.UNKNOWN }
                                points.add(
                                    WorldPoint3D(
                                        x = x, y = y, z = z,
                                        intensity = intensity,
                                        frameId = frameId,
                                        timestampNs = timestampNs,
                                        heightColorRatio = heightRatio,
                                        surfaceClass = surface
                                    )
                                )
                            }
                        }
                        CMD_TRUNCATE_AFTER -> {
                            val cutoff = input.readLong()
                            points.removeAll { it.timestampNs > cutoff }
                        }
                        CMD_CLEAR -> points.clear()
                        else -> break
                    }

                    if (points.size > maxPoints) {
                        val over = points.size - maxPoints
                        points.subList(0, over).clear()
                    }
                }
            }
        } catch (_: EOFException) {
            // A crash can end the journal mid-command. All complete commands before
            // the partial tail remain usable.
        } catch (_: Throwable) {
            return null
        }

        return if (points.isEmpty()) null else RecoverySnapshot(started, points)
    }

    private fun isValidFile(): Boolean {
        if (!file.exists() || file.length() < HEADER_BYTES) return false
        return try {
            DataInputStream(BufferedInputStream(FileInputStream(file))).use { input ->
                input.readInt() == MAGIC && input.readInt() == VERSION
            }
        } catch (_: Throwable) {
            false
        }
    }
}

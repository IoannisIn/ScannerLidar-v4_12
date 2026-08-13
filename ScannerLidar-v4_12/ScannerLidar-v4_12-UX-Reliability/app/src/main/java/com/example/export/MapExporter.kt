package com.example.export

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import androidx.core.content.FileProvider
import com.example.model.WorldPoint3D
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Exporter engine for 3D point cloud maps in standard PLY (.ply) and PCD (.pcd) formats.
 */
class MapExporter(private val context: Context) {

    enum class ExportFormat {
        PLY_ASCII,
        PCD_ASCII
    }

    data class ExportResult(
        val isSuccess: Boolean,
        val filePath: String,
        val pointCount: Int,
        val errorMessage: String? = null,
        val fileUri: Uri? = null
    )

    /**
     * Exports the collected 3D point cloud to a file in app storage or public Documents directory.
     */
    suspend fun exportPointCloud(
        points: List<WorldPoint3D>,
        format: ExportFormat = ExportFormat.PLY_ASCII
    ): ExportResult = withContext(Dispatchers.IO) {
        if (points.isEmpty()) {
            return@withContext ExportResult(
                isSuccess = false,
                filePath = "",
                pointCount = 0,
                errorMessage = "Point cloud is empty. Please start scanning first."
            )
        }

        val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val extension = if (format == ExportFormat.PLY_ASCII) "ply" else "pcd"
        val fileName = "Delta2G_SLAM_Map_$timeStamp.$extension"

        val exportDir = File(
            context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS),
            "Delta2G_SLAM"
        ).apply { if (!exists()) mkdirs() }

        val targetFile = File(exportDir, fileName)

        try {
            BufferedWriter(FileWriter(targetFile)).use { writer ->
                if (format == ExportFormat.PLY_ASCII) {
                    writePlyHeader(writer, points.size)
                    for (pt in points) {
                        // Green intensity hue calculation for PLY
                        val green = (pt.intensity * 255f).toInt().coerceIn(120, 255)
                        val red = (pt.heightColorRatio * 80f).toInt().coerceIn(0, 255)
                        val blue = ((1f - pt.heightColorRatio) * 100f).toInt().coerceIn(0, 255)

                        writer.write(
                            String.format(
                                Locale.US,
                                "%.4f %.4f %.4f %d %d %d\n",
                                pt.x, pt.y, pt.z, red, green, blue
                            )
                        )
                    }
                } else {
                    writePcdHeader(writer, points.size)
                    for (pt in points) {
                        val green = (pt.intensity * 255f).toInt().coerceIn(120, 255)
                        val rgbInt = (0 shl 16) or (green shl 8) or 50
                        val rgbFloat = java.lang.Float.intBitsToFloat(rgbInt)

                        writer.write(
                            String.format(
                                Locale.US,
                                "%.4f %.4f %.4f %.8e\n",
                                pt.x, pt.y, pt.z, rgbFloat
                            )
                        )
                    }
                }
            }

            val fileUri = try {
                FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    targetFile
                )
            } catch (e: Exception) {
                Uri.fromFile(targetFile)
            }

            ExportResult(
                isSuccess = true,
                filePath = targetFile.absolutePath,
                pointCount = points.size,
                fileUri = fileUri
            )
        } catch (e: Exception) {
            ExportResult(
                isSuccess = false,
                filePath = targetFile.absolutePath,
                pointCount = 0,
                errorMessage = "Export failed: ${e.message}"
            )
        }
    }

    private fun writePlyHeader(writer: BufferedWriter, vertexCount: Int) {
        writer.write("ply\n")
        writer.write("format ascii 1.0\n")
        writer.write("comment Created by Delta-2G LiDAR SLAM Mobile Mapper\n")
        writer.write("element vertex $vertexCount\n")
        writer.write("property float x\n")
        writer.write("property float y\n")
        writer.write("property float z\n")
        writer.write("property uchar red\n")
        writer.write("property uchar green\n")
        writer.write("property uchar blue\n")
        writer.write("end_header\n")
    }

    private fun writePcdHeader(writer: BufferedWriter, pointCount: Int) {
        writer.write("# .PCD v0.7 - Point Cloud Data file format\n")
        writer.write("VERSION 0.7\n")
        writer.write("FIELDS x y z rgb\n")
        writer.write("SIZE 4 4 4 4\n")
        writer.write("TYPE F F F F\n")
        writer.write("COUNT 1 1 1 1\n")
        writer.write("WIDTH $pointCount\n")
        writer.write("HEIGHT 1\n")
        writer.write("VIEWPOINT 0 0 0 1 0 0 0\n")
        writer.write("POINTS $pointCount\n")
        writer.write("DATA ascii\n")
    }

    fun shareExportedFile(result: ExportResult) {
        if (!result.isSuccess || result.filePath.isEmpty()) return

        val file = File(result.filePath)
        if (!file.exists()) return

        val uri = result.fileUri ?: Uri.fromFile(file)

        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/octet-stream"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        context.startActivity(
            Intent.createChooser(shareIntent, "Share 3D Point Cloud Map").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
    }
}

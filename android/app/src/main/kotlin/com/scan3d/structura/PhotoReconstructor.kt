package com.scan3d.structura

import com.google.ar.core.Pose
import android.content.Context
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import java.io.BufferedOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Local adapter to the portable C++ engine. No server/desktop processing. */
object PhotoReconstructor {
    init { System.loadLibrary("opencv_java4"); System.loadLibrary("structura_mesher") }
    interface Progress { fun onProgress(completed: Int, total: Int) }
    @JvmStatic private external fun reconstructNative(input: String, output: String, size: Float, progress: Progress?, planarSurfaces: Boolean, headMode: Boolean, refinePoses: Boolean, reviewFusion: Boolean, prepareTexture: Boolean)
    @JvmStatic private external fun prepareOpenMvsNative(input: String, output: String, size: Float)
    /** Developer verification of exact SGM aggregation and phone timings. */
    @JvmStatic external fun stereoAggregationRuntimeInfo(): DoubleArray

    fun report(directory: File): String? {
        val file = File(directory, "photo_report.json").takeIf { it.isFile } ?: return null
        val report = JSONObject(file.readText())
        // Presentation metadata only. Preserve stored reconstruction geometry
        // and show its observed side first, including for older saved scans.
        if (!report.has("previewCameraPosition")) {
            val source = if (File(directory, "poses/trajectory.jsonl").isFile) directory else directory.parentFile
            val poses = File(source, "poses/trajectory.jsonl")
            if (poses.isFile) {
                val first = poses.useLines { lines -> lines.filter { it.isNotBlank() }.map { JSONObject(it) }
                    .firstOrNull { File(source, "rgb/frame_%05d.jpg".format(it.getInt("frame"))).isFile } }
                if (first != null) report.put("previewCameraPosition", JSONArray(listOf(
                    first.getDouble("tx"), first.getDouble("ty"), first.getDouble("tz"))))
            }
        }
        return report.toString()
    }

    fun reconstruct(directory: File, size: Float, progress: Progress? = null,
                    outputDirectory: File = directory, planarSurfaces: Boolean = false, headMode: Boolean = false,
                    context: Context, refinePoses: Boolean = true, reviewFusion: Boolean = false, prepareTexture: Boolean = false): Pair<ByteArray, ByteArray> = ReconstructionPower.withAwakeCpu(context) {
        reconstructSources(directory, size, progress, outputDirectory, planarSurfaces, headMode, refinePoses, reviewFusion, prepareTexture=prepareTexture)
    }

    private fun reconstructSources(directory: File, size: Float, progress: Progress?,
                    outputDirectory: File = directory, planarSurfaces: Boolean = false, headMode: Boolean = false,
                    refinePoses: Boolean = true, reviewFusion: Boolean = false,
                    prepareOpenMvs: Boolean = false, prepareTexture: Boolean = false): Pair<ByteArray, ByteArray> {
        val records = File(directory, "poses/trajectory.jsonl").readLines()
            .filter { it.isNotBlank() }.map { JSONObject(it) }
            .associateBy { it.getInt("frame") }.values.sortedBy { it.getLong("timestamp") }
            .filter { File(directory, "rgb/frame_%05d.jpg".format(it.getInt("frame"))).isFile }
        check(records.size in 3..160) { "حداقل سه عکس با حرکت دوربین لازم است؛ تصاویر این اسکن روی گوشی ذخیره شده‌اند." }
        val fallback = File(directory, "camera_intrinsics.json").takeIf { it.exists() }?.readText()?.let { JSONObject(it) }
        outputDirectory.mkdirs()
        val input = File(outputDirectory, "photo_input.sph1")
        BufferedOutputStream(input.outputStream()).use { out ->
            fun int(v: Int) { out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()) }
            int(0x31504853); int(records.size)
            for (record in records) {
                val photo = File(directory, "rgb/frame_%05d.jpg".format(record.getInt("frame")))
                val path = photo.absolutePath.toByteArray(Charsets.UTF_8)
                int(path.size); out.write(path)
                val calibration = record.optJSONObject("rgb") ?: checkNotNull(fallback)
                val buffer = ByteBuffer.allocate(8 + 16 * 4).order(ByteOrder.LITTLE_ENDIAN)
                buffer.putDouble(record.getDouble("timestamp"))
                for (key in arrayOf("fx", "fy", "cx", "cy")) buffer.putFloat(calibration.getDouble(key).toFloat())
                val pose = Pose(floatArrayOf(record.getDouble("tx").toFloat(), record.getDouble("ty").toFloat(), record.getDouble("tz").toFloat()),
                    floatArrayOf(record.getDouble("qx").toFloat(), record.getDouble("qy").toFloat(), record.getDouble("qz").toFloat(), record.getDouble("qw").toFloat()))
                val m = FloatArray(16); pose.toMatrix(m, 0)
                // AR camera Y-up/-Z-forward -> image camera Y-down/+Z-forward.
                val rotation = FloatArray(9)
                for (row in 0..2) for (col in 0..2) {
                    rotation[row * 3 + col] = m[row * 4 + col] * (if (row == 0) 1f else -1f)
                    buffer.putFloat(rotation[row * 3 + col])
                }
                for (row in 0..2) buffer.putFloat(-(rotation[row * 3] * m[12] + rotation[row * 3 + 1] * m[13] + rotation[row * 3 + 2] * m[14]))
                out.write(buffer.array())
            }
        }
        try {
            if (prepareOpenMvs) {
                prepareOpenMvsNative(input.absolutePath, outputDirectory.absolutePath, size)
                return ByteArray(0) to ByteArray(0)
            }
            if (reviewFusion && !headMode) {
                for (name in listOf("coarse", "short-band", "coarse-short-band", "unsmoothed"))
                    File(outputDirectory, "fusion-$name").mkdirs()
            }
            reconstructNative(input.absolutePath, outputDirectory.absolutePath, size, progress, planarSurfaces && !headMode, headMode, refinePoses, reviewFusion, prepareTexture)
        } catch (e: Exception) {
            File(outputDirectory, "photo_error.json").writeText(JSONObject().put("error", e.message).toString())
            val explanation = when {
                e.message?.contains("Head cap") == true ->
                    "نشانگرهای مشترکِ کلاه در نماهای مختلف کافی یا سازگار نیستند. کلاه SC20 چاپ‌شده و سرِ ثابت لازم است؛ همه طرف‌ها و تاج را ثبت کنید."
                e.message?.contains("too few consistent photo matches") == true ->
                    "مرکز جسم از نماهای ثبت‌شده مشخص نشد؛ تطبیق کافی روی خود جسم پیدا نشد."
                e.message?.contains("Too few multi-view feature tracks") == true ->
                    "جزئیات مشترک کافی بین عکس‌های چندزاویه پیدا نشد."
                e.message?.contains("Not enough consistent photo depth") == true ->
                    "عمق سطح جسم در نماهای مختلف به‌اندازه کافی با هم سازگار نبود."
                else -> "بازسازی عکس‌ها نتوانست یک مدل قابل‌اعتماد بسازد."
            }
            throw IllegalStateException("$explanation عکس‌های این اسکن روی گوشی محفوظ‌اند؛ می‌توانید همین اسکن را دوباره بازسازی کنید.", e)
        }
        return File(outputDirectory, "photo_mesh.stm1").readBytes() to File(outputDirectory, "photo_cloud.stc1").readBytes()
    }

    /** Prepares calibrated photos and feature tracks only; dense reconstruction runs in OpenMVS. */
    fun prepareOpenMvs(directory: File, size: Float, output: File, context: Context) =
        ReconstructionPower.withAwakeCpu(context) {
            require(output.canonicalFile.parentFile == directory.canonicalFile && output != directory)
            reconstructSources(directory, size, null, output, prepareOpenMvs = true)
        }
}

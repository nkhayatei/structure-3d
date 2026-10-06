package com.scan3d.structura

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.Assert.*
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Explicit developer replay; sources and existing scan models are preserved. */
@RunWith(AndroidJUnit4::class)
class PhotoReplayTest {
    @Test fun reconstructSavedPhotosOnDevice() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val arguments = InstrumentationRegistry.getArguments()
        val scan = arguments.getString("scan") ?: error("Pass -e scan scan_YYYYMMDD_HHMMSS")
        require(scan.matches(Regex("scan_[0-9]{8}_[0-9]{6}")))
        val directory = File(context.filesDir, scan)
        assertTrue("Missing saved scan: $scan", directory.isDirectory)
        val size = arguments.getString("size")?.toFloat() ?: 0.15f
        val output = File(directory, "phone-replay-${System.currentTimeMillis()}")
        val planar = arguments.getString("planar")?.toBooleanStrict() ?: false
        val kind = File(directory, "capture_kind.json").takeIf { it.isFile }
            ?.readText()?.let { JSONObject(it).optString("scanKind") }
        val head = kind == "head"
        val refine = arguments.getString("refine")?.toBooleanStrict() ?: true
        val fusionReview = arguments.getString("fusionReview")?.toBooleanStrict() ?: false
        val progress = object : PhotoReconstructor.Progress {
            override fun onProgress(completed: Int, total: Int) {
                if(completed % 10 == 0 || completed == total)
                    android.util.Log.i("PhotoReplayTest", "Measured depth $completed / $total")
            }
        }
        val (mesh, cloud) = PhotoReconstructor.reconstruct(directory, size, outputDirectory = output,
            planarSurfaces = planar, headMode = head, context = context, refinePoses = refine, progress = progress,
            reviewFusion = fusionReview)
        val data = ByteBuffer.wrap(mesh).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x53544D31, data.int)
        val vertices = data.int
        val indices = data.int
        assertEquals(3, data.int)
        assertTrue(vertices > 100)
        assertTrue(indices > 300 && indices % 3 == 0)
        assertEquals(16 + vertices * 28 + indices * 4, mesh.size)
        repeat(vertices * 3) { assertTrue(data.float.isFinite()) }
        data.position(16 + vertices * 28)
        repeat(indices) { assertTrue(data.int in 0 until vertices) }
        assertEquals(0x53544331, ByteBuffer.wrap(cloud).order(ByteOrder.LITTLE_ENDIAN).int)
        val report = JSONObject(File(output, "photo_report.json").readText())
        assertTrue(report.getInt("viewsWithDepth") >= 3)
        val presented = JSONObject(PhotoReconstructor.report(output)!!)
        if (fusionReview && !head) {
            for (name in listOf("coarse", "short-band", "coarse-short-band", "unsmoothed")) {
                val folder = File(output, "fusion-$name")
                val settings = JSONObject(File(folder, "fusion_settings.json").readText())
                val variantReport = JSONObject(presented.toString())
                settings.keys().forEach { key -> variantReport.put(key, settings.get(key)) }
                val variantMesh = File(folder, "photo_mesh.stm1").readBytes()
                val header = ByteBuffer.wrap(variantMesh).order(ByteOrder.LITTLE_ENDIAN)
                assertEquals(0x53544D31, header.int)
                val count = header.int; val faces = header.int; val flags = header.int
                assertEquals(16 + count * 28 + faces * 4, variantMesh.size)
                assertEquals(3, flags)
                assertTrue(count > 0 && faces > 0 && faces % 3 == 0)
                header.position(16 + count * 28)
                repeat(faces) { assertTrue(header.int in 0 until count) }
                variantReport.put("vertices", count).put("triangles", faces / 3)
                    .put("fusionComparison", name).put("completePlanarSurfaces", false).put("planarPatches", 0)
                File(folder, "photo_report.json").writeText(variantReport.toString())
                File(folder, "photo_cloud.stc1").writeBytes(cloud)
            }
        }
        val previewCamera = presented.getJSONArray("previewCameraPosition")
        assertEquals(3, previewCamera.length())
        repeat(3) { assertTrue(previewCamera.getDouble(it).isFinite()) }
        android.util.Log.i("PhotoReplayTest", "Output ${output.absolutePath}: $report")
    }
}

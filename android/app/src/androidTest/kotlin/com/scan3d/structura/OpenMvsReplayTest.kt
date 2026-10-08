package com.scan3d.structura

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import android.util.JsonReader
import android.util.JsonToken
import java.io.InputStreamReader

@RunWith(AndroidJUnit4::class)
class OpenMvsReplayTest {
    @Test fun prepareCalibratedInputOnDevice() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val args=InstrumentationRegistry.getArguments()
        val id=args.getString("scan") ?: error("Pass saved scan id")
        require(id.matches(Regex("scan_[0-9]{8}_[0-9]{6}")))
        val root=File(context.filesDir,id)
        val output=File(root,"openmvs-input-${System.currentTimeMillis()}")
        check(output.mkdir())
        PhotoReconstructor.prepareOpenMvs(root,args.getString("size")!!.toFloat(),output,context)
        val scene=ByteBuffer.wrap(File(output,"scene.mvs").readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x4953564d,scene.int);assertEquals(7,scene.int)
        val input=JSONObject(File(output,"openmvs_input.json").readText())
        assertTrue(input.getInt("targetTracks")>=40);assertEquals("ARWorldMeters",input.getString("space"))
        android.util.Log.i("OpenMvsReplayTest","Prepared ${output.absolutePath}: $input")
    }

    @Test fun reconstructSavedPhotosOnDevice() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val args = InstrumentationRegistry.getArguments()
        val id = args.getString("scan") ?: error("Pass saved scan id")
        require(id.matches(Regex("scan_[0-9]{8}_[0-9]{6}")))
        val root = File(context.filesDir, id)
        val size = args.getString("size")?.toFloat() ?: error("Pass original capture volume size")
        val kind = File(root, "capture_kind.json").takeIf { it.isFile }?.readText()?.let { JSONObject(it).optString("scanKind") }
        require(kind != "head") { "Prototype head motion handling is not ready" }
        fun digest(file: File) = if(file.isFile) MessageDigest.getInstance("SHA-256").digest(file.readBytes()).toList() else null
        val originals = listOf("mesh.stm1", "cloud.stc1", "photo_mesh.stm1", "photo_cloud.stc1", "latest_reconstruction.json").associateWith { digest(File(root,it)) }
        val out = try {
            OpenMvsReconstructor.reconstruct(root, size, context,
                args.getString("resolution")?.toInt() ?: 960, args.getString("refine")?.toBooleanStrict() ?: true)
        } finally {
            originals.forEach { (name, hash) -> assertEquals("Original changed: $name", hash, digest(File(root,name))) }
        }
        validateResult(out)
    }

    /** Validate a completed phone result without repeating the expensive reconstruction. */
    @Test fun validateSavedResultOnDevice() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val args=InstrumentationRegistry.getArguments()
        val id=args.getString("scan") ?: error("Pass saved scan id")
        val result=args.getString("result") ?: error("Pass completed result directory")
        require(id.matches(Regex("scan_[0-9]{8}_[0-9]{6}")))
        require(result.matches(Regex("openmvs-[0-9]+")))
        val out=File(File(context.filesDir,id),result)
        assertEquals("complete",JSONObject(File(out,"openmvs_status.json").readText()).getString("phase"))
        if(args.getString("restoreLegacyCloud") == "true") {
            val reportFile=File(out,"photo_report.json")
            val report=JSONObject(reportFile.readText())
            assertEquals(0,report.getInt("points"))
            val meshBefore=File(out,"photo_mesh.stm1").readBytes()
            val glbBefore=File(out,"textured.glb").readBytes()
            val count=OpenMvsReconstructor.restoreDenseCloudNative(out.absolutePath)
            report.put("points",count).put("denseCloudRestoredFromPhonePly",true)
            reportFile.writeText(report.toString())
            assertArrayEquals(meshBefore,File(out,"photo_mesh.stm1").readBytes())
            assertArrayEquals(glbBefore,File(out,"textured.glb").readBytes())
        }
        validateResult(out)
    }

    private fun validateResult(out: File) {
        var imageCount=0
        var hasUv=false
        File(out,"textured.glb").inputStream().use { stream ->
            val headerBytes=ByteArray(20)
            java.io.DataInputStream(stream).readFully(headerBytes)
            val header=ByteBuffer.wrap(headerBytes).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(0x46546c67,header.int); assertEquals(2,header.int)
            assertEquals(File(out,"textured.glb").length(),header.int.toLong())
            val jsonSize=header.int;assertTrue(jsonSize>0)
            assertEquals(0x4e4f534a,header.int)
            // Skip large base64 strings while streaming; never allocate the GLB
            // or its entire JSON chunk in the phone's managed heap.
            val reader=JsonReader(InputStreamReader(stream,Charsets.UTF_8))
            fun visit() {
                when(reader.peek()) {
                    JsonToken.BEGIN_OBJECT -> {
                        reader.beginObject()
                        while(reader.hasNext()) {
                            val name=reader.nextName()
                            if(name=="TEXCOORD_0")hasUv=true
                            visit()
                        }
                        reader.endObject()
                    }
                    JsonToken.BEGIN_ARRAY -> {
                        reader.beginArray();while(reader.hasNext())visit();reader.endArray()
                    }
                    else -> reader.skipValue()
                }
            }
            reader.beginObject()
            while(reader.hasNext()) {
                when(reader.nextName()) {
                    "images" -> {
                        reader.beginArray()
                        while(reader.hasNext()) {
                            var embedded=false
                            reader.beginObject()
                            while(reader.hasNext()) {
                                when(reader.nextName()) {
                                    "bufferView" -> { embedded=true;reader.skipValue() }
                                    "uri" -> embedded=reader.nextString().startsWith("data:image/png;base64,")
                                    else -> reader.skipValue()
                                }
                            }
                            reader.endObject();assertTrue("GLB must include its photo texture",embedded);imageCount++
                        }
                        reader.endArray()
                    }
                    "meshes" -> visit()
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
        }
        assertTrue(imageCount>0);assertTrue(hasUv)
        val report = JSONObject(File(out,"photo_report.json").readText())
        assertTrue(report.getBoolean("onDevice")); assertTrue(report.getInt("triangles")>100)
        assertTrue(report.getInt("textureAtlases")>0)
        val cloud=ByteBuffer.wrap(File(out,"photo_cloud.stc1").readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x53544331,cloud.int)
        assertEquals(report.getInt("points"),cloud.int)
        assertTrue(report.getInt("points")>100)
        val uv=ByteBuffer.wrap(File(out,"photo_uv.suv1").readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x31565553,uv.int)
        assertEquals(report.getInt("triangles"),uv.int)
        val count=uv.int
        assertEquals(report.getInt("textureAtlases"),count)
        assertEquals(count,imageCount)
        for(i in 0 until count) {
            val png=File(out,"atlas-$i.png").readBytes()
            assertTrue(png.size>24)
            assertEquals(listOf(137,80,78,71,13,10,26,10),png.take(8).map { it.toInt() and 255 })
        }
        android.util.Log.i("OpenMvsReplayTest", "Output ${out.absolutePath}: $report")
    }
}

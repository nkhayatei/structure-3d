package com.scan3d.structura

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

@RunWith(AndroidJUnit4::class)
class MobileReconstructionTest {
    @Test fun cacheRejectsChangedPhotosSettingsAndIncompleteOutput() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val root=File(context.cacheDir,"mobile-cache-${System.nanoTime()}")
        check(root.mkdir())
        try {
            File(root,"poses").mkdir();File(root,"rgb").mkdir()
            File(root,"poses/trajectory.jsonl").writeText("fixture calibration")
            repeat(3){File(root,"rgb/frame_%05d.jpg".format(it)).writeBytes(byteArrayOf(1,2,it.toByte()))}
            val original=MobileReconstructionCache.fingerprint(root,.25f)
            val out=File(root,"openmvs-100");check(out.mkdir())
            File(out,"mobile_input.json").writeText(JSONObject().put("fingerprint",original).toString())
            File(out,"openmvs_status.json").writeText("{\"phase\":\"complete\"}")
            File(out,"photo_report.json").writeText("{\"mobileSurface\":true,\"textureAtlases\":1}")
            listOf("photo_mesh.stm1","photo_cloud.stc1","photo_uv.suv1","textured.glb","openmvs_input.json").forEach {
                File(out,it).writeBytes(ByteArray(25))
            }
            assertNull(MobileReconstructionCache.find(root,original))
            File(out,"atlas-0.png").writeBytes(ByteArray(25))
            assertEquals(out,MobileReconstructionCache.find(root,original))
            assertNull(MobileReconstructionCache.find(root,MobileReconstructionCache.fingerprint(root,.3f)))
            assertNull(MobileReconstructionCache.find(root,MobileReconstructionCache.fingerprint(root,.25f,640)))
            assertNull(MobileReconstructionCache.find(root,MobileReconstructionCache.fingerprint(root,.25f,960,true)))
            val photo=File(root,"rgb/frame_00000.jpg")
            val modified=photo.lastModified();photo.writeBytes(byteArrayOf(2,2,0));photo.setLastModified(modified)
            assertNotEquals(original,MobileReconstructionCache.fingerprint(root,.25f))
            File(out,"openmvs_status.json").writeText("{\"phase\":\"failed\"}")
            assertNull(MobileReconstructionCache.find(root,original))
            assertNull(MobileReconstructionCache.findGeometry(root,original))
            File(out,"photo_report.json").writeText("{\"mobileSurface\":true,\"geometryAvailable\":true}")
            listOf("scene.mvs","geometry_report.json").forEach {File(out,it).writeBytes(ByteArray(25))}
            assertEquals(out,MobileReconstructionCache.findGeometry(root,original))
            assertNull(MobileReconstructionCache.findGeometry(root,MobileReconstructionCache.fingerprint(root,.25f)))
        } finally {
            require(root.canonicalFile.parentFile==context.cacheDir.canonicalFile)
            root.deleteRecursively()
        }
    }

    /** Explicit phone benchmark; never runs as part of the small cache test. */
    @Test fun reconstructAndReuseIdenticalCapture() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val args=InstrumentationRegistry.getArguments()
        val scan=checkNotNull(args.getString("scan")) { "Pass an explicit saved scan" }
        require(scan.matches(Regex("scan_[0-9]{8}_[0-9]{6}")))
        val root=File(context.filesDir,scan)
        val size=checkNotNull(args.getString("size")).toFloat()
        val planar=args.getString("planar")=="true"
        fun hash(file:File)=if(file.isFile)MessageDigest.getInstance("SHA-256").digest(file.readBytes()).toList() else null
        val originals=listOf("mesh.stm1","cloud.stc1","photo_mesh.stm1","photo_cloud.stc1","latest_reconstruction.json")
            .associateWith {hash(File(root,it))}
        try {
            fun run():File {
                val job=ReconstructionWorker.begin(context)
                try { return job.run(root,size,openMvs=true,mobileSurface=true,planar=planar,recoverFrom=args.getString("source")) }finally {job.close()}
            }
            val out=run()
            val report=JSONObject(File(out,"photo_report.json").readText())
            assertTrue(report.getBoolean("mobileSurface"));assertFalse(report.getBoolean("refineMesh"))
            assertTrue(report.getDouble("denseSeconds")<1)
            assertTrue(File(out,"photo_uv.suv1").length()>12)
            assertTrue(File(out,"textured.glb").length()>100)
            android.util.Log.i("MobileReconstructionTest","Completed ${out.absolutePath}: $report")
            val cachedStarted=System.nanoTime()
            assertEquals(out,run())
            android.util.Log.i("MobileReconstructionTest","Cache reuse seconds: ${(System.nanoTime()-cachedStarted)/1e9}")
        } finally { originals.forEach { (name,before)->assertEquals("Original changed: $name",before,hash(File(root,name))) } }
    }
}

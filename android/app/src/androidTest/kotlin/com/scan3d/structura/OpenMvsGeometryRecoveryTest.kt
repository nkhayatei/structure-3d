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

@RunWith(AndroidJUnit4::class)
class OpenMvsGeometryRecoveryTest {
    @Test fun restoreUnrefinedWithNewTextureWithoutRepeatingDepth() {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val context=instrumentation.targetContext
        val args=InstrumentationRegistry.getArguments()
        val scan=requireNotNull(args.getString("scan"))
        val source=requireNotNull(args.getString("source"))
        require(scan.matches(Regex("scan_[0-9]{8}_[0-9]{6}")))
        require(source.matches(Regex("openmvs-[0-9]+")))
        val root=File(context.filesDir,scan)
        fun hash(file:File)=if(file.isFile)file.inputStream().use { input ->
            val digest=MessageDigest.getInstance("SHA-256")
            val bytes=ByteArray(65536)
            while(true) {val n=input.read(bytes);if(n<0)break;digest.update(bytes,0,n)}
            digest.digest().toList()
        } else null
        val originalNames=listOf("mesh.stm1","cloud.stc1","photo_mesh.stm1","photo_cloud.stc1","latest_reconstruction.json","$source/photo_mesh.stm1","$source/photo_uv.suv1")
        val hashes=originalNames.associateWith {hash(File(root,it))}
        val job=ReconstructionWorker.begin(context)
        try {
            val size=args.getString("size")?.toFloat() ?: .3f
            val out=job.run(root,size,openMvs=true,recoverFrom=source)
            val report=JSONObject(File(out,"photo_report.json").readText())
            assertTrue(report.getBoolean("restoredUnrefinedGeometry"))
            assertFalse(report.getBoolean("refineMesh"))
            assertTrue(report.getDouble("denseSeconds")<1)
            assertTrue(File(out,"textured.glb").length()>1000)
            // The original unrefined mesh contains 127,288 vertices / 253,429
            // faces. More importantly, recovered coordinates stay in the ROI.
            val mesh=ByteBuffer.wrap(File(out,"photo_mesh.stm1").readBytes()).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(0x53544d31,mesh.int)
            val vertices=mesh.int;mesh.int;mesh.int
            val center=report.getJSONArray("center")
            repeat(vertices) {
                repeat(3) { axis -> assertTrue(kotlin.math.abs(mesh.float-center.getDouble(axis))<=size/2+.001) }
            }
            android.util.Log.i("OpenMvsGeometryRecoveryTest","Recovered ${out.absolutePath}: $report")
        } finally {
            job.close()
            hashes.forEach {(name,value)->assertEquals("Original changed: $name",value,hash(File(root,name)))}
        }
    }
}

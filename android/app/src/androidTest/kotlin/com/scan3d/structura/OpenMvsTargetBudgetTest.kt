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
class OpenMvsTargetBudgetTest {
    @Test fun verifyProjectionAndMeasuredMeshPreservation() {
        OpenMvsReconstructor.verifyTargetBudgetNative()
    }

    @Test fun reconstructFullSavedCaptureInWorker() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val args=InstrumentationRegistry.getArguments()
        val scan=requireNotNull(args.getString("scan"))
        require(scan.matches(Regex("scan_[0-9]{8}_[0-9]{6}")))
        val root=File(context.filesDir,scan)
        val size=requireNotNull(args.getString("size")).toFloat()
        // Match the user workflow: a visible activity keeps the bound worker
        // in the foreground CPU scheduling group during a long benchmark.
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val activity=instrumentation.startActivitySync(android.content.Intent(context,MainActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        val awakeFlag=android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        val previousFlags=activity.window.attributes.flags and awakeFlag
        fun hash(file:File)=if(file.isFile) MessageDigest.getInstance("SHA-256").digest(file.readBytes()).toList() else null
        val names=listOf("mesh.stm1","cloud.stc1","photo_mesh.stm1","photo_cloud.stc1","latest_reconstruction.json")
        val originals=names.associateWith {hash(File(root,it))}
        val job=ReconstructionWorker.begin(activity)
        instrumentation.runOnMainSync {assertTrue(activity.window.attributes.flags and awakeFlag!=0)}
        try {
            val out=job.run(root,size,openMvs=true)
            val report=JSONObject(File(out,"photo_report.json").readText())
            assertFalse(report.getBoolean("mobileSurface"))
            assertFalse(report.getBoolean("refineMesh"))
            assertEquals(report.getInt("depthReferenceFrames"),report.getInt("depthVolumeMasks"))
            assertTrue(report.getDouble("targetTwoViewCoverage")>=.995)
            assertEquals("stable-anchors-v3",report.getString("fullPipelineVersion"))
            if(report.getInt("targetSparseTracks").toDouble()/report.getInt("allTargetSparseTracks")<.6) {
                assertEquals(report.getInt("frames"),report.getInt("depthReferenceFrames"))
            }
            assertTrue(report.getDouble("depthActivePixelRatio") in 0.0..1.0)
            assertTrue(report.getInt("triangles")>1000)
            assertTrue(File(out,"textured.glb").length()>1000)
            assertEquals("complete",JSONObject(File(out,"openmvs_status.json").readText()).getString("phase"))
            android.util.Log.i("OpenMvsTargetBudgetTest","Full result ${out.absolutePath}: $report")
        } finally {
            job.close()
            instrumentation.runOnMainSync {assertEquals(previousFlags,activity.window.attributes.flags and awakeFlag)}
            originals.forEach {(name,value)->assertEquals("Original changed: $name",value,hash(File(root,name)))}
        }
    }
}

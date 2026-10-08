package com.scan3d.structura

import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(AndroidJUnit4::class)
class ReconstructionCancellationTest {
    @Test fun cancelDepthAndRestartWithoutChangingOriginals() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val args=InstrumentationRegistry.getArguments()
        val root=File(context.filesDir,args.getString("scan") ?: "scan_20261006_045447")
        val size=args.getString("size")?.toFloat() ?: .3f
        val mainPid=Process.myPid()
        fun digest(file:File)=if(file.isFile)MessageDigest.getInstance("SHA-256").digest(file.readBytes()).toList() else null
        val names=listOf("mesh.stm1","cloud.stc1","photo_mesh.stm1","photo_cloud.stc1","latest_reconstruction.json","rgb/frame_00000.jpg")
        val originals=names.associateWith { digest(File(root,it)) }
        try {
            for(targetPhase in listOf("dense","preparing")) {
                val job=ReconstructionWorker.begin(context)
                val ready=CountDownLatch(1)
                val error=AtomicReference<Throwable?>()
                val thread=Thread {
                    try { job.run(root,size,openMvs=true,onPhase={if(it==targetPhase)ready.countDown()}) }
                    catch(e:Throwable) {error.set(e)}
                }
                thread.start()
                try {
                    assertTrue("Worker did not reach $targetPhase",ready.await(90,TimeUnit.SECONDS))
                    if(targetPhase=="dense")Thread.sleep(1000)
                    val started=System.nanoTime()
                    assertTrue(job.cancel())
                    thread.join(5000)
                    assertFalse("Native worker is still running",thread.isAlive)
                    assertTrue(error.get() is ReconstructionCancelledException)
                    assertEquals(mainPid,Process.myPid())
                    android.util.Log.i("ReconstructionCancelTest","Cancelled $targetPhase in ${(System.nanoTime()-started)/1e6} ms; UI pid $mainPid alive")
                } finally { if(thread.isAlive)job.cancel();job.close() }
            }
        } finally {
            originals.forEach { (name,hash) -> assertEquals("Original changed: $name",hash,digest(File(root,name))) }
        }
    }

    @Test fun cancellationBeforeBindingAllowsAnotherJob() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val job=ReconstructionWorker.begin(context)
        try {
            assertTrue(job.cancel())
            try { job.run(File(context.filesDir,"scan_20990101_000000"),.3f);fail("Expected cancellation") }
            catch(e:ReconstructionCancelledException) { }
        } finally {job.close()}
        ReconstructionWorker.begin(context).close()
    }

    @Test fun environmentJobsReturnFilesAndWorkerCanBeReused() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val root=File(context.filesDir,"scan_20990101_000001")
        check(root.mkdir()) { "Synthetic test directory already exists" }
        try {
            val input=ByteBuffer.allocate(36).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(0x31564e45).putInt(0)
            repeat(7){input.putFloat(0f)}
            File(root,"environment_meshing_input.bin").writeBytes(input.array())
            repeat(2) {
                val job=ReconstructionWorker.begin(context)
                try {
                    val out=job.run(root,0f,environment=true)
                    assertEquals(16,File(out,"photo_mesh.stm1").length().toInt())
                    assertEquals(12,File(out,"photo_cloud.stc1").length().toInt())
                    assertEquals("complete",org.json.JSONObject(File(out,"reconstruction_status.json").readText()).getString("phase"))
                } finally {job.close()}
            }
        } finally {
            require(root.canonicalFile.parentFile==context.filesDir.canonicalFile)
            root.deleteRecursively()
        }
    }
}

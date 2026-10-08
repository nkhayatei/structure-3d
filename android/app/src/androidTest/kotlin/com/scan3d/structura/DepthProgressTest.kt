package com.scan3d.structura

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class DepthProgressTest {
    @Test fun completedNativeWorkProducesReadableProgress() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val output=File(context.cacheDir,"depth-progress-fixture-${System.nanoTime()}")
        check(output.mkdir())
        try {
            OpenMvsReconstructor.verifyDepthProgressNative(output.absolutePath)
            val status=JSONObject(File(output,"openmvs_status.json").readText())
            assertEquals("dense",status.getString("phase"))
            assertEquals(999,status.getInt("completed"))
            assertEquals(1000,status.getInt("total"))
            assertEquals(10,status.getInt("workCompleted"))
            assertEquals(10,status.getInt("workTotal"))
            assertEquals(3,status.getInt("pass"))
            assertFalse(File(output,"openmvs_status.tmp").exists())
        } finally { output.deleteRecursively() }
    }
}

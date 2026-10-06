package com.scan3d.structura

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import android.os.ParcelFileDescriptor
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReconstructionPowerTest {
    private fun held(): Boolean {
        val descriptor = InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("dumpsys power")
        val dump = ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { it.readText() }
        return dump.substringAfter("Wake Locks:").substringBefore("Suspend Blockers:")
            .contains("structura:reconstruction")
    }
    @Test fun releasesCpuAfterSuccessAndFailure() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertFalse(held())
        val value = ReconstructionPower.withAwakeCpu(context) { assertTrue(held()); 42 }
        assertEquals(42, value); assertFalse(held())
        try {
            ReconstructionPower.withAwakeCpu(context) { assertTrue(held()); error("synthetic reconstruction failure") }
            fail("Expected failure")
        } catch (expected: IllegalStateException) {
            assertEquals("synthetic reconstruction failure", expected.message)
        }
        assertFalse(held())
    }
}

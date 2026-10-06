package com.scan3d.structura

import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Actual rasterisation of the final printable PDF; no patient photographs. */
@RunWith(AndroidJUnit4::class)
class HeadCapMarkersTest {
    @Test fun undersampledPrintDoesNotInventIds() {
        val bytes=InstrumentationRegistry.getInstrumentation().context.assets
            .open("infant-c32-undersampled.png").use { it.readBytes() }
        val ids=HeadCapMarkers.detectNative(bytes).toSet()
        assertTrue((0..5).toSet().containsAll(ids))
    }
    @Test fun finalPrintSheetMatchesNativeCodebook() {
        val jpeg = InstrumentationRegistry.getInstrumentation().context.assets
            .open("head-cap-print-sheet.png").use { it.readBytes() }
        val ids = HeadCapMarkers.detectNative(jpeg).toSet()
        assertEquals((0..47).toSet(), ids)
    }
    @Test fun infantFabricSmallestAndLargestAllIds() {
        val assets=InstrumentationRegistry.getInstrumentation().context.assets
        for(size in listOf(32,52)) {
            for(panel in 0..7) {
                val bytes=assets.open("infant-c$size-panel$panel.png").use { it.readBytes() }
                assertEquals("C$size panel $panel",(panel*6..panel*6+5).toSet(),HeadCapMarkers.detectNative(bytes).toSet())
            }
            val crown=assets.open("infant-c$size-crown.png").use { it.readBytes() }
            assertEquals(setOf(48),HeadCapMarkers.detectNative(crown).toSet())
        }
    }
}

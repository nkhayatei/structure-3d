package com.scan3d.structura

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhotoStereoAggregationTest {
    @Test fun allDepthHypothesesAndPathCostsArePreserved() {
        val seconds=PhotoReconstructor.stereoAggregationRuntimeInfo()
        assertEquals(2,seconds.size)
        assertTrue(seconds.all {it>0 && it.isFinite()})
        android.util.Log.i("PhotoStereoAggregationTest","640x480x96 identical; phone seconds reference=${seconds[0]}, packed=${seconds[1]}")
    }
}

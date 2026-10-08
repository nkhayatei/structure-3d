package com.scan3d.structura

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** No camera session or saved scan is modified by these device checks. */
@RunWith(AndroidJUnit4::class)
class PhotoFrameSelectionTest {
    @Test fun fiveMinuteRevisitsRetainEveryDistinctView() {
        val width=960;val height=540;val stride=width+32
        val bytes=ByteArray(stride*height)
        for(y in 0 until height)for(x in 0 until width)bytes[y*stride+x]=(25+(x*13+y*17+x*y%37)%200).toByte()
        val plane=YuvPlaneSnapshot(bytes,stride,1)
        val start=System.nanoTime()
        val quality=PhotoFrameQuality.analyze(width,height,plane)
        assertNull(quality.rejection)
        val selector=PhotoKeyframeSelector()
        val ring=(0 until 32).map {i ->
            val a=i*2*Math.PI/32
            floatArrayOf((.3*kotlin.math.sin(a)).toFloat(),0f,(.3*kotlin.math.cos(a)).toFloat(),
                (-kotlin.math.sin(a)).toFloat(),0f,(-kotlin.math.cos(a)).toFloat())
        }
        var rejected=0
        repeat(1200) {i ->
            val view=ring[i%ring.size]
            val slot=selector.propose(view,quality)
            if(slot<0)++rejected else selector.commit(slot,view,quality)
        }
        assertEquals(32,selector.size);assertEquals(1168,rejected)
        assertEquals(12,selector.orbitProgress(floatArrayOf(0f,0f,0f))!!.first)
        val blank=PhotoFrameQuality.analyze(width,height,YuvPlaneSnapshot(ByteArray(stride*height),stride,1))
        assertEquals("underexposed",blank.rejection)
        assertEquals(-1,selector.propose(ring[0],blank))
        android.util.Log.i("PhotoFrameSelectionTest","1200 synthetic candidates: 32 distinct retained, 1168 revisits rejected; elapsed ${(System.nanoTime()-start)/1e6} ms (not camera FPS or reconstruction accuracy)")
    }
}

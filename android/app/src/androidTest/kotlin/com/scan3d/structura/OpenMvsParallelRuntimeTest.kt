package com.scan3d.structura

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OpenMvsParallelRuntimeTest {
    @Test fun nativeParallelismIsEnabledAndBounded() {
        // Also checks an external caller thread, whose OpenMP control variables
        // do not inherit omp_set_num_threads from the reconstruction thread.
        var info: IntArray? = null
        val thread = Thread { info = OpenMvsReconstructor.parallelRuntimeInfo() }
        thread.start()
        thread.join(5000)
        assertArrayEquals(intArrayOf(2, 2, 49_995_000), info)
    }
}

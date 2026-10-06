package com.scan3d.structura

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic inputs only; verifies production reconstruction maths on the phone. */
@RunWith(AndroidJUnit4::class)
class NativePhotoGeometryTest {
    companion object {
        init { System.loadLibrary("opencv_java4"); System.loadLibrary("structura_geometry_test") }
        @JvmStatic private external fun run()
    }
    @Test fun measuredPlanesAndCurves() { run() }
}

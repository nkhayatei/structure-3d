package com.scan3d.structura

/** Detection runs on the RGB worker, never on the AR render thread. */
object HeadCapMarkers {
    init { System.loadLibrary("opencv_java4"); System.loadLibrary("structura_mesher") }
    @JvmStatic external fun detectNative(jpeg: ByteArray): IntArray
}

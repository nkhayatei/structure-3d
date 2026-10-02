package com.sinhaankur.structura

object PointMesher {
    init {
        System.loadLibrary("structura_mesher")
    }

    @JvmStatic external fun init(minX: Float, maxX: Float, minY: Float, maxY: Float, minZ: Float, maxZ: Float, resolution: Float)
    @JvmStatic external fun addPoints(points: FloatArray, count: Int, cameraPos: FloatArray?)
    @JvmStatic external fun extractMesh(): ByteArray
}

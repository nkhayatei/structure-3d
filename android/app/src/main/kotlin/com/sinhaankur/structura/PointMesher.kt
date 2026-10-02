package com.sinhaankur.structura

object PointMesher {
    init {
        System.loadLibrary("structura_mesher")
    }

    external fun init(minX: Float, maxX: Float, minY: Float, maxY: Float, minZ: Float, maxZ: Float, resolution: Float)
    external fun addPoints(points: FloatArray, count: Int)
    external fun extractMesh(): ByteArray
}

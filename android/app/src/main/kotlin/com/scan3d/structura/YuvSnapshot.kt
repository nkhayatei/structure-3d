package com.scan3d.structura

internal data class YuvPlaneSnapshot(val bytes: ByteArray, val rowStride: Int, val pixelStride: Int)

/** Detached planes can be encoded on a worker after the camera Image closes. */
internal class YuvSnapshot(
    val width: Int, val height: Int,
    private val y: YuvPlaneSnapshot,
    private val u: YuvPlaneSnapshot,
    private val v: YuvPlaneSnapshot,
) {
    fun photoQuality(): PhotoFrameQuality = PhotoFrameQuality.analyze(width,height,y)
    fun toNv21(): ByteArray {
        val result = ByteArray(width * height * 3 / 2)
        var offset = 0
        for (row in 0 until height) {
            for (col in 0 until width) {
                result[offset++] = y.bytes[row * y.rowStride + col * y.pixelStride]
            }
        }
        for (row in 0 until height / 2) {
            for (col in 0 until width / 2) {
                result[offset++] = v.bytes[row * v.rowStride + col * v.pixelStride]
                result[offset++] = u.bytes[row * u.rowStride + col * u.pixelStride]
            }
        }
        return result
    }
}

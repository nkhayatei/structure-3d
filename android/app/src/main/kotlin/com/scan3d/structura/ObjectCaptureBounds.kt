package com.scan3d.structura

import kotlin.math.abs

/** A fixed world-space selection. It never follows the moving camera. */
data class ObjectCaptureBounds(val x: Float, val y: Float, val z: Float, val size: Float) {
    fun contains(px: Float, py: Float, pz: Float): Boolean {
        val half = size / 2f
        return px.isFinite() && py.isFinite() && pz.isFinite() &&
            abs(px - x) <= half && abs(py - y) <= half && abs(pz - z) <= half
    }
}

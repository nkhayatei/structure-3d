package com.scan3d.structura

import kotlin.math.floor

/** Bounded primitive voxel map. Repeat measurements refine existing cells. */
internal class ScanPointStore(val capacity: Int, val voxelSize: Float) {
    val positions = FloatArray(capacity * 3)
    val origins = FloatArray(capacity * 3)
    private val observations = IntArray(capacity)
    private val keys = LongArray(capacity * 2 + 1)
    private val slots = IntArray(keys.size) { -1 }
    private var zeroIndex = -1
    var count = 0
        private set
    var revision = 0L
        private set

    fun observe(x: Float, y: Float, z: Float, ox: Float, oy: Float, oz: Float): Boolean {
        if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return false
        val ix = floor(x / voxelSize).toLong()
        val iy = floor(y / voxelSize).toLong()
        val iz = floor(z / voxelSize).toLong()
        val key = ((ix and 0x1fffffL) shl 42) or
            ((iy and 0x1fffffL) shl 21) or (iz and 0x1fffffL)
        var slot = -1
        var index: Int
        if (key == 0L) {
            index = zeroIndex
        } else {
            slot = (key.hashCode() and Int.MAX_VALUE) % keys.size
            while (slots[slot] >= 0 && keys[slot] != key) slot = (slot + 1) % keys.size
            index = slots[slot]
        }
        val added = index < 0
        if (added) {
            if (count == capacity) return false
            index = count++
            if (key == 0L) zeroIndex = index else {
                keys[slot] = key
                slots[slot] = index
            }
        }
        val p = index * 3
        // Cap history so later, better observations still influence the result.
        val n = (observations[index] + 1).coerceAtMost(16)
        val alpha = 1f / n
        positions[p] += (x - positions[p]) * alpha
        positions[p + 1] += (y - positions[p + 1]) * alpha
        positions[p + 2] += (z - positions[p + 2]) * alpha
        // Retain an actual camera origin, favouring the closer view. Averaging
        // origins from opposite sides would invent an invalid ray for meshing.
        val oldDistance = distanceSquared(positions[p], positions[p + 1], positions[p + 2],
            origins[p], origins[p + 1], origins[p + 2])
        val newDistance = distanceSquared(x, y, z, ox, oy, oz)
        if (added || newDistance < oldDistance) {
            origins[p] = ox; origins[p + 1] = oy; origins[p + 2] = oz
        }
        observations[index] = n
        revision++
        return added
    }

    private fun distanceSquared(x: Float, y: Float, z: Float, ox: Float, oy: Float, oz: Float): Float {
        val dx = x - ox; val dy = y - oy; val dz = z - oz
        return dx * dx + dy * dy + dz * dz
    }

    fun clear() {
        slots.fill(-1)
        observations.fill(0)
        positions.fill(0f)
        zeroIndex = -1
        count = 0
        revision++
    }
}

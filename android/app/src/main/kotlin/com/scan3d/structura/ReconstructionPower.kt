package com.scan3d.structura

import android.content.Context
import android.os.PowerManager

/** Prevent CPU suspend during an active local job, without turning on the screen. */
object ReconstructionPower {
    fun <T> withAwakeCpu(context: Context, block: () -> T): T {
        val manager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val lock = manager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "structura:reconstruction")
        lock.setReferenceCounted(false)
        lock.acquire(20 * 60 * 1000L)
        try { return block() }
        finally { if (lock.isHeld) lock.release() }
    }
}

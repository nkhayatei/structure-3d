package com.scan3d.structura

import android.content.Context
import android.os.PowerManager

/** Prevent CPU suspend during an active local job, without turning on the screen. */
object ReconstructionPower {
    fun <T> withAwakeCpu(context: Context, block: () -> T): T {
        val manager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val lock = manager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "structura:reconstruction")
        lock.setReferenceCounted(false)
        // Job completion releases it in finally; cancellation terminates the
        // isolated process, which also releases its locks. A long job must not
        // silently lose CPU wakefulness after the former 20-minute timeout.
        lock.acquire()
        try { return block() }
        finally { if (lock.isHeld) lock.release() }
    }
}

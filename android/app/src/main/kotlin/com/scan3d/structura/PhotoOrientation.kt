package com.scan3d.structura

import kotlin.math.atan2
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Display metadata only; reconstruction keeps physical-camera image axes. */
internal object PhotoOrientation {
    fun quarterTurnDegrees(x: Float, y: Float): Int {
        if (!x.isFinite() || !y.isFinite() || x*x+y*y < .01f) return 0
        val turns = (atan2(y.toDouble(), x.toDouble()) / (Math.PI / 2)).roundToInt()
        return ((turns % 4 + 4) % 4) * 90
    }

    // Legacy captures did not record display orientation. In a Y-up scan frame,
    // choose the quarter turn that places projected gravity downward. Near a
    // vertical optical axis gravity cannot determine roll; retain orientation.
    fun legacyDegrees(qx: Double, qy: Double, qz: Double, qw: Double): Int {
        val length = sqrt(qx*qx + qy*qy + qz*qz + qw*qw)
        if (!length.isFinite() || length < .01) return 0
        val x=qx/length;val y=qy/length;val z=qz/length;val w=qw/length
        val downX = -(2*x*y + 2*z*w)
        val downY = 1 - 2*(x*x + z*z) // image Y points down
        if (downX*downX + downY*downY < .04) return 0
        return quarterTurnDegrees(downY.toFloat(), downX.toFloat())
    }
}

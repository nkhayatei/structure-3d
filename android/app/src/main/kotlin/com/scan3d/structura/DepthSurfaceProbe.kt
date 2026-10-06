package com.scan3d.structura

import com.google.ar.core.DepthPoint
import com.google.ar.core.Frame
import com.google.ar.core.TrackingState
import kotlin.math.abs
import kotlin.math.sqrt

/** ARCore computed-depth surface estimate, independently labelled from raw confidence depth. */
internal class DepthSurfaceProbe {
    data class Sample(val meters: Float, val world: FloatArray)
    private var depthTimestamp=-1L
    private var freshAt=-1L
    private var steadySince=-1L
    private var previous=0f
    private var observations=0
    var status="waiting"
        private set

    fun reset() { depthTimestamp=-1;freshAt=-1;steadySince=-1;observations=0 }

    fun sample(frame: Frame, width: Int, height: Int, now: Long): Sample? {
        if(width<2 || height<2 || frame.camera.trackingState!=TrackingState.TRACKING) {
            reset();status="trackingLost";return null
        }
        try {
            val timestamp=frame.acquireDepthImage16Bits().use { it.timestamp }
            if(timestamp!=depthTimestamp) { depthTimestamp=timestamp;freshAt=now }
            if(timestamp<=0 || freshAt<0 || now-freshAt>700)return reject("staleDepth")
            val x=width*.5f;val y=height*.5f
            val delta=maxOf(4f,minOf(width,height)*.01f)
            fun hit(px: Float,py: Float): Sample? {
                // Never substitute a table plane, feature point or InstantPlacement
                // approximate-distance result for the surface under the crosshair.
                val result=frame.hitTest(px,py).firstOrNull {
                    it.trackable is DepthPoint && it.trackable.trackingState==TrackingState.TRACKING
                } ?: return null
                val world=result.hitPose.translation
                val local=frame.camera.pose.inverse().transformPoint(world)
                val meters=sqrt(local.sumOf { (it*it).toDouble() }).toFloat()
                return if(meters.isFinite() && meters in .08f..5f)Sample(meters,world) else null
            }
            val center=hit(x,y) ?: return reject("noCenterDepthHit")
            val hits=listOfNotNull(center,hit(x-delta,y),hit(x+delta,y),hit(x,y-delta),hit(x,y+delta))
            if(!SurfaceDepthConsensus.supported(center.meters,hits.map { it.meters }))return reject("mixedSurface")
            if(steadySince<0 || abs(center.meters-previous)>maxOf(.02f,center.meters*.05f)) {
                steadySince=now;observations=0
            }
            previous=center.meters;observations++
            val stable=observations>=3 && now-steadySince>=500
            status=if(stable)"accepted" else "settling"
            return if(stable)center else null
        } catch(e: Exception) { return reject(e.javaClass.simpleName) }
    }
    private fun reject(reason: String): Sample? { status=reason;steadySince=-1;observations=0;return null }
}

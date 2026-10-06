package com.scan3d.structura

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.sqrt

/** Centre must agree with at least two neighbouring depth rays; discard edge/background outliers. */
internal object SurfaceDepthConsensus {
    fun supported(center: Float, distances: List<Float>): Boolean =
        center.isFinite() && center in .08f..5f && distances.count {
            it.isFinite() && it in .08f..5f && abs(it-center)<=maxOf(.015f,center*.04f)
        }>=3
}

/** Only confident measured surface depth. No lens-position-as-distance or synthetic hit test. */
internal object TargetDepthSampler {
    data class Sample(val meters: Float, val x: Float, val y: Float, val z: Float, val spread: Float)

    fun sample(depth: ByteBuffer, confidence: ByteBuffer, width: Int, height: Int,
               depthRow: Int, depthPixel: Int, confidenceRow: Int, confidencePixel: Int,
               fx: Float, fy: Float, cx: Float, cy: Float, u: Float, v: Float): Sample? {
        if(width<=0 || height<=0 || depthPixel<2 || confidencePixel<1 || depthRow<=0 || confidenceRow<=0 ||
           !fx.isFinite() || !fy.isFinite() || fx<=0 || fy<=0 || !u.isFinite() || !v.isFinite() ||
           u !in 0f..1f || v !in 0f..1f || !cx.isFinite() || !cy.isFinite())return null
        val tx=(u*width).toInt().coerceIn(0,width-1);val ty=(v*height).toInt().coerceIn(0,height-1)
        val values=ArrayList<Float>(49)
        val central=ArrayList<Float>(9)
        var total=0
        for(y in maxOf(0,ty-3)..minOf(height-1,ty+3))for(x in maxOf(0,tx-3)..minOf(width-1,tx+3)) {
            total++
            val di=y*depthRow+x*depthPixel;val ci=y*confidenceRow+x*confidencePixel
            if(di<0 || ci<0 || di+1>=depth.limit() || ci>=confidence.limit())continue
            if((confidence[ci].toInt() and 255)<160)continue
            val mm=(depth[di].toInt() and 255) or ((depth[di+1].toInt() and 255) shl 8)
            if(mm in 80..5000) {
                values.add(mm*.001f)
                if(abs(x-tx)<=1 && abs(y-ty)<=1)central.add(mm*.001f)
            }
        }
        if(values.size<maxOf(9,total/3))return null
        values.sort()
        val z=values[values.size/2];val spread=values[values.size*3/4]-values[values.size/4]
        // Reject edges/background mixtures rather than averaging two unrelated surfaces.
        if(spread>maxOf(.015f,z*.04f))return null
        if(central.count { abs(it-z)<=maxOf(.015f,z*.04f) }<3)return null
        val x=(tx-cx)*z/fx;val y=(cy-ty)*z/fy
        return Sample(sqrt(x*x+y*y+z*z),x,y,-z,spread)
    }
}

/** Relative capture-distance guidance with filtering, hysteresis and explicit expiry. */
internal class CaptureDistanceGuide {
    var reference: Float? = null
        private set
    var lower: Float? = null
        private set
    var upper: Float? = null
        private set
    var referenceSource: String? = null
        private set
    private var source="confidentRawDepth"
    private var filtered: Float? = null
    private var updatedAt = -1L
    private var state = "waiting"
    private var steadySince = -1L
    private var previous = 0f
    var stable = false
        private set

    fun reset() { reference=null;lower=null;upper=null;referenceSource=null;filtered=null;updatedAt=-1;state="waiting";steadySince=-1;stable=false }
    fun invalidate() { filtered=null;updatedAt=-1;steadySince=-1;stable=false }
    fun observe(meters: Float, now: Long, measurementSource: String = "confidentRawDepth") {
        if(!meters.isFinite() || meters !in .08f..5f)return
        source=measurementSource
        if(updatedAt<0 || now-updatedAt>700) { filtered=meters;steadySince=now }
        else {
            if(abs(meters-previous)>maxOf(.015f,meters*.04f))steadySince=now
            filtered=filtered!!*.65f+meters*.35f
        }
        previous=meters;updatedAt=now
        stable=steadySince>=0 && now-steadySince>=500
    }
    fun lockReference(now: Long): Boolean {
        val d=current(now) ?: return false
        reference=d
        referenceSource=source
        // This is a distance-maintenance band, not a calibrated optical depth of field.
        val tolerance=maxOf(.025f,d*.12f)
        lower=maxOf(.08f,d-tolerance);upper=minOf(5f,d+tolerance)
        state="good"
        return true
    }
    fun current(now: Long): Float? = filtered?.takeIf { updatedAt>=0 && now-updatedAt in 0..700 }
    fun event(now: Long, tracking: Boolean, targetVisible: Boolean = true): Map<String,Any?> {
        val d=if(tracking && targetVisible)current(now) else null
        state=when {
            !tracking -> "trackingLost"
            !targetVisible -> "targetLost"
            d==null -> "waiting"
            reference==null -> "measuring"
            state=="tooClose" && d<lower!!+.008f -> "tooClose"
            state=="tooFar" && d>upper!!-.008f -> "tooFar"
            d<lower!! -> "tooClose"
            d>upper!! -> "tooFar"
            else -> "good"
        }
        return mapOf("distanceMeters" to d,"distanceReferenceMeters" to reference,
            "distanceMinMeters" to lower,"distanceMaxMeters" to upper,"distanceState" to state,
            "distanceSource" to (if(d!=null)source else null),
            "distanceStable" to (d!=null && stable))
    }
}

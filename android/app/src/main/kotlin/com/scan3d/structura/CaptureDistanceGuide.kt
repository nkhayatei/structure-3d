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

/** The reference is one surface point, not the centre of the selected cube. */
internal object GuidanceSurfaceBounds {
    fun compatible(first: FloatArray, measured: FloatArray, side: Float?): Boolean {
        if(first.size!=3 || measured.size!=3 || first.any { !it.isFinite() } || measured.any { !it.isFinite() })return false
        // An environment capture intentionally moves between different surfaces.
        if(side==null)return true
        if(!side.isFinite() || side<=0f)return false
        val distance=sqrt(first.indices.sumOf { i ->
            val delta=(measured[i]-first[i]).toDouble();delta*delta
        })
        // Any two points inside a cube can be a full space diagonal apart.
        return distance<=sqrt(3.0)*side+.03
    }
}

/** Only confident measured surface depth. No lens-position-as-distance or synthetic hit test. */
internal object TargetDepthSampler {
    data class Sample(val meters: Float, val x: Float, val y: Float, val z: Float, val spread: Float)

    fun sample(depth: ByteBuffer, confidence: ByteBuffer, width: Int, height: Int,
               depthRow: Int, depthPixel: Int, confidenceRow: Int, confidencePixel: Int,
               fx: Float, fy: Float, cx: Float, cy: Float, u: Float, v: Float): Sample? =
        sampleSurface(depth, confidence, width, height, depthRow, depthPixel, confidenceRow, confidencePixel,
            fx, fy, cx, cy, u, v)

    /** Computed depth is an estimate; use the same centre/edge checks, without inventing confidence. */
    fun computed(depth: ByteBuffer, width: Int, height: Int, depthRow: Int, depthPixel: Int,
                 fx: Float, fy: Float, cx: Float, cy: Float, u: Float, v: Float): Sample? =
        sampleSurface(depth, null, width, height, depthRow, depthPixel, 0, 0, fx, fy, cx, cy, u, v)

    /** Only for a separately established target: preserve a supported foreground
     * edge rather than requiring background and foreground to share one median. */
    fun computedSelected(depth: ByteBuffer, width: Int, height: Int, depthRow: Int, depthPixel: Int,
                         fx: Float, fy: Float, cx: Float, cy: Float, u: Float, v: Float): Sample? =
        sampleSurface(depth, null, width, height, depthRow, depthPixel, 0, 0, fx, fy, cx, cy, u, v, true)

    /** Smoothed depth can fill an entirely unmeasured foreground with background
     * estimates. Numeric range guidance needs local measured support, not only a
     * visually smooth computed patch. This does not require a raw center pixel. */
    fun measuredSupport(depth: ByteBuffer, confidence: ByteBuffer, width: Int, height: Int,
                        depthRow: Int, depthPixel: Int, confidenceRow: Int, confidencePixel: Int,
                        u: Float, v: Float): List<Float> {
        if(width<=0 || height<=0 || depthRow<=0 || depthPixel<2 || confidenceRow<=0 || confidencePixel<1 ||
           !u.isFinite() || !v.isFinite() || u !in 0f..1f || v !in 0f..1f)return emptyList()
        val tx=(u*width).toInt().coerceIn(0,width-1);val ty=(v*height).toInt().coerceIn(0,height-1)
        val values=ArrayList<Float>(49)
        for(y in maxOf(0,ty-3)..minOf(height-1,ty+3))for(x in maxOf(0,tx-3)..minOf(width-1,tx+3)) {
            val di=y*depthRow+x*depthPixel;val ci=y*confidenceRow+x*confidencePixel
            if(di<0 || ci<0 || di+1>=depth.limit() || ci>=confidence.limit() ||
               (confidence[ci].toInt() and 255)<128)continue
            val mm=(depth[di].toInt() and 255) or ((depth[di+1].toInt() and 255) shl 8)
            if(mm in 80..5000)values.add(mm*.001f)
        }
        return values
    }

    fun computedSupported(sample: Sample, measurements: List<Float>): Boolean {
        val axial=-sample.z
        return axial.isFinite() && axial>0f && measurements.count {
            it.isFinite() && it in .08f..5f && abs(it-axial)<=maxOf(.03f,axial*.1f)
        }>=3
    }

    private fun sampleSurface(depth: ByteBuffer, confidence: ByteBuffer?, width: Int, height: Int,
                              depthRow: Int, depthPixel: Int, confidenceRow: Int, confidencePixel: Int,
                              fx: Float, fy: Float, cx: Float, cy: Float, u: Float, v: Float,
                              selectedCenter: Boolean = false): Sample? {
        if(width<=0 || height<=0 || depthPixel<2 || depthRow<=0 ||
           (confidence!=null && (confidencePixel<1 || confidenceRow<=0)) ||
           !fx.isFinite() || !fy.isFinite() || fx<=0 || fy<=0 || !u.isFinite() || !v.isFinite() ||
           u !in 0f..1f || v !in 0f..1f || !cx.isFinite() || !cy.isFinite())return null
        val tx=(u*width).toInt().coerceIn(0,width-1);val ty=(v*height).toInt().coerceIn(0,height-1)
        fun read(x: Int, y: Int): Float? {
            val di=y*depthRow+x*depthPixel
            if(di<0 || di+1>=depth.limit())return null
            if(confidence!=null) {
                val ci=y*confidenceRow+x*confidencePixel
                if(ci<0 || ci>=confidence.limit() || (confidence[ci].toInt() and 255)<160)return null
            }
            val mm=(depth[di].toInt() and 255) or ((depth[di+1].toInt() and 255) shl 8)
            return if(mm in 80..5000)mm*.001f else null
        }
        // Neighbours must not replace a missing/low-confidence foreground at the reticle.
        val center=read(tx,ty) ?: return null
        val values=ArrayList<Float>(49)
        val central=ArrayList<Float>(9)
        var total=0
        for(y in maxOf(0,ty-3)..minOf(height-1,ty+3))for(x in maxOf(0,tx-3)..minOf(width-1,tx+3)) {
            total++
            val value=read(x,y) ?: continue
            values.add(value)
            if(abs(x-tx)<=1 && abs(y-ty)<=1)central.add(value)
        }
        if(values.size<maxOf(9,total/3))return null
        if(selectedCenter) {
            val tolerance=maxOf(.015f,center*.04f)
            values.removeAll { abs(it-center)>tolerance }
            if(values.size<maxOf(9,total/5) || central.count { abs(it-center)<=tolerance }<3)return null
        }
        values.sort()
        val z=values[values.size/2];val spread=values[values.size*3/4]-values[values.size/4]
        // Reject edges/background mixtures rather than averaging two unrelated surfaces.
        if(spread>maxOf(.015f,z*.04f))return null
        if(abs(center-z)>maxOf(.015f,z*.04f))return null
        if(central.count { abs(it-z)<=maxOf(.015f,z*.04f) }<3)return null
        val x=(tx-cx)*z/fx;val y=(cy-ty)*z/fy
        return Sample(sqrt(x*x+y*y+z*z),x,y,-z,spread)
    }
}

internal object GuidanceDepthTiming {
    // Computed depth can be returned from an earlier frame; raw depth is explicitly
    // reprojected to the current camera even when its observation timestamp repeats.
    fun computedCurrent(frameTimestamp: Long, depthTimestamp: Long): Boolean =
        // The device returned current computed images with ~1 ms positive image
        // clock skew. Allow a small skew, not an actual future camera frame.
        frameTimestamp>0 && depthTimestamp>0 && frameTimestamp-depthTimestamp in -5_000_000L..150_000_000L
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
    /** A brief depth hole keeps the last reading until its TTL, but cannot establish a reference. */
    fun missing() { steadySince=-1;stable=false }
    fun observe(meters: Float, now: Long, measurementSource: String = "confidentRawDepth") {
        if(!meters.isFinite() || meters !in .08f..5f)return
        val changedSurface=source!=measurementSource && filtered!=null &&
            abs(meters-filtered!!)>maxOf(.04f,meters*.1f)
        source=measurementSource
        if(updatedAt<0 || now-updatedAt>700 || changedSurface) { filtered=meters;steadySince=now;previous=meters }
        else {
            // Check displacement across the whole settling window, not just one
            // frame: slow continuous approach must not count as holding still.
            if(steadySince<0 || abs(meters-previous)>maxOf(.015f,meters*.04f)) {
                steadySince=now;previous=meters
            }
            filtered=filtered!!*.65f+meters*.35f
        }
        updatedAt=now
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
    fun event(now: Long, tracking: Boolean, surfaceCompatible: Boolean = true): Map<String,Any?> {
        val d=if(tracking && surfaceCompatible)current(now) else null
        state=when {
            !tracking -> "trackingLost"
            !surfaceCompatible -> "surfaceUncertain"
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

package com.scan3d.structura

import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import com.google.ar.core.TrackingState
import kotlin.math.abs

/** Current-frame crosshair depth. Shared by capture and the interactive camera test. */
internal class DepthSurfaceProbe {
    data class Sample(val meters: Float, val world: FloatArray, val source: String)
    private var lastFrameTimestamp=-1L
    private var lastRawTimestamp=-1L
    var status="waiting"
        private set
    var reprojectedSamples=0
        private set

    fun reset() { lastFrameTimestamp=-1;lastRawTimestamp=-1;reprojectedSamples=0;status="waiting" }

    fun sample(frame: Frame, width: Int, height: Int, now: Long,
               acceptTarget: ((FloatArray)->Boolean)? = null): Sample? {
        if(width<2 || height<2 || now<0 || frame.camera.trackingState!=TrackingState.TRACKING) {
            reset();status="trackingLost";return null
        }
        if(frame.timestamp<=0 || frame.timestamp==lastFrameTimestamp) {
            status="noNewCameraFrame";return null
        }
        lastFrameTimestamp=frame.timestamp
        val k=frame.camera.textureIntrinsics;val dims=k.imageDimensions
        val offsets=if(acceptTarget==null)floatArrayOf(0f,0f) else
            floatArrayOf(0f,0f, -.02f,0f, .02f,0f, 0f,-.02f, 0f,.02f,
                -.02f,-.02f, .02f,-.02f, -.02f,.02f, .02f,.02f)
        val uv=FloatArray(offsets.size)
        val view=FloatArray(offsets.size) { .5f+offsets[it] }
        frame.transformCoordinates2d(Coordinates2d.VIEW_NORMALIZED,view,
            Coordinates2d.TEXTURE_NORMALIZED,uv)
        val raw=arrayOfNulls<TargetDepthSampler.Sample>(uv.size/2)
        val computed=arrayOfNulls<TargetDepthSampler.Sample>(uv.size/2)
        val support=Array(uv.size/2) { emptyList<Float>() }
        val pose=frame.camera.pose
        fun permitted(sample: TargetDepthSampler.Sample?): TargetDepthSampler.Sample? = sample?.takeIf {
            acceptTarget==null || acceptTarget(pose.transformPoint(floatArrayOf(it.x,it.y,it.z)))
        }
        var reprojected=false
        try {
            frame.acquireRawDepthImage16Bits().use { depth ->
                reprojected=depth.timestamp==lastRawTimestamp
                lastRawTimestamp=depth.timestamp
                frame.acquireRawDepthConfidenceImage().use { confidence ->
                    if(confidence.width==depth.width && confidence.height==depth.height) {
                        val sx=depth.width.toFloat()/dims[0];val sy=depth.height.toFloat()/dims[1]
                        val dp=depth.planes[0];val cp=confidence.planes[0]
                        // A repeated raw observation timestamp still has CURRENT-camera
                        // reprojection. Expiry belongs to the camera frame, not this timestamp.
                        for(i in raw.indices) {
                            support[i]=TargetDepthSampler.measuredSupport(dp.buffer,cp.buffer,depth.width,depth.height,
                                dp.rowStride,dp.pixelStride,cp.rowStride,cp.pixelStride,uv[i*2],uv[i*2+1])
                            raw[i]=permitted(TargetDepthSampler.sample(dp.buffer,cp.buffer,depth.width,depth.height,
                            dp.rowStride,dp.pixelStride,cp.rowStride,cp.pixelStride,
                            k.focalLength[0]*sx,k.focalLength[1]*sy,k.principalPoint[0]*sx,
                            k.principalPoint[1]*sy,uv[i*2],uv[i*2+1]))
                        }
                    }
                }
            }
        } catch(_: Exception) { /* Computed depth remains independently available. */ }
        status="noCenterDepth"
        try {
            frame.acquireDepthImage16Bits().use { depth ->
                if(GuidanceDepthTiming.computedCurrent(frame.timestamp,depth.timestamp)) {
                    val sx=depth.width.toFloat()/dims[0];val sy=depth.height.toFloat()/dims[1]
                    val dp=depth.planes[0]
                    for(i in computed.indices)computed[i]=permitted(if(acceptTarget!=null)
                        TargetDepthSampler.computedSelected(dp.buffer,depth.width,depth.height,
                        dp.rowStride,dp.pixelStride,k.focalLength[0]*sx,k.focalLength[1]*sy,
                        k.principalPoint[0]*sx,k.principalPoint[1]*sy,uv[i*2],uv[i*2+1]) else
                        TargetDepthSampler.computed(dp.buffer,depth.width,depth.height,
                        dp.rowStride,dp.pixelStride,k.focalLength[0]*sx,k.focalLength[1]*sy,
                        k.principalPoint[0]*sx,k.principalPoint[1]*sy,uv[i*2],uv[i*2+1]))
                } else status="staleComputedDepth"
            }
        } catch(_: Exception) { /* Never substitute a plane/background hit or lens position. */ }
        for(i in raw.indices) {
            val r=raw[i];val c=computed[i]
            if(r!=null && c!=null && abs(r.meters-c.meters)>maxOf(.04f,minOf(r.meters,c.meters)*.1f)) {
                status="conflictingDepth";continue
            }
            if(r==null && c!=null && !TargetDepthSampler.computedSupported(c,support[i])) {
                status="unconfirmedComputedDepth";continue
            }
            val selected=r ?: c ?: continue
            val source=if(r!=null)"confidentRawDepth" else "arcoreComputedDepthSurface"
            if(r!=null && reprojected)reprojectedSamples++
            status=if(r!=null)"acceptedRaw" else "acceptedComputed"
            return Sample(selected.meters,pose.transformPoint(
                floatArrayOf(selected.x,selected.y,selected.z)),source)
        }
        return null
    }
}

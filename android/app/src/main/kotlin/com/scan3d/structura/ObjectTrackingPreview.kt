package com.scan3d.structura

import java.nio.FloatBuffer
import java.nio.ByteBuffer
import kotlin.math.abs

/** Estimated depth and sparse tracking points for live feedback, never meshing. */
internal class ObjectTrackingPreview {
    val store = ScanPointStore(25_000, .003f)
    var bounds: ObjectCaptureBounds? = null
        private set
    private val depths = FloatArray(4_000)
    var hasDepthPreview = false
        private set
    var observedFeatures = 0
        private set
    var acceptedDepthPixels = 0
        private set
    fun clear() { store.clear(); bounds = null; hasDepthPreview=false;observedFeatures=0;acceptedDepthPixels=0 }

    fun updateDepth(buffer: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int,
                    fx: Float, fy: Float, cx: Float, cy: Float, targetU: Float, targetV: Float,
                    cameraToLocal: FloatArray, size: Float) {
        acceptedDepthPixels=0
        if(width<=0 || height<=0 || rowStride<=0 || pixelStride<2 ||
            !fx.isFinite() || !fy.isFinite() || fx<=0f || fy<=0f || !targetU.isFinite() || !targetV.isFinite())return
        fun depthAt(x: Int,y: Int): Float {
            val index=y*rowStride+x*pixelStride
            if(index<0 || index+1>=buffer.limit())return 0f
            val mm=(buffer[index].toInt() and 255) or ((buffer[index+1].toInt() and 255) shl 8)
            return if(mm in 80..2000)mm*.001f else 0f
        }
        if(!hasDepthPreview) {
            val tx=(targetU*width).toInt().coerceIn(0,width-1)
            val ty=(targetV*height).toInt().coerceIn(0,height-1)
            var count=0
            for(y in maxOf(0,ty-3)..minOf(height-1,ty+3))
                for(x in maxOf(0,tx-3)..minOf(width-1,tx+3)) {
                    val d=depthAt(x,y);if(d>0f)depths[count++]=d
                }
            if(count<5)return
            java.util.Arrays.sort(depths,0,count)
            val z=depths[count/2]
            if(depths[count*3/4]-depths[count/4]>maxOf(.04f,z*.08f))return
            val x=(tx-cx)*z/fx;val y=(cy-ty)*z/fy
            bounds=ObjectCaptureBounds(component(cameraToLocal,0,x,y,-z),
                component(cameraToLocal,1,x,y,-z),component(cameraToLocal,2,x,y,-z),size)
            // Replace an uncertain sparse-feature seed with the centre depth estimate.
            store.clear()
            hasDepthPreview=true
        }
        val selection=bounds!!
        val step=maxOf(1,(maxOf(width,height)+79)/80) // At most 80x80 estimated samples.
        var y=0
        while(y<height) {
            var x=0
            while(x<width) {
                val z=depthAt(x,y)
                if(z>0f) {
                    val px=(x-cx)*z/fx;val py=(cy-y)*z/fy
                    val lx=component(cameraToLocal,0,px,py,-z)
                    val ly=component(cameraToLocal,1,px,py,-z)
                    val lz=component(cameraToLocal,2,px,py,-z)
                    if(selection.contains(lx,ly,lz)) {
                        store.observe(lx,ly,lz,cameraToLocal[12],cameraToLocal[13],cameraToLocal[14])
                        acceptedDepthPixels++
                    }
                }
                x+=step
            }
            y+=step
        }
    }

    // ARCore points are world x/y/z/confidence. Matrices are column-major.
    fun update(points: FloatBuffer, worldToLocal: FloatArray, worldToCamera: FloatArray,
               cameraToLocal: FloatArray, size: Float) {
        val start = points.position()
        val end = minOf(points.limit(), start + 4 * depths.size)
        observedFeatures=(end-start)/4
        if (bounds == null) {
            var count = 0
            var i = start
            while (i + 3 < end) {
                val x=points[i]; val y=points[i+1]; val z=points[i+2]; val confidence=points[i+3]
                if(x.isFinite() && y.isFinite() && z.isFinite() && confidence.isFinite() && confidence>=.5f) {
                    val depth = -component(worldToCamera, 2, x,y,z)
                    val cx = component(worldToCamera, 0, x,y,z)
                    val cy = component(worldToCamera, 1, x,y,z)
                    if(depth in .08f..2f && abs(cx)<depth*.25f && abs(cy)<depth*.25f) depths[count++]=depth
                }
                i+=4
            }
            if(count<3)return
            java.util.Arrays.sort(depths, 0, count)
            // A supported foreground cluster avoids letting distant walls dominate.
            var depth=0f
            for(a in 0 until count) {
                var b=a+1
                while(b<count && depths[b]-depths[a]<maxOf(.015f,depths[a]*.08f))b++
                if(b-a>=3) { depth=depths[(a+b-1)/2];break }
            }
            if(depth==0f)return
            bounds=ObjectCaptureBounds(cameraToLocal[12]-cameraToLocal[8]*depth,
                cameraToLocal[13]-cameraToLocal[9]*depth,
                cameraToLocal[14]-cameraToLocal[10]*depth,size)
        }
        val selection = bounds!!
        var i=start
        while(i+3<end) {
            val x=points[i];val y=points[i+1];val z=points[i+2];val confidence=points[i+3]
            if(confidence.isFinite() && confidence>=.5f) {
                val lx=component(worldToLocal,0,x,y,z)
                val ly=component(worldToLocal,1,x,y,z)
                val lz=component(worldToLocal,2,x,y,z)
                if(selection.contains(lx,ly,lz))store.observe(lx,ly,lz,cameraToLocal[12],cameraToLocal[13],cameraToLocal[14])
            }
            i+=4
        }
    }

    private fun component(m: FloatArray, row: Int, x: Float, y: Float, z: Float) =
        m[row]*x + m[row+4]*y + m[row+8]*z + m[row+12]
}

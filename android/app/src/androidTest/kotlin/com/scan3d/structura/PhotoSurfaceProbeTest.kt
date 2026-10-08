package com.scan3d.structura

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.ar.core.Pose
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class PhotoSurfaceProbeTest {
    @Test fun cameraAnchorSurvivesWorldCoordinateRevision() {
        val initialOrigin=Pose.makeTranslation(.8f,-.2f,1.4f)
        val cameraLocal=Pose.makeTranslation(.03f,0f,0f)
        val initialCamera=initialOrigin.compose(cameraLocal)
        val revision=Pose.makeTranslation(4f,-3f,2f).compose(Pose.makeRotation(0f,.3f,0f,.9539392f))
        val revisedOrigin=revision.compose(initialOrigin)
        val revisedCamera=revision.compose(initialCamera)
        val a=PhotoSurfaceProbe.poseRelativeTo(initialOrigin,initialCamera)
        val b=PhotoSurfaceProbe.poseRelativeTo(revisedOrigin,revisedCamera)
        assertArrayEquals(a,b,.00001f)
        val localSurface=floatArrayOf(0f,0f,-.3f)
        assertArrayEquals(initialCamera.inverse().transformPoint(initialOrigin.transformPoint(localSurface)),
            revisedCamera.inverse().transformPoint(revisedOrigin.transformPoint(localSurface)),.00001f)
        val k=floatArrayOf(440f,440f,320f,180f)
        val identity=PhotoSurfaceProbe.poseRelativeTo(revisedOrigin,revisedOrigin)
        val point=PhotoSurfaceGeometry.triangulate(identity,b,k,k,320f,180f,276f,180f)
        assertNotNull(point)
        assertEquals(.3f,point!!.depth,.0001f)
    }
    @Test fun shiftedTexturedPlaneHasThirtyCentimeterRangeAndRejectsNoParallax() {
        val width=640;val height=360;val random=java.util.Random(738)
        val source=ByteArray(width*height)
        for(y in 0 until height step 3)for(x in 0 until width step 3) {
            val value=(30+random.nextInt(190)).toByte()
            for(v in y until minOf(height,y+3))for(u in x until minOf(width,x+3))source[v*width+u]=value
        }
        val pose=floatArrayOf(1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f)
        val k=floatArrayOf(440f,440f,320f,180f)
        fun snapshot(data: ByteArray,p: FloatArray,t: Long)=PhotoSurfaceProbe.Snapshot(data,width,height,k,p,floatArrayOf(320f,180f),t)
        val probe=PhotoSurfaceProbe()
        try {
            assertNull(probe.process(snapshot(source,pose,1000)))
            assertNull(probe.process(snapshot(source,pose,1100)))
            val start=System.nanoTime()
            var result: PhotoSurfaceProbe.Measurement?=null
            for(step in 1..4) {
                val shifted=ByteArray(source.size) { i -> source[(i/width)*width+minOf(width-1,i%width+step*11)] }
                val moved=pose.copyOf().apply { this[12]=step*.0075f }
                result=probe.process(snapshot(shifted,moved,1100+step*100L))
            }
            assertNotNull("Calibrated shifted texture must produce a supported surface",result)
            assertTrue(result!!.support>=6)
            assertTrue("Depth ${-result.local[2]}",abs(-result.local[2]-.3f)<.01f)
            assertTrue(result.error<=1.5f)
            // A translated pose without image parallax cannot produce this range.
            val moved=pose.copyOf().apply { this[12]=.03f }
            assertNull(probe.process(snapshot(source,moved,1800)))
            android.util.Log.i("PhotoSurfaceProbeTest","RGB plane depth=${-result.local[2]} support=${result.support} elapsedMs=${(System.nanoTime()-start)/1e6} (synthetic; not physical validation)")
        } finally { probe.close() }
    }
    @Test fun freshTracksRetainRangeAtRestAndRefreshOutsideReticle() {
        val width=640;val height=360;val random=java.util.Random(738)
        val source=ByteArray(width*height)
        for(y in 0 until height step 3)for(x in 0 until width step 3) {
            val value=(30+random.nextInt(190)).toByte()
            for(v in y until minOf(height,y+3))for(u in x until minOf(width,x+3))source[v*width+u]=value
        }
        val identity=floatArrayOf(1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f)
        val k=floatArrayOf(440f,440f,320f,180f)
        fun snapshot(step:Int,time:Long,blank:Boolean=false):PhotoSurfaceProbe.Snapshot {
            val image=if(blank)ByteArray(source.size) else ByteArray(source.size) { i ->
                source[(i/width)*width+minOf(width-1,i%width+step*11)]
            }
            return PhotoSurfaceProbe.Snapshot(image,width,height,k,
                identity.copyOf().apply {this[12]=step*.0075f},floatArrayOf(320f,180f),time)
        }
        val probe=PhotoSurfaceProbe()
        try {
            assertNull(probe.process(snapshot(0,1000)))
            assertNull(probe.process(snapshot(0,1200)))
            var acquired:PhotoSurfaceProbe.Measurement?=null
            for(step in 1..4)acquired=probe.process(snapshot(step,1200+step*200L))
            assertNotNull(acquired)
            for(step in 3 downTo 0)assertNotNull(probe.process(snapshot(step,3000+(3-step)*200L)))
            repeat(12) { i ->
                val measurement=probe.process(snapshot(0,4000+i*200L))
                assertNotNull(measurement);assertEquals(4000+i*200L,measurement!!.time)
                assertEquals(.3f,-measurement.local[2],.01f)
            }
            assertNull(probe.process(snapshot(0,6600,blank=true)))
        } finally {probe.close()}
        val orbit=PhotoSurfaceProbe()
        try {
            assertNull(orbit.process(snapshot(0,1000)))
            var last:PhotoSurfaceProbe.Measurement?=null;var refreshes=0
            for(step in 1..20) {
                last=orbit.process(snapshot(step,1000+step*200L))
                if(orbit.status=="photoReferenceRefreshing")++refreshes
            }
            assertTrue(refreshes>0);assertNotNull(last)
            assertEquals(.3f,-last!!.local[2],.01f)
        } finally {orbit.close()}
    }
}

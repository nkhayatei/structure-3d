package com.scan3d.structura

import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.ar.core.Config
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.NotYetAvailableException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/** Interactive camera/GL verification. Never starts a saved scan or transfers pixels. */
@RunWith(AndroidJUnit4::class)
class SharedFocusCameraTest {
    @Test fun locksCurrentFocusWithoutLosingCalibratedPhotoOrDepth() {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val exclusiveDepth=InstrumentationRegistry.getArguments().getString("exclusiveDepth")=="true"
        val foreground=ActivityScenario.launch(MainActivity::class.java)
        // Finish Flutter's initial capability probe before opening another AR session.
        SystemClock.sleep(2000)
        val ready=CountDownLatch(1)
        val failure=AtomicReference<Throwable>()
        lateinit var view: GLSurfaceView
        lateinit var status: TextView
        lateinit var activity: MainActivity
        var attached=false
        val renderer=object: GLSurfaceView.Renderer {
            var ar: Session?=null
            @Volatile var control: SharedFocusCamera?=null
            private val background=BackgroundRenderer()
            private var resumed=false
            private var width=1080;private var height=1920
            private val quad=floatArrayOf(0f,1f,1f,1f,0f,0f,1f,0f)
            private val textureUvs=FloatArray(8)
            private var lastDepthTime=-1L
            private var lastSampleMs=0L
            private var lastPhotoMs=0L
            private var lastStatusMs=0L
            val guide=CaptureDistanceGuide()
            val surfaceProbe=DepthSurfaceProbe()
            val photoProbe=PhotoSurfaceProbe()
            @Volatile var photoVerified=false
            @Volatile var depthAvailable=false
            @Volatile var distanceSamples=0
            @Volatile var computedSurfaceSamples=0
            @Volatile var photoSurfaceSamples=0
            @Volatile var rawUpdates=0
            @Volatile var maxConfidentCenter=0
            @Volatile var maxValidCenter=0
            @Volatile var depthSummary="none"
            @Volatile var computedSummary="none"
            @Volatile var globalConfidencePeak=0
            @Volatile var globalConfidentPixels=0
            @Volatile var confidenceLayout="none"
            @Volatile var lastDistance: Float?=null
            @Volatile var sensorTimestamp=0L
            @Volatile var trackingReason="initializing"
            @Volatile var referenceRequested=false
            @Volatile var goodGuideEvents=0
            private var cameraOrigin: com.google.ar.core.Anchor?=null
            @Volatile var translationMeters=0f
            @Volatile var centralFeatures="none"
            override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
                try {
                    background.createOnGlThread()
                    val s=if(exclusiveDepth)Session(activity) else Session(activity,setOf(Session.Feature.SHARED_CAMERA));ar=s
                    PhotoCameraConfig.configure(s)
                    assertEquals(Config.DepthMode.AUTOMATIC,s.config.depthMode)
                    s.setCameraTextureName(background.textureId)
                    s.setDisplayGeometry(activity.display?.rotation ?: 0,width,height)
                    if(exclusiveDepth) { s.resume();resumed=true;ready.countDown() }
                    else {
                        val c=SharedFocusCamera(activity,s);control=c
                        c.open({ view.queueEvent {
                            try { s.resume();c.arResumed();resumed=true }
                            catch(e: Throwable){failure.set(e)}
                            ready.countDown()
                        } },{ error -> failure.set(error);ready.countDown() })
                    }
                } catch(e: Throwable){failure.set(e);ready.countDown()}
            }
            override fun onSurfaceChanged(gl: GL10?, w: Int,h: Int) {
                width=w;height=h
                GLES20.glViewport(0,0,w,h)
                ar?.setDisplayGeometry(activity.display?.rotation ?: 0,w,h)
            }
            override fun onDrawFrame(gl: GL10?) {
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
                val s=ar ?: return
                if(!resumed || failure.get()!=null)return
                try {
                    s.setCameraTextureName(background.textureId)
                    val frame=s.update()
                    frame.transformCoordinates2d(Coordinates2d.VIEW_NORMALIZED,quad,Coordinates2d.TEXTURE_NORMALIZED,textureUvs)
                    background.drawTransformed(textureUvs)
                    sensorTimestamp=frame.androidCameraTimestamp
                    val tracking=frame.camera.trackingState==TrackingState.TRACKING
                    trackingReason=if(tracking)"TRACKING" else frame.camera.trackingFailureReason.toString()
                    if(tracking) {
                        val origin=cameraOrigin ?: s.createAnchor(frame.camera.pose).also { cameraOrigin=it }
                        if(origin.trackingState==TrackingState.TRACKING) {
                            val position=origin.pose.inverse().compose(frame.camera.pose).translation
                            translationMeters=maxOf(translationMeters,kotlin.math.sqrt(position.sumOf { (it*it).toDouble() }).toFloat())
                        }
                    }
                    val now=SystemClock.elapsedRealtime()
                    if(now-lastPhotoMs>=200) {
                        lastPhotoMs=now
                        try { frame.acquireCameraImage().use { image ->
                            assertEquals(1920,image.width);assertEquals(1080,image.height)
                            assertArrayEquals(intArrayOf(image.width,image.height),frame.camera.imageIntrinsics.imageDimensions)
                            photoVerified=true
                        } } catch(_: NotYetAvailableException) {}
                    }
                    if(tracking && now-lastSampleMs>=100) {
                        lastSampleMs=now
                        frame.acquirePointCloud().use { cloud ->
                            val depths=ArrayList<Float>()
                            val p=cloud.points;val inverse=frame.camera.pose.inverse()
                            for(i in p.position() until p.limit()-3 step 4)if(p[i+3]>=.5f) {
                                val v=inverse.transformPoint(floatArrayOf(p[i],p[i+1],p[i+2]));val z=-v[2]
                                if(z in .08f..5f && kotlin.math.abs(v[0])<z*.08f && kotlin.math.abs(v[1])<z*.08f)depths.add(z)
                            }
                            depths.sort()
                            centralFeatures="count=${depths.size} axialMeters=$depths"
                        }
                        try { frame.acquireRawDepthImage16Bits().use { d ->
                            depthAvailable=true
                            if(d.timestamp!=lastDepthTime) {
                                rawUpdates++
                                lastDepthTime=d.timestamp
                                frame.acquireRawDepthConfidenceImage().use { confidence ->
                                    if(confidence.width==d.width && confidence.height==d.height) {
                                        val k=frame.camera.textureIntrinsics;val dims=k.imageDimensions
                                        val sx=d.width.toFloat()/dims[0];val sy=d.height.toFloat()/dims[1]
                                        val uv=FloatArray(2)
                                        frame.transformCoordinates2d(Coordinates2d.VIEW_NORMALIZED,floatArrayOf(.5f,.5f),Coordinates2d.TEXTURE_NORMALIZED,uv)
                                        val dp=d.planes[0];val cp=confidence.planes[0]
                                        var good=0;var peak=0
                                        for(y in 0 until confidence.height)for(x in 0 until confidence.width) {
                                            val ci=y*cp.rowStride+x*cp.pixelStride
                                            if(ci>=cp.buffer.limit())continue
                                            val value=cp.buffer[ci].toInt() and 255
                                            peak=maxOf(peak,value);if(value>=160)good++
                                        }
                                        globalConfidencePeak=maxOf(globalConfidencePeak,peak)
                                        globalConfidentPixels=maxOf(globalConfidentPixels,good)
                                        confidenceLayout="row=${cp.rowStride} pixel=${cp.pixelStride} position=${cp.buffer.position()} limit=${cp.buffer.limit()} depthTime=${d.timestamp} confidenceTime=${confidence.timestamp}"
                                        val tx=(uv[0]*d.width).toInt().coerceIn(0,d.width-1)
                                        val ty=(uv[1]*d.height).toInt().coerceIn(0,d.height-1)
                                        var valid=0;var confident=0;var minMm=Int.MAX_VALUE;var maxMm=0
                                        for(y in maxOf(0,ty-3)..minOf(d.height-1,ty+3))for(x in maxOf(0,tx-3)..minOf(d.width-1,tx+3)) {
                                            val di=y*dp.rowStride+x*dp.pixelStride;val ci=y*cp.rowStride+x*cp.pixelStride
                                            if(di+1>=dp.buffer.limit() || ci>=cp.buffer.limit())continue
                                            val mm=(dp.buffer[di].toInt() and 255) or ((dp.buffer[di+1].toInt() and 255) shl 8)
                                            if(mm in 80..5000) {
                                                valid++;minMm=minOf(minMm,mm);maxMm=maxOf(maxMm,mm)
                                                if((cp.buffer[ci].toInt() and 255)>=160)confident++
                                            }
                                        }
                                        maxValidCenter=maxOf(maxValidCenter,valid);maxConfidentCenter=maxOf(maxConfidentCenter,confident)
                                        depthSummary="${d.width}x${d.height} uv=${uv[0]},${uv[1]} valid=$valid confident=$confident mm=$minMm..$maxMm"

                                    }
                                }
                            }
                        } } catch(_: NotYetAvailableException) {}
                        try { frame.acquireDepthImage16Bits().use { d ->
                            val uv=FloatArray(2)
                            frame.transformCoordinates2d(Coordinates2d.VIEW_NORMALIZED,floatArrayOf(.5f,.5f),Coordinates2d.TEXTURE_NORMALIZED,uv)
                            val dp=d.planes[0];val b=dp.buffer
                            val tx=(uv[0]*d.width).toInt().coerceIn(0,d.width-1)
                            val ty=(uv[1]*d.height).toInt().coerceIn(0,d.height-1)
                            val di=ty*dp.rowStride+tx*dp.pixelStride
                            val mm=if(di+1<b.limit())(b[di].toInt() and 255) or ((b[di+1].toInt() and 255) shl 8) else -1
                            val k=frame.camera.textureIntrinsics
                            computedSummary="${d.width}x${d.height} uv=${uv[0]},${uv[1]} centerMm=$mm ageMs=${(frame.timestamp-d.timestamp)/1000000} row=${dp.rowStride} pixel=${dp.pixelStride} offset=${b.position()} texture=${k.imageDimensions.joinToString()} focal=${k.focalLength.joinToString()} principal=${k.principalPoint.joinToString()}"
                        } } catch(_: NotYetAvailableException) {}
                        var surface=surfaceProbe.sample(frame,width,height,now)
                        if(surface==null) { photoProbe.update(frame,now,s);surface=photoProbe.sample(frame,now) }
                        surface?.let {
                            when(it.source) {
                                "confidentRawDepth" -> distanceSamples++
                                "photoTriangulatedSurface" -> photoSurfaceSamples++
                                else -> computedSurfaceSamples++
                            }
                            lastDistance=it.meters;guide.observe(it.meters,now,it.source)
                        } ?: guide.missing()
                    }
                    if(!tracking)guide.invalidate()
                    if(referenceRequested && guide.reference==null && guide.stable)guide.lockReference(now)
                    if(now-lastStatusMs>=200) {
                        lastStatusMs=now
                        if(guide.event(now,tracking)["distanceState"]=="good")goodGuideEvents++
                        val distance=guide.current(now)?.let { (it*100).toInt().toString()+" cm" } ?: "—"
                        val text="آزمون دوربین · فاصله تقریبی: "+distance+" · فوکوس: "+control?.state+" · ردیابی: "+trackingReason
                        activity.runOnUiThread { status.text=text }
                    }
                } catch(e: Throwable){failure.compareAndSet(null,e)}
            }
            fun close() {
                if(resumed)ar?.pause()
                cameraOrigin?.detach();cameraOrigin=null
                photoProbe.close();control?.close();ar?.close();ar=null;resumed=false
            }
        }
        try {
            foreground.onActivity { a ->
                activity=a;a.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                view=GLSurfaceView(a).apply {
                    setEGLContextClientVersion(2);setEGLConfigChooser(8,8,8,8,16,0)
                    setRenderer(renderer)
                }
                status=TextView(a).apply { setTextColor(android.graphics.Color.WHITE);textSize=18f;setBackgroundColor(0xAA000000.toInt()) }
                val reticle=TextView(a).apply { text="+";textSize=36f;setTextColor(android.graphics.Color.WHITE) }
                val layout=FrameLayout(a).apply {
                    addView(view,FrameLayout.LayoutParams(-1,-1))
                    addView(status,FrameLayout.LayoutParams(-1,-2).apply { gravity=android.view.Gravity.BOTTOM })
                    addView(reticle,FrameLayout.LayoutParams(-2,-2).apply { gravity=android.view.Gravity.CENTER })
                }
                a.setContentView(layout);attached=true
            }
            assertTrue("Camera did not open",ready.await(8,TimeUnit.SECONDS))
            failure.get()?.let { throw it }
            val settleUntil=SystemClock.elapsedRealtime()+25000
            while(SystemClock.elapsedRealtime()<settleUntil) {
                failure.get()?.let { throw it };SystemClock.sleep(50)
            }
            instrumentation.sendStatus(0,Bundle().apply {
                putString("cameraMode",if(exclusiveDepth)"exclusiveARCore" else "sharedCamera")
                putString("previewLastSurfaceMeters",renderer.lastDistance.toString())
                putString("previewPhotoSurfaceSamples",renderer.photoSurfaceSamples.toString())
                putString("previewPhotoSurfaceState",renderer.photoProbe.status)
                putString("previewTracking",renderer.trackingReason);putString("previewRawUpdates",renderer.rawUpdates.toString())
                putString("previewTranslationMeters",renderer.translationMeters.toString())
                putString("previewCentralFeatures",renderer.centralFeatures)
                putString("previewSurfaceSamples",renderer.distanceSamples.toString());putString("previewDepthSummary",renderer.depthSummary)
                putString("previewComputedSurfaceSamples",renderer.computedSurfaceSamples.toString())
                putString("previewComputedSurfaceState",renderer.surfaceProbe.status)
                putString("previewComputedSummary",renderer.computedSummary)
                putString("previewGlobalPeak",renderer.globalConfidencePeak.toString());putString("previewGlobalConfident",renderer.globalConfidentPixels.toString())
                putString("previewConfidenceLayout",renderer.confidenceLayout)
            })
            if(exclusiveDepth) {
                // Diagnostic comparison only: this never claims physical range or
                // focus-lock accuracy. It reports the same depth probe's inputs.
                assertTrue("No calibrated camera image",renderer.photoVerified)
                return
            }
            val c=renderer.control ?: error("Camera control missing")
            val before=c.lensDistance ?: error("Missing preview lens position")
            val lock=AtomicReference<Result<Unit>>()
            c.lock { lock.set(it) }
            val lockUntil=SystemClock.elapsedRealtime()+5000
            while(lock.get()==null && SystemClock.elapsedRealtime()<lockUntil)SystemClock.sleep(20)
            assertNotNull("Focus lock timed out",lock.get());lock.get().getOrThrow()
            assertEquals("locked",c.state)
            val after=c.lensDistance ?: error("Missing locked lens position")
            assertEquals("Lock changed lens plane",before,after,maxOf(.1f,before*.05f))
            view.queueEvent { renderer.referenceRequested=true }
            var held=0;var lastHeldTimestamp=-1L
            val holdUntil=SystemClock.elapsedRealtime()+8000
            while(SystemClock.elapsedRealtime()<holdUntil) {
                failure.get()?.let { throw it }
                assertEquals("Autofocus restarted during hold","locked",c.state)
                val timestamp=renderer.sensorTimestamp
                if(timestamp!=lastHeldTimestamp && c.captureAllowed(SystemClock.elapsedRealtime(),timestamp)) {
                    held++;lastHeldTimestamp=timestamp
                }
                SystemClock.sleep(20)
            }
            instrumentation.sendStatus(0,Bundle().apply {
                putString("cameraResolution","1920x1080");putString("lensBefore",before.toString());putString("lensLocked",after.toString())
                putString("distinctHeldFrames",held.toString());putString("holdSeconds","8")
                putString("rawDepthAvailable",renderer.depthAvailable.toString());putString("validSurfaceSamples",renderer.distanceSamples.toString())
                putString("computedSurfaceSamples",renderer.computedSurfaceSamples.toString())
                putString("photoSurfaceSamples",renderer.photoSurfaceSamples.toString())
                putString("photoSurfaceState",renderer.photoProbe.status)
                putString("computedSurfaceState",renderer.surfaceProbe.status)
                putString("computedSummary",renderer.computedSummary)
                putString("reprojectedSamples",renderer.surfaceProbe.reprojectedSamples.toString())
                putString("distanceReferenceMeters",renderer.guide.reference.toString());putString("goodGuideEvents",renderer.goodGuideEvents.toString())
                putString("lastSurfaceMeters",renderer.lastDistance.toString());putString("tracking",renderer.trackingReason)
                putString("rawUpdates",renderer.rawUpdates.toString());putString("maxValidCenter",renderer.maxValidCenter.toString())
                putString("maxConfidentCenter",renderer.maxConfidentCenter.toString());putString("depthSummary",renderer.depthSummary)
                putString("globalConfidencePeak",renderer.globalConfidencePeak.toString());putString("globalConfidentPixels",renderer.globalConfidentPixels.toString())
                putString("confidenceLayout",renderer.confidenceLayout)
            })
            assertTrue("No calibrated camera image",renderer.photoVerified)
            assertTrue("No distinct confirmed post-lock frames",held>10)
            assertTrue("No depth during interactive capture; check motion and texture",renderer.depthAvailable)
            assertTrue("No supported surface under crosshair; aim at the subject",renderer.distanceSamples+renderer.computedSurfaceSamples+renderer.photoSurfaceSamples>3)
            assertNotNull("No stable distance reference",renderer.guide.reference)
            assertTrue("No valid distance-band feedback",renderer.goodGuideEvents>0)
            InstrumentationRegistry.getArguments().getString("maxDistanceMeters")?.toFloat()?.let { upper ->
                assertNotNull("No final surface range",renderer.lastDistance)
                assertTrue("Surface range ${renderer.lastDistance} exceeds known subject range $upper",renderer.lastDistance!!<=upper)
            }
            InstrumentationRegistry.getArguments().getString("minDistanceMeters")?.toFloat()?.let { lower ->
                assertNotNull("No final surface range",renderer.lastDistance)
                assertTrue("Surface range ${renderer.lastDistance} is below known subject range $lower",renderer.lastDistance!!>=lower)
            }
            c.unlock();SystemClock.sleep(500)
            assertEquals("auto",c.state)
            assertFalse(c.captureAllowed(SystemClock.elapsedRealtime(),Long.MAX_VALUE))
        } finally {
            if(attached) {
                val closed=CountDownLatch(1)
                view.queueEvent { try { renderer.close() } finally { closed.countDown() } }
                closed.await(8,TimeUnit.SECONDS)
            }
            foreground.close()
        }
    }
}

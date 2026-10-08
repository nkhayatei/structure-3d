package com.scan3d.structura

import kotlin.math.abs
import kotlin.system.measureTimeMillis

fun main() {
    val camera0=floatArrayOf(1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f)
    val camera1=camera0.copyOf().apply { this[12]=.03f }
    val calibration=floatArrayOf(440f,440f,320f,180f)
    val rgbPoint=PhotoSurfaceGeometry.triangulate(camera0,camera1,calibration,calibration,320f,180f,276f,180f)!!
    check(abs(rgbPoint.depth-.3f)<.0001f && rgbPoint.reprojection<.001f)
    check(abs(rgbPoint.world[2]+.3f)<.0001f)
    check(PhotoSurfaceGeometry.tracked(rgbPoint.world,camera1,calibration,276f,180f)!=null)
    check(PhotoSurfaceGeometry.tracked(rgbPoint.world,camera1,calibration,280f,180f)==null)
    check(PhotoSurfaceGeometry.tracked(floatArrayOf(0f,0f,.3f),camera1,calibration,276f,180f)==null)
    val yaw=.1f;val cosYaw=kotlin.math.cos(yaw);val sinYaw=kotlin.math.sin(yaw)
    val rotated=camera1.copyOf().apply { this[0]=cosYaw;this[2]=-sinYaw;this[8]=sinYaw;this[10]=cosYaw }
    val changedCalibration=calibration.copyOf().apply { this[0]=460f }
    val rotatedDepth=sinYaw*.03f+cosYaw*.3f
    val rotatedX=320f+460f*(-cosYaw*.03f+sinYaw*.3f)/rotatedDepth
    val rotatedPoint=PhotoSurfaceGeometry.triangulate(camera0,rotated,calibration,changedCalibration,320f,180f,rotatedX,180f)!!
    check(abs(rotatedPoint.world[2]+.3f)<.0001f) // Translation with camera yaw and changing calibrated focal length.
    // Pure rotation/identical views cannot establish metric distance; mismatches
    // on opposite scan lines and points behind the camera must be rejected.
    check(PhotoSurfaceGeometry.triangulate(camera0,camera0,calibration,calibration,320f,180f,320f,180f)==null)
    check(PhotoSurfaceGeometry.triangulate(camera0,camera1,calibration,calibration,320f,180f,364f,180f)==null)
    check(PhotoSurfaceGeometry.triangulate(camera0,camera1,calibration,calibration,320f,180f,276f,220f)==null)
    val tiny=camera0.copyOf().apply { this[12]=.001f }
    check(PhotoSurfaceGeometry.triangulate(camera0,tiny,calibration,calibration,320f,180f,319f,180f)==null)
    // A 30 cm box viewed from opposite corners remains the same selected target.
    check(GuidanceSurfaceBounds.compatible(floatArrayOf(0f,0f,0f),floatArrayOf(.3f,.3f,.3f),.3f))
    check(GuidanceSurfaceBounds.compatible(floatArrayOf(0f,0f,0f),floatArrayOf(.1f,.1f,.1f),.1f))
    check(!GuidanceSurfaceBounds.compatible(floatArrayOf(0f,0f,0f),floatArrayOf(1f,0f,0f),.3f))
    check(GuidanceSurfaceBounds.compatible(floatArrayOf(0f,0f,0f),floatArrayOf(10f,0f,0f),null))
    check(!GuidanceSurfaceBounds.compatible(floatArrayOf(0f,0f,0f),floatArrayOf(Float.NaN,0f,0f),.3f))
    // Known foreground selection rejects a distant background depth, while
    // opposite corners of the same selected object still remain compatible.
    check(!GuidanceSurfaceBounds.compatible(floatArrayOf(0f,0f,-.3f),floatArrayOf(0f,0f,-2.7f),.3f))
    check(SurfaceDepthConsensus.supported(.5f,listOf(.5f,.501f,.498f,1f,1.1f)))
    check(!SurfaceDepthConsensus.supported(.5f,listOf(.5f,.501f,1f,1.1f,1.2f)))
    check(!SurfaceDepthConsensus.supported(.5f,listOf(.5f,1f,1.001f,1.002f,1.003f)))
    check(!SurfaceDepthConsensus.supported(Float.NaN,listOf(.5f,.501f,.498f)))
    val guide=CaptureDistanceGuide()
    check(guide.event(0,true)["distanceMeters"]==null)
    guide.observe(.3f,100);guide.observe(.301f,400);guide.observe(.3f,650)
    check(guide.stable && guide.lockReference(650))
    check(guide.event(650,true)["distanceState"]=="good")
    repeat(10){guide.observe(.24f,700+it*10L)}
    check(guide.event(790,true)["distanceState"]=="tooClose")
    repeat(10){guide.observe(.302f,800+it*10L)}
    check(guide.event(890,true)["distanceState"]=="good")
    repeat(10){guide.observe(.4f,900+it*10L)}
    check(guide.event(990,true)["distanceState"]=="tooFar")
    check(guide.event(1700,true)["distanceMeters"]==null)
    check(guide.event(990,false)["distanceState"]=="trackingLost")
    check(guide.event(990,true,false)["distanceState"]=="surfaceUncertain")
    check(guide.event(990,true,false)["distanceMeters"]==null && guide.reference!=null)
    guide.invalidate();check(guide.current(990)==null && guide.reference!=null)
    guide.reset();check(guide.reference==null)
    guide.observe(.5f,2000,"arcoreComputedDepthSurface")
    check(guide.lockReference(2000) && guide.referenceSource=="arcoreComputedDepthSurface")
    check(guide.event(2000,true)["distanceSource"]=="arcoreComputedDepthSurface")
    guide.invalidate();check(guide.event(2001,true)["distanceSource"]==null)
    guide.reset();check(guide.referenceSource==null)

    // Short dropouts preserve the last reading, never create a stable reference,
    // and cannot leave a stale green reading indefinitely.
    guide.observe(.4f,3000);guide.observe(.4f,3600);check(guide.stable)
    guide.missing();check(!guide.stable && abs(guide.current(3800)!!-.4f)<.00001f)
    check(guide.current(4301)==null)
    guide.reset()
    for(i in 0..10)guide.observe(.3f+i*.006f,5000+i*100L)
    check(!guide.stable && guide.current(6000)!!>.34f) // Moving distance is displayed immediately.
    guide.observe(.36f,6600);check(guide.stable)
    guide.observe(2f,6700,"arcoreComputedDepthSurface")
    check(!guide.stable && abs(guide.current(6700)!!-2f)<.00001f) // No blending different surfaces.
    check(GuidanceDepthTiming.computedCurrent(1_000_000_000,900_000_000))
    check(!GuidanceDepthTiming.computedCurrent(1_000_000_000,700_000_000))
    check(GuidanceDepthTiming.computedCurrent(1_000_000_000,1_001_000_000))
    check(GuidanceDepthTiming.computedCurrent(1_000_000_000,1_005_000_000))
    check(!GuidanceDepthTiming.computedCurrent(1_000_000_000,1_005_000_001))
    check(!GuidanceDepthTiming.computedCurrent(0,0))

    val depth=java.nio.ByteBuffer.allocate(9*20)
    val conf=java.nio.ByteBuffer.allocate(9*12)
    for(y in 0..8)for(x in 0..8) {
        val p=y*20+x*2;depth.put(p,44);depth.put(p+1,1) // 300 mm with row padding
        conf.put(y*12+x,200.toByte())
    }
    val sample=TargetDepthSampler.sample(depth,conf,9,9,20,2,12,1,100f,100f,4f,4f,.5f,.5f)!!
    check(abs(sample.meters-.3f)<.0001f && sample.z<0)
    val computed=TargetDepthSampler.computed(depth,9,9,20,2,100f,100f,4f,4f,.5f,.5f)!!
    check(abs(computed.meters-.3f)<.0001f)
    val measured=TargetDepthSampler.measuredSupport(depth,conf,9,9,20,2,12,1,.5f,.5f)
    check(TargetDepthSampler.computedSupported(computed,measured))
    check(!TargetDepthSampler.computedSupported(computed,emptyList()))
    check(!TargetDepthSampler.computedSupported(computed,listOf(.3f,.301f)))
    check(!TargetDepthSampler.computedSupported(computed,listOf(1.18f,1.19f,1.2f)))
    check(!TargetDepthSampler.computedSupported(computed.copy(z=-2.7f),measured))
    val zeroConfidence=java.nio.ByteBuffer.allocate(9*12)
    check(TargetDepthSampler.measuredSupport(depth,zeroConfidence,9,9,20,2,12,1,.5f,.5f).isEmpty())
    // A missing raw center may still have supported neighbours on the same surface.
    conf.put(4*12+4,0)
    check(TargetDepthSampler.computedSupported(computed,
        TargetDepthSampler.measuredSupport(depth,conf,9,9,20,2,12,1,.5f,.5f)))
    conf.put(4*12+4,200.toByte())
    // A hole or a different surface at the actual reticle must not silently
    // become the surrounding background, even with many confident neighbours.
    conf.put(4*12+4,0)
    check(TargetDepthSampler.sample(depth,conf,9,9,20,2,12,1,100f,100f,4f,4f,.5f,.5f)==null)
    conf.put(4*12+4,200.toByte())
    depth.put(4*20+4*2,232.toByte());depth.put(4*20+4*2+1,3)
    check(TargetDepthSampler.computed(depth,9,9,20,2,100f,100f,4f,4f,.5f,.5f)==null)
    depth.put(4*20+4*2,0);depth.put(4*20+4*2+1,0)
    check(TargetDepthSampler.computed(depth,9,9,20,2,100f,100f,4f,4f,.5f,.5f)==null)
    depth.put(4*20+4*2,44);depth.put(4*20+4*2+1,1)
    val stridedDepth=java.nio.ByteBuffer.allocate(9*48)
    for(y in 0..8)for(x in 0..8) {
        stridedDepth.put(y*48+x*4,244.toByte());stridedDepth.put(y*48+x*4+1,1) // 500 mm
    }
    val oblique=TargetDepthSampler.computed(stridedDepth,9,9,48,4,8f,8f,0f,0f,.5f,.5f)!!
    check(abs(oblique.meters-kotlin.math.sqrt(.375f))<.00001f)
    check(oblique.y<0 && oblique.z==-.5f && stridedDepth.position()==0)
    for(y in 3..5)for(x in 3..5)conf.put(y*12+x,0)
    check(TargetDepthSampler.sample(depth,conf,9,9,20,2,12,1,100f,100f,4f,4f,.5f,.5f)==null)
    conf.clear();for(i in 0 until conf.limit())conf.put(i,0)
    check(TargetDepthSampler.sample(depth,conf,9,9,20,2,12,1,100f,100f,4f,4f,.5f,.5f)==null)
    for(y in 0..8)for(x in 0..8) {
        conf.put(y*12+x,200.toByte())
        if(x<4){depth.put(y*20+x*2,232.toByte());depth.put(y*20+x*2+1,3)} // background 1 m
    }
    check(TargetDepthSampler.sample(depth,conf,9,9,20,2,12,1,100f,100f,4f,4f,.5f,.5f)==null)
    // A known target can preserve the supported 30 cm foreground at its edge;
    // it still must never average it with the 1 m background.
    val foreground=TargetDepthSampler.computedSelected(depth,9,9,20,2,100f,100f,4f,4f,.5f,.5f)!!
    check(abs(foreground.meters-.3f)<.0001f)
    val orbit=PhotoKeyframeSelector()
    val center=floatArrayOf(0f,0f,0f)
    check(orbit.orbitProgress(center)==null)
    for(i in 0..2) {
        val angle=(i*10+5)*Math.PI/180
        orbit.commit(i,floatArrayOf((.2*kotlin.math.sin(angle)).toFloat(),.1f,
            (.2*kotlin.math.cos(angle)).toFloat(),0f,0f,-1f))
    }
    check(orbit.orbitProgress(center)!!.second>339)
    orbit.clear()
    for(i in 0..11) {
        val angle=(i*30+5)*Math.PI/180
        orbit.commit(i,floatArrayOf((.2*kotlin.math.sin(angle)).toFloat(),.1f,
            (.2*kotlin.math.cos(angle)).toFloat(),0f,0f,-1f))
    }
    check(orbit.orbitProgress(center)!!.first==12)
    check(abs(orbit.orbitProgress(center)!!.second-30)<.001)
    check(orbit.orbitProgress(floatArrayOf(Float.NaN,0f,0f))==null)
    val identity = floatArrayOf(1f,0f,0f,0f, 0f,1f,0f,0f, 0f,0f,1f,0f, 0f,0f,0f,1f)
    val preview=ObjectTrackingPreview()
    val features=java.nio.FloatBuffer.wrap(floatArrayOf(
        -.01f,0f,-.30f,.9f, .01f,0f,-.31f,.9f, 0f,.01f,-.305f,.9f,
        0f,0f,-1.5f,.9f, 0f,0f,-1.51f,.9f, 0f,0f,-1.52f,.9f,
        0f,0f,-.20f,.1f, Float.NaN,0f,-.3f,.9f))
    preview.update(features,identity,identity,identity,.2f)
    check(preview.store.count==3) // Foreground only; low confidence and invalid points rejected.
    check(abs(preview.bounds!!.z+.305f)<.00001f)
    val locked=preview.bounds
    val moved=identity.copyOf().apply { this[12]=.5f }
    preview.update(features,identity,identity,moved,.2f)
    check(preview.bounds==locked && preview.store.count==3) // Selection does not follow camera.
    check(features.position()==0) // Borrowed ARCore buffer remains untouched.
    preview.clear()
    check(preview.store.count==0 && preview.bounds==null)
    val worldToLocal=identity.copyOf().apply { this[12]=-1f }
    val worldToCamera=worldToLocal.copyOf()
    val worldFeatures=java.nio.FloatBuffer.wrap(floatArrayOf(.99f,0f,-.3f,.9f,1.01f,0f,-.31f,.9f,1f,.01f,-.305f,.9f))
    preview.update(worldFeatures,worldToLocal,worldToCamera,identity,.2f)
    check(preview.store.count==3 && abs(preview.bounds!!.x)<.00001f)
    check(abs(preview.store.positions[0]+.01f)<.00001f) // Anchor-local coordinates.
    preview.clear()
    // No sparse tracking features: a padded D16 map still produces surface points.
    val depthBuffer=java.nio.ByteBuffer.allocate(16*72)
    for(y in 0 until 16)for(x in 0 until 16) {
        depthBuffer.put(y*72+x*4,150.toByte());depthBuffer.put(y*72+x*4+1,0)
    }
    preview.updateDepth(depthBuffer,16,16,72,4,50f,50f,8f,8f,.5f,.5f,identity,.2f)
    check(preview.hasDepthPreview && preview.acceptedDepthPixels==256 && preview.store.count>100)
    check(abs(preview.bounds!!.z+.15f)<.00001f) // Close-range object is not rejected at 20 cm.
    check(preview.store.positions[1]>0f) // Image rows down -> camera Y up.
    check(depthBuffer.position()==0)
    val depthBounds=preview.bounds
    for(y in 0 until 16)for(x in 0 until 8) {
        depthBuffer.put(y*72+x*4,0xb0.toByte());depthBuffer.put(y*72+x*4+1,4) // 1.2 m background.
    }
    preview.updateDepth(depthBuffer,16,16,72,4,50f,50f,8f,8f,.5f,.5f,identity,.2f)
    check(preview.bounds==depthBounds && preview.acceptedDepthPixels==128)
    preview.clear()
    depthBuffer.clear()
    for(i in 0 until depthBuffer.limit())depthBuffer.put(i,0)
    preview.updateDepth(depthBuffer,16,16,72,4,50f,50f,8f,8f,.5f,.5f,identity,.2f)
    check(preview.store.count==0 && !preview.hasDepthPreview) // No invented fallback geometry.
    check(PhotoOrientation.quarterTurnDegrees(1f, 0f) == 0)
    check(PhotoOrientation.quarterTurnDegrees(0f, 1f) == 90)
    check(PhotoOrientation.quarterTurnDegrees(-1f, 0f) == 180)
    check(PhotoOrientation.quarterTurnDegrees(0f, -1f) == 270)
    val rootHalf = kotlin.math.sqrt(.5)
    check(PhotoOrientation.legacyDegrees(0.0, 0.0, -rootHalf, rootHalf) == 90)
    check(PhotoOrientation.legacyDegrees(0.0, 0.0, rootHalf, rootHalf) == 270)
    check(PhotoOrientation.legacyDegrees(0.0, 0.0, 0.0, 1.0) == 0)
    check(PhotoOrientation.legacyDegrees(0.0, 0.0, 1.0, 0.0) == 180)
    check(PhotoOrientation.legacyDegrees(rootHalf, 0.0, 0.0, rootHalf) == 0)
    val selection = PhotoKeyframeSelector()
    val photoWidth=320;val photoHeight=240;val photoStride=photoWidth*2+17
    fun luminance(value:(Int,Int)->Int):YuvPlaneSnapshot {
        val bytes=ByteArray(photoStride*photoHeight)
        for(y in 0 until photoHeight)for(x in 0 until photoWidth)bytes[y*photoStride+x*2]=value(x,y).toByte()
        return YuvPlaneSnapshot(bytes,photoStride,2)
    }
    val sharp=PhotoFrameQuality.analyze(photoWidth,photoHeight,luminance {x,y -> 25+(x*13+y*17+x*y%37)%200})
    val darkPhoto=PhotoFrameQuality.analyze(photoWidth,photoHeight,luminance {_,_ -> 0})
    val brightPhoto=PhotoFrameQuality.analyze(photoWidth,photoHeight,luminance {_,_ -> 255})
    val smooth=PhotoFrameQuality.analyze(photoWidth,photoHeight,luminance {_,_ -> 120})
    check(sharp.rejection==null && darkPhoto.rejection=="underexposed" && brightPhoto.rejection=="overexposed")
    check(smooth.rejection==null && smooth.contrast==0.0)
    val streaming=PhotoKeyframeSelector()
    val ring=(0 until 32).map {i ->
        val a=i*2*Math.PI/32
        floatArrayOf((.3*kotlin.math.sin(a)).toFloat(),0f,(.3*kotlin.math.cos(a)).toFloat(),
            (-kotlin.math.sin(a)).toFloat(),0f,(-kotlin.math.cos(a)).toFloat())
    }
    for(view in ring)streaming.commit(streaming.propose(view,sharp),view,sharp)
    repeat(20) {for(view in ring)check(streaming.propose(view,sharp)==-1)}
    check(streaming.size==32 && streaming.orbitProgress(floatArrayOf(0f,0f,0f))!!.first==12)
    check(streaming.propose(ring[0],darkPhoto)==-1 && streaming.propose(ring[0],brightPhoto)==-1)
    // Different image evidence at the same camera must survive (e.g. a newly
    // visible head marker). Do not infer repetition from the pose alone.
    val changed=PhotoFrameQuality.analyze(photoWidth,photoHeight,luminance {x,y -> 25+(x*7+y*31+x*y%53)%200})
    check(streaming.propose(ring[0],changed)==32)
    val edgeChanged=PhotoFrameQuality.analyze(photoWidth,photoHeight,luminance {x,y ->
        if(x<photoWidth/10)220 else 25+(x*13+y*17+x*y%37)%200
    })
    check(!sharp.sameAppearance(edgeChanged) && streaming.propose(ring[0],edgeChanged)==32)
    val whiteWithEdgeMarker=PhotoFrameQuality.analyze(photoWidth,photoHeight,luminance {x,y ->
        if(x<photoWidth/10 && y<photoHeight/3)0 else 255
    })
    check(whiteWithEdgeMarker.rejection==null)
    check(streaming.propose(ring[0],sharp,preserveEvidence=true)==32)
    // A softer unique side still contributes coverage; low texture is not blur.
    val unique=floatArrayOf(0f,.2f,.3f,0f,0f,-1f)
    check(streaming.propose(unique,sharp.copy(rejection="severeBlur"))==32)
    check(streaming.propose(unique,smooth)==32)
    val nearbySoft=ring[0].copyOf().apply { this[0]+=.015f }
    check(streaming.propose(nearbySoft,sharp.copy(sharpness=sharp.sharpness*.3,rejection="severeBlur"))==-1)
    check(streaming.propose(nearbySoft,changed.copy(rejection="severeBlur"))==32)
    val replace=PhotoKeyframeSelector()
    for(view in ring.take(9))replace.commit(replace.propose(view,sharp),view,sharp)
    check(replace.propose(ring[8],sharp.copy(sharpness=sharp.sharpness*2))==8)
    replace.commit(8,ring[8],sharp.copy(sharpness=sharp.sharpness*2))
    check(replace.size==9 && replace.propose(ring[8],sharp)==-1)
    check(replace.propose(ring[0],sharp.copy(sharpness=sharp.sharpness*2))==9)
    val frontViews = (0 until 160).map { floatArrayOf(it*.002f,0f,0f,0f,0f,-1f) }
    for(view in frontViews)selection.commit(selection.propose(view),view)
    check(selection.size==160)
    check(selection.propose(frontViews.last())==-1)
    // A later backside must be retained even after dense front views filled
    // the budget. The first eight target-seeding images remain protected.
    val back = floatArrayOf(.1f,0f,-.3f,0f,0f,1f)
    val backSlot = selection.propose(back)
    check(backSlot in 8 until 160)
    selection.commit(backSlot,back)
    check(selection.size==160 && selection.propose(back)==-1)
    for(i in 0 until 8)check(selection.propose(frontViews[i])==-1)
    val target = ObjectCaptureBounds(1f, -0.3f, 2f, 0.2f)
    check(target.contains(1.05f, -0.32f, 2.08f))
    check(!target.contains(1.2f, -0.3f, 2f)) // Background stays outside.
    check(!target.contains(1f, -0.5f, 2f)) // Support below the selection.
    check(!target.contains(Float.NaN, -0.3f, 2f))
    val store = ScanPointStore(1, 0.02f)
    check(store.observe(0.101f, 0.101f, 0.101f, 0f, 0f, 2f))
    check(!store.observe(0.109f, 0.109f, 0.109f, 0f, 0f, 0.5f))
    check(store.count == 1)
    check(abs(store.positions[0] - 0.105f) < 0.00001f)
    check(store.origins[2] == 0.5f) // Preserve a real, closer camera pose.
    val before = store.positions[0]
    check(!store.observe(2f, 2f, 2f, 0f, 0f, 0f)) // Full capacity.
    store.observe(0.108f, 0.108f, 0.108f, 0f, 0f, 0.5f)
    check(store.positions[0] > before) // Revisit still refines after capacity fills.
    store.clear()
    check(store.observe(0.001f, 0.001f, 0.001f, 0f, 0f, 1f))
    check(abs(store.positions[0] - 0.001f) < 0.00001f)

    val cells = ScanPointStore(4, 0.02f)
    check(cells.observe(0.001f, 0f, 0f, 0f, 0f, 1f))
    check(cells.observe(-0.001f, 0f, 0f, 0f, 0f, 1f))
    check(cells.observe(0f, 0f, 0.021f, 0f, 0f, 1f))
    check(cells.count == 3)
    check(!cells.observe(Float.NaN, 0f, 0f, 0f, 0f, 1f))

    val y = byteArrayOf(1,2,3,4,99,99,5,6,7,8,99,99,9,10,11,12,99,99,13,14,15,16)
    val u = byteArrayOf(31,99,32,99,99,99,33,99,34)
    val v = byteArrayOf(21,99,22,99,99,99,23,99,24)
    val image = YuvSnapshot(4, 4,
        YuvPlaneSnapshot(y, 6, 1), YuvPlaneSnapshot(u, 6, 2), YuvPlaneSnapshot(v, 6, 2))
    check(image.toNv21().contentEquals(byteArrayOf(
        1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,21,31,22,32,23,33,24,34)))

    val dense = ScanPointStore(150_000, 0.015f)
    val elapsed = measureTimeMillis {
        repeat(100) {
            for (row in 0 until 90) for (col in 0 until 160) {
                dense.observe(col * 0.005f, row * 0.005f, 0.5f, 0f, 0f, 0f)
            }
        }
    }
    check(dense.count > 0)
    println("PASS: revisits refine, capacity remains bounded, zero/negative cells stay distinct, stride-safe YUV packing")
    println("1,440,000 measurements: ${elapsed} ms on this host (not a phone FPS measurement)")
}

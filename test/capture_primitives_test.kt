package com.scan3d.structura

import kotlin.math.abs
import kotlin.system.measureTimeMillis

fun main() {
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
    check(guide.event(990,true,false)["distanceState"]=="targetLost")
    guide.invalidate();check(guide.current(990)==null && guide.reference!=null)
    guide.reset();check(guide.reference==null)
    guide.observe(.5f,2000,"arcoreComputedDepthSurface")
    check(guide.lockReference(2000) && guide.referenceSource=="arcoreComputedDepthSurface")
    check(guide.event(2000,true)["distanceSource"]=="arcoreComputedDepthSurface")
    guide.invalidate();check(guide.event(2001,true)["distanceSource"]==null)
    guide.reset();check(guide.referenceSource==null)

    val depth=java.nio.ByteBuffer.allocate(9*20)
    val conf=java.nio.ByteBuffer.allocate(9*12)
    for(y in 0..8)for(x in 0..8) {
        val p=y*20+x*2;depth.put(p,44);depth.put(p+1,1) // 300 mm with row padding
        conf.put(y*12+x,200.toByte())
    }
    val sample=TargetDepthSampler.sample(depth,conf,9,9,20,2,12,1,100f,100f,4f,4f,.5f,.5f)!!
    check(abs(sample.meters-.3f)<.0001f && sample.z<0)
    for(y in 3..5)for(x in 3..5)conf.put(y*12+x,0)
    check(TargetDepthSampler.sample(depth,conf,9,9,20,2,12,1,100f,100f,4f,4f,.5f,.5f)==null)
    conf.clear();for(i in 0 until conf.limit())conf.put(i,0)
    check(TargetDepthSampler.sample(depth,conf,9,9,20,2,12,1,100f,100f,4f,4f,.5f,.5f)==null)
    for(y in 0..8)for(x in 0..8) {
        conf.put(y*12+x,200.toByte())
        if(x<4){depth.put(y*20+x*2,232.toByte());depth.put(y*20+x*2+1,3)} // background 1 m
    }
    check(TargetDepthSampler.sample(depth,conf,9,9,20,2,12,1,100f,100f,4f,4f,.5f,.5f)==null)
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

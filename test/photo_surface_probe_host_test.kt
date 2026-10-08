package com.scan3d.structura

import kotlin.math.abs

/** Executes the production OpenCV tracker without opening a camera. */
fun main() {
    val width=640;val height=360;val random=java.util.Random(738)
    val source=ByteArray(width*height)
    for(y in 0 until height step 3)for(x in 0 until width step 3) {
        val value=(30+random.nextInt(190)).toByte()
        for(v in y until minOf(height,y+3))for(u in x until minOf(width,x+3))source[v*width+u]=value
    }
    val identity=floatArrayOf(1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f)
    val k=floatArrayOf(440f,440f,320f,180f)
    fun snapshot(step: Int,time: Long,blank: Boolean=false): PhotoSurfaceProbe.Snapshot {
        val image=if(blank)ByteArray(source.size) else ByteArray(source.size) { i -> source[(i/width)*width+minOf(width-1,i%width+step*11)] }
        return PhotoSurfaceProbe.Snapshot(image,width,height,k,identity.copyOf().apply { this[12]=step*.0075f },floatArrayOf(320f,180f),time)
    }
    val probe=PhotoSurfaceProbe()
    try {
        check(probe.process(snapshot(0,1000))==null)
        check(probe.process(snapshot(0,1200))==null) { "A stationary image cannot establish depth" }
        var result: PhotoSurfaceProbe.Measurement?=null
        for(step in 1..4)result=probe.process(snapshot(step,1200+step*200L))
        check(result!=null && result.support>=6 && abs(-result.local[2]-.3f)<.01f)
        for(step in 3 downTo 0)result=probe.process(snapshot(step,3000+(3-step)*200L))
        check(result!=null && abs(-result.local[2]-.3f)<.01f) { "Validated landmarks must survive returning to zero baseline" }
        repeat(12) { i ->
            result=probe.process(snapshot(0,4000+i*200L))
            check(result!=null && result!!.time==4000+i*200L && abs(-result!!.local[2]-.3f)<.01f)
        }
        check(probe.process(snapshot(0,6600,blank=true))==null) { "A blank image cannot refresh old range" }
        check(probe.process(snapshot(0,6800,blank=true))==null)
    } finally { probe.close() }
    val orbit=PhotoSurfaceProbe()
    try {
        check(orbit.process(snapshot(0,1000))==null)
        var result: PhotoSurfaceProbe.Measurement?=null
        var refreshes=0
        for(step in 1..20) {
            result=orbit.process(snapshot(step,1000+step*200L))
            if(orbit.status=="photoReferenceRefreshing")refreshes++
        }
        check(refreshes>0) { "Old corners outside the reticle must trigger reference refresh" }
        check(result!=null && abs(-result.local[2]-.3f)<.01f) { "Current subject patch must reacquire supported range" }
    } finally { orbit.close() }
    println("PASS: production RGB tracker; metric plane, stationary rejection, fresh tracked depth at zero baseline, blank-frame rejection, reticle refresh/reacquisition (synthetic only)")
}

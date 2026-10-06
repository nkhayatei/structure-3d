package com.scan3d.structura

import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

/** Analyse private sources/model on the phone; only aggregate metrics leave it. */
@RunWith(AndroidJUnit4::class)
class PhotoReviewTest {
    @Test fun inspectSavedCaptureOnPhone() {
        val args=InstrumentationRegistry.getArguments()
        val id=args.getString("scan") ?: error("Pass a scan identifier")
        require(id.matches(Regex("scan_[0-9]{8}_[0-9]{6}")))
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val dir=File(context.filesDir,id)
        val output=args.getString("output")
        if(output!=null)require(output.matches(Regex("(phone-replay-|reconstruction_)[0-9]+")))
        val modelDir=if(output==null)dir else File(dir,output)
        val report=JSONObject(File(modelDir,"photo_report.json").readText())
        val center=report.getJSONArray("center")
        val records=File(dir,"poses/trajectory.jsonl").readLines().filter { it.isNotBlank() }.map { JSONObject(it) }
        val angles=records.map { atan2(it.getDouble("tx")-center.getDouble(0),it.getDouble("tz")-center.getDouble(2)) }
            .map { (it*180/Math.PI+360)%360 }.sorted()
        val gaps=angles.zipWithNext { a,b -> b-a }+listOf(angles.first()+360-angles.last())
        val blur=records.map { record ->
            val photo=File(dir,"rgb/frame_%05d.jpg".format(record.getInt("frame")))
            val bitmap=BitmapFactory.decodeFile(photo.absolutePath)
            assertNotNull(bitmap)
            val w=bitmap.width;val h=bitmap.height;val pixels=IntArray(w*h)
            bitmap.getPixels(pixels,0,w,0,0,w,h);bitmap.recycle()
            fun gray(p:Int):Double = ((p shr 16 and 255)*.299+(p shr 8 and 255)*.587+(p and 255)*.114)
            var sum=0.0;var square=0.0;var n=0
            for(y in h/4 until h*3/4 step 3)for(x in w/4 until w*3/4 step 3) {
                val lap=gray(pixels[y*w+x-1])+gray(pixels[y*w+x+1])+gray(pixels[(y-1)*w+x])+gray(pixels[(y+1)*w+x])-4*gray(pixels[y*w+x])
                sum+=lap;square+=lap*lap;++n
            }
            square/n-(sum/n).pow(2)
        }.sorted()
        val meshName=if(output==null)"mesh.stm1" else "photo_mesh.stm1"
        val data=ByteBuffer.wrap(File(modelDir,meshName).readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x53544D31,data.int)
        val n=data.int;val m=data.int;val flags=data.int
        val positions=FloatArray(n*3) { data.float }
        val blueMin=DoubleArray(3) { Double.POSITIVE_INFINITY };val blueMax=DoubleArray(3) { Double.NEGATIVE_INFINITY };var blueVertices=0
        if(flags and 2!=0) {
            val colourOffset=16+n*12+(if(flags and 1!=0)n*12 else 0)
            for(v in 0 until n) {
                val red=data.get(colourOffset+v*4).toInt() and 255
                val green=data.get(colourOffset+v*4+1).toInt() and 255
                val blue=data.get(colourOffset+v*4+2).toInt() and 255
                if(blue>60 && blue>red*1.3 && blue>green*1.1) {
                    ++blueVertices
                    for(j in 0..2) { val p=positions[v*3+j].toDouble();blueMin[j]=min(blueMin[j],p);blueMax[j]=max(blueMax[j],p) }
                }
            }
        }
        data.position(16+n*12+(if(flags and 1!=0)n*12 else 0)+(if(flags and 2!=0)n*4 else 0))
        val edges=HashMap<Long,Int>();val parent=IntArray(n) { it };val triangles=IntArray(m) { data.int }
        fun root(v:Int):Int { var a=v;while(parent[a]!=a) { parent[a]=parent[parent[a]];a=parent[a] };return a }
        val min=DoubleArray(3) { Double.POSITIVE_INFINITY };val max=DoubleArray(3) { Double.NEGATIVE_INFINITY }
        var area=0.0
        for(t in triangles.indices step 3) {
            val a=triangles[t];val b=triangles[t+1];val c=triangles[t+2]
            for(v in intArrayOf(a,b,c)) { assertTrue(v in 0 until n)
                for(j in 0..2) { val value=positions[v*3+j].toDouble();assertTrue(value.isFinite());min[j]=min(min[j],value);max[j]=max(max[j],value) } }
            parent[root(b)]=root(a);parent[root(c)]=root(a)
            for(pair in arrayOf(a to b,b to c,c to a)) {
                val key=(min(pair.first,pair.second).toLong() shl 32) or max(pair.first,pair.second).toLong()
                edges[key]=(edges[key] ?: 0)+1
            }
            val u=DoubleArray(3) { positions[b*3+it].toDouble()-positions[a*3+it] }
            val v=DoubleArray(3) { positions[c*3+it].toDouble()-positions[a*3+it] }
            area+=sqrt((u[1]*v[2]-u[2]*v[1]).pow(2)+(u[2]*v[0]-u[0]*v[2]).pow(2)+(u[0]*v[1]-u[1]*v[0]).pow(2))*.5
        }
        val components=HashMap<Int,Int>()
        for(t in triangles.indices step 3) { val r=root(triangles[t]);components[r]=(components[r] ?: 0)+1 }
        val result=JSONObject().put("frames",records.size)
            .put("recordedSeconds",(records.last().getDouble("timestamp")-records.first().getDouble("timestamp"))/1000)
            .put("largestCameraBearingGapDegrees",gaps.max())
            .put("imageLaplacianVarianceMedian",blur[blur.size/2]).put("imageLaplacianVarianceP10",blur[blur.size/10])
            .put("nativeTriangles",m/3).put("surfaceAreaSquareMeters",area)
            .put("dimensionsMeters",JSONArray((0..2).map { max[it]-min[it] }))
            .put("boundaryEdges",edges.values.count { it==1 }).put("nonManifoldEdges",edges.values.count { it>2 })
            .put("components",components.size).put("largestComponentTriangleFraction",components.values.max().toDouble()/(m/3))
            .put("blueVertices",blueVertices)
        if(blueVertices>0)result.put("blueSurfaceDimensionsMeters",JSONArray((0..2).map { blueMax[it]-blueMin[it] }))
        android.util.Log.i("PhotoReviewTest",result.toString())
        // Persist only inside the phone's private package; no images/models copied.
        File(modelDir,"quality_review.json").writeText(result.toString())
        if(output!=null && args.getString("publish")=="true") {
            File(dir,"latest_reconstruction.json").writeText(JSONObject().put("directory",output).toString())
        }
    }
}

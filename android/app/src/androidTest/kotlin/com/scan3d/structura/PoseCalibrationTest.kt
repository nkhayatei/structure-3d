package com.scan3d.structura

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.ar.core.Pose
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Test
import org.junit.runner.RunWith
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

/** Only aggregate pose calibration metrics leave private phone storage. */
@RunWith(AndroidJUnit4::class)
class PoseCalibrationTest {
    @Test fun inspectRecordedViewingRays() {
        System.loadLibrary("opencv_java4")
        val id=InstrumentationRegistry.getArguments().getString("scan") ?: error("Pass scan")
        require(id.matches(Regex("scan_[0-9]{8}_[0-9]{6}")))
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val records=File(context.filesDir,"$id/poses/trajectory.jsonl").readLines().filter { it.isNotBlank() }.map { JSONObject(it) }
        val poses=records.map { r -> Pose(floatArrayOf(r.getDouble("tx").toFloat(),r.getDouble("ty").toFloat(),r.getDouble("tz").toFloat()),
            floatArrayOf(r.getDouble("qx").toFloat(),r.getDouble("qy").toFloat(),r.getDouble("qz").toFloat(),r.getDouble("qw").toFloat())) }
        val origins=poses.map { p -> p.translation.map { it.toDouble() }.toDoubleArray() }
        val rays=poses.map { p -> p.rotateVector(floatArrayOf(0f,0f,-1f)).map { it.toDouble() }.toDoubleArray() }
        val weights=DoubleArray(poses.size) { 1.0 };var centre=DoubleArray(3)
        repeat(8) {
            val a=DoubleArray(9);val b=DoubleArray(3)
            for(i in poses.indices)for(row in 0..2)for(col in 0..2) {
                val value=weights[i]*((if(row==col)1.0 else 0.0)-rays[i][row]*rays[i][col])
                a[row*3+col]+=value;b[row]+=value*origins[i][col]
            }
            val matrix=Mat(3,3,CvType.CV_64F).apply { put(0,0,*a) }
            val rhs=Mat(3,1,CvType.CV_64F).apply { put(0,0,*b) };val solution=Mat()
            check(Core.solve(matrix,rhs,solution,Core.DECOMP_SVD));solution.get(0,0,centre)
            matrix.release();rhs.release();solution.release()
            for(i in poses.indices) {
                val delta=DoubleArray(3) { centre[it]-origins[i][it] };val depth=delta.indices.sumOf { delta[it]*rays[i][it] }
                val distance=sqrt(delta.indices.sumOf { (delta[it]-depth*rays[i][it]).pow(2) })
                weights[i]=min(1.0,.02/max(distance,.0001))
            }
        }
        val errors=ArrayList<Double>();val depths=ArrayList<Double>()
        for(i in poses.indices) {
            val delta=DoubleArray(3) { centre[it]-origins[i][it] };val depth=delta.indices.sumOf { delta[it]*rays[i][it] }
            depths.add(depth);errors.add(sqrt(delta.indices.sumOf { (delta[it]-depth*rays[i][it]).pow(2) }))
        }
        val ordered=errors.sorted();val sortedDepths=depths.sorted()
        val input=ByteBuffer.wrap(File(context.filesDir,"$id/photo_input.sph1").readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        check(input.int==0x31504853);check(input.int==poses.size)
        var centreConversionError=0.0;var rayConversionError=0.0
        for(i in poses.indices) {
            val pathLength=input.int;input.position(input.position()+pathLength+8+16)
            val rotation=DoubleArray(9) { input.float.toDouble() };val translation=DoubleArray(3) { input.float.toDouble() }
            val origin=DoubleArray(3) { col -> -(0..2).sumOf { row -> rotation[row*3+col]*translation[row] } }
            centreConversionError=max(centreConversionError,sqrt((0..2).sumOf { (origin[it]-origins[i][it]).pow(2) }))
            rayConversionError=max(rayConversionError,sqrt((0..2).sumOf { (rotation[6+it]-rays[i][it]).pow(2) }))
        }
        android.util.Log.i("PoseCalibrationTest",JSONObject().put("frames",poses.size).put("aimMedianErrorMeters",ordered[ordered.size/2])
            .put("aimWithin3cm",errors.count { it<.03 }).put("positiveDepthViews",depths.count { it>.08 && it<2 })
            .put("aimMedianDepthMeters",sortedDepths[sortedDepths.size/2]).put("aimCentre",JSONArray(centre.toList()))
            .put("centreConversionError",centreConversionError).put("rayConversionError",rayConversionError).toString())
    }
}

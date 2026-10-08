package com.scan3d.structura

import kotlin.math.*

/** Metric two-view intersection using calibrated RGB rays and ARCore camera poses.
 * No smoothed-depth, assumed subject size, focal diopters or fabricated range. */
internal object PhotoSurfaceGeometry {
    data class Point(val world: FloatArray, val depth: Float, val reprojection: Float, val angleDegrees: Float)
    /** Re-observe a previously triangulated static landmark in a NEW tracked
     * image. A saved anchor alone cannot refresh a measurement. */
    fun tracked(world: FloatArray,pose: FloatArray,k: FloatArray,x: Float,y: Float): Point? {
        if(world.size!=3 || pose.size!=16 || k.size!=4 ||
            (world.asList()+pose.asList()+k.asList()+listOf(x,y)).any { !it.isFinite() } || k[0]<=0 || k[1]<=0)return null
        val delta=FloatArray(3) { world[it]-pose[it+12] }
        val cx=(0..2).sumOf { (pose[it]*delta[it]).toDouble() }.toFloat()
        val cy=(0..2).sumOf { (pose[it+4]*delta[it]).toDouble() }.toFloat()
        val z=-(0..2).sumOf { (pose[it+8]*delta[it]).toDouble() }.toFloat()
        if(z !in .08f..3f)return null
        val error=hypot(k[0]*cx/z+k[2]-x,k[3]-k[1]*cy/z-y)
        if(!error.isFinite() || error>1.5f)return null
        return Point(world,z,error,0f)
    }
    fun triangulate(a: FloatArray,b: FloatArray,ka: FloatArray,kb: FloatArray,
                    ax: Float,ay: Float,bx: Float,by: Float,onReject: ((String)->Unit)?=null): Point? {
        fun reject(reason: String): Point? { onReject?.invoke(reason);return null }
        if(a.size!=16 || b.size!=16 || ka.size!=4 || kb.size!=4 ||
           (a.asList()+b.asList()+ka.asList()+kb.asList()+listOf(ax,ay,bx,by)).any { !it.isFinite() } ||
           ka[0]<=0 || ka[1]<=0 || kb[0]<=0 || kb[1]<=0)return reject("calibration")
        fun ray(p: FloatArray,k: FloatArray,x: Float,y: Float): DoubleArray {
            val cx=(x-k[2])/k[0];val cy=(k[3]-y)/k[1]
            val r=DoubleArray(3) { (p[it]*cx+p[it+4]*cy-p[it+8]).toDouble() }
            val length=sqrt(r.sumOf { it*it });return DoubleArray(3) { r[it]/length }
        }
        val da=ray(a,ka,ax,ay);val db=ray(b,kb,bx,by)
        val delta=DoubleArray(3) { (a[it+12]-b[it+12]).toDouble() }
        val baseline=sqrt(delta.sumOf { it*it });if(baseline !in .008.. .25)return reject("baseline")
        val dot=da.indices.sumOf { da[it]*db[it] }.coerceIn(-1.0,1.0)
        val angle=acos(dot)*180/PI;if(angle<1.25 || angle>40)return reject("parallax")
        val den=1-dot*dot
        val d=da.indices.sumOf { da[it]*delta[it] };val e=db.indices.sumOf { db[it]*delta[it] }
        val ta=(dot*e-d)/den;val tb=(e-dot*d)/den
        if(ta !in .08..3.0 || tb !in .08..3.0)return reject("intersectionRange")
        val pa=DoubleArray(3) { a[it+12]+ta*da[it] };val pb=DoubleArray(3) { b[it+12]+tb*db[it] }
        val gap=sqrt(pa.indices.sumOf { (pa[it]-pb[it]).pow(2) })
        if(gap>max(.004,min(ta,tb)*.02))return reject("rayGap")
        val world=FloatArray(3) { ((pa[it]+pb[it])*.5).toFloat() }
        fun project(p: FloatArray,k: FloatArray): FloatArray {
            val t=FloatArray(3) { world[it]-p[it+12] }
            val x=(0..2).sumOf { (p[it]*t[it]).toDouble() }.toFloat()
            val y=(0..2).sumOf { (p[it+4]*t[it]).toDouble() }.toFloat()
            val z=-(0..2).sumOf { (p[it+8]*t[it]).toDouble() }.toFloat()
            return floatArrayOf(k[0]*x/z+k[2],k[3]-k[1]*y/z,z)
        }
        val qa=project(a,ka);val qb=project(b,kb)
        if(qa[2]<=0 || qb[2]<=0)return reject("behindCamera")
        val error=max(hypot(qa[0]-ax,qa[1]-ay),hypot(qb[0]-bx,qb[1]-by))
        if(!error.isFinite() || error>1.5f)return reject("reprojection")
        return Point(world,qb[2],error,angle.toFloat())
    }
}

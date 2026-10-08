package com.scan3d.structura

import android.os.SystemClock
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Anchor
import com.google.ar.core.Frame
import com.google.ar.core.Pose
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import org.opencv.video.Video
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.*

/** Bounded RGB-only distance fallback for stationary objects. Optical flow runs
 * on a single worker; the camera/GL thread copies a <=640px luminance image only. */
internal class PhotoSurfaceProbe {
    data class Snapshot(val bytes: ByteArray,val width: Int,val height: Int,val k: FloatArray,
                        val pose: FloatArray,val target: FloatArray,val time: Long)
    // Coordinates are local to the reference-camera anchor, never a cached AR
    // world pose. ARCore may revise world coordinates between any two frames.
    data class Measurement(val local: FloatArray,val time: Long,val support: Int,val error: Float)
    private data class Reference(val snapshot: Snapshot,var gray: Mat,var points: MatOfPoint2f,
                                 val original: Array<Point>,val valid: BooleanArray,
                                 val landmarks: Array<FloatArray?>,var failedSince: Long=-1)
    private val executor=Executors.newSingleThreadExecutor { r -> Thread(r,"PhotoRange").apply { isDaemon=true } }
    private val busy=AtomicBoolean(false)
    private val generation=AtomicInteger()
    private var reference: Reference?=null // worker-owned Mats
    private var workerGeneration=-1
    private var lastAttempt=0L
    private var lastFrame=-1L
    private var origin: Anchor?=null // GL-thread owned
    @Volatile private var measured: Measurement?=null
    @Volatile var status="photoParallaxNeeded"
        private set

    fun reset() { generation.incrementAndGet();measured=null;origin?.detach();origin=null;lastAttempt=0;lastFrame=-1;status="photoParallaxNeeded" }
    fun close() { reset();executor.execute { reference?.gray?.release();reference?.points?.release();reference=null };executor.shutdown() }

    fun update(frame: Frame,now: Long,session: Session) {
        if(frame.camera.trackingState!=TrackingState.TRACKING)return
        if(now-lastAttempt<160 || frame.timestamp==lastFrame || !busy.compareAndSet(false,true))return
        lastAttempt=now;lastFrame=frame.timestamp
        val revision=generation.get()
        try {
            val anchor=origin ?: session.createAnchor(frame.camera.pose).also { origin=it }
            if(anchor.trackingState!=TrackingState.TRACKING) { busy.set(false);measured=null;status="photoOriginUntracked";return }
            val snapshot=frame.acquireCameraImage().use { image ->
                val step=max(1,(image.width+639)/640);val w=image.width/step;val h=image.height/step
                val plane=image.planes[0];val buffer=plane.buffer;val start=buffer.position()
                val bytes=ByteArray(w*h)
                for(y in 0 until h)for(x in 0 until w)bytes[y*w+x]=buffer[start+y*step*plane.rowStride+x*step*plane.pixelStride]
                val k=frame.camera.imageIntrinsics
                val target=FloatArray(2)
                frame.transformCoordinates2d(Coordinates2d.VIEW_NORMALIZED,floatArrayOf(.5f,.5f),Coordinates2d.IMAGE_PIXELS,target)
                val pose=poseRelativeTo(anchor.pose,frame.camera.pose)
                Snapshot(bytes,w,h,floatArrayOf(k.focalLength[0]/step,k.focalLength[1]/step,
                    k.principalPoint[0]/step,k.principalPoint[1]/step),pose,
                    floatArrayOf(target[0]/step,target[1]/step),now)
            }
            executor.execute {
                try {
                    if(revision==generation.get()) {
                        if(workerGeneration!=revision) {
                            reference?.gray?.release();reference?.points?.release();reference=null;workerGeneration=revision
                        }
                        val result=process(snapshot)
                        if(revision==generation.get() && result!=null)measured=result
                    }
                } catch(e: Exception) { status="photoRangeUnavailable";android.util.Log.w("PhotoSurfaceProbe","RGB range failed",e) }
                finally { busy.set(false) }
            }
        } catch(_: Exception) { busy.set(false) }
    }

    fun sample(frame: Frame,now: Long): DepthSurfaceProbe.Sample? {
        val m=measured ?: return null
        val anchor=origin?.takeIf { it.trackingState==TrackingState.TRACKING } ?: return null
        if(now-m.time !in 0..700)return null
        val world=anchor.pose.transformPoint(m.local)
        val camera=frame.camera.pose.inverse().transformPoint(world);val z=-camera[2]
        if(z !in .08f..3f)return null
        val k=frame.camera.imageIntrinsics
        val xy=floatArrayOf(k.focalLength[0]*camera[0]/z+k.principalPoint[0],
            k.principalPoint[1]-k.focalLength[1]*camera[1]/z)
        val view=FloatArray(2)
        frame.transformCoordinates2d(Coordinates2d.IMAGE_PIXELS,xy,Coordinates2d.VIEW_NORMALIZED,view)
        if(abs(view[0]-.5f)>.055f || abs(view[1]-.5f)>.055f)return null
        return DepthSurfaceProbe.Sample(sqrt(camera.sumOf { (it*it).toDouble() }).toFloat(),world,"photoTriangulatedSurface")
    }

    /** Also used by the on-device synthetic shifted-plane regression. */
    internal fun process(s: Snapshot): Measurement? {
        ensureOpenCv()
        val gray=Mat(s.height,s.width,CvType.CV_8UC1);gray.put(0,0,s.bytes)
        var keep=false
        try {
            val r=reference
            val baseline=r?.let { sqrt((0..2).sumOf { i -> (s.pose[i+12]-it.snapshot.pose[i+12]).toDouble().pow(2) }) } ?: 0.0
            if(r==null || r.snapshot.width!=s.width || r.snapshot.height!=s.height || baseline>.25 || s.time-r.snapshot.time>45000) {
                reference?.gray?.release();reference?.points?.release();reference=null
                val mask=Mat.zeros(s.height,s.width,CvType.CV_8UC1)
                val corners=MatOfPoint()
                try {
                    val radius=min(s.width,s.height)*.24
                    Imgproc.rectangle(mask,Point(max(0.0,s.target[0]-radius),max(0.0,s.target[1]-radius)),
                        Point(min((s.width-1).toDouble(),s.target[0]+radius),min((s.height-1).toDouble(),s.target[1]+radius)),Scalar(255.0),-1)
                    Imgproc.goodFeaturesToTrack(gray,corners,160,.015,4.0,mask,5,false,.04)
                    val p=corners.toArray()
                    if(p.size<8) { status="photoTextureNeeded";return null }
                    reference=Reference(s,gray,MatOfPoint2f(*p),p,BooleanArray(p.size) { true },arrayOfNulls(p.size));keep=true;status="photoParallaxNeeded";return null
                } finally { mask.release();corners.release() }
            }
            val next=MatOfPoint2f();val back=MatOfPoint2f()
            val flags=MatOfByte();val backwardFlags=MatOfByte();val errors=MatOfFloat();val backwardErrors=MatOfFloat()
            try {
                val criteria=TermCriteria(TermCriteria.COUNT or TermCriteria.EPS,25,.01)
                Video.calcOpticalFlowPyrLK(r.gray,gray,r.points,next,flags,errors,Size(21.0,21.0),3,criteria)
                Video.calcOpticalFlowPyrLK(gray,r.gray,next,back,backwardFlags,backwardErrors,Size(21.0,21.0),3,criteria)
                val previous=r.points.toArray();val original=r.original;val current=next.toArray();val returned=back.toArray()
                val ok=flags.toArray();val reverse=backwardFlags.toArray()
                val candidates=ArrayList<Pair<Int,PhotoSurfaceGeometry.Point>>()
                var centralTracks=0
                val rejected=linkedMapOf<String,Int>()
                val radius=min(s.width,s.height)*.12
                for(i in original.indices) {
                    if(!r.valid[i])continue
                    if(ok[i].toInt()==0 || reverse[i].toInt()==0 ||
                       hypot(returned[i].x-previous[i].x,returned[i].y-previous[i].y)>1.0) {
                        r.valid[i]=false;continue
                    }
                    if(hypot(current[i].x-s.target[0],current[i].y-s.target[1])>radius)continue
                    ++centralTracks
                    val triangulated=PhotoSurfaceGeometry.triangulate(r.snapshot.pose,s.pose,r.snapshot.k,s.k,
                        original[i].x.toFloat(),original[i].y.toFloat(),current[i].x.toFloat(),current[i].y.toFloat()) {
                        reason -> rejected[reason]=(rejected[reason] ?: 0)+1
                    }
                    val supported=triangulated ?: r.landmarks[i]?.let {
                        PhotoSurfaceGeometry.tracked(it,s.pose,s.k,current[i].x.toFloat(),current[i].y.toFloat())
                    }
                    supported?.let { candidates.add(i to it) }
                }
                // Track every small motion from the last image while retaining
                // the original calibrated rays for the accumulated baseline.
                // Matching a distant reference directly lost fine label features.
                r.gray.release();r.points.release();r.gray=gray;r.points=MatOfPoint2f(*current);keep=true
                if(r.valid.count { it }<8) {
                    r.gray.release();r.points.release();reference=null;keep=true
                    status="photoTextureNeeded";return null
                }
                candidates.sortBy { it.second.depth }
                var cluster: List<Pair<Int,PhotoSurfaceGeometry.Point>>?=null
                for(i in candidates.indices) {
                    val depth=candidates[i].second.depth
                    val group=candidates.drop(i).takeWhile { it.second.depth-depth<=max(.015f,depth*.06f) }
                    if(group.size>=6) { cluster=group;break }
                }
                if(cluster==null) {
                    // Old tracks can remain valid outside the reticle for tens
                    // of seconds. Refresh the current subject patch instead of
                    // waiting for every old corner to disappear.
                    if(r.failedSince<0)r.failedSince=s.time
                    if(centralTracks<8 || (baseline>=.008 && s.time-r.failedSince>=1200)) {
                        r.gray.release();r.points.release();reference=null
                        status="photoReferenceRefreshing"
                    } else status=if(baseline<.008)"photoParallaxNeeded" else "photoCorrespondenceNeeded"
                    android.util.Log.d("PhotoSurfaceProbe","RGB rejected: tracks=${r.valid.count { it }} geometric=${candidates.size} baseline=$baseline reasons=$rejected")
                    return null
                }
                r.failedSince=-1
                // Only a consistent, accepted cluster becomes reusable 3D
                // evidence. Six fresh forward/backward image tracks and current
                // reprojection checks are still required on every update.
                for((index,point) in cluster)r.landmarks[index]=point.world.copyOf()
                val world=FloatArray(3) { axis -> cluster.map { it.second.world[axis] }.sorted()[cluster.size/2] }
                val result=Measurement(world,s.time,cluster.size,cluster.maxOf { it.second.reprojection })
                status="acceptedPhotoTriangulation"
                android.util.Log.d("PhotoSurfaceProbe","RGB support=${result.support} depth=${cluster[cluster.size/2].second.depth} baseline=$baseline error=${result.error}")
                return result
            } finally { next.release();back.release();flags.release();backwardFlags.release();errors.release();backwardErrors.release() }
        } finally { if(!keep)gray.release() }
    }
    companion object {
        internal fun poseRelativeTo(origin: Pose,camera: Pose): FloatArray =
            FloatArray(16).also { origin.inverse().compose(camera).toMatrix(it,0) }
        @Volatile private var loaded=false
        @Synchronized private fun ensureOpenCv() { if(!loaded) { System.loadLibrary("opencv_java4");loaded=true } }
    }
}

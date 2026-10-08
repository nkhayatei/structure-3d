package com.scan3d.structura

import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.os.SystemClock
import android.util.Log
import com.google.ar.core.CameraIntrinsics
import com.google.ar.core.Frame
import com.google.ar.core.Pose
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.sqrt

class ScanPackageLogger(private val context: Context) {
    private val TAG = "ScanPackageLogger"
    
    private var baseDir: File? = null
    private var rgbDir: File? = null
    private var depthDir: File? = null
    private var posesFile: File? = null
    private var trajectoryWriter: FileWriter? = null
    
    private val executor = Executors.newSingleThreadExecutor()
    private val pendingFrames = AtomicInteger(0)
    @Volatile private var isRecording = false
    @Volatile private var frameIndex = 0
    private var sessionId = ""
    val savedFrames: Int get() = frameIndex
    private var objectCapture = false
    private var headCapture = false
    @Volatile var headMarkersVisible = 0; private set
    @Volatile var headMarkersSeen = 0; private set
    @Volatile var headRegionsSeen = 0; private set
    private val seenHeadIds = mutableSetOf<Int>() // RGB worker only
    private val photoSelection = PhotoKeyframeSelector()
    fun orbitProgress(center: ObjectCaptureBounds): Pair<Int, Double>? =
        photoSelection.orbitProgress(floatArrayOf(center.x,center.y,center.z))
    
    // Keyframing state
    @Volatile private var lastSavedPose: Pose? = null
    @Volatile private var lastSavedTime: Long = 0
    private var lastConsideredTime: Long = 0
    private var photoCandidates=0
    private var badExposurePhotos=0
    private var severeBlurPhotos=0
    private var redundantPhotos=0
    private var improvedPhotos=0
    private val MIN_DISTANCE_M = 0.05f // 5 cm
    private val MIN_ROTATION_RAD = 0.087f // ~5 degrees
    private val MIN_TIME_MS = 500L // Diagnostic snapshots, separate from depth fusion.
    
    fun startSession(forObject: Boolean = false, forHead: Boolean = false): String {
        objectCapture = forObject
        headCapture = forHead
        seenHeadIds.clear(); headMarkersVisible=0; headMarkersSeen=0; headRegionsSeen=0
        isRecording = true
        frameIndex = 0
        lastSavedPose = null
        lastSavedTime = 0
        lastConsideredTime = 0
        photoCandidates=0;badExposurePhotos=0;severeBlurPhotos=0;redundantPhotos=0;improvedPhotos=0
        photoSelection.clear()
        
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        sessionId = "scan_$timestamp"
        
        baseDir = File(context.filesDir, sessionId)
        baseDir?.mkdirs()
        
        rgbDir = File(baseDir, "rgb")
        rgbDir?.mkdirs()
        
        depthDir = File(baseDir, "depth")
        depthDir?.mkdirs()
        
        val posesDir = File(baseDir, "poses")
        posesDir.mkdirs()
        
        posesFile = File(posesDir, "trajectory.jsonl")
        trajectoryWriter = FileWriter(posesFile, true)
        
        return baseDir!!.absolutePath
    }
    
    fun processFrame(
        frame: Frame,
        pose: Pose,
        depthImage: android.media.Image? = null,
        confidenceImage: android.media.Image? = null,
        depthIntrinsics: CameraIntrinsics? = null,
    ) {
        if (!isRecording || pendingFrames.get() >= (if(objectCapture)1 else 2) || (!objectCapture && frameIndex >= 160)) return
        val cameraIntrinsics = frame.camera.imageIntrinsics
        
        val currentTime = SystemClock.elapsedRealtime()
        
        // Keyframe selection logic
        var shouldSave = false
        if (lastSavedPose == null) {
            shouldSave = true
        } else {
            val dt = currentTime - lastSavedTime
            if (dt >= (if (objectCapture) 250L else MIN_TIME_MS)) {
                val dx = pose.tx() - lastSavedPose!!.tx()
                val dy = pose.ty() - lastSavedPose!!.ty()
                val dz = pose.tz() - lastSavedPose!!.tz()
                val dist = sqrt(dx*dx + dy*dy + dz*dz)
                
                // Quaternion distance approximation
                val dqx = pose.qx() - lastSavedPose!!.qx()
                val dqy = pose.qy() - lastSavedPose!!.qy()
                val dqz = pose.qz() - lastSavedPose!!.qz()
                val dqw = pose.qw() - lastSavedPose!!.qw()
                val rotDist = sqrt(dqx*dqx + dqy*dqy + dqz*dqz + dqw*dqw)
                
                // Account for quaternion double cover (q and -q represent same rotation)
                val dqx2 = pose.qx() + lastSavedPose!!.qx()
                val dqy2 = pose.qy() + lastSavedPose!!.qy()
                val dqz2 = pose.qz() + lastSavedPose!!.qz()
                val dqw2 = pose.qw() + lastSavedPose!!.qw()
                val rotDist2 = sqrt(dqx2*dqx2 + dqy2*dqy2 + dqz2*dqz2 + dqw2*dqw2)
                
                val minRotDist = minOf(rotDist, rotDist2)
                
                if (dist > (if (objectCapture) 0.01f else MIN_DISTANCE_M) || minRotDist > MIN_ROTATION_RAD) {
                    shouldSave = true
                }
                // Occasionally recheck a stationary view: a sharper replacement
                // after settling is useful, another identical JPEG is not.
                if(objectCapture && dt>=1500 && currentTime-lastConsideredTime>=1500)shouldSave=true
            }
        }
        
        if (!shouldSave) return
        if(objectCapture) {
            if(currentTime-lastConsideredTime<250L)return
            lastConsideredTime=currentTime
        }
        
        val forward = pose.rotateVector(floatArrayOf(0f, 0f, -1f))
        val viewpoint = floatArrayOf(pose.tx(), pose.ty(), pose.tz(), forward[0], forward[1], forward[2])
        var currentFrameIndex = if(objectCapture) -1 else frameIndex
        val displayX = frame.camera.pose.inverse().compose(frame.camera.displayOrientedPose)
            .rotateVector(floatArrayOf(1f, 0f, 0f))
        val displayRotation = PhotoOrientation.quarterTurnDegrees(displayX[0], displayX[1])
        
        // Extract data on main thread/render thread to avoid Image being closed
        // 1. Intrinsics
        var intrinsicsJson: JSONObject? = null
        if (cameraIntrinsics != null && frameIndex == 0) {
            val f = cameraIntrinsics.focalLength
            val p = cameraIntrinsics.principalPoint
            val dims = cameraIntrinsics.imageDimensions
            intrinsicsJson = JSONObject().apply {
                put("fx", f[0])
                put("fy", f[1])
                put("cx", p[0])
                put("cy", p[1])
                put("width", dims[0])
                put("height", dims[1])
            }
        }
        
        // 2. Pose
        val poseObj = JSONObject().apply {
            put("timestamp", currentTime)
            put("frameTimestampNanoseconds", frame.timestamp)
            put("poseSpace", "scanAnchor")
            put("displayRotationDegrees", displayRotation)
            put("frame", currentFrameIndex)
            put("tx", pose.tx())
            put("ty", pose.ty())
            put("tz", pose.tz())
            put("qx", pose.qx())
            put("qy", pose.qy())
            put("qz", pose.qz())
            put("qw", pose.qw())
            val rgbFocal = cameraIntrinsics.focalLength
            val rgbPrincipal = cameraIntrinsics.principalPoint
            val rgbDims = cameraIntrinsics.imageDimensions
            put("rgb", JSONObject().apply {
                put("fx", rgbFocal[0]); put("fy", rgbFocal[1])
                put("cx", rgbPrincipal[0]); put("cy", rgbPrincipal[1])
                put("width", rgbDims[0]); put("height", rgbDims[1])
            })
            if (confidenceImage != null) put("confidence", JSONObject().apply {
                put("rowStride", confidenceImage.planes[0].rowStride)
                put("pixelStride", confidenceImage.planes[0].pixelStride)
                put("timestamp", confidenceImage.timestamp)
            })
            if (depthImage != null && depthIntrinsics != null) {
                val dims = depthIntrinsics.imageDimensions
                val scaleX = depthImage.width.toDouble() / dims[0]
                val scaleY = depthImage.height.toDouble() / dims[1]
                put("depth", JSONObject().apply {
                    put("width", depthImage.width)
                    put("height", depthImage.height)
                    put("rowStride", depthImage.planes[0].rowStride)
                    put("pixelStride", depthImage.planes[0].pixelStride)
                    put("timestamp", depthImage.timestamp)
                    put("fx", depthIntrinsics.focalLength[0] * scaleX)
                    put("fy", depthIntrinsics.focalLength[1] * scaleY)
                    put("cx", depthIntrinsics.principalPoint[0] * scaleX)
                    put("cy", depthIntrinsics.principalPoint[1] * scaleY)
                })
            }
        }
        
        // Only detach bytes here. YUV packing/JPEG encoding happens on the worker.
        // Do not acquire RGB at all for frames that failed the keyframe gate.
        val rgb = try {
            frame.acquireCameraImage().use { image ->
                poseObj.put("rgbTimestampNanoseconds", image.timestamp)
                val planes = image.planes.map { plane ->
                    val buffer = plane.buffer.duplicate()
                    val bytes = ByteArray(buffer.remaining())
                    buffer.get(bytes)
                    YuvPlaneSnapshot(bytes, plane.rowStride, plane.pixelStride)
                }
                YuvSnapshot(image.width, image.height, planes[0], planes[1], planes[2])
            }
        } catch (_: Exception) { null }
        // A missing CPU image is not a captured photograph. Preserve the gate
        // so the next available frame can retry, instead of consuming capacity.
        if (objectCapture && rgb == null) return
        if(!objectCapture) {
            lastSavedPose = pose;lastSavedTime = currentTime;frameIndex++
        }
        
        // 4. Depth Data
        var depthBytes: ByteArray? = null
        if (depthImage != null) {
            val plane = depthImage.planes[0]
            val buffer = plane.buffer.duplicate()
            buffer.position(0)
            depthBytes = ByteArray(buffer.remaining())
            buffer.get(depthBytes)
        }
        val confidenceBytes = confidenceImage?.planes?.get(0)?.buffer?.duplicate()?.let { buffer ->
            buffer.position(0)
            ByteArray(buffer.remaining()).also { buffer.get(it) }
        }
        
        // Offload saving to disk
        val outputDir = baseDir!!
        val rgbOutputDir = rgbDir!!
        val depthOutputDir = depthDir!!
        val writer = trajectoryWriter
        pendingFrames.incrementAndGet()
        executor.submit {
            try {
                val quality=if(objectCapture)rgb!!.photoQuality() else null
                var headJpeg:ByteArray?=null
                var headIds:IntArray?=null
                if(quality!=null) {
                    ++photoCandidates
                    if(quality.rejection!=null && quality.rejection!="severeBlur") {
                        ++badExposurePhotos
                        return@submit
                    }
                    if(headCapture) {
                        headJpeg=encodeJpeg(rgb!!)
                        headIds=try { HeadCapMarkers.detectNative(headJpeg) } catch(e:Exception) {
                            Log.w(TAG,"Cap detector failed; preserving photo",e);null
                        }
                        headMarkersVisible=headIds?.size ?: 0
                    }
                    val newMarkerEvidence=headCapture && (headIds==null || headIds.any {it !in seenHeadIds})
                    currentFrameIndex=photoSelection.propose(viewpoint,quality,newMarkerEvidence)
                    if(currentFrameIndex<0) {
                        if(quality.rejection=="severeBlur")++severeBlurPhotos else ++redundantPhotos
                        return@submit
                    }
                    poseObj.put("frame",currentFrameIndex)
                    poseObj.put("photoQuality",JSONObject().apply {
                        put("meanLuma",quality.mean);put("contrast",quality.contrast)
                        put("sharpness",quality.sharpness)
                        put("blurSuspected",quality.rejection=="severeBlur")
                    })
                }
                if (intrinsicsJson != null) {
                    val file = File(outputDir, "camera_intrinsics.json")
                    FileWriter(file).use { it.write(intrinsicsJson.toString(2)) }
                }
                
                if (rgb != null) {
                    val file = File(rgbOutputDir, String.format("frame_%05d.jpg", currentFrameIndex))
                    val temporary = File(rgbOutputDir, "${file.name}.tmp")
                    val jpeg = headJpeg ?: encodeJpeg(rgb)
                    if(headCapture) {
                        poseObj.put("headCapMarkerIds",org.json.JSONArray((headIds ?: intArrayOf()).toList()))
                    }
                    FileOutputStream(temporary).use { it.write(jpeg) }
                    SavedPhotoPreview.writeOrientation(temporary, displayRotation)
                    check(temporary.renameTo(file)) { "Could not commit photo keyframe" }
                }
                // Append the pose only after its image was committed. A failed
                // replacement must not associate the old pixels with a new pose.
                writer?.append(poseObj.toString() + "\n")
                writer?.flush()
                
                if (depthBytes != null) {
                    val file = File(depthOutputDir, String.format("depth_%05d.bin", currentFrameIndex))
                    FileOutputStream(file).use { it.write(depthBytes) }
                }
                if (confidenceBytes != null) {
                    val confidenceDir = File(outputDir, "confidence").apply { mkdirs() }
                    File(confidenceDir, String.format("confidence_%05d.bin", currentFrameIndex))
                        .writeBytes(confidenceBytes)
                }
                // Count/commit only successfully saved photographs. Rejected
                // candidates never consume slots, change poses or get files.
                if(objectCapture) {
                    if(currentFrameIndex<photoSelection.size)++improvedPhotos
                    photoSelection.commit(currentFrameIndex,viewpoint,quality)
                    frameIndex=photoSelection.size
                    lastSavedTime=currentTime;lastSavedPose=pose
                    if(headCapture) {
                        seenHeadIds.addAll((headIds ?: intArrayOf()).toList())
                        headMarkersSeen=seenHeadIds.size
                        headRegionsSeen=seenHeadIds.map {if(it==48)8 else it/6}.toSet().size
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error saving frame $currentFrameIndex", e)
            } finally {
                pendingFrames.decrementAndGet()
            }
        }
    }
    
    fun finishSession(): String {
        isRecording = false
        executor.submit {
            try {
                trajectoryWriter?.close()
                trajectoryWriter = null
                if(objectCapture) {
                    val file = posesFile!!
                    val retained = file.readLines().filter { it.isNotBlank() }.map { JSONObject(it) }
                        .associateBy { it.getInt("frame") }.values.sortedBy { it.getLong("timestamp") }
                    file.writeText(retained.joinToString("\n", postfix="\n") { it.toString() })
                }
                
                // Create manifest
                val manifest = JSONObject().apply {
                    put("id", sessionId)
                    put("frameCount", frameIndex)
                    put("timestamp", System.currentTimeMillis())
                    put("provider", if (objectCapture) "onDevicePhotos" else "rawDepth")
                    if(objectCapture)put("photoSelection",JSONObject().apply {
                        put("version","capture-quality-v2")
                        put("candidates",photoCandidates);put("retained",frameIndex)
                        put("rejectedExposure",badExposurePhotos);put("rejectedSevereBlur",severeBlurPhotos)
                        put("rejectedRedundantOrCapacity",redundantPhotos);put("replaced",improvedPhotos)
                        put("physicalAccuracyValidated",false)
                    })
                }
                FileWriter(File(baseDir, "manifest.json")).use { it.write(manifest.toString(2)) }
                
            } catch (e: Exception) {
                Log.e(TAG, "Error closing session", e)
            }
        }.get() // Block until all writes are done
        
        return baseDir!!.absolutePath
    }
    
    private fun encodeJpeg(image: YuvSnapshot): ByteArray {
        val yuvImage = YuvImage(image.toNv21(), ImageFormat.NV21, image.width, image.height, null)
        val out = ByteArrayOutputStream()
        yuvImage.compressToJpeg(Rect(0, 0, yuvImage.width, yuvImage.height), 90, out)
        // Preserve CPU camera orientation so saved intrinsics match the image.
        return out.toByteArray()
    }
}

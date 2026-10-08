package com.scan3d.structura

import android.app.Activity
import android.content.Context
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.os.SystemClock
import android.view.Display
import android.view.WindowManager
import com.google.ar.core.Config
import com.google.ar.core.Anchor
import com.google.ar.core.Pose
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.CameraNotAvailableException
import io.flutter.plugin.platform.PlatformView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * Flutter platform view that owns the ARCore [Session] and draws the live camera
 * feed with OpenGL. Depth frames are sampled for progress events; a sparse point
 * cloud is accumulated for [finishSession].
 */
class ArCameraView(
  private val activity: Activity,
) : GLSurfaceView(activity), GLSurfaceView.Renderer, PlatformView {

  private val backgroundRenderer = BackgroundRenderer()
  private val pointCloudRenderer = PointCloudRenderer()
  private val objectPreviewRenderer = PointCloudRenderer()
  private val objectPreview = ObjectTrackingPreview()
  private val worldToPreview = FloatArray(16)
  private val physicalViewMatrix = FloatArray(16)
  private val previewProjection = FloatArray(16)
  private var lastPreviewAttemptMs = 0L
  private var lastPreviewTimestamp = -1L
  private var lastPreviewDepthTimestamp = -1L
  private val previewTargetUv = FloatArray(2)
  private var session: Session? = null
  private var sharedFocusCamera: SharedFocusCamera? = null
  private var sharedCameraAvailable = false
  private var recordingFocusState: String? = null
  private var recordingFocusDiopters: Float? = null
  private var scanAnchor: Anchor? = null
  private val anchorMatrix = FloatArray(16)
  private val anchoredViewMatrix = FloatArray(16)
  private var viewportWidth = 1
  private var viewportHeight = 1
  private var frameCount = 0
  private var hasTof = false
  private var glReady = false
  private var running = false
  private var recording = false
  private var isReadyEmitted = false

  private val scanLogger = ScanPackageLogger(activity)
  private var scanKind = "object"
  private var headProfileJson: String? = null
  private var preparedScanPath: String? = null

  // Primitive arrays and variables for tracking
  private val maxPoints = 150_000
  private var pointStore = ScanPointStore(maxPoints, 0.015f)
  private var objectSizeMeters: Float? = null
  private var completePlanarSurfaces = false
  private var objectBounds: ObjectCaptureBounds? = null
  private val distanceGuide = CaptureDistanceGuide()
  private val depthSurfaceProbe = DepthSurfaceProbe()
  private val photoSurfaceProbe = PhotoSurfaceProbe()
  private var guidanceAnchor: Anchor? = null
  private var lastGuidanceSampleMs = 0L
  private var lastGuidanceEventMs = 0L
  private var guidanceTargetVisible = true
  private var lastGuidanceWorld: FloatArray? = null
  private val points get() = pointStore.positions
  private val cameraOrigins get() = pointStore.origins
  private val pointCount get() = pointStore.count
  private var lastDepthAttemptMs = 0L
  private var lastDepthTimestamp = -1L
  private var lastProgressMs = 0L
  private var lastDepthSuccessMs = 0L
  private var statsStartedMs = 0L
  private var depthFrames = 0
  private var reliablePixels = 0
  private var lastCaptureMs = 0L
  private var tracking = false
  private val viewMatrix = FloatArray(16)
  private val projMatrix = FloatArray(16)
  private val pipViewMatrix = FloatArray(16)
  private val cWorld = FloatArray(4)
  private val cCam = FloatArray(4)
  private val translateMat = FloatArray(16)
  private val poseMatrix = FloatArray(16)
  private val cameraUvIn = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
    put(floatArrayOf(0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f)); position(0)
  }
  private val cameraUvOut = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer()
  private val cameraUvs = FloatArray(8)
  
  private var sumX = 0.0
  private var sumY = 0.0
  private var sumZ = 0.0
  
  private var minX = Float.POSITIVE_INFINITY
  private var maxX = Float.NEGATIVE_INFINITY
  private var minY = Float.POSITIVE_INFINITY
  private var maxY = Float.NEGATIVE_INFINITY
  private var minZ = Float.POSITIVE_INFINITY
  private var maxZ = Float.NEGATIVE_INFINITY

  private val VOXEL_SIZE get() = pointStore.voxelSize

  init {
    preserveEGLContextOnPause = true
    setEGLContextClientVersion(2)
    setEGLConfigChooser(8, 8, 8, 8, 16, 0)
    setRenderer(this)
    renderMode = RENDERMODE_CONTINUOUSLY
    CaptureSessionBridge.attach(this)
  }

  override fun getView() = this

  fun queryTorchSupport(done: (Result<Boolean>) -> Unit) {
    queueEvent {
      val answer=runCatching { torchSupportedLocked() }
      activity.runOnUiThread { done(answer) }
    }
  }

  fun setTorch(enabled: Boolean, done: (Result<Boolean>) -> Unit) {
    queueEvent {
      val answer=runCatching {
        val s=session ?: error("Camera session is not running")
        check(running && torchSupportedLocked()) { "Camera flash is not available" }
        val config=s.config
        config.flashMode=if(enabled) Config.FlashMode.TORCH else Config.FlashMode.OFF
        s.configure(config)
        enabled
      }
      activity.runOnUiThread { done(answer) }
    }
  }

  private fun torchSupportedLocked(): Boolean {
    val s=session ?: return false
    val manager=activity.getSystemService(Context.CAMERA_SERVICE) as android.hardware.camera2.CameraManager
    return manager.getCameraCharacteristics(s.cameraConfig.cameraId)
      .get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE)==true
  }

  private fun turnOffTorchLocked() {
    val s=session ?: return
    try {
      val config=s.config
      if(config.flashMode!=Config.FlashMode.OFF) {
        config.flashMode=Config.FlashMode.OFF
        s.configure(config)
      }
    } catch(e: Exception) { android.util.Log.w(TAG,"Could not clear torch config",e) }
  }

  override fun dispose() {
    queueEvent { cancelSessionLocked();photoSurfaceProbe.close() }
    CaptureSessionBridge.detach(this)
    onPause()
  }

  fun startSession(voxelSizeMeters: Double) {
    queueEvent {
      try {
        if(session!=null) {
          runCatching { session?.pause() }
          sharedFocusCamera?.close();sharedFocusCamera=null
        }
        if (session == null) {
          val s = try {
            Session(activity,setOf(Session.Feature.SHARED_CAMERA)).also { sharedCameraAvailable=true }
          } catch (e: Exception) { sharedCameraAvailable=false;Session(activity) }
          PhotoCameraConfig.configure(s)
          hasTof = s.config.depthMode == Config.DepthMode.AUTOMATIC
          session = s
        }
        if (glReady) {
          session?.setCameraTextureName(backgroundRenderer.textureId)
          session?.setDisplayGeometry(displayRotation(), viewportWidth, viewportHeight)
        }
        running = false
        recording = false
        isReadyEmitted = false
        frameCount = 0
        pointStore = ScanPointStore(maxPoints, voxelSizeMeters.toFloat().coerceIn(0.01f, 0.05f))
        objectSizeMeters = null
        objectBounds = null
        distanceGuide.reset()
        depthSurfaceProbe.reset()
        photoSurfaceProbe.reset()
        guidanceAnchor?.detach();guidanceAnchor=null
        lastGuidanceSampleMs=0L;lastGuidanceEventMs=0L
        guidanceTargetVisible=true;lastGuidanceWorld=null
        objectPreview.clear()
        lastDepthAttemptMs = 0L
        lastDepthTimestamp = -1L
        lastProgressMs = 0L
        lastDepthSuccessMs = 0L
        statsStartedMs = 0L
        depthFrames = 0
        sumX = 0.0
        sumY = 0.0
        sumZ = 0.0
        minX = Float.POSITIVE_INFINITY
        maxX = Float.NEGATIVE_INFINITY
        minY = Float.POSITIVE_INFINITY
        maxY = Float.NEGATIVE_INFINITY
        minZ = Float.POSITIVE_INFINITY
        maxZ = Float.NEGATIVE_INFINITY
        resumeCameraLocked()
      } catch (e: Exception) {
        android.util.Log.e(TAG, "startSession failed", e)
        running = false
        emitCameraError("آماده‌سازی دوربین انجام نشد؛ دوباره اسکن را شروع کنید.")
      }
    }
    onResume()
  }

  private fun resumeCameraLocked() {
    val s=session ?: return
    if(!sharedCameraAvailable) { s.resume();running=true;return }
    val focus=SharedFocusCamera(activity,s)
    sharedFocusCamera=focus
    focus.open(ready={ queueEvent {
      if(session===s && sharedFocusCamera===focus)try {
        s.resume();focus.arResumed();running=true
        // A reopened camera cannot promise the original lens plane. Preserve
        // captured data but require a new scan rather than quietly refocusing.
        if(recording)focus.invalidateLock()
      } catch(e: Exception) {
        android.util.Log.e(TAG,"Shared camera resume failed",e);running=false
        emitCameraError("دوربین باز نشد؛ از صفحه خارج شوید و دوباره اسکن را شروع کنید.")
      }
    } },failed={ error -> queueEvent {
      if(session===s && sharedFocusCamera===focus) {
        if(recording) {
          running=false
          runCatching { s.pause() };focus.close();sharedFocusCamera=null
          emitCameraError("ارتباط با دوربین قطع شد؛ ثبت را تمام کنید یا اسکن تازه‌ای شروع کنید.")
          return@queueEvent
        }
        android.util.Log.w(TAG,"Shared camera unavailable; restoring exclusive ARCore camera",error)
        runCatching { s.pause() };focus.close();sharedFocusCamera=null
        s.close();session=null;sharedCameraAvailable=false
        try {
          val fallback=Session(activity);PhotoCameraConfig.configure(fallback);session=fallback
          hasTof=fallback.config.depthMode==Config.DepthMode.AUTOMATIC
          fallback.setCameraTextureName(backgroundRenderer.textureId)
          fallback.setDisplayGeometry(displayRotation(),viewportWidth,viewportHeight)
          fallback.resume();running=true
        } catch(e: Exception) {
          android.util.Log.e(TAG,"Camera fallback failed",e);running=false
          emitCameraError("دوربین در دسترس نیست؛ دوباره اسکن را شروع کنید.")
        }
      }
    } })
  }

  fun startRecording(objectSize: Float? = null, planarSurfaces: Boolean = false, kind: String = "object", headProfile: String? = null,
                     done: (Result<Unit>)->Unit) {
    queueEvent {
      val s=session
      if(s==null || !running) {
        activity.runOnUiThread { done(Result.failure(IllegalStateException("دوربین هنوز آماده نیست."))) };return@queueEvent
      }
      val begin: (Result<Unit>)->Unit = { answer -> queueEvent {
        if(answer.isFailure || session!==s || !running) {
          activity.runOnUiThread { done(if(answer.isFailure)answer else Result.failure(IllegalStateException("Capture cancelled"))) }
        } else {
      scanKind = kind
      headProfileJson = if(kind=="head") headProfile else null
      completePlanarSurfaces = kind != "head" && planarSurfaces
      preparedScanPath = null
      objectSizeMeters = objectSize?.coerceIn(0.1f, 1f)
      objectBounds = null
      objectPreview.clear()
      lastPreviewAttemptMs = 0L
      lastPreviewTimestamp = -1L
      lastPreviewDepthTimestamp = -1L
      // A small object must not share the room-scanning voxel size.
      objectSizeMeters?.let { size ->
        pointStore = ScanPointStore(maxPoints, (size / 100f).coerceIn(0.002f, 0.008f))
      }
      scanAnchor?.detach()
      scanAnchor = null
      scanLogger.startSession(objectSizeMeters != null, scanKind == "head")
      statsStartedMs = SystemClock.elapsedRealtime()
      // Before Record the centre may have been on the background. Object/head
      // guidance must establish its reference against the actual capture selection.
      guidanceAnchor?.detach();guidanceAnchor=null
      if(objectSizeMeters!=null) {
        distanceGuide.reset();photoSurfaceProbe.reset();guidanceTargetVisible=true;lastGuidanceWorld=null
      } else if(distanceGuide.stable && distanceGuide.lockReference(statsStartedMs)) {
        lastGuidanceWorld?.let { point ->
          guidanceAnchor?.detach()
          guidanceAnchor=session?.createAnchor(Pose.makeTranslation(point))
        }
      }
      recording = true
      recordingFocusState=sharedFocusCamera?.state ?: "unavailable"
      recordingFocusDiopters=sharedFocusCamera?.lensDistance?.takeIf { it.isFinite() }
      activity.runOnUiThread { done(Result.success(Unit)) }
        }
      } }
      val focus=sharedFocusCamera
      if(focus!=null)focus.lock(begin) else begin(Result.success(Unit))
    }
  }

  fun pauseSession() {
    queueEvent {
      try {
        turnOffTorchLocked()
        session?.pause()
        sharedFocusCamera?.close();sharedFocusCamera=null
      } catch (_: Exception) {
      }
      running = false
      distanceGuide.invalidate()
    }
    onPause()
  }

  fun resumeSession() {
    queueEvent {
      try {
        resumeCameraLocked()
      } catch (e: CameraNotAvailableException) {
        android.util.Log.e(TAG, "camera not available", e)
      }
    }
    onResume()
  }
  fun prepareFinishSession(): String {
    preparedScanPath?.let { return it }
    // Freeze on the producer thread before reading its point/pose buffers.
    // Otherwise a depth frame can mutate the arrays while the worker meshes them.
    val stopped = CountDownLatch(1)
    queueEvent {
      running = false
      recording = false
      try {
        turnOffTorchLocked()
        session?.pause()
        sharedFocusCamera?.close();sharedFocusCamera=null
      } finally {
        stopped.countDown()
      }
    }
    check(stopped.await(5, TimeUnit.SECONDS)) { "Capture renderer did not stop" }
    val scanPath = scanLogger.finishSession()
    headProfileJson?.let { File(scanPath,"head_profile.json").writeText(it) }
    File(scanPath,"capture_kind.json").writeText(org.json.JSONObject()
      .put("scanKind",scanKind).put("markerFamily",if(scanKind=="head")"SC20-v1" else org.json.JSONObject.NULL).toString())
    objectBounds?.let { bounds ->
      File(scanPath, "object_bounds.json").writeText(
        "{\"x\":${bounds.x},\"y\":${bounds.y},\"z\":${bounds.z},\"sizeMeters\":${bounds.size},\"voxelMeters\":$VOXEL_SIZE}")
    }
    File(scanPath,"capture_controls.json").writeText(org.json.JSONObject()
      .put("focusStrategy",if(sharedCameraAvailable)"camera2SingleAfTrigger" else "arcoreAutoUnavailableLock")
      .put("focusStateAtStart",recordingFocusState ?: org.json.JSONObject.NULL)
      .put("lockedLensDiopters",recordingFocusDiopters ?: org.json.JSONObject.NULL)
      .put("distanceReferenceMeters",distanceGuide.reference ?: org.json.JSONObject.NULL)
      .put("distanceMinMeters",distanceGuide.lower ?: org.json.JSONObject.NULL)
      .put("distanceMaxMeters",distanceGuide.upper ?: org.json.JSONObject.NULL)
      .put("distanceSource",distanceGuide.referenceSource ?: org.json.JSONObject.NULL)
      .put("distanceGuidanceVersion","rgb-anchor-distance-v6")
      .put("photoDistanceStatus",photoSurfaceProbe.status)
      .put("distanceLastSampleStatus",depthSurfaceProbe.status)
      .put("distanceReprojectedSamples",depthSurfaceProbe.reprojectedSamples).toString())
    preparedScanPath=scanPath
    return scanPath
  }

  fun finishSession(job: ReconstructionWorker.Job? = null): Map<String, Any?> {
    val scanPath=prepareFinishSession()
    var mesh: ByteArray
    val cloud: ByteArray
    var modelDirectory=File(scanPath)
    if (objectSizeMeters != null) {
      if(job!=null) {
        val texturedObject=scanKind=="object" && android.os.Build.SUPPORTED_ABIS.contains("arm64-v8a") &&
          runCatching { OpenMvsReconstructor.backendVersion().startsWith("OpenMVS-") }.getOrDefault(false)
        modelDirectory=job.run(File(scanPath),objectSizeMeters!!,planar=completePlanarSurfaces,
          openMvs=texturedObject,mobileSurface=false,openMvsResolution=640,
          onPhase={ phase -> activity.runOnUiThread { CaptureSessionBridge.eventSink?.success(mapOf(
            "type" to "processing","status" to "photoTexture:$phase","frameCount" to 0,"keyframes" to 0)) } },
          head=scanKind=="head",onProgress={ completed,total ->
            activity.runOnUiThread { CaptureSessionBridge.eventSink?.success(mapOf(
              "type" to "processing", "status" to "reconstructingPhotos",
              "coverage" to completed.toDouble() / total, "keyframes" to total,
              "frameCount" to completed, "vertexCount" to 0)) }
          })
        job.ensureActive()
        mesh=File(modelDirectory,"photo_mesh.stm1").readBytes()
        cloud=File(modelDirectory,"photo_cloud.stc1").readBytes()
      } else {
        val result=PhotoReconstructor.reconstruct(File(scanPath),objectSizeMeters!!,
          planarSurfaces=completePlanarSurfaces,headMode=scanKind=="head",context=activity)
        mesh=result.first;cloud=result.second
      }
    } else {
    if(job!=null) {
      job.ensureActive()
      val input=java.nio.ByteBuffer.allocate(36+pointCount*24).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        .putInt(0x31564e45).putInt(pointCount)
      for(value in floatArrayOf(minX,maxX,minY,maxY,minZ,maxZ,VOXEL_SIZE))input.putFloat(value)
      for(i in 0 until pointCount*3) { if(i%4096==0)job.ensureActive();input.putFloat(points[i]) }
      for(i in 0 until pointCount*3) { if(i%4096==0)job.ensureActive();input.putFloat(cameraOrigins[i]) }
      File(scanPath,"environment_meshing_input.bin").writeBytes(input.array())
      modelDirectory=job.run(File(scanPath),0f,environment=true)
      mesh=File(modelDirectory,"photo_mesh.stm1").readBytes()
      cloud=File(modelDirectory,"photo_cloud.stc1").readBytes()
    } else {
    try {
      if (pointCount == 0 || minX == Float.POSITIVE_INFINITY) {
          mesh = encodeStm1(floatArrayOf(), floatArrayOf(), intArrayOf())
      } else {
          PointMesher.init(minX, maxX, minY, maxY, minZ, maxZ, VOXEL_SIZE)
          PointMesher.addPoints(points, pointCount, cameraOrigins)
          mesh = PointMesher.extractMesh()
      }
    } catch (e: Exception) {
      android.util.Log.e(TAG, "Meshing failed", e)
      mesh = encodeStm1(floatArrayOf(), floatArrayOf(), intArrayOf())
    }
    
    cloud = encodeStc1(points.copyOf(pointCount * 3))
    }
    }
    // Keep the exact native result beside the source frames for scan diagnosis.
    job?.ensureActive()
    if(modelDirectory != File(scanPath)) {
      File(scanPath,"latest_reconstruction.json").writeText(org.json.JSONObject()
        .put("directory",modelDirectory.name).toString())
    }
    File(scanPath, "mesh.stm1").writeBytes(mesh)
    File(scanPath, "cloud.stc1").writeBytes(cloud)
    // Depth API support does not establish that a device has a ToF sensor.
    val quality = "depthFromMotion"
    val id = UUID.randomUUID().toString()
    queueEvent { cancelSessionLocked() }
    onPause()
    return mapOf(
      "id" to id,
      "name" to SavedCaptureStorage.name(File(scanPath)),
      "quality" to quality,
      "gravityAligned" to true,
      "mesh" to mesh,
      "pointCloud" to cloud,
      "scanPackage" to scanPath,
      "objectSizeMeters" to (objectSizeMeters ?: 0f),
      "scanKind" to scanKind,
      "headProfile" to HeadScanMetadata.read(File(scanPath)),
      "reconstructionReport" to PhotoReconstructor.report(modelDirectory),
      "textureDirectory" to modelDirectory.absolutePath.takeIf { File(modelDirectory,"photo_uv.suv1").isFile },
    )
  }

  fun cancelSession() {
    queueEvent { cancelSessionLocked() }
    onPause()
  }

  private fun cancelSessionLocked() {
    turnOffTorchLocked()
    running = false
    recording = false
    scanAnchor?.detach()
    guidanceAnchor?.detach();guidanceAnchor=null
    distanceGuide.reset()
    depthSurfaceProbe.reset()
    photoSurfaceProbe.reset()
    scanAnchor = null
    try {
      session?.pause()
      sharedFocusCamera?.close();sharedFocusCamera=null
      session?.close()
    } catch (_: Exception) {
    }
    session = null
    pointStore.clear()
    objectPreview.clear()
    sumX = 0.0
    sumY = 0.0
    sumZ = 0.0
    minX = Float.POSITIVE_INFINITY
    maxX = Float.NEGATIVE_INFINITY
    minY = Float.POSITIVE_INFINITY
    maxY = Float.NEGATIVE_INFINITY
    minZ = Float.POSITIVE_INFINITY
    maxZ = Float.NEGATIVE_INFINITY
    frameCount = 0
  }

  override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
    GLES20.glClearColor(0.0f, 0.0f, 0.0f, 1.0f)
    backgroundRenderer.createOnGlThread()
    pointCloudRenderer.createOnGlThread()
    objectPreviewRenderer.createOnGlThread()
    glReady = true
    session?.setCameraTextureName(backgroundRenderer.textureId)
  }

  override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
    viewportWidth = width.coerceAtLeast(1)
    viewportHeight = height.coerceAtLeast(1)
    GLES20.glViewport(0, 0, viewportWidth, viewportHeight)
    session?.setDisplayGeometry(displayRotation(), viewportWidth, viewportHeight)
  }

  override fun onDrawFrame(gl: GL10?) {
    GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
    val s = session ?: return
    if (!running || !glReady) return

    try {
      s.setCameraTextureName(backgroundRenderer.textureId)
      val frame = s.update()
      
      // 1. Draw full screen camera background
      GLES20.glViewport(0, 0, viewportWidth, viewportHeight)
      drawCameraBackground(frame)
      val camera = frame.camera
      
      // Object preview is sparse tracking evidence; photo reconstruction stays separate.
      val photoMode = objectSizeMeters != null
      val previewStore = if(photoMode) objectPreview.store else pointStore
      val previewPoints = previewStore.positions
      val previewCount = previewStore.count
      run {
      val pipSize = viewportWidth / 3
      val padding = 40
      GLES20.glViewport(padding, padding, pipSize, pipSize)
      
      // Clear a dark background for the PiP box
      GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
      GLES20.glScissor(padding, padding, pipSize, pipSize)
      GLES20.glClearColor(0.1f, 0.1f, 0.1f, 0.8f)
      GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
      GLES20.glDisable(GLES20.GL_SCISSOR_TEST)

      camera.getViewMatrix(viewMatrix, 0)
      scanAnchor?.let { anchor ->
        anchor.pose.toMatrix(anchorMatrix, 0)
        android.opengl.Matrix.multiplyMM(anchoredViewMatrix, 0, viewMatrix, 0, anchorMatrix, 0)
        anchoredViewMatrix.copyInto(viewMatrix)
      }
      
      // Calculate center of the bounding box to perfectly frame the scan
      
      if (previewCount > 0) {
        val selection = objectPreview.bounds
        val cx = if(photoMode) selection!!.x else (minX + maxX) / 2f
        val cy = if(photoMode) selection!!.y else (minY + maxY) / 2f
        val cz = if(photoMode) selection!!.z else (minZ + maxZ) / 2f
        
        val sizeX = maxX - minX
        val sizeY = maxY - minY
        val sizeZ = maxZ - minZ
        val maxDim = maxOf(sizeX, sizeY, sizeZ, 0.5f) // Minimum scale
        
        // Calculate dynamic distance to fit the whole object + comfortable margins
        // maxDim * 2.0f + 1.5f makes it much larger and more visible, while keeping it safely inside the box
        val distance = if(photoMode) objectSizeMeters!!*2f else maxDim * 2.0f + 1.5f
        
        // Find where the center is in the current camera's view space
        cWorld[0] = cx; cWorld[1] = cy; cWorld[2] = cz; cWorld[3] = 1f
        android.opengl.Matrix.multiplyMV(cCam, 0, viewMatrix, 0, cWorld, 0)
        
        // We must apply the translation in CAMERA space, which means multiplying on the LEFT of viewMatrix.
        // P_cam_new = Translate(-cCam.x, -cCam.y, -distance - cCam.z) * P_cam
        android.opengl.Matrix.setIdentityM(translateMat, 0)
        android.opengl.Matrix.translateM(
          translateMat, 0,
          -cCam[0], -cCam[1], -distance - cCam[2]
        )
        android.opengl.Matrix.multiplyMM(pipViewMatrix, 0, translateMat, 0, viewMatrix, 0)
      } else {
        // Fallback if no points yet
        android.opengl.Matrix.setIdentityM(pipViewMatrix, 0)
      }
      
      if(photoMode) {
        // The inset is square; using the portrait camera projection distorts its shape.
        android.opengl.Matrix.perspectiveM(previewProjection,0,45f,1f,.01f,20f)
        objectPreviewRenderer.draw(previewPoints,previewCount,previewStore.revision,pipViewMatrix,previewProjection)
      } else {
        camera.getProjectionMatrix(projMatrix, 0, 0.1f, 500.0f)
        pointCloudRenderer.draw(previewPoints,previewCount,previewStore.revision,pipViewMatrix,projMatrix)
      }
      }

      // Restore full viewport
      GLES20.glViewport(0, 0, viewportWidth, viewportHeight)

      frameCount++
      tracking = camera.trackingState == TrackingState.TRACKING
      updateCaptureGuidance(frame)
      if (tracking) {
        if (!isReadyEmitted) {
          try {
            frame.acquireCameraImage().use { /* RGB and tracking establish readiness. */ }
            isReadyEmitted = true
            val evt = mapOf("type" to "ready")
            activity.runOnUiThread {
              CaptureSessionBridge.eventSink?.success(evt)
            }
          } catch (e: Exception) {
            // Depth not yet available, will try next frame
          }
        }
        if (recording) {
          if (scanAnchor == null) scanAnchor = s.createAnchor(Pose.makeTranslation(camera.pose.translation))
          if (scanAnchor?.trackingState != TrackingState.TRACKING) {
            tracking = false
            emitProgress()
            return
          }
          // Photo keyframes are independent of fresh/sparse depth availability.
          if (objectSizeMeters != null) {
            val focus=sharedFocusCamera
            if(focus==null || focus.captureAllowed(SystemClock.elapsedRealtime(),frame.androidCameraTimestamp))
              scanLogger.processFrame(frame, capturePose(camera.pose))
            maybeSampleObjectPreview(frame)
          }
          if (objectSizeMeters == null && (sharedFocusCamera==null ||
              sharedFocusCamera!!.captureAllowed(SystemClock.elapsedRealtime(),frame.androidCameraTimestamp)))maybeSampleDepth(frame)
        }
      }
      if (recording) emitProgress()
    } catch (e: CameraNotAvailableException) {
      android.util.Log.e(TAG, "CameraNotAvailable", e)
      running = false
      emitCameraError("ارتباط با دوربین قطع شد؛ دوباره اسکن را شروع کنید.")
    } catch (e: Exception) {
      android.util.Log.e(TAG, "onDrawFrame", e)
    }
  }

  private fun emitCameraError(message: String) {
    activity.runOnUiThread { CaptureSessionBridge.eventSink?.success(mapOf("type" to "error","status" to message)) }
  }

  private fun drawCameraBackground(frame: Frame) {
    cameraUvIn.position(0)
    cameraUvOut.position(0)
    frame.transformDisplayUvCoords(cameraUvIn, cameraUvOut)
    cameraUvOut.position(0)
    cameraUvOut.get(cameraUvs)
    backgroundRenderer.drawTransformed(cameraUvs)
  }

  private fun updateCaptureGuidance(frame: Frame) {
    val now=SystemClock.elapsedRealtime()
    if(!tracking) { distanceGuide.invalidate();depthSurfaceProbe.reset();photoSurfaceProbe.reset();guidanceTargetVisible=true }
    if(tracking && now-lastGuidanceSampleMs>=100) {
      lastGuidanceSampleMs=now
      val trackedSelection=objectPreview.bounds
      val trackedAnchor=scanAnchor?.takeIf { it.trackingState==TrackingState.TRACKING }
      val targetTest: ((FloatArray)->Boolean)? = if(recording && objectSizeMeters!=null && trackedSelection!=null && trackedAnchor!=null) {
        val inverse=trackedAnchor.pose.inverse();
        { point: FloatArray -> GuidanceSurfaceBounds.compatible(
          floatArrayOf(trackedSelection.x,trackedSelection.y,trackedSelection.z),
          inverse.transformPoint(point),trackedSelection.size) }
      } else null
      var sample=if(hasTof)depthSurfaceProbe.sample(frame,viewportWidth,viewportHeight,now,targetTest) else null
      if(sample==null && scanKind=="object") {
        session?.let { photoSurfaceProbe.update(frame,now,it) }
        sample=photoSurfaceProbe.sample(frame,now)
      }
      if(sample==null) {
        distanceGuide.missing()
        if(distanceGuide.current(now)==null)lastGuidanceWorld=null
      }
      else {
        val point=sample.world;val distance=sample.meters
        val locked=guidanceAnchor
        val selection=objectPreview.bounds
        val captureAnchor=scanAnchor
        val photoSurface=sample.source=="photoTriangulatedSurface"
        val targetEstablished=photoSurface || objectSizeMeters==null || (selection!=null && captureAnchor?.trackingState==TrackingState.TRACKING)
        guidanceTargetVisible=if(photoSurface) {
          // Estimated inset bounds can themselves be on the wrong background.
          // RGB triangulation establishes its own supported subject surface.
          locked==null || (locked.trackingState==TrackingState.TRACKING &&
            GuidanceSurfaceBounds.compatible(locked.pose.translation,point,objectSizeMeters))
        } else if(recording && objectSizeMeters!=null && !targetEstablished) {
          false // A visible camera frame is not evidence that the subject's depth was selected.
        } else if(objectSizeMeters!=null && selection!=null && captureAnchor?.trackingState==TrackingState.TRACKING) {
          val local=captureAnchor.pose.inverse().transformPoint(point)
          GuidanceSurfaceBounds.compatible(floatArrayOf(selection.x,selection.y,selection.z),local,selection.size)
        } else objectSizeMeters==null || locked==null ||
          (locked.trackingState==TrackingState.TRACKING &&
            GuidanceSurfaceBounds.compatible(locked.pose.translation,point,objectSizeMeters))
        if(guidanceTargetVisible) {
          distanceGuide.observe(distance,now,sample.source);lastGuidanceWorld=point
          if(recording && targetEstablished && distanceGuide.reference==null && distanceGuide.stable && distanceGuide.lockReference(now))
            guidanceAnchor=session?.createAnchor(Pose.makeTranslation(point))
        } else distanceGuide.invalidate()
      }
    }
    if(now-lastGuidanceEventMs<200)return
    lastGuidanceEventMs=now
    val event=distanceGuide.event(now,tracking,guidanceTargetVisible).toMutableMap()
    if(tracking && event["distanceMeters"]==null && depthSurfaceProbe.status=="unconfirmedComputedDepth")
      event["distanceState"]="surfaceUncertain"
    if(!hasTof && scanKind!="object")event["distanceState"]="unavailable"
    event["distanceSampleStatus"]=depthSurfaceProbe.status
    event["photoDistanceStatus"]=photoSurfaceProbe.status
    if(now%2000<200)android.util.Log.d(TAG,"Distance ${depthSurfaceProbe.status}: meters=${event["distanceMeters"]} source=${event["distanceSource"]} reference=${distanceGuide.reference} compatible=$guidanceTargetVisible selected=${objectPreview.bounds}")
    event["type"]="guidance"
    event["focusState"]=sharedFocusCamera?.state ?: "unavailable"
    activity.runOnUiThread { CaptureSessionBridge.eventSink?.success(event) }
  }

  private fun maybeSampleObjectPreview(frame: Frame) {
    val now = SystemClock.elapsedRealtime()
    if(now-lastPreviewAttemptMs<100)return
    lastPreviewAttemptMs=now
    val anchor=scanAnchor ?: return
    anchor.pose.inverse().toMatrix(worldToPreview,0)
    frame.camera.pose.inverse().toMatrix(physicalViewMatrix,0)
    capturePose(frame.camera.pose).toMatrix(poseMatrix,0)
    // Smoothed depth supplies visible surface samples even when sparse tracking
    // features have too few central matches. It is used only in this inset.
    if(hasTof)try {
      frame.acquireDepthImage16Bits().use { depth ->
        if(depth.timestamp!=lastPreviewDepthTimestamp) {
          lastPreviewDepthTimestamp=depth.timestamp
          val intrinsics=frame.camera.textureIntrinsics
          val dims=intrinsics.imageDimensions
          val sx=depth.width.toFloat()/dims[0];val sy=depth.height.toFloat()/dims[1]
          frame.transformCoordinates2d(Coordinates2d.VIEW_NORMALIZED,floatArrayOf(.5f,.5f),
            Coordinates2d.TEXTURE_NORMALIZED,previewTargetUv)
          val plane=depth.planes[0]
          objectPreview.updateDepth(plane.buffer,depth.width,depth.height,plane.rowStride,plane.pixelStride,
            intrinsics.focalLength[0]*sx,intrinsics.focalLength[1]*sy,
            intrinsics.principalPoint[0]*sx,intrinsics.principalPoint[1]*sy,
            previewTargetUv[0],previewTargetUv[1],poseMatrix,objectSizeMeters!!)
        }
      }
    } catch(_: com.google.ar.core.exceptions.NotYetAvailableException) {
      // Sparse features remain available as an independent fallback.
    }
    try {
      frame.acquirePointCloud().use { cloud ->
        if(cloud.timestamp==lastPreviewTimestamp)return
        lastPreviewTimestamp=cloud.timestamp
        objectPreview.update(cloud.points,worldToPreview,physicalViewMatrix,poseMatrix,objectSizeMeters!!)
      }
    } catch (_: com.google.ar.core.exceptions.NotYetAvailableException) {
      // RGB keyframes continue independently while tracking features become available.
    }
  }

  private fun maybeSampleDepth(frame: Frame) {
    val started = SystemClock.elapsedRealtime()
    if (started - lastDepthAttemptMs < 80) return
    lastDepthAttemptMs = started
    try {
      frame.acquireRawDepthImage16Bits().use { depth ->
      if (depth.timestamp == lastDepthTimestamp) return
      lastDepthTimestamp = depth.timestamp
      frame.acquireRawDepthConfidenceImage().use { confidence ->
      val camera = frame.camera
      // Depth is aligned to the GPU texture crop, not the CPU camera image.
      // Their aspect ratios can differ (e.g. 16:9 depth vs 4:3 CPU image).
      val intrinsics = camera.textureIntrinsics

      if (objectSizeMeters == null) scanLogger.processFrame(frame, capturePose(camera.pose), depth, confidence, intrinsics)
      val intDims = intrinsics.imageDimensions
      val w = depth.width
      val h = depth.height
      val scaleX = w.toFloat() / intDims[0].toFloat()
      val scaleY = h.toFloat() / intDims[1].toFloat()
      
      val fx = intrinsics.focalLength[0] * scaleX
      val fy = intrinsics.focalLength[1] * scaleY
      val cx = intrinsics.principalPoint[0] * scaleX
      val cy = intrinsics.principalPoint[1] * scaleY
      
      val pose = capturePose(camera.pose)
      pose.toMatrix(poseMatrix, 0)
      
      val plane = depth.planes[0]
      val buf = plane.buffer.duplicate()
      val rowStride = plane.rowStride
      val confidencePlane = confidence.planes[0]
      val confidenceBuffer = confidencePlane.buffer.duplicate()
      if (objectSizeMeters != null && objectBounds == null) {
        // Map the on-screen crosshair through ARCore's display crop/rotation.
        // Treat only measured, confident centre pixels as an object seed;
        // interpolated full-depth/background hit tests are not surface evidence.
        val targetUv = FloatArray(2)
        frame.transformCoordinates2d(Coordinates2d.VIEW_NORMALIZED, floatArrayOf(0.5f, 0.5f),
          Coordinates2d.TEXTURE_NORMALIZED, targetUv)
        val targetX = (targetUv[0] * w).toInt().coerceIn(0, w - 1)
        val targetY = (targetUv[1] * h).toInt().coerceIn(0, h - 1)
        val candidates = ArrayList<Int>()
        for (y in maxOf(0, targetY - 3)..minOf(h - 1, targetY + 3)) {
          for (x in maxOf(0, targetX - 3)..minOf(w - 1, targetX + 3)) {
            val ci = y * confidencePlane.rowStride + x * confidencePlane.pixelStride
            val di = y * rowStride + x * plane.pixelStride
            if (ci >= confidenceBuffer.limit() || di + 1 >= buf.limit()) continue
            val conf = confidenceBuffer.get(ci).toInt() and 0xff
            val mm = (buf.get(di).toInt() and 0xff) or ((buf.get(di + 1).toInt() and 0xff) shl 8)
            if (conf >= 128 && mm in 200..2000) candidates.add(mm)
          }
        }
        if (candidates.size >= 5) {
          candidates.sort()
          val z = candidates[candidates.size / 2] / 1000f
          // Reject a centre window straddling very different surfaces.
          if (candidates[candidates.size * 3 / 4] - candidates[candidates.size / 4] < 50) {
            val x = (targetX - cx) * z / fx
            val y = (cy - targetY) * z / fy
            objectBounds = ObjectCaptureBounds(
              poseMatrix[0]*x + poseMatrix[4]*y - poseMatrix[8]*z + poseMatrix[12],
              poseMatrix[1]*x + poseMatrix[5]*y - poseMatrix[9]*z + poseMatrix[13],
              poseMatrix[2]*x + poseMatrix[6]*y - poseMatrix[10]*z + poseMatrix[14], objectSizeMeters!!)
          }
        }
        if (objectBounds == null) {
          reliablePixels = 0
          return
        }
      }
      // Raw depth is sparse: sample every pixel at 160x90 instead of discarding
      // 75% of its already limited measurements. Bound work on larger maps.
      val step = Math.max(1, w / 320)
      reliablePixels = 0
      var i = 0
      while (i < h) {
        var j = 0
        while (j < w) {
          val index = i * rowStride + j * plane.pixelStride
          val confidenceIndex = i * confidencePlane.rowStride + j * confidencePlane.pixelStride
          if (confidenceIndex >= confidenceBuffer.limit() ||
              (confidenceBuffer.get(confidenceIndex).toInt() and 0xff) < 128) {
            j += step
            continue
          }
          if (index + 1 >= buf.limit()) {
            j += step
            continue
          }
          val depthMm = (buf.get(index).toInt() and 0xff) or
            ((buf.get(index + 1).toInt() and 0xff) shl 8)
          if (depthMm in 200..8000) {
            val z = depthMm / 1000.0f
            val xCam = (j - cx) * z / fx
            // Image rows increase downward; ARCore camera Y increases upward.
            val yCam = (cy - i) * z / fy
            val zCam = -z
            
            // Manual matrix multiplication to avoid huge JNI overhead of pose.transformPoint in a tight loop
            val tx0 = poseMatrix[0] * xCam + poseMatrix[4] * yCam + poseMatrix[8] * zCam + poseMatrix[12]
            val tx1 = poseMatrix[1] * xCam + poseMatrix[5] * yCam + poseMatrix[9] * zCam + poseMatrix[13]
            val tx2 = poseMatrix[2] * xCam + poseMatrix[6] * yCam + poseMatrix[10] * zCam + poseMatrix[14]
            if (objectBounds?.contains(tx0, tx1, tx2) == false) {
              j += step
              continue
            }
            reliablePixels++
            
            if (pointStore.observe(tx0, tx1, tx2, poseMatrix[12], poseMatrix[13], poseMatrix[14])) {
                sumX += tx0
                sumY += tx1
                sumZ += tx2
                
                if (tx0 < minX) minX = tx0
                if (tx0 > maxX) maxX = tx0
                if (tx1 < minY) minY = tx1
                if (tx1 > maxY) maxY = tx1
                if (tx2 < minZ) minZ = tx2
                if (tx2 > maxZ) maxZ = tx2
                
            }
          }
          j += step
        }
        i += step
      }
      depthFrames++
      lastDepthSuccessMs = SystemClock.elapsedRealtime()
      lastCaptureMs = lastDepthSuccessMs - started
      }
      }
    } catch (_: Exception) {
      // Depth may be unavailable on some frames.
    }
  }

  private fun emitProgress() {
    val now = SystemClock.elapsedRealtime()
    if (now - lastProgressMs < 300) return
    lastProgressMs = now
    val sink = CaptureSessionBridge.eventSink ?: return
    val coverage = (pointCount / 100_000.0).coerceIn(0.0, 0.98)
    val elapsedSeconds = ((now - statsStartedMs) / 1000.0).coerceAtLeast(1.0)
    val depthFps = depthFrames / elapsedSeconds
    val orbit = if(objectSizeMeters!=null && scanKind=="object")
      objectPreview.bounds?.let { scanLogger.orbitProgress(it) } else null
    val status = when {
      !tracking -> "trackingLost"
      orbit!=null && scanLogger.savedFrames>=30 && orbit.second>60 -> "photoOrbitIncomplete"
      objectSizeMeters != null && scanLogger.savedFrames >= 160 -> "refiningPhotoCoverage"
      objectSizeMeters != null -> "capturingPhotos"
      objectSizeMeters != null && objectBounds == null -> "targetWaiting"
      now - lastDepthSuccessMs > 2000 -> "waitingForDepth"
      reliablePixels < (if (objectSizeMeters != null) 30 else 100) -> "depthSparse"
      pointCount == maxPoints -> "capacity"
      else -> "scanning"
    }
    android.util.Log.d(TAG, "capture points=$pointCount preview=${objectPreview.store.count} previewDepth=${objectPreview.hasDepthPreview} previewPixels=${objectPreview.acceptedDepthPixels} features=${objectPreview.observedFeatures} depthFps=$depthFps reliable=$reliablePixels captureMs=$lastCaptureMs status=$status")
    activity.runOnUiThread {
      sink.success(
        mapOf(
          "coverage" to coverage,
          "frameCount" to frameCount,
          "vertexCount" to (if(objectSizeMeters!=null) objectPreview.store.count else pointCount),
          "depthFps" to depthFps,
          "status" to status,
          "keyframes" to scanLogger.savedFrames,
          "viewSectors" to orbit?.first,
          "largestViewGapDegrees" to orbit?.second,
          "headMarkersVisible" to scanLogger.headMarkersVisible,
          "headMarkersSeen" to scanLogger.headMarkersSeen,
          "headRegionsSeen" to scanLogger.headRegionsSeen,
        ),
      )
    }
  }

  private fun displayRotation(): Int {
    val wm = activity.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    @Suppress("DEPRECATION")
    val display: Display = wm.defaultDisplay
    return display.rotation
  }

  private fun capturePose(pose: Pose): Pose = scanAnchor?.pose?.inverse()?.compose(pose) ?: pose

  private fun encodeStm1(positions: FloatArray, normals: FloatArray, indices: IntArray): ByteArray {
    val vCount = positions.size / 3
    val iCount = indices.size
    val hasNormals = normals.isNotEmpty()
    val flags = if (hasNormals) 0x1 else 0x0
    val size = 16 + positions.size * 4 + (if (hasNormals) normals.size * 4 else 0) + iCount * 4
    val buf = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
    buf.putInt(0x53544D31)
    buf.putInt(vCount)
    buf.putInt(iCount)
    buf.putInt(flags)
    for (f in positions) buf.putFloat(f)
    if (hasNormals) for (f in normals) buf.putFloat(f)
    for (i in indices) buf.putInt(i)
    return buf.array()
  }

  private fun encodeStc1(positions: FloatArray): ByteArray {
    val pCount = positions.size / 3
    val size = 12 + positions.size * 4
    val buf = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
    buf.putInt(0x53544331)
    buf.putInt(pCount)
    buf.putInt(0)
    for (f in positions) buf.putFloat(f)
    return buf.array()
  }

  companion object {
    private const val TAG = "ArCameraView"
  }
}

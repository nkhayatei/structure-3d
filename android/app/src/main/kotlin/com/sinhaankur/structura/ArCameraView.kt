package com.sinhaankur.structura

import android.app.Activity
import android.content.Context
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.view.Display
import android.view.WindowManager
import com.google.ar.core.Config
import com.google.ar.core.Frame
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.CameraNotAvailableException
import io.flutter.plugin.platform.PlatformView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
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
  private var session: Session? = null
  private var viewportWidth = 1
  private var viewportHeight = 1
  private var frameCount = 0
  private var hasTof = false
  private var glReady = false
  private var running = false
  private var recording = false
  private var isReadyEmitted = false

  // Primitive arrays and variables for tracking
  private var points = FloatArray(450_000)
  private var pointCount = 0
  private val maxPoints = 150_000
  
  private var sumX = 0.0
  private var sumY = 0.0
  private var sumZ = 0.0
  
  private var minX = Float.POSITIVE_INFINITY
  private var maxX = Float.NEGATIVE_INFINITY
  private var minY = Float.POSITIVE_INFINITY
  private var maxY = Float.NEGATIVE_INFINITY
  private var minZ = Float.POSITIVE_INFINITY
  private var maxZ = Float.NEGATIVE_INFINITY

  // Primitive hash set to avoid autoboxing overhead for voxel grid
  class LongHashSet(capacity: Int) {
      private val keys = LongArray(capacity)
      private var size = 0
      
      fun add(key: Long): Boolean {
          if (key == 0L) return false
          if (size >= keys.size * 0.75) return false
          var idx = (key.hashCode() and 0x7FFFFFFF) % keys.size
          while (true) {
              val k = keys[idx]
              if (k == key) return false
              if (k == 0L) {
                  keys[idx] = key
                  size++
                  return true
              }
              idx = (idx + 1) % keys.size
          }
      }
      fun clear() {
          keys.fill(0L)
          size = 0
      }
  }
  
  private val voxelGrid = LongHashSet(1_000_000)
  private val VOXEL_SIZE = 0.02f // 2 cm resolution to prevent lag in Flutter viewer

  init {
    preserveEGLContextOnPause = true
    setEGLContextClientVersion(2)
    setEGLConfigChooser(8, 8, 8, 8, 16, 0)
    setRenderer(this)
    renderMode = RENDERMODE_CONTINUOUSLY
    CaptureSessionBridge.attach(this)
  }

  override fun getView() = this

  override fun dispose() {
    queueEvent { cancelSessionLocked() }
    CaptureSessionBridge.detach(this)
    onPause()
  }

  fun startSession(voxelSizeMeters: Double) {
    queueEvent {
      try {
        if (session == null) {
          val s = Session(activity)
          val config = Config(s).apply {
            if (s.isDepthModeSupported(Config.DepthMode.AUTOMATIC)) {
              depthMode = Config.DepthMode.AUTOMATIC
              hasTof = true
            }
            focusMode = Config.FocusMode.AUTO
            updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
          }
          s.configure(config)
          session = s
        }
        if (glReady) {
          session?.setCameraTextureName(backgroundRenderer.textureId)
          session?.setDisplayGeometry(displayRotation(), viewportWidth, viewportHeight)
        }
        session?.resume()
        running = true
        recording = false
        isReadyEmitted = false
        frameCount = 0
        pointCount = 0
        sumX = 0.0
        sumY = 0.0
        sumZ = 0.0
        minX = Float.POSITIVE_INFINITY
        maxX = Float.NEGATIVE_INFINITY
        minY = Float.POSITIVE_INFINITY
        maxY = Float.NEGATIVE_INFINITY
        minZ = Float.POSITIVE_INFINITY
        maxZ = Float.NEGATIVE_INFINITY
        voxelGrid.clear()
      } catch (e: Exception) {
        android.util.Log.e(TAG, "startSession failed", e)
        running = false
      }
    }
    onResume()
  }

  fun startRecording() {
    recording = true
  }

  fun pauseSession() {
    queueEvent {
      try {
        session?.pause()
      } catch (_: Exception) {
      }
      running = false
    }
    onPause()
  }

  fun resumeSession() {
    queueEvent {
      try {
        session?.resume()
        running = true
      } catch (e: CameraNotAvailableException) {
        android.util.Log.e(TAG, "camera not available", e)
      }
    }
    onResume()
  }
  fun finishSession(): Map<String, Any> {
    running = false
    recording = false
    try {
      session?.pause()
    } catch (_: Exception) {}
    var mesh: ByteArray
    try {
      if (pointCount == 0 || minX == Float.POSITIVE_INFINITY) {
          mesh = encodeStm1(floatArrayOf(), floatArrayOf(), intArrayOf())
      } else {
          PointMesher.init(minX, maxX, minY, maxY, minZ, maxZ, VOXEL_SIZE)
          PointMesher.addPoints(points, pointCount, null)
          mesh = PointMesher.extractMesh()
      }
    } catch (e: Exception) {
      android.util.Log.e(TAG, "Meshing failed", e)
      mesh = encodeStm1(floatArrayOf(), floatArrayOf(), intArrayOf())
    }
    
    val cloud = encodeStc1(points.copyOf(pointCount * 3))
    val quality = if (hasTof) "lidar" else "depthFromMotion"
    val id = UUID.randomUUID().toString()
    queueEvent { cancelSessionLocked() }
    onPause()
    return mapOf(
      "id" to id,
      "quality" to quality,
      "gravityAligned" to true,
      "mesh" to mesh,
      "pointCloud" to cloud,
    )
  }

  fun cancelSession() {
    queueEvent { cancelSessionLocked() }
    onPause()
  }

  private fun cancelSessionLocked() {
    running = false
    try {
      session?.pause()
      session?.close()
    } catch (_: Exception) {
    }
    session = null
    pointCount = 0
    sumX = 0.0
    sumY = 0.0
    sumZ = 0.0
    minX = Float.POSITIVE_INFINITY
    maxX = Float.NEGATIVE_INFINITY
    minY = Float.POSITIVE_INFINITY
    maxY = Float.NEGATIVE_INFINITY
    minZ = Float.POSITIVE_INFINITY
    maxZ = Float.NEGATIVE_INFINITY
    voxelGrid.clear()
    frameCount = 0
  }

  override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
    GLES20.glClearColor(0.0f, 0.0f, 0.0f, 1.0f)
    backgroundRenderer.createOnGlThread()
    pointCloudRenderer.createOnGlThread()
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
      
      // 2. Draw Picture-in-Picture (PiP) Point Cloud preview in bottom corner
      val pipSize = viewportWidth / 3
      val padding = 40
      GLES20.glViewport(padding, padding, pipSize, pipSize)
      
      // Clear a dark background for the PiP box
      GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
      GLES20.glScissor(padding, padding, pipSize, pipSize)
      GLES20.glClearColor(0.1f, 0.1f, 0.1f, 0.8f)
      GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
      GLES20.glDisable(GLES20.GL_SCISSOR_TEST)

      val camera = frame.camera
      val viewMatrix = FloatArray(16)
      val projMatrix = FloatArray(16)
      camera.getViewMatrix(viewMatrix, 0)
      
      // Calculate center of the bounding box to perfectly frame the scan
      val pipViewMatrix = FloatArray(16)
      
      if (pointCount > 0) {
        val cx = (minX + maxX) / 2f
        val cy = (minY + maxY) / 2f
        val cz = (minZ + maxZ) / 2f
        
        val sizeX = maxX - minX
        val sizeY = maxY - minY
        val sizeZ = maxZ - minZ
        val maxDim = maxOf(sizeX, sizeY, sizeZ, 0.5f) // Minimum scale
        
        // Calculate dynamic distance to fit the whole object + comfortable margins
        // maxDim * 2.0f + 1.5f makes it much larger and more visible, while keeping it safely inside the box
        val distance = maxDim * 2.0f + 1.5f
        
        // Find where the center is in the current camera's view space
        val cWorld = floatArrayOf(cx, cy, cz, 1.0f)
        val cCam = FloatArray(4)
        android.opengl.Matrix.multiplyMV(cCam, 0, viewMatrix, 0, cWorld, 0)
        
        // We must apply the translation in CAMERA space, which means multiplying on the LEFT of viewMatrix.
        // P_cam_new = Translate(-cCam.x, -cCam.y, -distance - cCam.z) * P_cam
        val translateMat = FloatArray(16)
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
      
      camera.getProjectionMatrix(projMatrix, 0, 0.1f, 500.0f)
      pointCloudRenderer.draw(points, pointCount, pipViewMatrix, projMatrix)

      // Restore full viewport
      GLES20.glViewport(0, 0, viewportWidth, viewportHeight)

      frameCount++
      if (camera.trackingState == TrackingState.TRACKING) {
        if (!isReadyEmitted) {
          try {
            val depth = frame.acquireDepthImage16Bits()
            depth.close()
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
          maybeSampleDepth(frame)
          emitProgress()
        }
      }
    } catch (e: CameraNotAvailableException) {
      android.util.Log.e(TAG, "CameraNotAvailable", e)
      running = false
    } catch (e: Exception) {
      android.util.Log.e(TAG, "onDrawFrame", e)
    }
  }

  private fun drawCameraBackground(frame: Frame) {
    val uvsIn = floatArrayOf(0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f)
    val uvsOut = FloatArray(8)
    val inBuf = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    val outBuf = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    inBuf.put(uvsIn)
    inBuf.position(0)
    frame.transformDisplayUvCoords(inBuf, outBuf)
    outBuf.position(0)
    outBuf.get(uvsOut)
    backgroundRenderer.drawTransformed(uvsOut)
  }

  private fun maybeSampleDepth(frame: Frame) {
    if (pointCount >= maxPoints) return
    if (frameCount % 4 != 0) return
    try {
      val depth = frame.acquireDepthImage16Bits()
      val camera = frame.camera
      val intrinsics = camera.imageIntrinsics
      val intDims = intrinsics.imageDimensions
      val w = depth.width
      val h = depth.height
      val scaleX = w.toFloat() / intDims[0].toFloat()
      val scaleY = h.toFloat() / intDims[1].toFloat()
      
      val fx = intrinsics.focalLength[0] * scaleX
      val fy = intrinsics.focalLength[1] * scaleY
      val cx = intrinsics.principalPoint[0] * scaleX
      val cy = intrinsics.principalPoint[1] * scaleY
      
      val pose = camera.pose
      val poseMatrix = FloatArray(16)
      pose.toMatrix(poseMatrix, 0)
      
      val plane = depth.planes[0]
      val buf = plane.buffer.duplicate()
      val rowStride = plane.rowStride
      // Dense sampling: step proportional to width, approx 80 points across
      val step = Math.max(2, w / 80)
      var i = 0
      while (i < h) {
        var j = 0
        while (j < w) {
          val index = i * rowStride + j * 2
          if (index + 1 >= buf.limit()) {
            j += step
            continue
          }
          val depthMm = (buf.get(index).toInt() and 0xff) or
            ((buf.get(index + 1).toInt() and 0xff) shl 8)
          if (depthMm in 200..8000) {
            val z = depthMm / 1000.0f
            val xCam = (j - cx) * z / fx
            val yCam = (i - cy) * z / fy
            val zCam = -z
            
            // Manual matrix multiplication to avoid huge JNI overhead of pose.transformPoint in a tight loop
            val tx0 = poseMatrix[0] * xCam + poseMatrix[4] * yCam + poseMatrix[8] * zCam + poseMatrix[12]
            val tx1 = poseMatrix[1] * xCam + poseMatrix[5] * yCam + poseMatrix[9] * zCam + poseMatrix[13]
            val tx2 = poseMatrix[2] * xCam + poseMatrix[6] * yCam + poseMatrix[10] * zCam + poseMatrix[14]
            
            // Spatial Hashing (Voxel Grid) to prevent duplicates
            val vx = (tx0 / VOXEL_SIZE).toInt()
            val vy = (tx1 / VOXEL_SIZE).toInt()
            val vz = (tx2 / VOXEL_SIZE).toInt()
            val hx = (vx.toLong() and 0x1FFFFFL) shl 42
            val hy = (vy.toLong() and 0x1FFFFFL) shl 21
            val hz = (vz.toLong() and 0x1FFFFFL)
            // Ensure hash is never 0L
            val hash = (hx or hy or hz).let { if (it == 0L) 1L else it }
            
            if (voxelGrid.add(hash)) {
                val ptIdx = pointCount * 3
                points[ptIdx] = tx0
                points[ptIdx + 1] = tx1
                points[ptIdx + 2] = tx2
                sumX += tx0
                sumY += tx1
                sumZ += tx2
                
                if (tx0 < minX) minX = tx0
                if (tx0 > maxX) maxX = tx0
                if (tx1 < minY) minY = tx1
                if (tx1 > maxY) maxY = tx1
                if (tx2 < minZ) minZ = tx2
                if (tx2 > maxZ) maxZ = tx2
                
                pointCount++
                if (pointCount >= maxPoints) {
                  depth.close()
                  return
                }
            }
          }
          j += step
        }
        i += step
      }
      depth.close()
    } catch (_: Exception) {
      // Depth may be unavailable on some frames.
    }
  }

  private fun emitProgress() {
    if (frameCount % 6 != 0) return
    val sink = CaptureSessionBridge.eventSink ?: return
    val coverage = (pointCount / 100_000.0).coerceIn(0.0, 0.98)
    activity.runOnUiThread {
      sink.success(
        mapOf(
          "coverage" to coverage,
          "frameCount" to frameCount,
          "vertexCount" to pointCount,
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

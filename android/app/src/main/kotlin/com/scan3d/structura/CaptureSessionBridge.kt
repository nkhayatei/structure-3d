package com.scan3d.structura

import io.flutter.plugin.common.EventChannel

/**
 * Shared handle between [StructuraCapturePlugin] (Method/Event channels) and the
 * live [ArCameraView] platform view that owns the ARCore session + GL loop.
 *
 * Dart creates the platform view first, then calls `start`. If `start` arrives
 * a beat early, we remember it and run once the view attaches.
 */
object CaptureSessionBridge {
  @Volatile
  var view: ArCameraView? = null
    private set

  @Volatile
  private var pendingStart = false

  @Volatile
  private var pendingVoxelSize = 0.03

  @Volatile
  var eventSink: EventChannel.EventSink? = null

  fun attach(v: ArCameraView) {
    view = v
    if (pendingStart) {
      pendingStart = false
      v.startSession(pendingVoxelSize)
    }
  }

  fun detach(v: ArCameraView) {
    if (view === v) view = null
  }

  fun start(voxelSize: Double) {
    val v = view
    if (v != null) {
      v.startSession(voxelSize)
    } else {
      pendingStart = true
      pendingVoxelSize = voxelSize
    }
  }

  fun pause() {
    view?.pauseSession()
  }

  fun resume() {
    view?.resumeSession()
  }

  fun finish(job: ReconstructionWorker.Job? = null): Map<String, Any?> {
    pendingStart = false
    return view?.finishSession(job) ?: emptyFinish()
  }

  fun prepareFinish(): String = view?.prepareFinishSession()
    ?: error("Capture view is not available")

  fun startRecording(objectSizeMeters: Float? = null, planarSurfaces: Boolean = false, kind: String = "object", headProfile: String? = null,
                     done: (Result<Unit>)->Unit) {
    val v=view
    if(v==null)done(Result.failure(IllegalStateException("Capture view is not available")))
    else v.startRecording(objectSizeMeters, planarSurfaces, kind, headProfile,done)
  }

  fun cancel() {
    pendingStart = false
    view?.cancelSession()
  }

  private fun emptyFinish(): Map<String, Any> = mapOf(
    "id" to java.util.UUID.randomUUID().toString(),
    "quality" to "depthFromMotion",
    "gravityAligned" to true,
    "mesh" to ByteArray(16).also {
      // Minimal empty STM1 header so Dart's MeshCodec still parses.
      val buf = java.nio.ByteBuffer.wrap(it).order(java.nio.ByteOrder.LITTLE_ENDIAN)
      buf.putInt(0x53544D31)
      buf.putInt(0)
      buf.putInt(0)
      buf.putInt(0)
    },
  )
}

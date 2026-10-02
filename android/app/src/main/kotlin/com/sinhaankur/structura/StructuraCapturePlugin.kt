package com.sinhaankur.structura

import android.app.Activity
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.Session
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel

/**
 * Android capture bridge — ARCore Depth API.
 *
 * Method/Event channels stay here; the live camera + GL loop live in
 * [ArCameraView] (platform view), coordinated via [CaptureSessionBridge].
 */
class StructuraCapturePlugin(private val activity: Activity) :
  MethodChannel.MethodCallHandler, EventChannel.StreamHandler {

  private var hasTof = false

  fun register(messenger: BinaryMessenger) {
    MethodChannel(messenger, "structura/capture").setMethodCallHandler(this)
    EventChannel(messenger, "structura/capture/events").setStreamHandler(this)
  }

  override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
    when (call.method) {
      "querySupport" -> result.success(querySupport())
      "start" -> {
        val voxel = (call.argument<Number>("voxelSize"))?.toDouble() ?: 0.03
        CaptureSessionBridge.start(voxel)
        result.success(null)
      }
      "pause" -> {
        CaptureSessionBridge.pause()
        result.success(null)
      }
      "resume" -> {
        CaptureSessionBridge.resume()
        result.success(null)
      }
      "startRecording" -> {
        CaptureSessionBridge.startRecording()
        result.success(null)
      }
      "finish" -> {
        Thread {
          val resultData = CaptureSessionBridge.finish()
          activity.runOnUiThread {
            result.success(resultData)
          }
        }.start()
      }
      "cancel" -> {
        CaptureSessionBridge.cancel()
        result.success(null)
      }
      else -> result.notImplemented()
    }
  }

  private fun querySupport(): Map<String, Any> {
    val availability = ArCoreApk.getInstance().checkAvailability(activity)
    if (!availability.isSupported) {
      return mapOf(
        "supported" to false,
        "quality" to "unknown",
        "reason" to "ARCore isn't supported on this device.",
      )
    }
    return try {
      val s = Session(activity)
      val depthSupported = s.isDepthModeSupported(Config.DepthMode.AUTOMATIC)
      hasTof = depthSupported
      s.close()
      if (depthSupported) {
        mapOf(
          "supported" to true,
          "quality" to if (hasTof) "lidar" else "depthFromMotion",
        )
      } else {
        mapOf(
          "supported" to false,
          "quality" to "unknown",
          "reason" to "This phone's ARCore build has no Depth API support.",
        )
      }
    } catch (e: Exception) {
      mapOf(
        "supported" to false,
        "quality" to "unknown",
        "reason" to (e.message ?: "ARCore error"),
      )
    }
  }

  override fun onListen(arguments: Any?, events: EventChannel.EventSink?) {
    CaptureSessionBridge.eventSink = events
  }

  override fun onCancel(arguments: Any?) {
    CaptureSessionBridge.eventSink = null
  }
}

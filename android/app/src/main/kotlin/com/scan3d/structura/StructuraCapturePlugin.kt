package com.scan3d.structura

import android.app.Activity
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.Session
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject

/**
 * Android capture bridge — ARCore Depth API.
 *
 * Method/Event channels stay here; the live camera + GL loop live in
 * [ArCameraView] (platform view), coordinated via [CaptureSessionBridge].
 */
class StructuraCapturePlugin(private val activity: Activity) :
  MethodChannel.MethodCallHandler, EventChannel.StreamHandler {

  private var hasTof = false
  private val processing = AtomicBoolean(false)

  fun register(messenger: BinaryMessenger) {
    MethodChannel(messenger, "structura/capture").setMethodCallHandler(this)
    EventChannel(messenger, "structura/capture/events").setStreamHandler(this)
  }

  override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
    when (call.method) {
      "querySupport" -> result.success(querySupport())
      "queryTorchSupport" -> {
        val view=CaptureSessionBridge.view
        if(view==null) { result.success(false);return }
        view.queryTorchSupport { answer -> answer.fold({ result.success(it) }, { result.error("torch_failed",it.message,null) }) }
      }
      "setTorch" -> {
        val view=CaptureSessionBridge.view
        if(view==null) { result.error("torch_failed","Camera session is not running",null);return }
        view.setTorch(call.argument<Boolean>("enabled")==true) { answer ->
          answer.fold({ result.success(it) }, { result.error("torch_failed",it.message,null) })
        }
      }
      "listPhotoCaptures" -> {
        val captures = activity.filesDir.listFiles().orEmpty()
          .filter { it.isDirectory && it.name.matches(Regex("scan_[0-9]{8}_[0-9]{6}")) }
          .sortedByDescending { it.name }.take(50).mapNotNull { dir ->
            val count = File(dir, "rgb").listFiles().orEmpty().count { it.name.endsWith(".jpg") }
            if (count < 3 || !File(dir, "poses/trajectory.jsonl").isFile) null
            else {
              val model = savedModelDirectory(dir)
              val report = File(model, "photo_report.json").takeIf { it.isFile }?.readText()?.let { JSONObject(it) }
              mapOf("id" to dir.name, "frames" to count,
                "name" to SavedCaptureStorage.name(dir),
                "scanKind" to SavedCaptureStorage.kind(dir),
                "modelAvailable" to (File(model,"photo_mesh.stm1").isFile || File(model,"mesh.stm1").isFile),
                "hasReconstruction" to (model != dir),
                "originalModelAvailable" to (File(dir,"photo_mesh.stm1").isFile || File(dir,"mesh.stm1").isFile),
                "objectSizeMeters" to report?.optDouble("selectionMeters", .15),
                "planarSurfaces" to (report?.optBoolean("completePlanarSurfaces", false) ?: false))
            }
          }
        result.success(captures)
      }
      "capturePreview" -> {
        try {
          val dir = packageDirectory(call.argument<String>("id"))
          val photo = File(dir, "rgb").listFiles().orEmpty().filter { it.name.matches(Regex("frame_[0-9]{5}\\.jpg")) }.minByOrNull { it.name }
          result.success(photo?.let { SavedPhotoPreview.read(it, dir) })
        } catch (e: Exception) { result.error("capture_missing", e.message, null) }
      }
      "reconstructSavedCapture" -> {
        if (!processing.compareAndSet(false, true)) { result.error("capture_busy", "A reconstruction is already running", null); return }
        Thread {
          try {
            val dir = packageDirectory(call.argument<String>("id"))
            val size = call.argument<Number>("objectSizeMeters")?.toFloat() ?: .15f
            val output = File(dir, "reconstruction_${System.currentTimeMillis()}")
            val kind = SavedCaptureStorage.kind(dir)
            val planar = kind != "head" && (call.argument<Boolean>("planarSurfaces") ?: false)
            val (mesh, cloud) = PhotoReconstructor.reconstruct(dir, size, photoProgress(), output, planar, kind == "head", context = activity)
            File(dir, "latest_reconstruction.json").writeText(JSONObject().put("directory", output.name).toString())
            val scan = mapOf("id" to UUID.randomUUID().toString(), "quality" to "depthFromMotion",
              "name" to SavedCaptureStorage.name(dir),
              "scanKind" to kind,
              "headProfile" to HeadScanMetadata.read(dir),
              "gravityAligned" to true, "objectSizeMeters" to size, "mesh" to mesh, "pointCloud" to cloud,
              "reconstructionReport" to PhotoReconstructor.report(output))
            activity.runOnUiThread { result.success(scan) }
          } catch (e: Exception) { activity.runOnUiThread { result.error("reconstruction_failed", e.message, null) } }
          finally { processing.set(false) }
        }.start()
      }
      "loadSavedCapture" -> {
        if (!processing.compareAndSet(false, true)) { result.error("capture_busy", "A saved scan operation is already running", null); return }
        Thread {
          try {
            val dir=packageDirectory(call.argument<String>("id"))
            val model=if(call.argument<Boolean>("original")==true) dir else savedModelDirectory(dir)
            val mesh=File(model,"photo_mesh.stm1").takeIf { it.isFile } ?: File(model,"mesh.stm1")
            val cloud=File(model,"photo_cloud.stc1").takeIf { it.isFile } ?: File(model,"cloud.stc1")
            val report=File(model,"photo_report.json").takeIf { it.isFile }?.readText()?.let { JSONObject(it) }
            val scan=mapOf("id" to dir.name, "quality" to "depthFromMotion", "gravityAligned" to true,
              "name" to SavedCaptureStorage.name(dir),
              "scanKind" to SavedCaptureStorage.kind(dir),
              "headProfile" to HeadScanMetadata.read(dir),
              "objectSizeMeters" to report?.optDouble("selectionMeters", .15),
              "mesh" to mesh.readBytes(), "pointCloud" to cloud.takeIf { it.isFile }?.readBytes(),
              "reconstructionReport" to PhotoReconstructor.report(model))
            activity.runOnUiThread { result.success(scan) }
          } catch(e: Exception) { activity.runOnUiThread { result.error("capture_missing",e.message,null) } }
          finally { processing.set(false) }
        }.start()
      }
      "deleteSavedCapture" -> {
        if(CaptureSessionBridge.view!=null) { result.error("capture_busy","Finish live capture before deleting a saved scan",null);return }
        if(!processing.compareAndSet(false,true)) { result.error("capture_busy","A saved scan operation is already running",null);return }
        Thread {
          try {
            SavedCaptureStorage.delete(activity.filesDir,call.argument<String>("id"))
            activity.runOnUiThread { result.success(null) }
          } catch(e: Exception) { activity.runOnUiThread { result.error("capture_delete_failed",e.message,null) } }
          finally { processing.set(false) }
        }.start()
      }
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
        val objectSize = call.argument<Number>("objectSizeMeters")?.toFloat()
        val kind = call.argument<String>("scanKind") ?: if (objectSize == null) "environment" else "object"
        if (kind !in setOf("head", "environment", "object") || (kind != "environment" && objectSize == null)) {
          result.error("invalid_scan_kind", "Select a valid scan type and capture size", null); return
        }
        val profile=try { if(kind=="head")HeadScanMetadata.validate(call.argument<Map<String,Any?>>("headProfile")) else null }
          catch(e:Exception) { result.error("invalid_head_profile",e.message,null);return }
        CaptureSessionBridge.startRecording(if (kind == "environment") null else objectSize,
          kind != "head" && (call.argument<Boolean>("planarSurfaces") ?: false), kind, profile) { answer ->
          answer.fold(onSuccess={ result.success(null) },onFailure={ result.error("focus_lock_failed",it.message,null) })
        }
      }
      "finish" -> {
        if (!processing.compareAndSet(false, true)) { result.error("capture_busy", "A reconstruction is already running", null); return }
        Thread {
          try {
            val resultData = CaptureSessionBridge.finish()
            activity.runOnUiThread { result.success(resultData) }
          } catch (e: Exception) {
            activity.runOnUiThread {
              result.error("capture_failed", e.message ?: "Capture failed", mapOf("captureStopped" to true))
            }
          } finally { processing.set(false) }
        }.start()
      }
      "prepareFinish" -> {
        if(!processing.compareAndSet(false,true)) { result.error("capture_busy","A saved scan operation is already running",null);return }
        Thread {
          try {
            val id=File(CaptureSessionBridge.prepareFinish()).name
            activity.runOnUiThread { result.success(id) }
          } catch(e: Exception) { activity.runOnUiThread { result.error("capture_failed",e.message,mapOf("captureStopped" to true)) } }
          finally { processing.set(false) }
        }.start()
      }
      "setCaptureName" -> {
        try {
          SavedCaptureStorage.saveName(activity.filesDir,call.argument<String>("id"),call.argument<String>("name"))
          result.success(null)
        } catch(e: Exception) { result.error("capture_name_failed",e.message,null) }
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
        "supportsPhotoReconstruction" to true,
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
          "quality" to "depthFromMotion",
          "supportsHeadCapScanning" to true,
          "supportsPhotoReconstruction" to true,
        )
      } else {
        mapOf(
          "supported" to true,
          "quality" to "depthFromMotion",
          "supportsHeadCapScanning" to true,
          "supportsPhotoReconstruction" to true,
          "reason" to "Object photos are supported; room scanning requires the Depth API.",
        )
      }
    } catch (e: Exception) {
      mapOf(
        "supported" to false,
        "quality" to "unknown",
        "reason" to (e.message ?: "ARCore error"),
        "supportsPhotoReconstruction" to true,
      )
    }
  }

  private fun packageDirectory(id: String?): File {
    return SavedCaptureStorage.directory(activity.filesDir,id)
  }

  private fun savedModelDirectory(dir: File): File {
    val pointer=File(dir,"latest_reconstruction.json")
    if(!pointer.isFile)return dir
    val name=JSONObject(pointer.readText()).getString("directory")
    require(name.matches(Regex("(reconstruction_|phone-replay-)[0-9]+"))) { "Invalid reconstruction identifier" }
    val model=File(dir,name).canonicalFile
    require(model.parentFile==dir.canonicalFile && model.isDirectory) { "Saved reconstruction not found" }
    return model
  }

  private fun photoProgress() = object : PhotoReconstructor.Progress {
    override fun onProgress(completed: Int, total: Int) {
      activity.runOnUiThread { CaptureSessionBridge.eventSink?.success(mapOf(
        "type" to "processing", "coverage" to completed.toDouble() / total,
        "frameCount" to completed, "keyframes" to total, "status" to "reconstructingPhotos")) }
    }
  }

  override fun onListen(arguments: Any?, events: EventChannel.EventSink?) {
    CaptureSessionBridge.eventSink = events
  }

  override fun onCancel(arguments: Any?) {
    CaptureSessionBridge.eventSink = null
  }
}

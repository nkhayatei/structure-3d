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
      "openMvsAvailable" -> {
        val available = try { OpenMvsReconstructor.backendVersion().startsWith("OpenMVS-") }
          catch (_: LinkageError) { false }
        result.success(available)
      }
      "reconstructOpenMvs", "loadOpenMvs" -> {
        if (!processing.compareAndSet(false,true)) { result.error("capture_busy","A reconstruction is already running",null);return }
        val job=if(call.method=="reconstructOpenMvs")ReconstructionWorker.begin(activity) else null
        Thread {
          try {
            val dir=packageDirectory(call.argument<String>("id"))
            require(SavedCaptureStorage.kind(dir)=="object") { "این نمونهٔ آزمایشی فعلاً برای جسم ثابت است." }
            val size=call.argument<Number>("objectSizeMeters")?.toFloat() ?: .3f
            val output=if(call.method=="loadOpenMvs") {
              dir.listFiles().orEmpty().filter { it.isDirectory && it.name.matches(Regex("openmvs-[0-9]+")) &&
                File(it,"photo_mesh.stm1").isFile && File(it,"photo_cloud.stc1").isFile &&
                File(it,"photo_report.json").isFile && File(it,"openmvs_input.json").isFile }
                .maxByOrNull { it.name.substringAfter("openmvs-").toLong() }
                ?: error("هنوز هندسه‌ای برای نمایش این اسکن ذخیره نشده است.")
            } else job!!.run(dir,size,openMvs=true,mobileSurface=call.argument<Boolean>("mobileSurface")==true,
                openMvsResolution=call.argument<Number>("maxResolution")?.toInt() ?: 960,
                planar=call.argument<Boolean>("planarSurfaces")==true,onPhase={ phase ->
              activity.runOnUiThread { CaptureSessionBridge.eventSink?.success(mapOf("type" to "processing","status" to "openmvs:$phase")) }
            })
            val report=JSONObject(PhotoReconstructor.report(output)!!)
            report.put("textureAvailable",File(output,"photo_uv.suv1").isFile && File(output,"textured.glb").isFile &&
                report.optBoolean("textureAvailable",true))
            val inputReport=JSONObject(File(output,"openmvs_input.json").readText())
            val selection=inputReport.optDouble("selectionMeters",size.toDouble())
            report.put("selectionMeters",selection)
            val response=mapOf(
              "id" to dir.name,"name" to SavedCaptureStorage.name(dir),"scanKind" to "object",
              "quality" to "depthFromMotion","gravityAligned" to true,"objectSizeMeters" to selection,
              "mesh" to File(output,"photo_mesh.stm1").readBytes(),
              "pointCloud" to File(output,"photo_cloud.stc1").readBytes(),
              "reconstructionReport" to report.toString(),"directory" to output.absolutePath)
            activity.runOnUiThread { result.success(response) }
          } catch(e:Exception) { activity.runOnUiThread { result.error(if(e is ReconstructionCancelledException) "reconstruction_cancelled" else "openmvs_failed",e.message,null) } }
          catch(e:LinkageError) { activity.runOnUiThread { result.error("openmvs_unavailable","OpenMVS library is not included in this build",null) } }
          finally { job?.close();processing.set(false) }
        }.start()
      }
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
        val job=ReconstructionWorker.begin(activity)
        Thread {
          try {
            val dir = packageDirectory(call.argument<String>("id"))
            val size = call.argument<Number>("objectSizeMeters")?.toFloat() ?: .15f
            val kind = SavedCaptureStorage.kind(dir)
            val planar = kind != "head" && (call.argument<Boolean>("planarSurfaces") ?: false)
            val output=job.run(dir,size,planar=planar,head=kind=="head",onProgress={ completed,total ->
                photoProgress().onProgress(completed,total)
            })
            val mesh=File(output,"photo_mesh.stm1").readBytes()
            val cloud=File(output,"photo_cloud.stc1").readBytes()
            job.ensureActive()
            File(dir, "latest_reconstruction.json").writeText(JSONObject().put("directory", output.name).toString())
            val scan = mapOf("id" to UUID.randomUUID().toString(), "quality" to "depthFromMotion",
              "name" to SavedCaptureStorage.name(dir),
              "scanKind" to kind,
              "headProfile" to HeadScanMetadata.read(dir),
              "gravityAligned" to true, "objectSizeMeters" to size, "mesh" to mesh, "pointCloud" to cloud,
              "reconstructionReport" to PhotoReconstructor.report(output))
            activity.runOnUiThread { result.success(scan) }
          } catch (e: Exception) { activity.runOnUiThread { result.error(if(e is ReconstructionCancelledException) "reconstruction_cancelled" else "reconstruction_failed", e.message, null) } }
          finally { job.close();processing.set(false) }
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
              "textureDirectory" to model.absolutePath.takeIf { File(model,"photo_uv.suv1").isFile },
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
        val job=ReconstructionWorker.begin(activity)
        Thread {
          try {
            val resultData = CaptureSessionBridge.finish(job)
            activity.runOnUiThread { result.success(resultData) }
          } catch (e: Exception) {
            activity.runOnUiThread {
              result.error(if(e is ReconstructionCancelledException) "reconstruction_cancelled" else "capture_failed", e.message ?: "Capture failed", mapOf("captureStopped" to true))
            }
          } finally { job.close();processing.set(false) }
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
      "cancelReconstruction" -> result.success(ReconstructionWorker.cancel())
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
    require(name.matches(Regex("(reconstruction_|phone-replay-|openmvs-)[0-9]+"))) { "Invalid reconstruction identifier" }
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

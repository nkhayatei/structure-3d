package com.scan3d.structura

import android.content.Context
import android.os.Build
import java.io.File

/** Explicit prototype backend. It never updates the saved model selection. */
object OpenMvsReconstructor {
    init { System.loadLibrary("opencv_java4"); System.loadLibrary("structura_openmvs") }
    @JvmStatic private external fun runNative(output: String, maxResolution: Int, refine: Boolean, restoreUnrefined: Boolean, mobileSurface: Boolean)
    @JvmStatic external fun backendVersion(): String
    /** Developer verification of the packaged, bounded OpenMP runtime. */
    @JvmStatic external fun parallelRuntimeInfo(): IntArray
    /** Small regression fixture for the actual single/multiple-atlas native exporters. */
    @JvmStatic external fun verifyTextureExportNative(output: String)
    /** Verify conservative ROI projection and extreme-edge removal in native code. */
    @JvmStatic external fun verifyTargetBudgetNative()
    @JvmStatic external fun verifyDepthProgressNative(output: String)
    /** Developer recovery from a preserved on-phone dense.ply; never reconstructs geometry. */
    @JvmStatic external fun restoreDenseCloudNative(output: String): Int

    fun reconstruct(directory: File, size: Float, context: Context,
                    maxResolution: Int = 960, refine: Boolean = false,
                    onPhase: (String) -> Unit = {}, outputDirectory: File? = null,
                    recoverSource: File? = null, mobileSurface: Boolean = false, planarSurfaces: Boolean = false): File =
        ReconstructionPower.withAwakeCpu(context) {
            require(Build.SUPPORTED_ABIS.contains("arm64-v8a")) { "OpenMVS prototype requires ARM64" }
            require(maxResolution in 320..1920)
            val fingerprint=if(mobileSurface)MobileReconstructionCache.fingerprint(directory,size,maxResolution,planarSurfaces) else null
            if(fingerprint!=null)MobileReconstructionCache.find(directory,fingerprint)?.let {
                onPhase("cached");return@withAwakeCpu it
            }
            val preserved=if(mobileSurface && fingerprint!=null)recoverSource ?: MobileReconstructionCache.findGeometry(directory,fingerprint) else recoverSource
            val output = outputDirectory ?: File(directory, "openmvs-${System.currentTimeMillis()}")
            require(output.canonicalFile.parentFile == directory.canonicalFile)
            check(output.mkdir()) { "Cannot create independent OpenMVS result" }
            if(fingerprint!=null)File(output,"mobile_input.json").writeText(
                org.json.JSONObject().put("fingerprint",fingerprint).toString())
            onPhase("preparing")
            val watching = java.util.concurrent.atomic.AtomicBoolean(true)
            val watcher = Thread {
                var previous = ""
                while (watching.get()) {
                    val phase = runCatching {
                        val status=org.json.JSONObject(File(output,"openmvs_status.json").readText())
                        val name=status.optString("phase")
                        val completed=status.optInt("completed",-1);val total=status.optInt("total",0)
                        if(name=="dense" && completed in 0..total && total>0)"dense:$completed:$total" else name
                    }.getOrDefault("")
                    if(phase.isNotEmpty() && phase != previous) { previous=phase; onPhase(phase) }
                    Thread.sleep(500)
                }
            }
            watcher.start()
            val started=System.nanoTime()
            try {
                if (mobileSurface && preserved == null) {
                    onPhase("mobileGeometry")
                    PhotoReconstructor.reconstruct(directory,size,outputDirectory=output,context=context,prepareTexture=true,planarSurfaces=planarSurfaces,
                        progress=object:PhotoReconstructor.Progress {
                            override fun onProgress(completed:Int,total:Int) { onPhase("mobileGeometry:$completed:$total") }
                        })
                    File(output,"photo_report.json").copyTo(File(output,"geometry_report.json"))
                } else if(mobileSurface) {
                    val source=checkNotNull(preserved)
                    require(source.canonicalFile.parentFile==directory.canonicalFile)
                    require(source.name.matches(Regex("openmvs-[0-9]+")))
                    onPhase("resumingGeometry")
                    for(name in listOf("scene.mvs","openmvs_input.json","photo_cloud.stc1","photo_mesh.stm1","geometry_report.json"))
                        File(source,name).copyTo(File(output,name))
                }
                if (recoverSource == null && !mobileSurface) PhotoReconstructor.prepareOpenMvs(directory, size, output, context)
                else if(mobileSurface)check(File(output,"scene.mvs").isFile && File(output,"openmvs_input.json").isFile)
                else {
                    val source=checkNotNull(recoverSource)
                    require(source.canonicalFile.parentFile == directory.canonicalFile)
                    require(source.name.matches(Regex("openmvs-[0-9]+")))
                    for (name in listOf("scene.mvs", "openmvs_input.json", "photo_cloud.stc1", "unrefined.ply"))
                        File(source,name).copyTo(File(output,name))
                }
                val preparationSeconds=(System.nanoTime()-started)/1e9
                runNative(output.absolutePath, maxResolution, refine && recoverSource == null && !mobileSurface, recoverSource != null && !mobileSurface, mobileSurface)
                check(File(output, "textured.glb").isFile) { "OpenMVS did not produce a textured model" }
                val input=org.json.JSONObject(File(output,"openmvs_input.json").readText())
                val reportFile=File(output,"photo_report.json")
                val report=org.json.JSONObject(reportFile.readText())
                    .put("selectionMeters",input.getDouble("selectionMeters"))
                    .put("center",input.getJSONArray("center"))
                    .put("scanKind","object")
                    .put("inputPreparationSeconds",preparationSeconds)
                    .put("totalSeconds",(System.nanoTime()-started)/1e9)
                if(mobileSurface) {
                    val geometry=org.json.JSONObject(File(output,"geometry_report.json").readText())
                    // Keep measured coverage, clipping and resolution diagnostics
                    // available after the texture stage replaces photo_report.json.
                    for(key in geometry.keys())if(!report.has(key))report.put(key,geometry.get(key))
                    report.put("surfaceExtraction",geometry.getString("surfaceExtraction"))
                        .put("geometryProvider",geometry.getString("provider"))
                        .put("reusedMobileGeometry",preserved!=null)
                        .put("originalGeometrySeconds",geometry.getDouble("seconds"))
                }
                reportFile.writeText(report.toString())
                if(fingerprint!=null)File(output,"mobile_input.json").writeText(
                    org.json.JSONObject().put("fingerprint",fingerprint).toString())
                File(output,"openmvs_status.json").writeText("{\"phase\":\"complete\"}")
                onPhase("complete")
            } finally { watching.set(false); watcher.join() }
            output
        }
}

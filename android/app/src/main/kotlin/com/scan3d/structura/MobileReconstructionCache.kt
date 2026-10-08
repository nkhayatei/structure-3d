package com.scan3d.structura

import java.io.File
import java.security.MessageDigest
import org.json.JSONObject

/** Reuse only our completed lightweight result for identical source bytes/settings. */
object MobileReconstructionCache {
    private const val version = "mobile-photo-texture-v1"
    fun fingerprint(directory: File, size: Float, resolution: Int = 960, planarSurfaces: Boolean = false): String {
        require(size.isFinite() && size in .1f..1f)
        val hash=MessageDigest.getInstance("SHA-256")
        hash.update("$version:$size:$resolution:$planarSurfaces".toByteArray())
        val files=listOf(File(directory,"poses/trajectory.jsonl"),File(directory,"camera_intrinsics.json")) +
            File(directory,"rgb").listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".jpg") }.sortedBy { it.name }
        require(files.size>=5 && files[0].isFile)
        val buffer=ByteArray(64*1024)
        for(file in files) {
            hash.update(file.relativeTo(directory).invariantSeparatorsPath.toByteArray())
            hash.update(0.toByte())
            hash.update(file.length().toString().toByteArray())
            hash.update(0.toByte())
            if(file.isFile)file.inputStream().use { stream ->
                while(true) { val read=stream.read(buffer);if(read<0)break;hash.update(buffer,0,read) }
            }
        }
        return hash.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
    fun find(directory: File, fingerprint: String): File? = directory.listFiles().orEmpty()
        .filter { it.isDirectory && it.name.matches(Regex("openmvs-[0-9]+")) }
        .sortedByDescending { it.name.substringAfter("openmvs-").toLong() }
        .firstOrNull { out -> runCatching {
            JSONObject(File(out,"mobile_input.json").readText()).getString("fingerprint")==fingerprint &&
                JSONObject(File(out,"openmvs_status.json").readText()).getString("phase")=="complete" &&
                JSONObject(File(out,"photo_report.json").readText()).optBoolean("mobileSurface") &&
                listOf("photo_mesh.stm1","photo_cloud.stc1","photo_uv.suv1","textured.glb","openmvs_input.json")
                    .all { File(out,it).isFile && File(out,it).length()>0 } &&
                JSONObject(File(out,"photo_report.json").readText()).getInt("textureAtlases").let { count ->
                    count in 1..128 && (0 until count).all { File(out,"atlas-$it.png").isFile && File(out,"atlas-$it.png").length()>24 }
                }
        }.getOrDefault(false) }

    /** Resume only geometry calibrated from exactly the same photos/settings. */
    fun findGeometry(directory: File, fingerprint: String): File? = directory.listFiles().orEmpty()
        .filter { it.isDirectory && it.name.matches(Regex("openmvs-[0-9]+")) }
        .sortedByDescending { it.name.substringAfter("openmvs-").toLong() }
        .firstOrNull { out -> runCatching {
            val report=JSONObject(File(out,"photo_report.json").readText())
            JSONObject(File(out,"mobile_input.json").readText()).getString("fingerprint")==fingerprint &&
                report.optBoolean("mobileSurface") && report.optBoolean("geometryAvailable") &&
                listOf("scene.mvs","openmvs_input.json","photo_cloud.stc1","photo_mesh.stm1","geometry_report.json")
                    .all {File(out,it).isFile && File(out,it).length()>12}
        }.getOrDefault(false) }
}

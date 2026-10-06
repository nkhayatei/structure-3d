package com.scan3d.structura

import java.io.File
import java.nio.file.Files
import java.util.Comparator
import org.json.JSONObject

internal object SavedCaptureStorage {
    fun kind(dir: File): String {
        val file=File(dir,"capture_kind.json")
        val value=if(file.isFile)JSONObject(file.readText()).optString("scanKind","object") else "object"
        require(value in setOf("head","environment","object")) { "Invalid scan type" }
        return value
    }
    fun name(dir: File): String {
        val file=File(dir,"capture_name.json")
        return if(file.isFile)JSONObject(file.readText()).optString("name",dir.name) else dir.name
    }

    fun saveName(root: File, id: String?, requestedName: String?) {
        val dir=directory(root,id)
        val name=requestedName?.trim().orEmpty()
        require(name.length in 1..80 && name.none { it.isISOControl() }) { "Enter a scan name (1–80 characters)" }
        val temporary=File(dir,"capture_name.json.tmp")
        temporary.writeText(JSONObject().put("name",name).toString())
        check(temporary.renameTo(File(dir,"capture_name.json"))) { "Could not save scan name" }
    }
    fun directory(root: File, id: String?): File {
        require(id != null && id.matches(Regex("scan_[0-9]{8}_[0-9]{6}"))) { "Invalid capture identifier" }
        val requested=File(root,id)
        require(!Files.isSymbolicLink(requested.toPath())) { "Invalid capture directory" }
        val dir=requested.canonicalFile
        require(dir.parentFile==root.canonicalFile && dir.isDirectory) { "Capture not found" }
        return dir
    }

    fun delete(root: File, id: String?) {
        val dir=directory(root,id)
        // Files.walk does not follow links. Only the validated package is removed.
        Files.walk(dir.toPath()).use { paths ->
            paths.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) }
        }
    }
}

package com.scan3d.structura

import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Local acquisition identity only; it never changes the reconstructed geometry. */
internal object HeadScanMetadata {
    fun validate(raw: Map<String, Any?>?): String {
        require(raw != null) { "نام و تاریخ تولد برای اسکن سر لازم است." }
        val name=(raw["name"] as? String)?.trim().orEmpty()
        require(name.length in 1..80 && name.none { it.isISOControl() }) { "نام معتبر وارد کنید." }
        val dob=(raw["dateOfBirth"] as? String).orEmpty()
        require(dob.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}"))) { "تاریخ تولد معتبر وارد کنید." }
        val format=SimpleDateFormat("yyyy-MM-dd",Locale.US).apply { isLenient=false }
        val birth=checkNotNull(format.parse(dob))
        require(dob >= "1900-01-01" && !birth.after(Date())) { "تاریخ تولد نمی‌تواند در آینده باشد." }
        val measured=(raw["measuredCircumferenceCm"] as? Number)?.toDouble()
        require(measured==null || measured.isFinite() && measured in 20.0..70.0) { "دور سر معتبر وارد کنید." }
        val value=JSONObject().put("name",name).put("dateOfBirth",dob).put("capturedOn",format.format(Date()))
        if(measured!=null)value.put("measuredCircumferenceCm",measured)
        return value.toString()
    }
    fun read(dir:File): Map<String,Any?>? {
        val file=File(dir,"head_profile.json");if(!file.isFile)return null
        val json=JSONObject(file.readText())
        return json.keys().asSequence().associateWith { key -> json.opt(key).takeUnless { it==JSONObject.NULL } }
    }
}

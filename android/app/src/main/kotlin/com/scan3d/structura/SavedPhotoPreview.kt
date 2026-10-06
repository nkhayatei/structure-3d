package com.scan3d.structura

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

/** Human-facing orientation without changing pixels or camera calibration. */
internal object SavedPhotoPreview {
    fun recordDegrees(record: JSONObject): Int {
        if (record.has("displayRotationDegrees")) return record.getInt("displayRotationDegrees")
        return PhotoOrientation.legacyDegrees(record.getDouble("qx"), record.getDouble("qy"),
            record.getDouble("qz"), record.getDouble("qw"))
    }

    fun writeOrientation(photo: File, degrees: Int) {
        val orientation = when (degrees) {
            90 -> ExifInterface.ORIENTATION_ROTATE_90
            180 -> ExifInterface.ORIENTATION_ROTATE_180
            270 -> ExifInterface.ORIENTATION_ROTATE_270
            else -> ExifInterface.ORIENTATION_NORMAL
        }
        ExifInterface(photo).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
            saveAttributes()
        }
    }

    fun read(photo: File, directory: File): ByteArray {
        val exif = ExifInterface(photo)
        val recorded = if (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_UNDEFINED) != ExifInterface.ORIENTATION_UNDEFINED) {
            exif.rotationDegrees
        } else {
            val frame = photo.nameWithoutExtension.removePrefix("frame_").toInt()
            val record = File(directory, "poses/trajectory.jsonl").useLines { lines ->
                lines.filter { it.isNotBlank() }.map { JSONObject(it) }
                    .firstOrNull { it.getInt("frame") == frame }
            }
            record?.let { recordDegrees(it) } ?: 0
        }
        // BitmapFactory decodes the physical pixels. Encode an upright thumbnail
        // without EXIF so every Flutter decoder displays it the same way.
        val original = checkNotNull(BitmapFactory.decodeFile(photo.absolutePath))
        val upright = if (recorded == 0) original else Bitmap.createBitmap(original, 0, 0,
            original.width, original.height, Matrix().apply { postRotate(recorded.toFloat()) }, true)
        try {
            return ByteArrayOutputStream().use { out ->
                check(upright.compress(Bitmap.CompressFormat.JPEG, 90, out))
                out.toByteArray()
            }
        } finally {
            if (upright !== original) upright.recycle()
            original.recycle()
        }
    }
}

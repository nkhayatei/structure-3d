package com.scan3d.structura

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import java.io.File

@RunWith(AndroidJUnit4::class)
class PhotoOrientationTest {
    @Test fun jpegOrientationDoesNotChangeReconstructionPixels() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.cacheDir, "orientation-test").apply { mkdirs() }
        try {
            val photo = File(directory, "frame_00000.jpg")
            val source = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
            source.eraseColor(0xff336699.toInt())
            photo.outputStream().use { assertTrue(source.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
            source.recycle()
            val before = BitmapFactory.decodeFile(photo.absolutePath)
            val pixels = IntArray(before.width*before.height)
            before.getPixels(pixels,0,before.width,0,0,before.width,before.height)
            before.recycle()
            SavedPhotoPreview.writeOrientation(photo, 90)
            assertEquals(90, ExifInterface(photo).rotationDegrees)
            val after = BitmapFactory.decodeFile(photo.absolutePath)
            assertEquals(64, after.width);assertEquals(48, after.height)
            val newPixels = IntArray(after.width*after.height)
            after.getPixels(newPixels,0,after.width,0,0,after.width,after.height)
            assertArrayEquals(pixels,newPixels);after.recycle()
            val preview = SavedPhotoPreview.read(photo, directory)
            val upright = BitmapFactory.decodeByteArray(preview,0,preview.size)
            assertEquals(48,upright.width);assertEquals(64,upright.height);upright.recycle()
        } finally { directory.deleteRecursively() }
    }

    /** Explicit maintenance test: adds display tags to existing private JPEGs. */
    @Test fun repairSavedPhotoDisplayTags() {
        val args = InstrumentationRegistry.getArguments()
        val scan = args.getString("scan") ?: return
        require(scan.matches(Regex("scan_[0-9]{8}_[0-9]{6}")))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.filesDir, scan)
        var count=0
        val rotations=IntArray(4)
        File(directory,"poses/trajectory.jsonl").forEachLine { line ->
            if(line.isNotBlank()) {
                val record = JSONObject(line)
                val photo = File(directory,"rgb/frame_%05d.jpg".format(record.getInt("frame")))
                if(photo.isFile) {
                    val exif = ExifInterface(photo)
                    if(exif.getAttributeInt(ExifInterface.TAG_ORIENTATION,0)==0) {
                        val degrees=SavedPhotoPreview.recordDegrees(record)
                        SavedPhotoPreview.writeOrientation(photo,degrees);++count
                        rotations[degrees/90]++
                    }
                }
            }
        }
        android.util.Log.i("PhotoOrientationTest","Display orientation tagged on phone: $count photos; quarter turns ${rotations.contentToString()}; raw pixels preserved")
    }
}

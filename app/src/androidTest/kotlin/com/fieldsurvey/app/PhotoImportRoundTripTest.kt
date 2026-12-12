package com.fieldsurvey.app

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.fieldsurvey.core.CaptureJson
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

/** Export a photo, delete it, import the exported file under another name: photo and record come back exactly. */
@RunWith(AndroidJUnit4::class)
class PhotoImportRoundTripTest {
    @Test fun exportedPhotoComesBackByteForByte() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val c = (ctx.applicationContext as FieldSurveyApp).container
        val rec = TestData.record(title = "Round trip").copy(captureId = "import-round-trip-0001", originalFilename = "20261206_990003.jpg")
        val base = "20261206_990003"
        val original = c.storage.original(base)
        original.outputStream().use { out ->
            Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }.compress(Bitmap.CompressFormat.JPEG, 90, out)
        }
        ExifInterface(original.path).apply { setLatLong(38.9, -120.8); saveAttributes() }
        val json = CaptureJson.encode(rec)
        c.storage.writeSidecarAtomic(base, json)
        val bytes = original.readBytes()
        val exported = File(ctx.cacheDir, "renamed (1).jpg")
        try {
            exported.outputStream().use { c.storage.writePortableJpeg(base, it) }
            // Android's own EXIF reader must still accept the exported file
            assertNotNull(ExifInterface(exported.path).latLong)
            c.storage.deleteCapture(base)

            val report = runBlocking { c.photos.import(listOf(Uri.fromFile(exported))) }
            assertEquals(1, report.imported)
            assertArrayEquals(bytes, c.storage.original(base).readBytes())
            assertEquals(json, c.storage.sidecar(base).readText())
            assertEquals(1, runBlocking { c.photos.import(listOf(Uri.fromFile(exported))) }.alreadyHere)
        } finally {
            exported.delete()
            runBlocking { c.repository.delete(listOf(rec)) }
        }
    }
}

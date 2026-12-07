package com.fieldsurvey.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import com.fieldsurvey.app.capture.ExifWriter
import com.fieldsurvey.core.ExifFormat
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.ZonedDateTime

class ExifWriterTest {
    private val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
    private val made = ArrayList<File>()

    private fun jpeg(w: Int = 64, h: Int = 48): File {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        for (y in 0 until h) for (x in 0 until w) bmp.setPixel(x, y, Color.rgb(x * 4 % 256, y * 5 % 256, (x + y) * 3 % 256))
        val f = File.createTempFile("exif", ".jpg", dir); made += f
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        return f
    }

    @After fun cleanup() { made.forEach { it.delete() } }

    @Test fun writesOrientationGpsDirectionAndTimes_withoutTouchingPixels() {
        val f = jpeg()
        val before = BitmapFactory.decodeFile(f.path)
        val record = TestData.record()
        val after = ExifWriter.write(f.path, record, "test", orientationToSet = 6)
        assertEquals(6, after)

        val exif = ExifInterface(f.path)
        assertEquals(6, exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0))
        val ll = exif.latLong
        assertNotNull(ll)
        assertEquals(TestData.LAT, ll!![0], 1e-5); assertEquals(TestData.LON, ll[1], 1e-5)
        // true bearing = magnetic 0 + declination 10, measured -> written with ref T
        assertEquals(10.0, exif.getAttributeDouble(ExifInterface.TAG_GPS_IMG_DIRECTION, -1.0), 0.011)
        assertEquals("T", exif.getAttribute(ExifInterface.TAG_GPS_IMG_DIRECTION_REF))
        val local = ZonedDateTime.ofInstant(TestData.INSTANT, TestData.ZONE).toLocalDateTime()
        assertEquals(ExifFormat.dateTime(local), exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
        assertEquals("-08:00", exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL))
        // EXIF altitude is sea-level referenced: the MSL value is written, never the ellipsoid height (1234.5)
        assertEquals(1205.25, exif.getAltitude(Double.NaN), 0.001)

        val decoded = BitmapFactory.decodeFile(f.path)
        assertTrue("EXIF editing must not change decoded pixels", before.sameAs(decoded))
    }

    @Test fun keepsExistingOrientationWhenNoneIsRequested() {
        val f = jpeg()
        ExifInterface(f.path).apply { setAttribute(ExifInterface.TAG_ORIENTATION, "8"); saveAttributes() }
        assertEquals(8, ExifWriter.readExisting(f.path).orientation)
        val after = ExifWriter.write(f.path, TestData.record(exif = 8), "test", orientationToSet = null)
        assertEquals(8, after)
    }

    @Test fun readExistingReportsMissingOrientationAsNull() {
        assertNull(ExifWriter.readExisting(jpeg().path).orientation)
    }

    @Test fun estimatedBearingIsNeverWrittenAsDirection() {
        val f = jpeg()
        ExifWriter.write(f.path, TestData.record(q = TestData.FLAT), "test", orientationToSet = 1)
        assertNull(ExifInterface(f.path).getAttribute(ExifInterface.TAG_GPS_IMG_DIRECTION))
    }

    @Test fun withoutFixNoGpsTagsAreWritten() {
        val f = jpeg()
        ExifWriter.write(f.path, TestData.record(withFix = false, declination = null), "test", orientationToSet = 1)
        val exif = ExifInterface(f.path)
        assertNull(exif.latLong)
        // magnetic-only direction is still a measured direction, labelled M
        assertEquals("M", exif.getAttribute(ExifInterface.TAG_GPS_IMG_DIRECTION_REF))
    }

    @Test fun ellipsoidOnlyAltitudeIsNotWrittenToExif() {
        val f = jpeg()
        ExifWriter.write(f.path, TestData.record(mslAltitude = null), "test", orientationToSet = 1)
        val exif = ExifInterface(f.path)
        assertNotNull(exif.latLong)
        assertNull(exif.getAttribute(ExifInterface.TAG_GPS_ALTITUDE))
    }

    @Test fun lastKnownFixKeepsItsOwnTimeStamp() {
        val f = jpeg()
        // fix 5 minutes before the photo -> LAST_KNOWN; EXIF GPS time must be the fix time, not the photo time
        ExifWriter.write(f.path, TestData.record(fixAgeNs = 300_000_000_000L), "test", orientationToSet = 1)
        val exif = ExifInterface(f.path)
        assertEquals("2026:12:06", exif.getAttribute(ExifInterface.TAG_GPS_DATESTAMP))
        assertEquals("18:25:15", exif.getAttribute(ExifInterface.TAG_GPS_TIMESTAMP))   // photo 18:30:15 minus 5 min
    }
}

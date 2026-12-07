package com.fieldsurvey.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import com.fieldsurvey.app.overlay.OverlayOutcome
import com.fieldsurvey.app.overlay.OverlayRenderer
import com.fieldsurvey.core.OverlayPresets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

class OverlayRendererTest {
    private val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir

    private fun whiteJpeg(w: Int, h: Int, orientation: Int): File {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); bmp.eraseColor(Color.WHITE)
        val f = File.createTempFile("white", ".jpg", dir)
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 100, it) }
        ExifInterface(f.path).apply { setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString()); saveAttributes() }
        return f
    }

    @Test fun overlayCopyIsUprightFullSizeAndLeavesTheOriginalUntouched() {
        val f = whiteJpeg(800, 600, 6)          // stored landscape, displayed portrait 600x800
        val originalBytes = f.readBytes()
        val record = TestData.record(width = 800, height = 600, exif = 6)
        val out = ByteArrayOutputStream()
        val r = OverlayRenderer.renderFull(f, record, OverlayPresets.DETAILED, 95, out)
        assertTrue(r.toString(), r is OverlayOutcome.Ok)
        val bmp = BitmapFactory.decodeByteArray(out.toByteArray(), 0, out.size())
        assertEquals(600, bmp.width); assertEquals(800, bmp.height)          // upright, not resized
        // default placement BOTTOM_LEFT with shading: somewhere in that corner the white source must have been darkened
        var minGreen = 255
        for (y in 560 until 800 step 3) for (x in 0 until 320 step 3) minGreen = minOf(minGreen, Color.green(bmp.getPixel(x, y)))
        assertTrue("bottom-left text block should darken the white image (min green=$minGreen)", minGreen < 170)
        // and the opposite corner must be untouched
        assertTrue(Color.green(bmp.getPixel(580, 20)) > 240)
        assertTrue("original file bytes must be unchanged", originalBytes.contentEquals(f.readBytes()))
        f.delete()
    }

    @Test fun originalPresetProducesNoOverlayTextJustAnUprightCopy() {
        val f = whiteJpeg(400, 300, 1)
        val out = ByteArrayOutputStream()
        assertTrue(OverlayRenderer.renderFull(f, TestData.record(width = 400, height = 300), OverlayPresets.ORIGINAL, 95, out) is OverlayOutcome.Ok)
        val bmp = BitmapFactory.decodeByteArray(out.toByteArray(), 0, out.size())
        assertEquals(400, bmp.width); assertEquals(300, bmp.height)
        assertTrue(Color.red(bmp.getPixel(20, 280)) > 240)                     // still white where text would have been
        f.delete()
    }

    @Test fun wrapNeverDropsCharacters() {
        val p = Paint().apply { textSize = 20f }
        val text = "Calibration: heading +1.50°, elevation -0.25°, roll +0.00° averyveryveryverylongunbrokenwordthatexceedsthewidth"
        val lines = OverlayRenderer.wrap(text, p, 180f)
        assertTrue(lines.size > 1)
        assertEquals(text.replace(" ", ""), lines.joinToString("").replace(" ", ""))
        lines.forEach { assertTrue("line too wide: $it", p.measureText(it) <= 180f + 0.5f) }
    }
}

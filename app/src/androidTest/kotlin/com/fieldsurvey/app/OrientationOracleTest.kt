package com.fieldsurvey.app

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import com.fieldsurvey.app.ui.ImageLoading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

/**
 * Independent oracle for EXIF orientation: Android's own ImageDecoder applies the EXIF tag when decoding. Our gallery loader
 * (and the overlay renderer's matrix, which uses the same mapping) must agree with it for all eight orientations.
 */
class OrientationOracleTest {
    private val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir

    private fun quadrantJpeg(o: Int): File {
        val w = 120; val h = 80
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        for (y in 0 until h) for (x in 0 until w) {
            bmp.setPixel(x, y, when {
                x < w / 2 && y < h / 2 -> Color.rgb(230, 20, 20)     // top-left red
                x >= w / 2 && y < h / 2 -> Color.rgb(20, 200, 20)    // top-right green
                x < w / 2 -> Color.rgb(20, 20, 230)                  // bottom-left blue
                else -> Color.rgb(230, 230, 20)                      // bottom-right yellow
            })
        }
        val f = File.createTempFile("quad", ".jpg", dir)
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 100, it) }
        ExifInterface(f.path).apply { setAttribute(ExifInterface.TAG_ORIENTATION, o.toString()); saveAttributes() }
        return f
    }

    private fun close(a: Int, b: Int) = abs(Color.red(a) - Color.red(b)) < 60 && abs(Color.green(a) - Color.green(b)) < 60 && abs(Color.blue(a) - Color.blue(b)) < 60

    @Test fun galleryLoaderMatchesAndroidDecoderForAllEightOrientations() {
        for (o in 1..8) {
            val f = quadrantJpeg(o)
            try {
                val oracle = ImageDecoder.decodeBitmap(ImageDecoder.createSource(f)) { d, _, _ -> d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE }
                val mine = ImageLoading.loadUpright(f, o, 2000)!!
                assertEquals("width for orientation $o", oracle.width, mine.width)
                assertEquals("height for orientation $o", oracle.height, mine.height)
                val pts = listOf(0.25 to 0.25, 0.75 to 0.25, 0.25 to 0.75, 0.75 to 0.75)
                for ((fx, fy) in pts) {
                    val x = (mine.width * fx).toInt(); val y = (mine.height * fy).toInt()
                    assertTrue("orientation $o at ($fx,$fy): ours=${Integer.toHexString(mine.getPixel(x, y))} android=${Integer.toHexString(oracle.getPixel(x, y))}",
                        close(mine.getPixel(x, y), oracle.getPixel(x, y)))
                }
            } finally { f.delete() }
        }
    }
}

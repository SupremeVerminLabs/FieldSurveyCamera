package com.fieldsurvey.app

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import com.fieldsurvey.app.export.SurveyPdfPhotos
import com.fieldsurvey.core.CaptureRecord
import com.fieldsurvey.core.SurveyReport
import com.fieldsurvey.core.SurveyReportOptions
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The survey PDF made on a real Android: photos decoded and shrunk by the app, the file opened by Android's own PDF reader. */
class SurveyPdfTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext

    private fun photo(w: Int, h: Int, exif: Int, color: Int): File {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); bmp.eraseColor(color)
        val f = File.createTempFile("pdfsrc", ".jpg", ctx.cacheDir)
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        ExifInterface(f.path).apply { setAttribute(ExifInterface.TAG_ORIENTATION, exif.toString()); saveAttributes() }
        return f
    }

    @Test fun threePhotoReportOpensInAndroidsPdfReaderWithCoverIndexAndSheets() {
        val files = HashMap<String, File>()
        val records: List<CaptureRecord> = (1..3).map { i ->
            val base = TestData.record(width = 4000, height = 3000, exif = if (i == 2) 6 else 1, title = "Photo $i")
            base.copy(captureId = "id-$i", originalFilename = "2026120${i}_100000.jpg",
                time = base.time.copy(epochMs = base.time.epochMs + i * 60_000L), user = base.user.copy(photoNumber = i))
                .also { files[it.captureId] = photo(4000, 3000, it.image.exifOrientation, Color.rgb(200, 60 * i, 40)) }
        }
        val out = File(ctx.cacheDir, "survey_test.pdf")
        val o = SurveyReportOptions(surveyor = "Test", generatedLocal = "2026-12-11 09:30")
        val plan = SurveyReport.plan(records, o)
        val pages = out.outputStream().buffered().use { os ->
            SurveyReport.write(os, records, o, SurveyPdfPhotos.from { files[it.captureId] })
        }
        assertEquals(plan.total, pages)
        assertEquals(3, plan.photoPages)
        assertTrue("PDF should stay small, was ${out.length()} bytes", out.length() < 3_000_000)

        PdfRenderer(ParcelFileDescriptor.open(out, ParcelFileDescriptor.MODE_READ_ONLY)).use { r ->
            assertEquals(plan.total, r.pageCount)
            r.openPage(plan.frontPages + plan.indexPages).use { page ->     // first photo sheet
                val bmp = Bitmap.createBitmap(page.width * 2, page.height * 2, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                // The photo box sits under the header: its middle must show the photo's colour, not white paper.
                val mid = bmp.getPixel(bmp.width / 2, (bmp.height * 0.28).toInt())
                assertTrue("photo not drawn (pixel ${Integer.toHexString(mid)})", Color.red(mid) > 150 && Color.blue(mid) < 120)
                saveForReview(bmp, "survey_pdf_sheet")
            }
            r.openPage(0).use { page ->
                val bmp = Bitmap.createBitmap(page.width * 2, page.height * 2, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                saveForReview(bmp, "survey_pdf_cover")
            }
            if (plan.frontPages > 1) r.openPage(1).use { page ->       // site plan or data page
                val bmp = Bitmap.createBitmap(page.width * 2, page.height * 2, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                saveForReview(bmp, "survey_pdf_plan")
            }
        }
        files.values.forEach { it.delete() }; out.delete()
    }

    /** Puts a PNG where the CI job collects screenshots; never fails the test. */
    private fun saveForReview(bmp: Bitmap, name: String) = runCatching {
        val png = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val pfds = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommandRw("dd of=/data/local/tmp/fsc_$name.png")
        pfds[0].close()
        ParcelFileDescriptor.AutoCloseOutputStream(pfds[1]).use { it.write(png) }
    }
}

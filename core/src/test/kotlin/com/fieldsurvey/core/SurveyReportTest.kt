package com.fieldsurvey.core

import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import javax.imageio.ImageIO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SurveyReportTest {
    private fun jpeg(w: Int, h: Int, tint: Int = 0): ByteArray {
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        for (y in 0 until h step 10) { g.color = Color((y * 255 / h + tint) % 256, 120, 200 - y * 150 / h); g.fillRect(0, y, w, 10) }
        g.color = Color.WHITE; g.drawString("test photo", 20, 40); g.dispose()
        return ByteArrayOutputStream().also { ImageIO.write(img, "jpg", it) }.toByteArray()
    }

    private fun rec(i: Int, n: Int? = i, lat: Double = 38.9 + i * 0.0003, lon: Double = -120.8 + i * 0.0004) =
        TestRecords.make(base = "2026120${i}_1000", heading = 30.0 * i, elev = 5.0 * i - 10, title = "Adit $i", fov = 66.0 to 52.0,
            location = TestRecords.fix.copy(latitude = lat, longitude = lon), instant = Instant.ofEpochSecond(1_800_000_000L + i * 60))
            .let { it.copy(user = it.user.copy(photoNumber = n, surveyor = "Vermin", jobNumber = "BH-24")) }

    private val photos = SurveyPhotoSource { r, _ -> jpeg(if (r.user.photoNumber == 2) 300 else 400, if (r.user.photoNumber == 2) 400 else 300, r.user.photoNumber ?: 0) }

    private fun pdf(records: List<CaptureRecord>, o: SurveyReportOptions = SurveyReportOptions(generatedLocal = "2026-12-11 09:30"), src: SurveyPhotoSource = photos): Pair<ByteArray, Int> {
        val bos = ByteArrayOutputStream()
        val pages = SurveyReport.write(bos, records, o, src)
        val bytes = bos.toByteArray()
        System.getenv("SURVEY_PDF_OUT")?.let { dir -> File(dir).mkdirs(); File(dir, "${o.layout}-${records.size}-${o.pageSize}.pdf").writeBytes(bytes) }
        return bytes to pages
    }

    /** Checks the file structure a reader relies on: header, every xref offset pointing at its object, trailer, page count. */
    private fun assertWellFormed(bytes: ByteArray, pages: Int) {
        val s = String(bytes, Charsets.ISO_8859_1)
        assertTrue(s.startsWith("%PDF-1.4"))
        assertTrue(s.trimEnd().endsWith("%%EOF"))
        val startXref = Regex("startxref\n(\\d+)\n").find(s)!!.groupValues[1].toInt()
        assertTrue(s.startsWith("xref\n", startXref))
        val size = Regex("/Size (\\d+)").find(s)!!.groupValues[1].toInt()
        val entries = s.substring(startXref).lines().drop(3).take(size - 1)
        entries.forEachIndexed { i, e ->
            val off = e.substring(0, 10).toInt()
            assertTrue("object ${i + 1} at $off", s.startsWith("${i + 1} 0 obj", off))
        }
        assertEquals(pages, Regex("/Type /Page ").findAll(s).count())
        assertTrue(s.contains("/Count $pages "))
    }

    @Test fun helveticaWidthsMatchTheAdobeMetrics() {
        assertEquals(22.78, PdfText.width("Hello", 10.0), 1e-9)          // H722 e556 l222 l222 o556
        assertEquals(7.22, PdfText.width("B", 10.0, bold = true), 1e-9)  // Helvetica-Bold B
    }

    @Test fun textIsEscapedAndEncodedAsWindows1252() {
        assertEquals("(a\\(b\\)\\\\ 12\\260 \\261 3 m)", PdfText.literal("a(b)\\ 12° ± 3 m"))
        assertEquals("(-2 ~ 5 ?)", PdfText.literal("−2 ≈ 5 中"))
        assertEquals("(\\227)", PdfText.literal(Units.NONE))
    }

    @Test fun wrapKeepsEveryLineInsideTheWidthAndMarksCutText() {
        val text = "The adit portal timbers have collapsed on the north side; the south set is intact.\nSecond paragraph here. " + "x".repeat(80)
        val lines = PdfText.wrap(text, 9.0, 150.0)
        assertTrue(lines.all { PdfText.width(it, 9.0) <= 150.0 + 1e-9 })
        assertTrue(lines.any { it.startsWith("Second") })
        val cut = PdfText.wrap(text, 9.0, 150.0, maxLines = 2)
        assertEquals(2, cut.size)
        assertTrue(cut[1].endsWith("..."))
        assertTrue(PdfText.width(cut[1], 9.0) <= 150.0 + 1e-9)
    }

    @Test fun jpegHeaderGivesSizeAndChannels() {
        val info = Jpeg.info(jpeg(321, 123))
        assertNotNull(info); assertEquals(321, info!!.width); assertEquals(123, info.height); assertEquals(3, info.components)
        assertEquals(null, Jpeg.info(byteArrayOf(1, 2, 3, 4)))
    }

    @Test fun singlePhotoIsOneSheetWithNoCover() {
        val (bytes, pages) = pdf(listOf(rec(1)))
        assertEquals(1, pages)
        assertWellFormed(bytes, 1)
        val s = String(bytes, Charsets.ISO_8859_1)
        assertTrue(s.contains("/Filter /DCTDecode"))
        assertTrue(s.contains("/Title (Site photo survey: P-001 Adit 1)"))
        assertTrue(s.contains("/Author (Vermin)").not())                // author comes from the options, not the photo
    }

    @Test fun groupGetsCoverIndexAndOneSheetEach() {
        val rs = (1..3).map { rec(it) }.reversed()
        val o = SurveyReportOptions(surveyor = "Vermin", generatedLocal = "2026-12-11 09:30")
        assertEquals(SurveyReport.Plan(3, 1, 3, 1, siteMap = true, dataPage = true), SurveyReport.plan(rs, o))
        val (bytes, pages) = pdf(rs, o)
        assertEquals(8, pages)
        assertWellFormed(bytes, 8)
        assertEquals(3, Regex("/Subtype /Image").findAll(String(bytes, Charsets.ISO_8859_1)).count())
    }

    @Test fun compactAndContactLayoutsPutSeveralPhotosOnAPage() {
        val rs = (1..7).map { rec(it) }
        val compact = SurveyReportOptions(layout = SurveyLayout.COMPACT, pageSize = PdfPageSize.A4)
        assertEquals(3 + 1 + 4 + 1, pdf(rs, compact).second)
        val lean = compact.copy(includeSiteMap = false, includeDataCharts = false, includeMethods = false)
        assertEquals(1 + 1 + 4, pdf(rs, lean).second)
        val contact = SurveyReportOptions(layout = SurveyLayout.CONTACT, includeCover = false)
        val (bytes, pages) = pdf(rs, contact)
        assertEquals(2, pages)
        assertWellFormed(bytes, 2)
    }

    @Test fun longReportsSpreadTheIndexOverSeveralPages() {
        val o = SurveyReportOptions()
        val plan = SurveyReport.plan((1..120).map { rec(it) }, o)
        assertTrue(plan.indexPages >= 3)
        assertEquals(120, plan.photoPages)
    }

    @Test fun missingPhotoFilesAndMissingPositionsStillMakeASheet() {
        val noFix = TestRecords.make(base = "20261209_1000", location = null, heading = null)
        val (bytes, pages) = pdf(listOf(rec(1), noFix), src = { r, _ -> if (r === noFix) null else jpeg(200, 150) })
        assertEquals(3 + 1 + 2 + 1, pages)
        assertWellFormed(bytes, 7)
    }

    @Test fun cancellingStopsTheReport() {
        try {
            SurveyReport.write(ByteArrayOutputStream(), (1..4).map { rec(it) }, SurveyReportOptions(), photos) { done, _ -> done < 2 }
            fail("expected cancel")
        } catch (_: SurveyReportCancelled) { }
    }

    @Test fun resultsAreMarkedEstimatedAndWeakRecordsAreFlagged() {
        val r = rec(1).copy(target = TargetEstimate(TargetMethodId.GROUND_PLANE, 38.91, -120.79, 790.0, 120.0, 118.0, 9.0, "n"))
        val lines = SurveyReport.resultLines(r, SurveyReportOptions())
        assertTrue(lines.first().first.startsWith("Target ESTIMATED (ground plane): 38.910000, -120.790000 ±9.0 m, 118.0 m away"))
        val stale = r.copy(location = r.location.copy(isLastKnown = true))
        assertTrue(SurveyReport.resultLines(stale, SurveyReportOptions()).any { it.second && it.first.contains("last known") })
    }

    @Test fun bearingFallsBackToMagneticWhenTrueIsMissing() {
        val r = rec(1)
        assertEquals("true N", SurveyReport.bearing(r, NorthReference.TRUE)!!.second)
        val noTrue = r.copy(orientation = r.orientation.copy(trueBearingCorrectedDeg = null))
        assertEquals("magnetic N", SurveyReport.bearing(noTrue, NorthReference.TRUE)!!.second)
    }

    @Test fun fileNameUsesProjectAndDate() {
        assertEquals("Survey_Bottle-Hill_P-001_2027-01-15.pdf", SurveyReport.fileName(listOf(rec(1)), SurveyReportOptions()))
        assertEquals("Survey_Mine-2-north_2027-01-15.pdf", SurveyReport.fileName(listOf(rec(1), rec(2)), SurveyReportOptions(project = "Mine #2 / north")))
    }

    @Test fun niceLengthsAreOneTwoOrFive() {
        assertEquals(50.0, SurveyReport.niceLength(73.0), 0.0)
        assertEquals(2.0, SurveyReport.niceLength(2.9), 0.0)
        assertEquals(100.0, SurveyReport.niceLength(100.0), 0.0)
        assertFalse(SurveyReport.niceLength(0.0) <= 0.0)
    }
}

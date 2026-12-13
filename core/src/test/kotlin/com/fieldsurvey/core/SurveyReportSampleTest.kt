package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import javax.imageio.ImageIO
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * A realistic multi-photo survey with every optional part: a shaded-terrain basemap from a made-up elevation model (through the
 * same tile renderer the app uses), a GPS track, ground heights, estimates and warnings. Writes the PDF to $SURVEY_PDF_OUT if set.
 */
class SurveyReportSampleTest {
    private val lat0 = 38.912; private val lon0 = -120.812

    /** A ridge running north-east with a gully: enough relief to make the hillshade look like ground. */
    private fun ground(lat: Double, lon: Double): Double {
        val e = (lon - lon0) * 111_320.0 * cos(lat0 * PI / 180); val n = (lat - lat0) * 110_574.0
        val ridge = 60.0 * exp(-((e - n) / 260.0).let { it * it })
        val gully = -25.0 * exp(-((e + 0.6 * n - 120) / 70.0).let { it * it })
        return 820.0 + 0.06 * n + ridge + gully + 4 * sin(e / 37.0) * cos(n / 53.0)
    }

    private class FnLayer(override val source: ElevationSource, override val bounds: DoubleArray, val f: (Double, Double) -> Double) : TerrainLayer {
        override fun elevation(lat: Double, lon: Double, stepM: Double) = f(lat, lon)
    }

    private val terrain = CompositeTerrain(listOf(FnLayer(
        ElevationSource("test-dem", "Test elevation model", 1.0, "made-up test data", SurfaceKind.BARE_EARTH),
        doubleArrayOf(38.8, -120.9, 39.0, -120.7), ::ground)))

    /** Stitches hillshade tiles into the requested window, like the app does with stored imagery tiles. */
    private val basemap = SurveyBasemap { req ->
        val img = BufferedImage(req.outWidthPx, req.outHeightPx, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.color = Color.WHITE; g.fillRect(0, 0, img.width, img.height)
        for (t in TileMosaic.pieces(req)) {
            val px = TerrainRender.tile(terrain, t.z, t.x, t.y, TerrainStyle.MULTI_HILLSHADE, TerrainParams()) ?: continue
            val tile = BufferedImage(256, 256, BufferedImage.TYPE_INT_ARGB).also { it.setRGB(0, 0, 256, 256, px, 0, 256) }
            g.drawImage(tile, t.left.toInt(), t.top.toInt(), (t.right - t.left + 0.999).toInt(), (t.bottom - t.top + 0.999).toInt(), null)
        }
        g.dispose()
        BasemapImage(ByteArrayOutputStream().also { ImageIO.write(img, "jpg", it) }.toByteArray(), "Test elevation model, shaded relief (made-up test data)")
    }

    private val t0 = Instant.parse("2026-12-06T17:05:00Z")

    private fun photo(i: Int, e: Double, n: Double, heading: Double, acc: Double, minutes: Long, title: String, notes: String?): CaptureRecord {
        val lat = lat0 + n / 110_574.0; val lon = lon0 + e / (111_320.0 * cos(lat0 * PI / 180))
        val fix = LocationFix(lat, lon, ground(lat, lon) - 28.0 + 1.6, acc, acc * 1.5, "gps", 9_000_000_000L, 1_700_000_000_000L,
            altitudeMslM = ground(lat, lon) + 1.6 + (i % 3 - 1) * 1.2, altitudeMslAccuracyM = acc * 1.4)
        val r = TestRecords.make(base = "20261206_09%02d00".format(i), heading = heading, elev = listOf(-4.0, 2.0, 12.0, -8.0, 0.5)[i % 5],
            location = fix, title = title, notes = notes, instant = t0.plusSeconds(minutes * 60), fov = 66.0 to 52.0,
            device = DeviceInfo("samsung", "SM-S906U"))
        return r.copy(user = r.user.copy(photoNumber = i, surveyor = "Vermin", jobNumber = "BH-24", organization = "Supreme Vermin Labs", project = "Bottle Hill"))
    }

    private fun records(): List<CaptureRecord> {
        val list = listOf(
            photo(1, -150.0, -90.0, 52.0, 3.8, 0, "Gate and access road", "Locked gate, chain intact. Road graded recently."),
            photo(2, -95.0, -40.0, 75.0, 4.2, 6, "Waste rock dump, lower", "Dump toe eroding into the gully."),
            photo(3, -40.0, 5.0, 110.0, 6.5, 11, "Adit 1 portal", "Portal timbers collapsed on the north side; south set intact. No airflow felt."),
            photo(4, 10.0, 40.0, 160.0, 12.0, 19, "Ore chute remains", null),
            photo(5, 55.0, 70.0, 200.0, 4.9, 26, "Shaft collar (fenced)", "Fence posts leaning. Collar about 2 m across."),
            photo(6, 95.0, 120.0, 250.0, 3.1, 34, "Headframe footings", "Four concrete footings, anchor bolts visible."),
            photo(7, 140.0, 150.0, 300.0, 18.0, 41, "Upper workings from ridge", "Looking back down the slope over the site."),
            photo(8, 70.0, 10.0, 20.0, 5.5, 52, "Drainage from Adit 1", "Orange staining along the channel."),
        )
        val p3 = list[2]
        val b = Math.toRadians(p3.orientation.trueBearingCorrectedDeg!!)
        val tLat = p3.location.latitude!! + 61.0 * cos(b) / 110_574.0
        val tLon = p3.location.longitude!! + 61.0 * sin(b) / (111_320.0 * cos(lat0 * PI / 180))
        val target = TargetEstimate(TargetMethodId.GROUND_PLANE, tLat, tLon, ground(tLat, tLon), 62.0, 61.0, 7.5, "test")
        return list.mapIndexed { i, r ->
            when (i) {
                2 -> r.copy(target = target)
                6 -> r.copy(location = r.location.copy(isLastKnown = true))
                3 -> r.copy(orientation = r.orientation.copy(sensorAccuracyLabel = "LOW"))
                else -> r
            }
        }
    }

    private fun track(rs: List<CaptureRecord>): SurveyTrack {
        val pts = ArrayList<TrackPoint>()
        val sorted = rs.sortedBy { it.time.epochMs }
        for (k in 0 until sorted.size - 1) {
            val a = sorted[k]; val b = sorted[k + 1]
            for (s in 0 until 12) {
                val f = s / 12.0
                val lat = a.location.latitude!! + (b.location.latitude!! - a.location.latitude!!) * f + 0.00004 * sin(s * 1.3)
                val lon = a.location.longitude!! + (b.location.longitude!! - a.location.longitude!!) * f + 0.00005 * cos(s * 0.9)
                val t = a.time.epochMs + ((b.time.epochMs - a.time.epochMs) * f).toLong()
                pts += TrackPoint(t, lat, lon, ground(lat, lon) - 26.4, ground(lat, lon) + 1.6 + sin(s * 0.7), 4.0 + s % 3, 6.0, 0.9, null, 0L, if (k >= 5) 1 else 0)
            }
        }
        return SurveyTrack("Bottle Hill walk", pts)
    }

    @Test fun fullSampleReportHasEveryPageAndAMapOnEachSheet() {
        val rs = records()
        val photos = SurveyPhotoSource { r, _ ->
            val n = r.user.photoNumber ?: 0
            val img = BufferedImage(800, 600, BufferedImage.TYPE_INT_RGB)
            val g = img.createGraphics()
            g.paint = java.awt.GradientPaint(0f, 0f, Color(120 + n * 12, 150, 190), 0f, 600f, Color(90, 80 + n * 10, 60))
            g.fillRect(0, 0, 800, 600)
            g.color = Color(70, 60, 50); g.fillRect(0, 380, 800, 220)
            g.color = Color.WHITE; g.font = g.font.deriveFont(48f); g.drawString("TEST PHOTO $n", 220, 300)
            g.dispose()
            ByteArrayOutputStream().also { ImageIO.write(img, "jpg", it) }.toByteArray()
        }
        val o = SurveyReportOptions(title = "Bottle Hill mine site survey", siteNote = "Walkover of the old Bottle Hill workings to record the condition of the adit, shaft and surface remains before winter. Weather clear, ground dry.",
            generatedLocal = "2026-12-12 18:40", appLabel = "Field Survey Camera 1.6.0")
        val extras = SurveyReportExtras(basemap, listOf(track(rs)), terrain)
        val bos = ByteArrayOutputStream()
        val pages = SurveyReport.write(bos, rs, o, photos, extras)
        val plan = SurveyReport.plan(rs, o)
        assertEquals(SurveyReport.Plan(3, 1, 8, 1, siteMap = true, dataPage = true), plan)
        assertEquals(plan.total, pages)
        val s = String(bos.toByteArray(), Charsets.ISO_8859_1)
        // 8 photos + cover map + site plan + 8 photo-sheet maps
        assertEquals(8 + 1 + 1 + 8, Regex("/Subtype /Image").findAll(s).count())
        assertTrue(s.contains("/ExtGState"))
        System.getenv("SURVEY_PDF_OUT")?.let { dir -> File(dir).mkdirs(); File(dir, "SAMPLE-full-survey.pdf").writeBytes(bos.toByteArray()) }

        // The same survey with nothing stored on the phone still has every page, with plain maps.
        val bare = ByteArrayOutputStream()
        assertEquals(plan.total, SurveyReport.write(bare, rs, o.copy(units = UnitSystem.IMPERIAL, layout = SurveyLayout.FULL), photos))
        assertEquals(8, Regex("/Subtype /Image").findAll(String(bare.toByteArray(), Charsets.ISO_8859_1)).count())
        System.getenv("SURVEY_PDF_OUT")?.let { dir -> File(dir, "SAMPLE-no-map-data-feet.pdf").writeBytes(bare.toByteArray()) }
    }

    @Test fun tileMosaicCoversTheWindowAndOverZoomsFromAncestors() {
        val req = BasemapRequest(16, 256.0 * 100 + 128, 256.0 * 200 + 64, 512.0, 256.0, 1024, 512)
        val pieces = TileMosaic.pieces(req)
        assertEquals(3 * 2, pieces.size)
        assertEquals(-256.0, pieces.first().left, 1e-9); assertEquals(-128.0, pieces.first().top, 1e-9)
        assertEquals(1024.0 + 256.0, pieces.last().right, 1e-9)
        val crop = TileMosaic.fromAncestor(18, 401, 803, 16)
        assertEquals(TileCrop(16, 100, 200, 64.0, 192.0, 64.0), crop)
    }

    @Test fun mapFrameKeepsEveryPointInsideAndReportsAScale() {
        val pts = listOf(38.91 to -120.81, 38.913 to -120.805)
        val f = MapFrame.fit(36.0, 90.0, 540.0, 560.0, pts, 40.0)
        for ((lat, lon) in pts) { val (x, y) = f.toPage(lat, lon); assertTrue(f.contains(x, y)) }
        val (lat, lon) = f.latLonAt(f.toPage(38.911, -120.807).first, f.toPage(38.911, -120.807).second)
        assertEquals(38.911, lat, 1e-7); assertEquals(-120.807, lon, 1e-7)
        assertTrue(f.scaleDenominator in 500.0..20_000.0)
        assertEquals(0.001, MapFrame.gridStep(0.004, 4), 1e-12)
        assertEquals(3, MapFrame.gridDecimals(0.001))
    }
}

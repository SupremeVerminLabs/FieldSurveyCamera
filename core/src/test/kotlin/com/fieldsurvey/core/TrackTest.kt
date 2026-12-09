package com.fieldsurvey.core

import org.junit.Assert.*
import org.junit.Test

class TrackTest {
    private fun p(tSec: Long, lat: Double, lon: Double, msl: Double? = null, acc: Double? = 5.0, seg: Int = 0) =
        TrackPoint(1_700_000_000_000L + tSec * 1000, lat, lon, msl?.plus(-30.0), msl, acc, null, null, null, 0, seg)

    @Test fun logRoundTripsAndSkipsATruncatedLastLine() {
        val a = p(0, 38.5, -120.8, 500.0); val b = p(1, 38.5001, -120.8, 501.0)
        val w = TrackWaypoint(1_700_000_000_500L, 38.5, -120.8, 500.0, "Camp, \"north\" ridge")
        val text = listOf(TrackLog.eventLine(TrackEvent(1, "start")), TrackLog.pointLine(a), TrackLog.waypointLine(w), TrackLog.pointLine(b)).joinToString("\n") + "\np,17000000010"
        val d = TrackLog.parse(text)
        assertEquals(2, d.points.size); assertEquals(a, d.points[0]); assertEquals(b, d.points[1])
        assertEquals(w, d.waypoints.single()); assertEquals("start", d.events.single().kind)
        assertEquals(1, d.skippedLines)
    }

    @Test fun stationaryGpsDriftDoesNotInflateDistance() {
        // phone lying still: random-walk jitter of a few metres around one spot for 10 minutes
        val rnd = java.util.Random(7)
        val pts = (0 until 600).map { p(it.toLong(), 38.5 + rnd.nextGaussian() * 0.00002, -120.8 + rnd.nextGaussian() * 0.00002, 500.0 + rnd.nextGaussian() * 2, acc = 8.0) }
        val s = TrackStatsCalc.compute(pts)
        assertTrue("raw distance should show the inflation: ${s.rawDistanceM}", s.rawDistanceM > 300)
        assertTrue("filtered distance should stay small: ${s.distanceM}", s.distanceM < s.rawDistanceM / 5)
        assertTrue("noisy altitude must not become climbing: ${s.elevationGainM}", (s.elevationGainM ?: 0.0) < 15)
    }

    @Test fun realWalkIsCountedAccurately() {
        // 1 km due north at 1.4 m/s in 1 s steps (0.0089932 deg lat ~ 1000 m)
        val n = 714
        val pts = (0..n).map { p(it.toLong(), 38.5 + it * 0.0089932 / n, -120.8, 500.0 + it * 0.1, acc = 4.0) }
        val s = TrackStatsCalc.compute(pts)
        assertEquals(1000.0, s.distanceM, 20.0)
        assertEquals((n * 1000L), s.recordedMs)
        assertEquals(s.recordedMs.toDouble(), s.movingMs.toDouble(), s.recordedMs * 0.05)
        assertEquals(71.4, s.elevationGainM!!, 6.0)
        assertEquals(0.0, s.elevationLossM!!, 3.0)
        assertEquals("MSL", s.altitudeBasis)
    }

    @Test fun pausesAndGpsGapsAreNotMovement() {
        val first = (0..60).map { p(it.toLong(), 38.5 + it * 0.00001, -120.8) }
        val afterPause = (0..60).map { p(1000L + it, 38.6 + it * 0.00001, -120.8, seg = 1) }   // far away, new segment after a pause
        val gapped = first + (0..30).map { p(200L + it, 38.5006 + it * 0.00001, -120.8) }     // 140 s hole inside one segment
        val s1 = TrackStatsCalc.compute(first + afterPause)
        assertTrue("distance must not include the 11 km jump across the pause: ${s1.distanceM}", s1.distanceM < 200)
        assertEquals(2, s1.segmentCount)
        val s2 = TrackStatsCalc.compute(gapped)
        assertEquals(1, s2.gapCount); assertTrue(s2.gapTotalMs >= 139_000)
    }

    @Test fun altitudeBasisFallsBackToEllipsoidWhenMslIsMissing() {
        val pts = (0..20).map { p(it.toLong(), 38.5 + it * 0.0001, -120.8, msl = null).copy(ellipsoidAltM = 470.0 + it) }
        val s = TrackStatsCalc.compute(pts)
        assertEquals("ellipsoid", s.altitudeBasis); assertNotNull(s.elevationGainM)
    }

    @Test fun emptyTrackIsHandled() {
        val s = TrackStatsCalc.compute(emptyList()); assertEquals(0, s.pointCount); assertNull(s.elevationGainM)
    }

    private val info = TrackInfo("Ridge walk <1>", "Project & A")
    private val data = TrackData(
        listOf(p(0, 38.5, -120.8, 500.0), p(10, 38.5001, -120.8001, 501.0), p(1000, 38.51, -120.81, 502.0, seg = 1), p(1010, 38.5101, -120.8101, 503.0, seg = 1)),
        listOf(TrackWaypoint(1_700_000_005_000L, 38.5, -120.8, 500.0, "Camp & \"spot\"")), emptyList())

    @Test fun gpxIsWellFormedAndKeepsSegmentsAndWaypoints() {
        val x = TrackExport.gpx(info, data)
        val doc = javax.xml.parsers.DocumentBuilderFactory.newInstance().also { it.isNamespaceAware = true }.newDocumentBuilder().parse(x.byteInputStream())
        assertEquals(2, doc.getElementsByTagName("trkseg").length); assertEquals(4, doc.getElementsByTagName("trkpt").length)
        assertEquals(1, doc.getElementsByTagName("wpt").length)
        assertTrue(x.contains("Ridge walk &lt;1&gt;")); assertTrue(x.contains("<ele>500.0</ele>"))
    }

    @Test fun kmlAndKmzParse() {
        val doc = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(TrackExport.kml(info, data).byteInputStream())
        assertEquals(2, doc.getElementsByTagName("LineString").length)
        val entries = java.util.zip.ZipInputStream(TrackExport.kmz(info, data).inputStream()).use { z -> generateSequence { z.nextEntry }.map { it.name }.toList() }
        assertEquals(listOf("doc.kml"), entries)
    }

    @Test fun geoJsonParsesAndCsvHasOneRowPerPoint() {
        val j = kotlinx.serialization.json.Json.parseToJsonElement(TrackExport.geoJson(info, data))
        val features = (j as kotlinx.serialization.json.JsonObject)["features"] as kotlinx.serialization.json.JsonArray
        assertEquals(2, features.size)
        val lines = TrackExport.csv(data).trim().lines()
        assertEquals(5, lines.size); assertTrue(lines[0].startsWith("time_utc,segment,latitude"))
    }
}

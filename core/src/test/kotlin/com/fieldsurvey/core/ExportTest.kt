package com.fieldsurvey.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

class ExportTest {
    private val a = TestRecords.make("20261206_192530")
    private val b = TestRecords.make("20261206_192530_02", heading = 350.0, elev = -10.0, title = "Shaft & <collar>", notes = "multi\nline, with comma")
    private val noLoc = TestRecords.make("20261206_192600", location = null, title = "No GPS")
    private val noHeading = TestRecords.make("20261206_192700", heading = null, title = "No compass")

    // ---------------- CSV ----------------
    private fun parseCsv(text: String): List<List<String>> {
        val rows = mutableListOf<MutableList<String>>(); var row = mutableListOf<String>(); val f = StringBuilder(); var q = false; var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                q && c == '"' && i + 1 < text.length && text[i + 1] == '"' -> { f.append('"'); i++ }
                c == '"' -> q = !q
                !q && c == ',' -> { row.add(f.toString()); f.clear() }
                !q && c == '\r' && i + 1 < text.length && text[i + 1] == '\n' -> { row.add(f.toString()); f.clear(); rows.add(row); row = mutableListOf(); i++ }
                else -> f.append(c)
            }
            i++
        }
        if (f.isNotEmpty() || row.isNotEmpty()) { row.add(f.toString()); rows.add(row) }
        return rows
    }

    @Test fun csvHasHeaderAndOneRowPerRecordWithMatchingColumnCounts() {
        val rows = parseCsv(CsvExport.write(listOf(a, b, noLoc, noHeading)))
        assertEquals(5, rows.size)
        assertEquals(CsvExport.COLUMNS, rows[0])
        assertTrue(rows.all { it.size == CsvExport.COLUMNS.size })
    }
    @Test fun csvEscapesQuotesCommasNewlinesAndRoundTrips() {
        val rows = parseCsv(CsvExport.write(listOf(a, b)))
        val notes = CsvExport.COLUMNS.indexOf("notes")
        assertEquals("Timber, \"collapsed\"", rows[1][notes]); assertEquals("multi\nline, with comma", rows[2][notes])
        assertEquals("Shaft & <collar>", rows[2][CsvExport.COLUMNS.indexOf("title")])
    }
    @Test fun csvUnavailableValuesAreEmptyNotZero() {
        val rows = parseCsv(CsvExport.write(listOf(noLoc, noHeading)))
        val c = CsvExport.COLUMNS
        assertEquals("", rows[1][c.indexOf("latitude")]); assertEquals("none", rows[1][c.indexOf("location_status")])
        assertEquals("", rows[2][c.indexOf("magnetic_bearing_raw_deg")]); assertEquals("", rows[2][c.indexOf("elevation_raw_deg")])
    }
    @Test fun csvNumbersAreLocaleIndependentPlainDecimals() {
        val rows = parseCsv(CsvExport.write(listOf(a)))
        val c = CsvExport.COLUMNS
        assertEquals("38.9", rows[1][c.indexOf("latitude")]); assertEquals("-120.8", rows[1][c.indexOf("longitude")])
        assertEquals(90.0, rows[1][c.indexOf("magnetic_bearing_raw_deg")].toDouble(), 1e-6)
        assertFalse(rows[1].any { it.contains("E-") || it.contains("e-") })
    }
    @Test fun csvUsesCrlfLineEndings() { assertTrue(CsvExport.write(listOf(a)).contains("\r\n")) }
    @Test fun csvTextThatLooksLikeAFormulaIsKeptAsText() {
        val f = TestRecords.make("20261206_192800", title = "=HYPERLINK(\"http://x\",\"y\")", notes = "@SUM(A1)")
        val rows = parseCsv(CsvExport.write(listOf(f, a)))
        val c = CsvExport.COLUMNS
        assertEquals("'=HYPERLINK(\"http://x\",\"y\")", rows[1][c.indexOf("title")])
        assertEquals("'@SUM(A1)", rows[1][c.indexOf("notes")])
        // negative numbers are numbers, not formulas: unchanged
        assertEquals("-120.8", rows[2][c.indexOf("longitude")])
    }

    // ---------------- geodesy helper ----------------
    @Test fun destinationPointDueNorthAndEast() {
        val n = Geo.destination(38.9, -120.8, 0.0, 1000.0)
        assertEquals(38.9 + 1000.0 / 111_195.0, n.first, 1e-5); assertEquals(-120.8, n.second, 1e-9)
        val e = Geo.destination(0.0, 0.0, 90.0, 111_195.0)
        assertEquals(0.0, e.first, 1e-6); assertEquals(1.0, e.second, 1e-3)
    }

    // ---------------- KML ----------------
    private fun xml(s: String): Element {
        val f = DocumentBuilderFactory.newInstance(); f.isNamespaceAware = true
        return f.newDocumentBuilder().parse(ByteArrayInputStream(s.toByteArray())).documentElement
    }
    private fun Element.all(tag: String): List<Element> {
        val l = getElementsByTagNameNS("*", tag); return (0 until l.length).map { l.item(it) as Element }
    }
    private fun Element.text(tag: String): String? = all(tag).firstOrNull()?.textContent

    @Test fun kmlIsWellFormedAndPlacesPhotographerAtRecordedLocation() {
        val k = xml(KmlExport.build(listOf(a), KmlOptions(includeDirection = false)))
        val pm = k.all("Placemark"); assertEquals(1, pm.size)
        val coords = pm[0].text("coordinates")!!.trim()
        val parts = coords.split(",")
        assertEquals(-120.8, parts[0].toDouble(), 1e-9); assertEquals(38.9, parts[1].toDouble(), 1e-9); assertEquals(800.0, parts[2].toDouble(), 1e-9)
        assertEquals("Adit portal", pm[0].text("name"))
    }
    @Test fun kmlSkipsRecordsWithoutLocation() {
        val k = xml(KmlExport.build(listOf(a, noLoc), KmlOptions(includeDirection = false)))
        assertEquals(1, k.all("Placemark").size)
    }
    @Test fun kmlEscapesSpecialCharacters() {
        val k = xml(KmlExport.build(listOf(b), KmlOptions(includeDirection = false)))
        assertEquals("Shaft & <collar>", k.all("Placemark")[0].text("name"))
    }
    @Test fun kmlDirectionIndicatorIsLabelledAndNotADistanceMeasurement() {
        val k = xml(KmlExport.build(listOf(a), KmlOptions(includeDirection = true, directionLengthM = 50.0)))
        val pms = k.all("Placemark"); assertEquals(2, pms.size)
        val line = pms.first { it.all("LineString").isNotEmpty() }
        assertTrue(line.text("name")!!.contains("view direction indicator", ignoreCase = true))
        assertTrue(line.text("description")!!.contains("not a measured distance", ignoreCase = true))
        val pts = line.text("coordinates")!!.trim().split(Regex("\\s+")).map { it.split(",") }
        assertEquals(2, pts.size); assertEquals(-120.8, pts[0][0].toDouble(), 1e-9)
        // heading 90 magnetic + 13 declination = 103 true: end point lies east-south-east, slightly south of start
        assertTrue(pts[1][0].toDouble() > pts[0][0].toDouble()); assertTrue(pts[1][1].toDouble() < pts[0][1].toDouble())
    }
    @Test fun kmlNoDirectionLineWhenTrueBearingUnknown() {
        val noDecl = TestRecords.make("x", declination = null)
        val k = xml(KmlExport.build(listOf(noDecl), KmlOptions(includeDirection = true)))
        assertEquals(1, k.all("Placemark").size)
    }
    @Test fun kmlExtendedDataCarriesCaptureIdentityAndMeasurements() {
        val k = xml(KmlExport.build(listOf(a), KmlOptions(includeDirection = false)))
        val data = k.all("Data").associate { it.getAttribute("name") to it.text("value") }
        assertEquals("id-20261206_192530", data["capture_id"]); assertEquals("20261206_192530.jpg", data["photo_filename"])
        assertNotNull(data["true_bearing_deg"]); assertNotNull(data["elevation_angle_deg"]); assertEquals("6.0", data["gps_horizontal_accuracy_m"])
    }
    @Test fun kmlUsesCorrectedValuesInExtendedData() {
        val cal = TestRecords.make("c", calibration = CalibrationOffsets(10.0, 0.0, 0.0))
        val data = xml(KmlExport.build(listOf(cal), KmlOptions(includeDirection = false))).all("Data").associate { it.getAttribute("name") to it.text("value") }
        assertEquals(113.0, data["true_bearing_deg"]!!.toDouble(), 1e-3)
    }

    // ---------------- GeoJSON ----------------
    @Test fun geoJsonFeatureCollectionStructure() {
        val j = Json.parseToJsonElement(GeoJsonExport.build(listOf(a, noLoc), GeoOptions(includeDirection = false))).jsonObject
        assertEquals("FeatureCollection", j["type"]!!.jsonPrimitive.content)
        val f = j["features"]!!.jsonArray; assertEquals(2, f.size)
        val c = f[0].jsonObject["geometry"]!!.jsonObject["coordinates"]!!.jsonArray
        assertEquals(-120.8, c[0].jsonPrimitive.doubleOrNull!!, 1e-9); assertEquals(38.9, c[1].jsonPrimitive.doubleOrNull!!, 1e-9); assertEquals(800.0, c[2].jsonPrimitive.doubleOrNull!!, 1e-9)
        assertEquals(JsonNull, f[1].jsonObject["geometry"])              // kept, not dropped, not invented
        val p = f[0].jsonObject["properties"]!!.jsonObject
        assertEquals("id-20261206_192530", p["capture_id"]!!.jsonPrimitive.content); assertEquals("20261206_192530.jpg", p["photo_filename"]!!.jsonPrimitive.content)
        assertEquals("Adit portal", p["title"]!!.jsonPrimitive.content)
        assertEquals(103.0, p["true_bearing_deg"]!!.jsonPrimitive.doubleOrNull!!, 1e-6)
    }
    @Test fun geoJsonUnavailableMeasurementsAreNull() {
        val j = Json.parseToJsonElement(GeoJsonExport.build(listOf(noHeading), GeoOptions(includeDirection = false))).jsonObject
        val p = j["features"]!!.jsonArray[0].jsonObject["properties"]!!.jsonObject
        assertEquals(JsonNull, p["magnetic_bearing_deg"]); assertEquals(JsonNull, p["elevation_angle_deg"])
    }
    @Test fun geoJsonDirectionIndicatorIsExplicitlyNotMeasured() {
        val j = Json.parseToJsonElement(GeoJsonExport.build(listOf(a), GeoOptions(includeDirection = true, directionLengthM = 80.0))).jsonObject
        val f = j["features"]!!.jsonArray; assertEquals(2, f.size)
        val line = f[1].jsonObject
        assertEquals("LineString", line["geometry"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        val p = line["properties"]!!.jsonObject
        assertEquals("view_direction_indicator", p["kind"]!!.jsonPrimitive.content)
        assertEquals("false", p["is_measured_distance"]!!.jsonPrimitive.content)
        assertEquals(80.0, p["indicator_length_m"]!!.jsonPrimitive.doubleOrNull!!, 0.0)
    }

    // ---------------- ZIP ----------------
    @Test fun zipRoundTripsEntries() {
        val z = ZipBuilder(); z.add("a/one.json", "{}".toByteArray()); z.add("two.jpg", byteArrayOf(1, 2, 3, 4), compress = false)
        val entries = mutableMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(z.build())).use { zin -> while (true) { val e = zin.nextEntry ?: break; entries[e.name] = zin.readBytes() } }
        assertEquals(setOf("a/one.json", "two.jpg"), entries.keys); assertEquals(listOf<Byte>(1, 2, 3, 4), entries["two.jpg"]!!.toList())
    }
    @Test fun zipRejectsDuplicateAndUnsafeNames() {
        val z = ZipBuilder(); z.add("x.jpg", byteArrayOf(1))
        for (bad in listOf("x.jpg", "../evil", "/abs", "a\\b", "")) {
            var threw = false
            try { z.add(bad, byteArrayOf(1)) } catch (e: IllegalArgumentException) { threw = true }
            assertTrue("should reject '$bad'", threw)
        }
    }

    // ---------------- Sidecar scan / recovery ----------------
    @Test fun scanClassifiesCompleteAndOrphanedFiles() {
        val s = SidecarScan.analyze(listOf(
            "20261206_192530.jpg", "20261206_192530.json", "20261206_192530_HUD.jpg",
            "20261206_192600.jpg",                                   // image without sidecar
            "20261206_192700.json",                                  // sidecar without image
            "20261206_192800_HUD.jpg",                               // overlay without original
            "20261206_192900.jpg.part", "readme.txt"))
        assertEquals(listOf("20261206_192530"), s.complete)
        assertEquals(listOf("20261206_192600"), s.imagesWithoutSidecar)
        assertEquals(listOf("20261206_192700"), s.sidecarsWithoutImage)
        assertEquals(listOf("20261206_192800"), s.overlaysWithoutOriginal)
        assertEquals(listOf("20261206_192900.jpg.part"), s.partialFiles)
        assertEquals(setOf("20261206_192530", "20261206_192600", "20261206_192700", "20261206_192800"), s.allBases)
    }
    @Test fun scanIsCaseInsensitiveOnExtensionsAndSorted() {
        val s = SidecarScan.analyze(listOf("20261206_192600.JPG", "20261206_192600.JSON", "20261206_192500.jpg", "20261206_192500.json"))
        assertEquals(listOf("20261206_192500", "20261206_192600"), s.complete)
    }

    // ---------------- Search / sort ----------------
    @Test fun searchMatchesTitleNotesProjectFilenameDateCaseInsensitive() {
        assertTrue(CaptureSearch.matches(a, "adit")); assertTrue(CaptureSearch.matches(a, "COLLAPSED"))
        assertTrue(CaptureSearch.matches(a, "bottle hill")); assertTrue(CaptureSearch.matches(a, "192530"))
        assertTrue(CaptureSearch.matches(a, "2026-12-06")); assertFalse(CaptureSearch.matches(a, "zzz"))
        assertTrue(CaptureSearch.matches(a, "")); assertTrue(CaptureSearch.matches(a, "   "))
    }
    @Test fun searchTokensAreAnded() {
        assertTrue(CaptureSearch.matches(a, "adit bottle")); assertFalse(CaptureSearch.matches(a, "adit nonexistent"))
    }
    @Test fun searchByCardinalDirection() {
        assertTrue(CaptureSearch.matches(a, "dir:ESE"))   // 103 deg true -> ESE (16-point)
        assertTrue(CaptureSearch.matches(a, "dir:E"))     // ... and E (8-point)
        assertFalse(CaptureSearch.matches(a, "dir:N"))
    }
    @Test fun sortByTimeAndBearingPutsUnavailableLast() {
        val early = TestRecords.make("e", instant = java.time.Instant.parse("2026-12-07T01:00:00Z"))
        val late = TestRecords.make("l", instant = java.time.Instant.parse("2026-12-07T05:00:00Z"))
        assertEquals(listOf("l", "e").map { "$it.jpg" }, listOf(early, late).sortedWith(CaptureSort.timeDescending).map { it.originalFilename })
        val byBearing = listOf(noHeading, b, a).sortedWith(CaptureSort.bearingAscending).map { it.originalFilename }
        // true bearings: b = 350+13 -> 3, a = 90+13 = 103, noHeading = unavailable -> last
        assertEquals(listOf("20261206_192530_02.jpg", "20261206_192530.jpg", "20261206_192700.jpg"), byBearing)
    }
}

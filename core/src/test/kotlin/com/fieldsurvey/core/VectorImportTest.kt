package com.fieldsurvey.core

import org.junit.Assert.*
import org.junit.Test

class VectorImportTest {
    private val kml = """<?xml version="1.0" encoding="UTF-8"?>
<kml xmlns="http://www.opengis.net/kml/2.2" xmlns:gx="http://www.google.com/kml/ext/2.2"><Document><name>Survey</name>
  <Style id="red"><LineStyle><color>ff0000ff</color><width>4</width></LineStyle><PolyStyle><color>7f00ff00</color></PolyStyle></Style>
  <StyleMap id="redMap"><Pair><key>normal</key><styleUrl>#red</styleUrl></Pair><Pair><key>highlight</key><styleUrl>#red</styleUrl></Pair></StyleMap>
  <Folder><name>Mines</name>
    <Placemark><name>Shaft 1</name><description>Collapsed</description><Point><coordinates>-120.81,38.71,610</coordinates></Point></Placemark>
    <Placemark><name>Ditch</name><styleUrl>#redMap</styleUrl><LineString><coordinates>-120.81,38.71 -120.80,38.72</coordinates></LineString></Placemark>
    <Placemark><name>Claim</name><styleUrl>#redMap</styleUrl><Polygon><outerBoundaryIs><LinearRing><coordinates>-120.8,38.7 -120.79,38.7 -120.79,38.71 -120.8,38.7</coordinates></LinearRing></outerBoundaryIs></Polygon></Placemark>
    <Placemark><name>Both</name><MultiGeometry><Point><coordinates>-120.7,38.6</coordinates></Point><LineString><coordinates>-120.7,38.6 -120.71,38.61</coordinates></LineString></MultiGeometry></Placemark>
    <Placemark><name>Walk</name><gx:Track><gx:coord>-120.7 38.6 500</gx:coord><gx:coord>-120.71 38.61 505</gx:coord></gx:Track></Placemark>
    <Placemark><name>Broken</name><Point><coordinates>-200,38.7</coordinates></Point></Placemark>
  </Folder>
  <GroundOverlay><name>1890 map</name><Icon><href>files/map.jpg</href></Icon><LatLonBox><north>38.72</north><south>38.70</south><east>-120.78</east><west>-120.82</west><rotation>0</rotation></LatLonBox></GroundOverlay>
  <NetworkLink><name>Live layer</name><Link><href>http://example.com/x.kml</href></Link></NetworkLink>
</Document></kml>"""

    @Test fun kmlKeepsFoldersStylesGeometryAndReportsWhatItSkipped() {
        val d = VectorImport.kml(kml.toByteArray())
        val names = d.features.map { it.name }
        assertEquals(listOf("Shaft 1", "Ditch", "Claim", "Both", "Both", "Walk"), names)
        val shaft = d.features[0]
        assertEquals(GeomKind.POINT, shaft.kind); assertEquals("Survey / Mines", shaft.folder); assertEquals("Collapsed", shaft.description)
        assertEquals(38.71, shaft.parts[0][0][0], 1e-12); assertEquals(-120.81, shaft.parts[0][0][1], 1e-12); assertEquals(610.0, shaft.parts[0][0][2], 1e-12)
        val ditch = d.features[1]
        assertEquals(0xFFFF0000.toInt(), ditch.stroke)          // aabbggrr ff0000ff = opaque red
        assertEquals(4.0, ditch.widthPx!!, 0.0)
        assertEquals(0x7F00FF00, d.features[2].fill)
        assertEquals(GeomKind.LINE, d.features[5].kind)
        assertEquals(1, d.overlays.size)
        assertEquals(listOf(38.72 to -120.82, 38.72 to -120.78, 38.70 to -120.78, 38.70 to -120.82), d.overlays[0].corners)
        assertTrue(d.warnings.toString(), d.warnings.any { it.contains("Network link") })
        assertTrue(d.warnings.toString(), d.warnings.any { it.contains("1 feature") })
        val b = d.bounds()!!
        assertEquals(38.6, b[0], 1e-9); assertEquals(-120.82, b[1], 1e-9)
    }

    @Test fun kmzReadsDocKmlAndCollectsImages() {
        val zb = ZipBuilder(); zb.add("doc.kml", kml.toByteArray()); zb.add("files/map.jpg", byteArrayOf(1, 2, 3))
        val imgs = HashMap<String, ByteArray>()
        val d = VectorImport.kmz(zb.build(), imgs)
        assertEquals("files/map.jpg", d.overlays[0].href)
        assertArrayEquals(byteArrayOf(1, 2, 3), imgs["files/map.jpg"])
    }

    @Test fun rotatedGroundOverlayKeepsItsCentre() {
        val c = VectorImport.rotatedBox(1.0, -1.0, 1.0, -1.0, 90.0)
        // rotating 90 deg counter-clockwise moves the top-left corner to the bottom-left
        assertEquals(-1.0, c[0].first, 1e-3); assertEquals(-1.0, c[0].second, 1e-3)
        assertEquals(0.0, c.sumOf { it.first }, 1e-9); assertEquals(0.0, c.sumOf { it.second }, 1e-9)
    }

    @Test fun gpxWaypointsRoutesAndTrackSegments() {
        val g = """<gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1"><wpt lat="38.7" lon="-120.8"><name>Camp</name></wpt>
            <trk><name>Day 1</name><trkseg><trkpt lat="38.7" lon="-120.8"/><trkpt lat="38.71" lon="-120.81"/></trkseg><trkseg><trkpt lat="38.72" lon="-120.82"/><trkpt lat="38.73" lon="-120.83"/></trkseg></trk></gpx>"""
        val d = VectorImport.gpx(g.toByteArray())
        assertEquals(3, d.features.size); assertEquals("Camp", d.features[0].name); assertEquals(2, d.features.count { it.kind == GeomKind.LINE })
    }

    @Test fun geoJsonIsReadAndProjectedCoordinatesAreRejected() {
        val ok = """{"type":"FeatureCollection","features":[{"type":"Feature","properties":{"name":"A"},"geometry":{"type":"Point","coordinates":[-120.8,38.7]}},
            {"type":"Feature","properties":{},"geometry":{"type":"MultiLineString","coordinates":[[[-120.8,38.7],[-120.7,38.6]],[[-120.6,38.5],[-120.5,38.4]]]}}]}"""
        assertEquals(3, VectorImport.geoJson(ok.toByteArray()).features.size)
        val utm = """{"type":"Feature","properties":{},"geometry":{"type":"Point","coordinates":[693000.5,4290000.2]}}"""
        val e = assertThrows(VectorImportException::class.java) { VectorImport.geoJson(utm.toByteArray()) }
        assertTrue(e.message!!.contains("projected"))
        val named = """{"type":"FeatureCollection","crs":{"type":"name","properties":{"name":"urn:ogc:def:crs:EPSG::26910"}},"features":[]}"""
        assertThrows(VectorImportException::class.java) { VectorImport.geoJson(named.toByteArray()) }
    }

    @Test fun damagedGeoJsonGeometryGivesAPlainReason() {
        for (bad in listOf("""{"type":"Feature","properties":{},"geometry":{"type":"Point"}}""",
                """{"type":"Feature","properties":{},"geometry":{"type":"LineString","coordinates":[["a","b"]]}}""",
                """{"type":"Feature","properties":{},"geometry":{"type":"Polygon","coordinates":5}}""")) {
            val e = assertThrows(VectorImportException::class.java) { VectorImport.geoJson(bad.toByteArray()) }
            assertTrue(e.message!!, e.message!!.isNotBlank() && !e.message!!.contains("null"))
        }
    }
    @Test fun mapGeoJsonIsValidJsonWithColours() {
        val d = VectorImport.kml(kml.toByteArray())
        val j = kotlinx.serialization.json.Json.parseToJsonElement(VectorImport.toMapGeoJson(d.features, "k1_"))
        val f = (j as kotlinx.serialization.json.JsonObject)["features"] as kotlinx.serialization.json.JsonArray
        assertEquals(6, f.size)
        assertTrue(f[1].toString().contains("\"stroke\":\"#FF0000\""))
    }
    @Test fun cappedReadStopsAtTheLimit() {
        val data = ByteArray(1000) { it.toByte() }
        assertArrayEquals(data, VectorImport.readCapped(java.io.ByteArrayInputStream(data), 1000))
        assertNull(VectorImport.readCapped(java.io.ByteArrayInputStream(data), 999))
    }
}

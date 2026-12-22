package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Usgs3depTest {
    private val half = Math.PI * 6378137.0

    @Test fun bboxOfTheWholeWorldAndAQuarter() {
        val w = TileMath.bbox3857(0, 0, 0)
        assertEquals(-half, w[0], 1e-6); assertEquals(-half, w[1], 1e-6); assertEquals(half, w[2], 1e-6); assertEquals(half, w[3], 1e-6)
        // zoom 1, x 1, y 0 is the north-east quarter
        val q = TileMath.bbox3857(1, 1, 0)
        assertEquals(0.0, q[0], 1e-6); assertEquals(0.0, q[1], 1e-6); assertEquals(half, q[2], 1e-6); assertEquals(half, q[3], 1e-6)
    }

    @Test fun bboxHoldsThePointItWasMadeFor() {
        // Georgetown, California at zoom 15
        val lat = 38.906; val lon = -120.838; val z = 15
        val b = TileMath.bbox3857(z, TileMath.x(lon, z), TileMath.y(lat, z))
        val mx = Math.toRadians(lon) * 6378137.0
        val my = Math.log(Math.tan(Math.PI / 4 + Math.toRadians(lat) / 2)) * 6378137.0
        assertTrue(mx > b[0] && mx < b[2]); assertTrue(my > b[1] && my < b[3])
        assertEquals(2 * half / (1 shl z), b[2] - b[0], 1e-6)
    }

    @Test fun urlAsksForAHillshadeOfThatBox() {
        val u = Usgs3dep.hillshadeUrl(5, 16, 0)!!
        assertTrue(u.startsWith("https://elevation.nationalmap.gov/arcgis/rest/services/3DEPElevation/ImageServer/exportImage?"))
        // zoom 5, x 16, y 0: west edge at 0, north edge at the top of the world
        assertTrue(u.contains("bbox=0.000,18785164.071,1252344.271,20037508.343&"))
        val z = 16; val x = TileMath.x(-120.838, z); val y = TileMath.y(38.906, z)
        val v = Usgs3dep.hillshadeUrl(z, x, y)!!
        assertTrue(v.contains("bboxSR=3857") && v.contains("imageSR=3857") && v.contains("size=512,512") && v.contains("format=png32") && v.endsWith("&f=image"))
        assertTrue(v.contains("Hillshade%20Multidirectional"))
        // no braces left: MapLibre and URL parsers must not see a {token}
        assertTrue(!v.contains("{") && !v.contains("}") && !v.contains(" "))
    }

    @Test fun nothingOutsideTheZoomsUsed() {
        assertNull(Usgs3dep.hillshadeUrl(Usgs3dep.MIN_ZOOM - 1, 0, 0))
        assertNull(Usgs3dep.hillshadeUrl(Usgs3dep.MAX_ZOOM + 1, 0, 0))
    }

    @Test fun everyViewAndContourHasItsOwnAddress() {
        val z = 16; val x = TileMath.x(-120.838, z); val y = TileMath.y(38.906, z)
        val all = Usgs3dep.View.values().map { it.key } + Usgs3dep.Contours.values().map { it.key }
        assertEquals(all.size, all.toSet().size)
        for (k in all) {
            val u = Usgs3dep.urlFor(k, z, x, y)!!
            assertTrue(k, !u.contains("{") && !u.contains("}") && !u.contains(" ") && !u.contains("+"))
        }
        assertTrue(Usgs3dep.urlFor("slope", z, x, y)!!.contains("Slope%20Map"))
        assertTrue(Usgs3dep.urlFor("c2", z, x, y)!!.contains("Preset%202ft%20Contour%20Interval"))
        assertNull(Usgs3dep.urlFor("nope", z, x, y))
        // contours start closer in than the hillshade
        assertNull(Usgs3dep.urlFor("c5", Usgs3dep.CONTOUR_MIN_ZOOM - 1, 0, 0))
        assertTrue(Usgs3dep.urlFor("multi", Usgs3dep.CONTOUR_MIN_ZOOM - 1, 0, 0) != null)
        assertEquals(Usgs3dep.View.MULTI, Usgs3dep.View.of("unknown"))
        assertEquals(Usgs3dep.Contours.FT5, Usgs3dep.Contours.of(null))
    }

    @Test fun ruleIsTheServicesJsonEncoded() {
        assertEquals("%7B%22rasterFunction%22%3A%22Hillshade%20Multidirectional%22%7D", Usgs3dep.rule("Hillshade Multidirectional"))
    }
    @Test fun coverageTilesComeFromTheIndexService() {
        val u = Usgs3dep.urlFor(Usgs3dep.COVERAGE_KEY, 14, 2700, 6250)!!
        assertTrue(u.startsWith("https://index.nationalmap.gov/arcgis/rest/services/3DEPElevationIndex/MapServer/export?"))
        assertTrue(u.contains("layers=show:1") && u.contains("transparent=true") && u.contains("bboxSR=3857"))
        assertNull(Usgs3dep.urlFor(Usgs3dep.COVERAGE_KEY, 3, 0, 0))
    }

    @Test fun projectsAtAPointAreReadNewestFirst() {
        val u = Usgs3dep.projectsUrl(38.9, -120.8)
        assertTrue(u.contains("/18/query?geometry=-120.800000,38.900000"))
        val json = """{"features":[{"attributes":{"project":"CA_NoCAL_Wildfires_2018","pub_date":"2019-06-01"}},
            {"attributes":{"project":"CA_SierraNevada_B22","pub_date":"2023-05-10"}},{"attributes":{"project":null}}]}"""
        val p = Usgs3dep.parseProjects(json)!!
        assertEquals(listOf("CA_SierraNevada_B22", "CA_NoCAL_Wildfires_2018"), p.map { it.name })
        assertEquals("CA_SierraNevada_B22 (published 2023)", p[0].line)
        assertEquals(emptyList<Usgs3dep.LidarProject>(), Usgs3dep.parseProjects("""{"features":[]}"""))
        assertNull(Usgs3dep.parseProjects("""{"error":{"code":400}}"""))
    }

    @Test fun heightsForASmallBoxAreOneMetreInTheRightUtmZone() {
        // about 2 km by 2 km near Georgetown, CA (UTM zone 10N)
        val r = Usgs3dep.heightsRequest(38.90, -120.85, 38.918, -120.827)!!
        assertEquals(32610, r.epsg)
        assertEquals(1.0, r.cellM, 1e-9)
        assertTrue(r.widthPx in 1900..2100 && r.heightPx in 1900..2100)
        assertTrue(r.url.contains("bboxSR=32610&imageSR=32610") && r.url.contains("format=tiff&pixelType=F32"))
        assertTrue(r.url.contains("size=${r.widthPx},${r.heightPx}"))
    }

    @Test fun aBigBoxGetsCoarserCellsAndANonsenseBoxNone() {
        val r = Usgs3dep.heightsRequest(38.8, -121.0, 39.0, -120.7)!!          // about 26 km across
        assertTrue(r.cellM > 8.0 && r.cellM < 10.0)
        assertTrue(maxOf(r.widthPx, r.heightPx) <= Usgs3dep.HEIGHTS_MAX_PX)
        assertNull(Usgs3dep.heightsRequest(39.0, -120.0, 38.0, -121.0))
        assertNull(Usgs3dep.heightsRequest(30.0, -125.0, 40.0, -110.0))
    }
}

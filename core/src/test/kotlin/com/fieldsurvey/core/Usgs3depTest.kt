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
        assertTrue(v.contains("bboxSR=3857") && v.contains("imageSR=3857") && v.contains("size=256,256") && v.contains("format=png") && v.endsWith("&f=image"))
        assertTrue(v.contains("Hillshade%20Multidirectional"))
        // no braces left: MapLibre and URL parsers must not see a {token}
        assertTrue(!v.contains("{") && !v.contains("}") && !v.contains(" "))
    }

    @Test fun nothingOutsideTheZoomsUsed() {
        assertNull(Usgs3dep.hillshadeUrl(Usgs3dep.MIN_ZOOM - 1, 0, 0))
        assertNull(Usgs3dep.hillshadeUrl(Usgs3dep.MAX_ZOOM + 1, 0, 0))
    }
}

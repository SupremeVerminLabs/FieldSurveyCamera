package com.fieldsurvey.core

import org.junit.Assert.*
import org.junit.Test

class MapGeoTest {
    @Test fun utmMatchesPublishedWhiteHouseCoordinates() {
        val (e, n) = Crs.fromEpsg(32618)!!.fromLatLon(38.8977, -77.0365)
        assertEquals(323394.3, e, 0.5); assertEquals(4307395.6, n, 0.5)
    }

    @Test fun utmRoundTripsToMicrodegrees() {
        for ((lat, lon, epsg) in listOf(Triple(38.75, -120.75, 26910), Triple(45.0, -117.1, 6340), Triple(-33.9, 18.4, 32734), Triple(64.0, -147.0, 32606))) {
            val crs = Crs.fromEpsg(epsg)!!
            val (x, y) = crs.fromLatLon(lat, lon); val (la, lo) = crs.toLatLon(x, y)
            assertEquals(lat, la, 1e-9); assertEquals(lon, lo, 1e-9)
        }
    }

    @Test fun nad83_2011ZoneCodesMapToTheRightZones() {
        assertEquals(10, (Crs.fromEpsg(6339) as Crs.Utm).zone)
        assertEquals(11, (Crs.fromEpsg(6340) as Crs.Utm).zone)
        assertEquals(1, (Crs.fromEpsg(6330) as Crs.Utm).zone)
        assertEquals(59, (Crs.fromEpsg(6328) as Crs.Utm).zone)
        assertNull(Crs.fromEpsg(2227))
    }

    @Test fun webMercatorRoundTripAndTileBounds() {
        val (px, py) = WebMercator.toPixel(38.7, -120.8, 15)
        val (lat, lon) = WebMercator.fromPixel(px, py, 15)
        assertEquals(38.7, lat, 1e-9); assertEquals(-120.8, lon, 1e-9)
        val b = WebMercator.tileBounds(1, 0, 0)          // NW quadrant of the world
        assertEquals(0.0, b[0], 1e-9); assertEquals(-180.0, b[1], 1e-9); assertEquals(WebMercator.MAX_LAT, b[2], 1e-6); assertEquals(0.0, b[3], 1e-9)
    }

    @Test fun nativeZoomForOneMetreLidarAtMidLatitude() {
        // 1 m cells at 38.7N: z17 has ~0.93 m pixels, z16 ~1.86 m -> z17 is the first zoom showing every cell
        assertEquals(17, WebMercator.nativeZoom(1.0, 38.7))
        assertEquals(0.93, WebMercator.metresPerPixel(38.7, 17.0), 0.01)
    }
}

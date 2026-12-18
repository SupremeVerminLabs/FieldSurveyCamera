package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaceSearchTest {
    @Test fun addressIsEncodedAndLeansTowardTheMap() {
        val u = PlaceSearch.url("Georgetown, CA", 38.9, -120.84)
        assertTrue(u, u.startsWith("https://photon.komoot.io/api/?q=Georgetown%2C%20CA&limit=8&lang=en"))
        assertTrue(u, u.contains("&lat=38.9000&lon=-120.8400"))
        assertTrue(!PlaceSearch.url("x y").contains("lat="))
        assertTrue(!PlaceSearch.url("x", Double.NaN, 1.0).contains("lat="))
    }

    @Test fun readsPhotonAnswer() {
        val json = """{"features":[
          {"type":"Feature","geometry":{"type":"Point","coordinates":[-120.8385,38.9066]},
           "properties":{"name":"Georgetown","type":"city","osm_value":"village","county":"El Dorado County","state":"California","country":"United States",
           "extent":[-120.86,38.92,-120.82,38.89]}},
          {"type":"Feature","geometry":{"type":"Point","coordinates":[-120.8,38.9]},
           "properties":{"street":"Main Street","housenumber":"6260","city":"Georgetown","state":"California","country":"United States","type":"house"}},
          {"type":"Feature","geometry":{"type":"Point","coordinates":[200,38.9]},"properties":{"name":"Bad"}},
          {"type":"Feature","properties":{"name":"No geometry"}}
        ]}"""
        val r = PlaceSearch.parse(json)
        assertEquals(2, r.size)
        val g = r[0]
        assertEquals("Georgetown", g.name)
        assertEquals("El Dorado County, California, United States", g.detail)
        assertEquals("city", g.kind)
        val b = g.bbox!!
        assertEquals(38.89, b[0], 1e-9); assertEquals(-120.86, b[1], 1e-9); assertEquals(38.92, b[2], 1e-9); assertEquals(-120.82, b[3], 1e-9)
        assertEquals("6260 Main Street", r[1].name)
        assertEquals("Georgetown, California, United States", r[1].detail)
        assertEquals(18.0, r[1].zoom, 0.0)
        assertNull(r[1].bbox)
    }

    @Test fun badAnswersGiveNothing() {
        assertTrue(PlaceSearch.parse("").isEmpty())
        assertTrue(PlaceSearch.parse("<html>busy</html>").isEmpty())
        assertTrue(PlaceSearch.parse("""{"features":5}""").isEmpty())
    }

    @Test fun readsTypedCoordinates() {
        fun ll(t: String) = PlaceSearch.coordinates(t)?.let { it.lat to it.lon }
        assertEquals(38.912 to -120.838, ll("38.912, -120.838"))
        assertEquals(38.912 to -120.838, ll("38.912 -120.838"))
        assertEquals(38.912 to -120.838, ll("38.912 N 120.838 W"))
        assertEquals(-33.9 to 18.4, ll("33.9S, 18.4E"))
        val d = PlaceSearch.coordinates("38°54'43\"N 120°50'17\"W")
        assertNotNull(d)
        assertEquals(38.91194, d!!.lat, 1e-4); assertEquals(-120.83806, d.lon, 1e-4)
        assertEquals("coordinates", d.kind)
        assertNull(ll("Georgetown"))
        assertNull(ll("95, 10"))
        assertNull(ll("12"))
    }
}

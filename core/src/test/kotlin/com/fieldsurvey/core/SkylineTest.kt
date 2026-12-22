package com.fieldsurvey.core

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class SkylineTest {
    private val lat = 38.9; private val lon = -120.8

    /** A straight ridge 1,000 m high running north-south, 2 km to the west; flat ground at 0 m everywhere else. */
    private val ridge = { la: Double, lo: Double ->
        val xM = (lo - lon) * 111_320 * Math.cos(Math.toRadians(lat))
        if (xM < -1_950 && xM > -2_050) 1000.0 else 0.0
    }

    @Test fun aRidgeToTheWestStandsUpAndFlatGroundSitsBelowLevel() {
        val s = Skyline.compute(ridge, lat, lon, 1.5, stepDeg = 5.0, maxDistM = 10_000.0)
        val west = s[270 / 5]!!
        assertEquals(Math.toDegrees(Math.atan2(998.5, 1950.0)), west.elevationDeg, 1.0)
        assertTrue(west.distanceM in 1900.0..2100.0)
        val east = s[90 / 5]!!
        assertTrue(east.elevationDeg < 0.1 && east.elevationDeg > -1.0)
        assertEquals(west.elevationDeg, Skyline.at(s, 271.0)!!, 2.0)
    }

    @Test fun curvatureLowersFarTerrain() {
        // 1 km high at 40 km: plain geometry 1.43°, curvature and refraction take about 0.16° off
        val far = { la: Double, lo: Double -> if ((la - lat) * 111_320 > 39_000) 1000.0 else 0.0 }
        val s = Skyline.compute(far, lat, lon, 0.0, stepDeg = 90.0, maxDistM = 40_000.0)
        val north = s[0]!!
        assertTrue(north.elevationDeg < 1.43 && north.elevationDeg > 1.2)
    }

    @Test fun aPeakOnTheRidgeIsLabelledAndOneBehindItIsNot() {
        val s = Skyline.compute(ridge, lat, lon, 1.5, stepDeg = 1.0, maxDistM = 10_000.0)
        val onRidge = Triple("Ridge Top", lat, lon - 2000 / (111_320 * Math.cos(Math.toRadians(lat))))
        val hidden = Triple("Low Hill", lat, lon - 5000 / (111_320 * Math.cos(Math.toRadians(lat))))
        val l = Skyline.labels(s, listOf(onRidge, hidden), { if (it.first == "Ridge Top") 1000.0 else 300.0 }, lat, lon, 1.5)
        assertEquals(listOf("Ridge Top"), l.map { it.name })
    }

    @Test fun theSunSetsBehindAWesternRidgeBeforeSeaLevelSunset() {
        val zone = ZoneId.of("America/Los_Angeles")
        val t = Instant.parse("2026-12-21T20:00:00Z").toEpochMilli()
        val plain = SunPath.day(t, zone, lat, lon)
        assertNotNull(plain.riseMs); assertNotNull(plain.setMs)
        assertNull(plain.behindRidgeMs)
        // sunset near Georgetown on the winter solstice is about 16:45 local (00:45 UTC)
        val set = Instant.ofEpochMilli(plain.setMs!!).atZone(zone)
        assertTrue(set.hour == 16 && set.minute in 35..55)
        val sky = Skyline.compute(ridge, lat, lon, 1.5, stepDeg = 1.0, maxDistM = 10_000.0)
        val d = SunPath.day(t, zone, lat, lon, sky)
        assertTrue(d.behindRidgeMs!! < plain.setMs!! - 60 * 60_000L)       // the ridge stands ~27° high to the west
        assertTrue(d.hours.isNotEmpty() && d.hours.all { it.elevationDeg > 0 })
    }
}

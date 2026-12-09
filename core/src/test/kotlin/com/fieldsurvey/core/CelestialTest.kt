package com.fieldsurvey.core

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlin.math.abs

class CelestialTest {
    private fun ms(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int = 0) = LocalDateTime.of(y, mo, d, h, mi, s).toInstant(ZoneOffset.UTC).toEpochMilli()

    @Test fun moonMatchesPublishedWorkedExample() {
        // Meeus, Astronomical Algorithms ex. 47.a: 1992 April 12, 0h TD -> lon 133.162655, lat -3.229126, distance 368409.7 km
        val (l, b, r) = Celestial.moonEcliptic(2_448_724.5)
        assertEquals(133.162655, l, 0.01)
        assertEquals(-3.229126, b, 0.01)
        assertEquals(368409.7, r, 200.0)
    }

    @Test fun sunDeclinationAtEquinoxAndSolstice() {
        val eq = Celestial.sunEquatorial(Celestial.julianDay(ms(2024, 3, 20, 3, 6)))
        assertEquals(0.0, Math.toDegrees(eq.second), 0.05)
        val sol = Celestial.sunEquatorial(Celestial.julianDay(ms(2024, 6, 20, 20, 51)))
        assertEquals(23.44, Math.toDegrees(sol.second), 0.05)
    }

    @Test fun sunAndMoonCoincideAtTheApril2024Eclipse() {
        // Greatest eclipse 2024-04-08 18:17:16 UTC at 25.28 N, 104.13 W: Sun and Moon are in the same place for that observer
        val bodies = Celestial.positions(ms(2024, 4, 8, 18, 17, 16), 25.2833, -104.1333, includePlanets = false)
        val sun = bodies.first { it.name == "Sun" }; val moon = bodies.first { it.name == "Moon" }
        assertTrue("sun should be high: ${sun.elevationDeg}", sun.elevationDeg > 65)
        assertEquals(sun.elevationDeg, moon.elevationDeg, 0.3)
        assertEquals(sun.azimuthDeg, moon.azimuthDeg, 0.3)
    }

    @Test fun sunIsDueSouthAndHighAtLocalNoonInSummerAtMidLatitude() {
        // 2024-06-21 ~20:00 UTC is near solar noon at 38 N, 120 W (about UTC-8 solar time): sun south, ~75 degrees up
        val sun = Celestial.positions(ms(2024, 6, 21, 20, 0), 38.0, -120.0, includePlanets = false).first { it.name == "Sun" }
        assertEquals(180.0, sun.azimuthDeg, 5.0)
        assertEquals(75.4, sun.elevationDeg, 1.0)
    }

    @Test fun outerPlanetsAreOppositeTheSunAtTheirOppositions() {
        // Mars opposition 2025-01-16, Jupiter 2024-12-07, Saturn 2024-09-08: the planet rises as the Sun sets, so at local midnight it is
        // about 12 hours away from the Sun's own transit.
        for ((name, t) in listOf("Mars" to ms(2025, 1, 16, 6, 0), "Jupiter" to ms(2024, 12, 7, 6, 0), "Saturn" to ms(2024, 9, 8, 6, 0))) {
            // Planet and Sun should be ~180 deg apart in right ascension: they transit 12 h apart. Scan a day at lon 0 for the highest elevation.
            var bestPlanet = 0L; var bestSun = 0L; var bp = -90.0; var bs = -90.0
            var m = 0
            while (m < 24 * 60) {
                val ts = t + m * 60_000L
                val sky = Celestial.positions(ts, 0.0, 0.0)
                val p = sky.first { it.name == name }.elevationDeg; val s = sky.first { it.name == "Sun" }.elevationDeg
                if (p > bp) { bp = p; bestPlanet = ts }
                if (s > bs) { bs = s; bestSun = ts }
                m += 5
            }
            val hours = abs(bestPlanet - bestSun) / 3_600_000.0
            assertEquals("$name should transit ~12 h from the Sun", 12.0, hours, 1.0)
        }
    }

    @Test fun planetsAreListedAndAzimuthsAreInRange() {
        val sky = Celestial.positions(ms(2026, 6, 1, 6, 0), 38.7, -120.8)
        assertEquals(listOf("Sun", "Moon", "Mercury", "Venus", "Mars", "Jupiter", "Saturn"), sky.map { it.name })
        sky.forEach { assertTrue(it.azimuthDeg in 0.0..360.0 && it.elevationDeg in -90.0..90.0) }
    }
}

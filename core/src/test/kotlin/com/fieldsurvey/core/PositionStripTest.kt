package com.fieldsurvey.core

import org.junit.Assert.*
import org.junit.Test

class PositionStripTest {
    private fun loc(lat: Double? = 38.12345, lon: Double? = -120.54321, ell: Double? = 900.0, msl: Double? = 837.0,
                    acc: Double? = 3.0, age: Long? = 1000, last: Boolean = false) =
        LocationSection("current", lat, lon, ell, acc, null, "gps", null, age, last, msl)

    @Test fun mslFixShowsMslAndTwoCoordinateLines() {
        val r = PositionStrip.of(loc(), CoordMode.DECIMAL, UnitSystem.METRIC)
        assertEquals("MSL", r.heightReference)
        assertEquals(listOf("38.12345° N", "120.54321° W"), r.coordinateLines)
        assertEquals("WGS 84", r.coordinateLabel)
        assertEquals("GPS ±3 m · 1 s", r.gpsChip)
        assertFalse(r.stale)
    }

    @Test fun ellipsoidOnlyIsNeverCalledMsl() {
        val r = PositionStrip.of(loc(msl = null), CoordMode.DECIMAL, UnitSystem.METRIC)
        assertEquals("ELLIPSOID", r.heightReference)
        assertTrue(r.heightValue.contains("900"))
    }

    @Test fun noHeightShowsDashAndNoReference() {
        val r = PositionStrip.of(loc(ell = null, msl = null), CoordMode.DECIMAL, UnitSystem.METRIC)
        assertNull(r.heightReference)
        assertEquals(Units.NONE, r.heightValue)
    }

    @Test fun noFixIsNotZero() {
        val r = PositionStrip.of(loc(lat = null, lon = null), CoordMode.DECIMAL, UnitSystem.METRIC)
        assertEquals(listOf("No position fix"), r.coordinateLines)
        assertEquals("GPS —", r.gpsChip)
        assertEquals(Units.NONE, r.heightValue)
        assertEquals("GPS —", PositionStrip.of(null, CoordMode.DECIMAL, UnitSystem.METRIC).gpsChip)
    }

    @Test fun oldAndLastKnownFixesSayTheyAreStale() {
        val old = PositionStrip.of(loc(age = 45_000), CoordMode.DECIMAL, UnitSystem.METRIC)
        assertTrue(old.stale); assertTrue(old.gpsChip.endsWith("45 s"))
        val last = PositionStrip.of(loc(last = true), CoordMode.DECIMAL, UnitSystem.METRIC)
        assertTrue(last.stale); assertTrue(last.gpsChip.startsWith("GPS last known"))
    }

    @Test fun gridModesAreOneLineAndNamed() {
        val r = PositionStrip.of(loc(), CoordMode.UTM, UnitSystem.METRIC)
        assertEquals(1, r.coordinateLines.size); assertEquals("UTM", r.coordinateLabel)
    }

    @Test fun missingAccuracyShowsDash() {
        assertEquals("GPS — · 1 s", PositionStrip.of(loc(acc = null), CoordMode.DECIMAL, UnitSystem.METRIC).gpsChip)
    }
}

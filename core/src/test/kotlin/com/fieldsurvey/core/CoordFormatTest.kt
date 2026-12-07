package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CoordFormatTest {
    @Test fun decimalDegrees() {
        assertEquals("38.900000, -120.800000", CoordFormat.decimal(38.9, -120.8))
        assertEquals("38.9000, -120.8000", CoordFormat.decimal(38.9, -120.8, 4))
    }
    @Test fun dmsFormatting() {
        assertEquals("38°30'00.00\"N", CoordFormat.dms(38.5, true))
        assertEquals("120°15'00.00\"W", CoordFormat.dms(-120.25, false))
        assertEquals("0°00'00.00\"E", CoordFormat.dms(0.0, false))
    }
    @Test fun dmsCarriesInsteadOfShowing60() {
        assertEquals("39°00'00.00\"N", CoordFormat.dms(38.99999999, true))
        assertEquals("38°59'59.99\"N", CoordFormat.dms(38.9999972, true))
    }
    @Test fun dmsPair() { assertEquals("38°30'00.00\"N 120°15'00.00\"W", CoordFormat.dmsPair(38.5, -120.25)) }

    // Expected values come from an independent implementation (Kruger/Karney series, see docs/TESTING.md);
    // anchors checked: M(45N)*0.9996 = 4982950.400, Empire State Building 18T 585628 4511322.
    private fun check(lat: Double, lon: Double, zone: Int, band: Char, e: Double, n: Double) {
        val u = Utm.fromLatLon(lat, lon)!!
        assertEquals(zone, u.zone); assertEquals(band, u.band)
        assertEquals("easting", e, u.easting, 0.01); assertEquals("northing", n, u.northing, 0.01)
    }
    @Test fun utmCentralMeridianEquator() = check(0.0, 3.0, 31, 'N', 500000.000, 0.000)
    @Test fun utm45NCentralMeridian() = check(45.0, 3.0, 31, 'T', 500000.000, 4982950.400)
    @Test fun utmEmpireState() = check(40.7484, -73.9857, 18, 'T', 585628.409, 4511322.447)
    @Test fun utmGeorgetownCA() = check(38.9, -120.8, 10, 'S', 690779.732, 4307980.246)
    @Test fun utmSouthernHemisphereSydney() = check(-33.8568, 151.2153, 56, 'H', 334900.570, 6252288.753)
    @Test fun utmHighLatitude() = check(64.0, -149.0, 6, 'W', 402187.890, 7098548.749)
    @Test fun utmZoneBoundary() = check(0.0, -0.0001, 30, 'N', 833967.414, 0.0)
    @Test fun utmOutsideDefinedLatitudesIsNull() {
        assertNull(Utm.fromLatLon(85.0, 0.0)); assertNull(Utm.fromLatLon(-81.0, 0.0))
    }
    @Test fun utmFormat() {
        assertEquals("10S 690780E 4307980N", Utm.fromLatLon(38.9, -120.8)!!.format())
    }

    @Test fun lengthUnits() {
        assertEquals(3.28084, Units.metersToFeet(1.0), 1e-5)
        assertEquals("800 m", Units.formatLength(800.2, UnitSystem.METRIC))
        assertEquals("2625 ft", Units.formatLength(800.2, UnitSystem.IMPERIAL))
        assertEquals("—", Units.formatLength(null, UnitSystem.METRIC))
    }
    @Test fun angleFormatting() {
        assertEquals("+12.3°", Units.formatElevation(12.34, GradeMode.DEGREES))
        assertEquals("-30.0°", Units.formatElevation(-30.0, GradeMode.DEGREES))
        assertEquals("+100.0%", Units.formatElevation(45.0, GradeMode.PERCENT))
        assertEquals("—", Units.formatElevation(null, GradeMode.DEGREES))
        assertEquals("123.4°", Units.formatBearing(123.44))
        assertEquals("—", Units.formatBearing(null))
    }
}

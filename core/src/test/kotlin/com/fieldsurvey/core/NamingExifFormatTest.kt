package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class NamingExifFormatTest {
    private val t = LocalDateTime.of(2026, 12, 6, 19, 25, 30)

    // ---------------- filenames ----------------
    @Test fun baseNameUsesLocalTimestampFormat() {
        assertEquals("20261206_192530", CaptureNaming.baseName(t, emptySet()))
    }
    @Test fun sameSecondGetsNumericSuffixStartingAt02() {
        assertEquals("20261206_192530_02", CaptureNaming.baseName(t, setOf("20261206_192530")))
        assertEquals("20261206_192530_03", CaptureNaming.baseName(t, setOf("20261206_192530", "20261206_192530_02")))
    }
    @Test fun gapsInSuffixesAreFilledNoOverwrite() {
        assertEquals("20261206_192530_02", CaptureNaming.baseName(t, setOf("20261206_192530", "20261206_192530_03")))
    }
    @Test fun associatedFileNamesShareTheBase() {
        val n = CaptureNaming.files("20261206_192530_02")
        assertEquals("20261206_192530_02.jpg", n.original)
        assertEquals("20261206_192530_02_HUD.jpg", n.overlay)
        assertEquals("20261206_192530_02.json", n.sidecar)
    }
    @Test fun baseOfStripsKnownSuffixes() {
        assertEquals("20261206_192530_02", CaptureNaming.baseOf("20261206_192530_02_HUD.jpg"))
        assertEquals("20261206_192530_02", CaptureNaming.baseOf("20261206_192530_02.json"))
        assertEquals("20261206_192530", CaptureNaming.baseOf("20261206_192530.JPG"))
        assertNull(CaptureNaming.baseOf("notes.txt"))
        assertNull(CaptureNaming.baseOf("random.jpg"))
    }
    @Test fun uniqueIdsAreUnique() {
        val ids = (1..1000).map { CaptureNaming.newCaptureId() }.toSet()
        assertEquals(1000, ids.size)
    }

    // ---------------- EXIF value formatting ----------------
    @Test fun gpsCoordinateRational() {
        assertEquals("38/1,30/1,0/10000", ExifFormat.gpsCoordinate(38.5))
        assertEquals("120/1,15/1,0/10000", ExifFormat.gpsCoordinate(-120.25))   // sign handled by the ref tag
        assertEquals("0/1,0/1,0/10000", ExifFormat.gpsCoordinate(0.0))
    }
    @Test fun gpsCoordinateSecondsRollover() {
        // 38 + 59/60 + 59.99999/3600 rounds seconds up to 60 -> must carry, never emit 60/10000 seconds
        assertEquals("39/1,0/1,0/10000", ExifFormat.gpsCoordinate(38.99999999))
    }
    @Test fun gpsRefs() {
        assertEquals("N", ExifFormat.latRef(10.0)); assertEquals("S", ExifFormat.latRef(-10.0))
        assertEquals("E", ExifFormat.lonRef(10.0)); assertEquals("W", ExifFormat.lonRef(-10.0))
    }
    @Test fun altitudeRationalAndRef() {
        assertEquals("800500/1000", ExifFormat.altitude(800.5)); assertEquals("0", ExifFormat.altitudeRef(800.5))
        assertEquals("12300/1000", ExifFormat.altitude(-12.3)); assertEquals("1", ExifFormat.altitudeRef(-12.3))
    }
    @Test fun directionRationalWrapsAndRoundsToHundredths() {
        assertEquals("12346/100", ExifFormat.direction(123.456))
        assertEquals("0/100", ExifFormat.direction(360.0))
        assertEquals("0/100", ExifFormat.direction(359.999))   // rounds to 360.00 -> wraps to 0
        assertEquals("35500/100", ExifFormat.direction(-5.0))
    }
    @Test fun exifDateTimeFormats() {
        assertEquals("2026:12:06 19:25:30", ExifFormat.dateTime(t))
        assertEquals("-08:00", ExifFormat.offset(java.time.ZoneOffset.ofHours(-8)))
        assertEquals("+05:30", ExifFormat.offset(java.time.ZoneOffset.ofHoursMinutes(5, 30)))
    }

    // ---------------- EXIF orientation geometry ----------------
    @Test fun orientationFromRotationDegrees() {
        assertEquals(1, ExifOrientation.fromRotationDegrees(0)); assertEquals(6, ExifOrientation.fromRotationDegrees(90))
        assertEquals(3, ExifOrientation.fromRotationDegrees(180)); assertEquals(8, ExifOrientation.fromRotationDegrees(270))
    }
    @Test fun uprightSizeSwapsForTransposingOrientations() {
        for (o in listOf(1, 2, 3, 4)) assertEquals(Pair(4000, 3000), ExifOrientation.uprightSize(4000, 3000, o))
        for (o in listOf(5, 6, 7, 8)) assertEquals(Pair(3000, 4000), ExifOrientation.uprightSize(4000, 3000, o))
        assertEquals(Pair(4000, 3000), ExifOrientation.uprightSize(4000, 3000, 0))   // undefined -> treated as normal
    }
    @Test fun cornersMapToExpectedUprightCorners() {
        val w = 4000.0; val h = 3000.0
        // rotate 90 CW to display: stored top-left -> upright top-right
        assertEquals(Pair(3000.0, 0.0), ExifOrientation.storedToUpright(0.0, 0.0, w, h, 6))
        // rotate 270 CW: stored top-left -> upright bottom-left
        assertEquals(Pair(0.0, 4000.0), ExifOrientation.storedToUpright(0.0, 0.0, w, h, 8))
        assertEquals(Pair(4000.0, 3000.0), ExifOrientation.storedToUpright(0.0, 0.0, w, h, 3))
        assertEquals(Pair(4000.0, 0.0), ExifOrientation.storedToUpright(0.0, 0.0, w, h, 2))
        assertEquals(Pair(0.0, 3000.0), ExifOrientation.storedToUpright(0.0, 0.0, w, h, 4))
        assertEquals(Pair(0.0, 0.0), ExifOrientation.storedToUpright(0.0, 0.0, w, h, 5))
        assertEquals(Pair(3000.0, 4000.0), ExifOrientation.storedToUpright(0.0, 0.0, w, h, 7))
    }
    @Test fun centreAlwaysMapsToUprightCentreAndRoundTrips() {
        for (o in 1..8) {
            val (uw, uh) = ExifOrientation.uprightSize(4000, 3000, o)
            val c = ExifOrientation.storedToUpright(2000.0, 1500.0, 4000.0, 3000.0, o)
            assertEquals("o=$o x", uw / 2.0, c.first, 1e-9); assertEquals("o=$o y", uh / 2.0, c.second, 1e-9)
            val p = ExifOrientation.storedToUpright(123.0, 456.0, 4000.0, 3000.0, o)
            val back = ExifOrientation.uprightToStored(p.first, p.second, 4000.0, 3000.0, o)
            assertEquals("o=$o rt x", 123.0, back.first, 1e-9); assertEquals("o=$o rt y", 456.0, back.second, 1e-9)
        }
    }
    @Test fun uprightPointsStayInsideUprightBounds() {
        for (o in 1..8) {
            val (uw, uh) = ExifOrientation.uprightSize(4000, 3000, o)
            for ((x, y) in listOf(0.0 to 0.0, 4000.0 to 0.0, 0.0 to 3000.0, 4000.0 to 3000.0)) {
                val (u, v) = ExifOrientation.storedToUpright(x, y, 4000.0, 3000.0, o)
                assertTrue("o=$o ($u,$v)", u in 0.0..uw.toDouble() && v in 0.0..uh.toDouble())
            }
        }
    }
}

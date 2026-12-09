package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveHudTest {
    private val noon = 1_700_000_000_000L          // 2023-11-14 22:13:20 UTC
    private fun inputs(
        lat: Double? = 38.9, lon: Double? = -120.8, nowMs: Long = noon, offsetMin: Int = -480,
        accuracyM: Double? = 4.0, fixAgeMs: Long? = 1_500, satsUsed: Int? = 18, satsVisible: Int? = 27,
        speedMps: Double? = null, courseDeg: Double? = null, fieldUt: Double? = null,
        elevation: Double? = 7.0, roll: Double? = 0.4, trueBearing: Double? = 245.0,
        ret: ReturnPoint? = null, fps: Double? = null, hz: Double? = null, ageMs: Long? = null,
        units: UnitSystem = UnitSystem.METRIC, coord: CoordMode = CoordMode.DECIMAL,
    ) = LiveHudInputs(nowMs, offsetMin, lat, lon, accuracyM, fixAgeMs, satsUsed, satsVisible, speedMps, courseDeg, fieldUt,
        trueBearing, elevation, roll, ret, fps, hz, ageMs, units, coord)

    private fun one(item: LiveHudItem, i: LiveHudInputs) = LiveHud.lines(setOf(item), i)

    @Test fun nothingIsShownUnlessSwitchedOn() {
        assertTrue(LiveHud.lines(emptySet(), inputs()).isEmpty())
        assertNull(LiveHud.level(emptySet(), inputs()))
    }

    @Test fun everyItemIsOffByDefaultAndNamedForTheUser() {
        for (it in LiveHudItem.values()) { assertTrue(it.label.isNotBlank()); assertTrue(it.blurb.isNotBlank()) }
        assertEquals(10, LiveHudItem.values().size)
    }

    // ---- magnetic interference ----------------------------------------------------------------------------------
    @Test fun normalEarthFieldIsReportedWithoutAWarning() {
        val l = one(LiveHudItem.MAG_WARNING, inputs(fieldUt = 48.0)).single()
        assertTrue(l.text, l.text.contains("48 µT")); assertFalse(l.warn)
    }

    @Test fun anAbnormalFieldWarnsThatTheBearingMayBeWrong() {
        val high = one(LiveHudItem.MAG_WARNING, inputs(fieldUt = 120.0)).single()
        assertTrue(high.warn); assertTrue(high.text.contains("interference", ignoreCase = true))
        val low = one(LiveHudItem.MAG_WARNING, inputs(fieldUt = 12.0)).single()
        assertTrue(low.warn)
    }

    @Test fun theEdgesOfTheNormalBandAreOnlyACaution() {
        val l = one(LiveHudItem.MAG_WARNING, inputs(fieldUt = 68.0)).single()
        assertTrue(l.warn); assertTrue(l.text.contains("check", ignoreCase = true))
    }

    @Test fun noMagnetometerReadingIsSaidPlainly() {
        val l = one(LiveHudItem.MAG_WARNING, inputs(fieldUt = null)).single()
        assertTrue(l.warn); assertTrue(l.text.contains("no reading", ignoreCase = true))
    }

    // ---- GPS status ----------------------------------------------------------------------------------------------
    @Test fun gpsStatusShowsAccuracyFixAgeAndSatellites() {
        val l = one(LiveHudItem.GPS_STATUS, inputs()).single()
        assertEquals("GPS ±4 m · fix 1.5 s old · 18/27 sats", l.text); assertFalse(l.warn)
    }

    @Test fun gpsStatusUsesFeetInImperial() {
        assertTrue(one(LiveHudItem.GPS_STATUS, inputs(units = UnitSystem.IMPERIAL)).single().text.contains("±13 ft"))
    }

    @Test fun poorOrOldFixesWarn() {
        assertTrue(one(LiveHudItem.GPS_STATUS, inputs(accuracyM = 45.0)).single().warn)
        assertTrue(one(LiveHudItem.GPS_STATUS, inputs(fixAgeMs = 30_000)).single().warn)
        val none = one(LiveHudItem.GPS_STATUS, inputs(lat = null, lon = null, accuracyM = null, fixAgeMs = null, satsUsed = null, satsVisible = null)).single()
        assertTrue(none.warn); assertTrue(none.text.contains("no fix", ignoreCase = true))
    }

    @Test fun missingSatelliteCountIsOmittedNotInvented() {
        val l = one(LiveHudItem.GPS_STATUS, inputs(satsUsed = null, satsVisible = null)).single()
        assertFalse(l.text.contains("sats"))
    }

    // ---- travel --------------------------------------------------------------------------------------------------
    @Test fun walkingShowsSpeedAndCourse() {
        val m = one(LiveHudItem.TRAVEL, inputs(speedMps = 1.4, courseDeg = 245.0)).single().text
        assertTrue(m, m.contains("5.0 km/h") && m.contains("245°") && m.contains("WSW"))
        val i = one(LiveHudItem.TRAVEL, inputs(speedMps = 1.4, courseDeg = 245.0, units = UnitSystem.IMPERIAL)).single().text
        assertTrue(i, i.contains("3.1 mph"))
    }

    @Test fun standingStillHasNoCourse() {
        val t = one(LiveHudItem.TRAVEL, inputs(speedMps = 0.2, courseDeg = 245.0)).single().text
        assertTrue(t, t.contains("stationary") && !t.contains("245"))
    }

    @Test fun unknownSpeedIsSaidPlainly() {
        assertTrue(one(LiveHudItem.TRAVEL, inputs(speedMps = null)).single().text.contains("no speed", ignoreCase = true))
    }

    // ---- return to last photo / marker -----------------------------------------------------------------------------
    @Test fun returnLineGivesDistanceBearingAndTurn() {
        val here = inputs(trueBearing = 0.0, ret = ReturnPoint("last photo", 38.9, -120.7991))   // ~78 m due east
        val t = one(LiveHudItem.RETURN_TO, here).single().text
        assertTrue(t, t.startsWith("To last photo ")); assertTrue(t, t.contains("78 m") || t.contains("77 m") || t.contains("79 m"))
        assertTrue(t, t.contains("90°")); assertTrue(t, t.contains("turn 90° R"))
    }

    @Test fun returnLineWithoutATargetOrPositionSaysSo() {
        assertTrue(one(LiveHudItem.RETURN_TO, inputs(ret = null)).single().text.contains("nothing to return to", ignoreCase = true))
        assertTrue(one(LiveHudItem.RETURN_TO, inputs(lat = null, lon = null, ret = ReturnPoint("marker", 1.0, 1.0))).single().warn)
    }

    // ---- clock -----------------------------------------------------------------------------------------------------
    @Test fun clockShowsLocalAndUtc() {
        val t = one(LiveHudItem.CLOCK, inputs()).single().text
        assertEquals("14:13:20 (UTC-08:00) · UTC 22:13:20", t)
    }

    // ---- slope -----------------------------------------------------------------------------------------------------
    @Test fun sightSlopeIsCalculatedFromTheElevationAngle() {
        val t = one(LiveHudItem.SIGHT_SLOPE, inputs(elevation = 10.0)).single().text
        assertEquals("Sight slope +17.6% (+10.0°) calc.", t)
        assertEquals("Sight slope -17.6% (-10.0°) calc.", one(LiveHudItem.SIGHT_SLOPE, inputs(elevation = -10.0)).single().text)
    }

    @Test fun sightSlopeWithoutOrientationIsDashes() {
        assertEquals("Sight slope —", one(LiveHudItem.SIGHT_SLOPE, inputs(elevation = null)).single().text)
    }

    @Test fun nearVerticalSlopeDoesNotExplode() {
        assertTrue(one(LiveHudItem.SIGHT_SLOPE, inputs(elevation = 89.9)).single().text.contains("steeper"))
    }

    // ---- grid reference ------------------------------------------------------------------------------------------------
    @Test fun gridShowsMgrsUnlessThatIsAlreadyTheMainFormat() {
        val m = one(LiveHudItem.GRID_REF, inputs(coord = CoordMode.DECIMAL)).single().text
        assertTrue(m, m.startsWith("MGRS 10S "))
        val u = one(LiveHudItem.GRID_REF, inputs(coord = CoordMode.MGRS)).single().text
        assertTrue(u, u.startsWith("UTM 10S "))
    }

    @Test fun gridWithoutPositionIsDashes() {
        assertEquals("Grid —", one(LiveHudItem.GRID_REF, inputs(lat = null, lon = null)).single().text)
    }

    // ---- sun and moon ------------------------------------------------------------------------------------------------------
    @Test fun sunAndMoonAreMarkedCalculated() {
        val ls = one(LiveHudItem.SUN_MOON, inputs())
        assertEquals(2, ls.size)
        assertTrue(ls[0].text, ls[0].text.startsWith("Sun ") && ls[0].text.endsWith("(calc.)"))
        assertTrue(ls[1].text, ls[1].text.startsWith("Moon ") && ls[1].text.endsWith("(calc.)"))
    }

    @Test fun belowTheHorizonIsStatedNotShownAsANegativeAngle() {
        // 2023-11-14 22:13 UTC at 38.9N,-120.8: the Sun is up (afternoon), at 05:00 UTC it is long down
        val night = one(LiveHudItem.SUN_MOON, inputs(nowMs = noon + 7L * 3_600_000L)).first().text
        assertTrue(night, night.contains("below horizon"))
        assertTrue(one(LiveHudItem.SUN_MOON, inputs()).first().text.contains("up"))
    }

    @Test fun sunMoonWithoutPositionExplainsWhy() {
        assertTrue(one(LiveHudItem.SUN_MOON, inputs(lat = null, lon = null)).single().text.contains("needs GPS"))
    }

    // ---- debug -----------------------------------------------------------------------------------------------------------
    @Test fun debugLineShowsRates() {
        assertEquals("HUD 58 fps · sensor 98 Hz · sample 6 ms old", one(LiveHudItem.DEBUG, inputs(fps = 58.4, hz = 97.6, ageMs = 6)).single().text)
        assertEquals("HUD — fps · sensor — Hz", one(LiveHudItem.DEBUG, inputs()).single().text)
    }

    // ---- big level ---------------------------------------------------------------------------------------------------------
    @Test fun levelReadoutIsLevelWithinHalfADegree() {
        val l = LiveHud.level(setOf(LiveHudItem.LEVEL_READOUT), inputs(elevation = 0.3, roll = -0.2))!!
        assertTrue(l.level); assertEquals("+0.3°", l.pitch); assertEquals("-0.2°", l.roll)
        assertFalse(LiveHud.level(setOf(LiveHudItem.LEVEL_READOUT), inputs(elevation = 0.3, roll = 1.4))!!.level)
    }

    @Test fun levelReadoutWithoutOrientationIsDashesAndNotLevel() {
        val l = LiveHud.level(setOf(LiveHudItem.LEVEL_READOUT), inputs(elevation = null, roll = null))!!
        assertFalse(l.level); assertEquals("—", l.pitch)
    }

    @Test fun levelReadoutIsNotAnOrdinaryTextLine() {
        assertTrue(LiveHud.lines(setOf(LiveHudItem.LEVEL_READOUT), inputs()).isEmpty())
    }

    // ---- ordering and storage ---------------------------------------------------------------------------------------------------
    @Test fun linesFollowTheFixedItemOrder() {
        val ls = LiveHud.lines(setOf(LiveHudItem.CLOCK, LiveHudItem.GPS_STATUS), inputs()).map { it.text }
        assertTrue(ls[0].startsWith("GPS")); assertTrue(ls[1].contains("UTC"))
    }

    @Test fun selectionRoundTripsAndIgnoresUnknownNames() {
        val s = setOf(LiveHudItem.CLOCK, LiveHudItem.DEBUG)
        assertEquals(s, LiveHudItem.parse(LiveHudItem.encode(s)))
        assertEquals(setOf(LiveHudItem.CLOCK), LiveHudItem.parse("CLOCK|FUTURE_THING"))
        assertEquals(emptySet<LiveHudItem>(), LiveHudItem.parse(""))
        assertEquals(emptySet<LiveHudItem>(), LiveHudItem.parse(null))
    }

    @Test fun needsFlagsMatchTheSensorsAnItemUses() {
        assertTrue(LiveHudItem.MAG_WARNING.needsMagnetometer)
        assertEquals(1, LiveHudItem.values().count { it.needsMagnetometer })
    }
}

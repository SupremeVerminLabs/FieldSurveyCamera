package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayTest {
    private val a = TestRecords.make("20261206_192530")                 // mag 90, true 103, elev +30, roll 0
    private fun plan(r: CaptureRecord, c: OverlayConfig, w: Int = 4000, h: Int = 3000, o: Int = 1) = OverlayLayout.compute(r, c, w, h, o)

    // ---- negative zero / formatting ----
    @Test fun noNegativeZeroInAngles() {
        assertEquals("+0.0°", Units.formatElevation(-1e-15, GradeMode.DEGREES))
        assertEquals("+0.0°", Units.formatElevation(-0.04, GradeMode.DEGREES))
        assertEquals("-0.1°", Units.formatElevation(-0.06, GradeMode.DEGREES))
        assertEquals("+0.0%", Units.formatElevation(-0.0001, GradeMode.PERCENT))
    }

    // ---- presets ----
    @Test fun originalPresetProducesNothing() {
        val p = plan(a, OverlayPresets.ORIGINAL)
        assertTrue(OverlayPresets.ORIGINAL.isOriginal); assertTrue(p.isEmpty); assertTrue(p.lines.isEmpty()); assertNull(p.crosshair)
    }
    @Test fun minimalPresetIsBearingAndElevationOnly() {
        assertEquals(listOf("Bearing 103.0° ESE (true N)", "Elevation +30.0°"), plan(a, OverlayPresets.MINIMAL).lines)
    }
    @Test fun surveyPresetHasCoordinatesBearingElevationAltitudeTimestamp() {
        val l = plan(a, OverlayPresets.SURVEY).lines
        assertEquals(listOf("38.900000, -120.800000", "Bearing 103.0° ESE (true N)", "Elevation +30.0°", "Altitude 800 m (ellipsoid)", "2026-12-06 19:25:30 (UTC-08:00)"), l)
    }
    @Test fun detailedPresetIncludesEverythingAvailable() {
        val p = plan(a, OverlayPresets.DETAILED)
        val l = p.lines
        assertTrue(l.contains("Roll +0.0°")); assertTrue(l.any { it.startsWith("GPS accuracy") }); assertTrue(l.any { it.startsWith("Compass accuracy") })
        assertTrue(l.contains("Adit portal")); assertTrue(l.contains("Timber, \"collapsed\""))
        assertTrue(p.crosshair != null)
    }

    // ---- north reference / honesty rules ----
    @Test fun magneticReferenceUsesMagneticValue() {
        val c = OverlayPresets.MINIMAL.copy(northReference = NorthReference.MAGNETIC)
        assertEquals("Bearing 90.0° E (magnetic N)", plan(a, c).lines[0])
    }
    @Test fun trueRequestedButDeclinationUnknownFallsBackToLabelledMagnetic() {
        val r = TestRecords.make("x", declination = null)
        assertEquals("Bearing 90.0° E (magnetic N; true unavailable)", plan(r, OverlayPresets.MINIMAL).lines[0])
    }
    @Test fun unavailableMeasurementsShowDashesNeverNumbers() {
        val r = TestRecords.make("x", heading = null)
        assertEquals(listOf("Bearing —", "Elevation —"), plan(r, OverlayPresets.MINIMAL).lines)
    }
    @Test fun estimatedBearingIsFlagged() {
        val r = TestRecords.make("x", heading = 120.0, elev = 88.0)
        assertTrue(plan(r, OverlayPresets.MINIMAL).lines[0].endsWith("(est.)"))
    }
    @Test fun lastKnownLocationIsNeverPresentedAsCurrent() {
        val old = TestRecords.make("x").let { r ->
            CaptureRecordFactory.assemble(AssemblyInput(
                r.captureId, r.app, r.originalFilename, java.time.Instant.parse("2026-12-07T03:25:30.250Z"), java.time.ZoneId.of("UTC"),
                null, CaptureTiming(0, SyncMethod.PRESS_TIME_FALLBACK, ""), null, null, null, null, null, ScreenRotation.ROT_0,
                LocationPolicy.assess(TestRecords.fix, 130_000_000_000L), null, null, CalibrationOffsets.NONE, r.camera, r.image, null, null, null))
        }
        val line = plan(old, OverlayPresets.SURVEY).lines[0]
        assertTrue(line, line.contains("LAST KNOWN") && line.contains("2m old"))
    }
    @Test fun noLocationSaysSo() {
        val r = TestRecords.make("x", location = null)
        assertEquals("Location unavailable", plan(r, OverlayPresets.SURVEY).lines[0])
        assertTrue(plan(r, OverlayPresets.SURVEY).lines.contains("Altitude —"))
    }
    @Test fun calibrationNoteAppearsWhenOffsetsApplied() {
        val r = TestRecords.make("x", calibration = CalibrationOffsets(5.0, -2.0, 1.0))
        val l = plan(r, OverlayPresets.DETAILED).lines
        assertTrue(l.contains("Calibration: heading +5.0°, elevation -2.0°, roll +1.0°"))
        assertTrue(plan(a, OverlayPresets.DETAILED).lines.none { it.startsWith("Calibration:") })
        assertEquals("Bearing 108.0° ESE (true N)", plan(r, OverlayPresets.MINIMAL).lines[0])     // corrected value shown
    }
    @Test fun coordinateModes() {
        assertEquals("38°54'00.00\"N 120°48'00.00\"W", plan(a, OverlayPresets.SURVEY.copy(coordinateMode = CoordMode.DMS)).lines[0])
        assertEquals("10S 690780E 4307980N", plan(a, OverlayPresets.SURVEY.copy(coordinateMode = CoordMode.UTM)).lines[0])
    }
    @Test fun unitsAndGradeModes() {
        val c = OverlayPresets.SURVEY.copy(unitSystem = UnitSystem.IMPERIAL, gradeMode = GradeMode.PERCENT)
        val l = plan(a, c).lines
        assertTrue(l.contains("Altitude 2625 ft (ellipsoid)")); assertTrue(l.contains("Elevation +57.7%"))
    }
    @Test fun ageFormatting() {
        assertEquals("45s", AgeFormat.short(45_000)); assertEquals("2m", AgeFormat.short(130_000)); assertEquals("3h", AgeFormat.short(3 * 3_600_000L + 5)); assertEquals("5d", AgeFormat.short(5 * 86_400_000L))
    }

    // ---- geometry ----
    @Test fun crosshairIsAtUprightCentreForEveryExifOrientation() {
        for (o in 1..8) {
            val p = plan(a, OverlayPresets.DETAILED, 4000, 3000, o)
            val (uw, uh) = ExifOrientation.uprightSize(4000, 3000, o)
            assertEquals("o=$o", uw, p.uprightWidth); assertEquals(uh, p.uprightHeight)
            assertEquals("o=$o cx", uw / 2.0, p.crosshair!!.centerX, 1e-9); assertEquals("o=$o cy", uh / 2.0, p.crosshair!!.centerY, 1e-9)
            assertEquals("o=$o stored cx", 2000.0, p.crosshair!!.storedCenterX, 1e-9); assertEquals("o=$o stored cy", 1500.0, p.crosshair!!.storedCenterY, 1e-9)
        }
    }
    @Test fun sizesScaleWithShortSideNotOrientation() {
        val land = plan(a, OverlayPresets.DETAILED, 4000, 3000, 1); val port = plan(a, OverlayPresets.DETAILED, 4000, 3000, 6)
        assertEquals(land.textSizePx, port.textSizePx, 1e-9); assertEquals(land.crosshair!!.halfSizePx, port.crosshair!!.halfSizePx, 1e-9)
        val big = plan(a, OverlayPresets.DETAILED, 8000, 6000, 1)
        assertEquals(land.textSizePx * 2, big.textSizePx, 1e-9)
        assertEquals(3000 * OverlayPresets.DETAILED.textSizeFraction, land.textSizePx, 1e-9)
    }
    @Test fun maxTextWidthLeavesMargins() {
        val p = plan(a, OverlayPresets.DETAILED, 4000, 3000, 1)
        assertTrue(p.maxTextWidthPx < p.uprightWidth - 2 * p.marginPx + 1e-9 && p.maxTextWidthPx > 0)
    }
    @Test fun opacityToAlpha() {
        assertEquals(0xFF, OverlayColors.alphaByte(1.0)); assertEquals(0, OverlayColors.alphaByte(0.0)); assertEquals(128, OverlayColors.alphaByte(0.5))
        assertEquals(0x80FFFF00.toInt(), OverlayColors.withOpacity(0xFFFFFF00.toInt(), 0.5))
        assertEquals(0xFF, OverlayColors.alphaByte(7.0)); assertEquals(0, OverlayColors.alphaByte(-1.0))
    }

    // ---- saved configurations ----
    @Test fun configJsonRoundTripAndTolerance() {
        val c = OverlayPresets.DETAILED.copy(name = "Mine", textSizeFraction = 0.045, placement = OverlayPlacement.TOP_RIGHT, northReference = NorthReference.MAGNETIC,
            textColorArgb = 0xFF00FF00.toInt(), coordinateMode = CoordMode.UTM, unitSystem = UnitSystem.IMPERIAL, gradeMode = GradeMode.PERCENT)
        assertEquals(c, OverlayConfigJson.decode(OverlayConfigJson.encode(c)))
        val partial = OverlayConfigJson.decode("""{"name":"p","show_bearing":true,"future":1}""")
        assertTrue(partial.showBearing); assertFalse(partial.showNotes); assertEquals("p", partial.name)
        assertEquals(listOf(c), OverlayConfigJson.decodeList(OverlayConfigJson.encodeList(listOf(c))))
    }
    @Test fun presetsHaveDistinctStableNames() {
        assertEquals(listOf("Original", "Minimal", "Survey", "Detailed", "Full AR"), OverlayPresets.ALL.map { it.name })
    }
}

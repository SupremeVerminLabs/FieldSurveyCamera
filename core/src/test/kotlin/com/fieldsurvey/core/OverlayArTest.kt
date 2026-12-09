package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class OverlayArTest {
    // Stored 4000x3000 with EXIF 6 = upright portrait 3000x4000; give the record a portrait field of view.
    private fun rec(elev: Double = 0.0, roll: Double = 0.0, fov: Boolean = true): CaptureRecord {
        val r = TestRecords.make(elev = elev, roll = roll)
        return if (!fov) r else r.copy(camera = r.camera.copy(horizontalFovDeg = 50.0, verticalFovDeg = 63.0))
    }
    private fun plan(r: CaptureRecord, c: OverlayConfig, extras: OverlayExtras = OverlayExtras(sky = emptyList())) =
        OverlayLayout.compute(r, c, 4000, 3000, 6, extras)
    private val full = OverlayPresets.FULL_AR

    @Test fun existingStylesDrawNoArGraphics() {
        for (p in listOf(OverlayPresets.MINIMAL, OverlayPresets.SURVEY, OverlayPresets.DETAILED)) assertNull(plan(rec(), p).graphics)
    }

    @Test fun originalIsStillEmptyAndFullArIsNot() {
        assertTrue(OverlayPresets.ORIGINAL.isOriginal)
        assertFalse(OverlayConfig(showHeadingTape = true).isOriginal)
        assertTrue(HudElements.of(full).containsAll(HudElement.values().toList()))
    }

    @Test fun levelHorizonCrossesTheCentre() {
        val g = plan(rec(), full).graphics!!
        val mid = g.horizon.minByOrNull { abs(it.x - 1500.0) }!!
        assertEquals(2000.0, mid.y, 5.0)
        assertTrue(g.ladder.any { it.label == "+10" })
    }

    @Test fun aMarkerStraightAheadIsPinnedAtTheCentre() {
        val r = rec()
        val b = r.orientation.trueBearingCorrectedDeg!!
        val (lat, lon) = Geo.offset(r.location.latitude!!, r.location.longitude!!, b, 1000.0)
        val m = Marker("m", "Shaft", lat, lon, r.location.altitudeMslM ?: r.location.altitudeM, null, "manual")
        val pin = plan(r, full, OverlayExtras(markers = listOf(m), sky = emptyList())).graphics!!.pins.single()
        assertEquals(1500.0, pin.x, 3.0)
        assertTrue(pin.label.startsWith("Shaft"))
        assertTrue(pin.label.contains("1.00 km"))   // Full AR keeps the default metric units; the app applies the user's units
    }

    @Test fun markersBehindOrOutOfRangeAreNotPinned() {
        val r = rec()
        val b = r.orientation.trueBearingCorrectedDeg!!
        val (la1, lo1) = Geo.offset(r.location.latitude!!, r.location.longitude!!, b + 180, 500.0)
        val (la2, lo2) = Geo.offset(r.location.latitude!!, r.location.longitude!!, b, 9000.0)
        val behind = Marker("a", "Behind", la1, lo1, null, null, "manual")
        val far = Marker("b", "Far", la2, lo2, null, null, "kml:x")
        val limits = RangeLimits(rules = listOf(RangeRule(RangeScope.GROUP, "kml:x", true, 1000.0)))
        val g = plan(r, full, OverlayExtras(markers = listOf(behind, far), rangeLimits = limits, sky = emptyList())).graphics!!
        assertTrue(g.pins.isEmpty())
    }

    @Test fun skyBodiesAreLabelledCalculated() {
        val r = rec()
        val sun = SkyBody("Sun", r.orientation.trueBearingCorrectedDeg!!, 5.0, SkyBody.Kind.SUN)
        val pin = plan(r, full, OverlayExtras(sky = listOf(sun))).graphics!!.pins.single()
        assertEquals(PinKind.SKY, pin.kind)
        assertTrue(pin.label.contains("(calc)"))
        assertTrue(pin.y < 2000.0)   // above the level centre line
    }

    @Test fun tapeHasATickAtTheCentreBearingsNearestFive() {
        val r = rec()
        val g = plan(r, full).graphics!!
        val tape = g.tape!!
        val b = r.orientation.trueBearingCorrectedDeg!!
        val near = Math.round(b / 5.0) * 5.0
        val expectX = 1500.0 + Math.tan(Math.toRadians(near - b)) / Math.tan(Math.toRadians(25.0)) * 1500.0
        assertTrue(tape.ticks.any { abs(it.x - expectX) < 1.0 })
        assertTrue(tape.centerLabel.contains("T"))
        assertTrue(tape.ticks.any { it.label != null })
    }

    @Test fun withoutAFieldOfViewTheArPartsAreSkippedAndSaidSo() {
        val p = plan(rec(fov = false), full)
        val g = p.graphics!!   // Full AR includes the grid, which needs no pose
        assertTrue(g.grid); assertNull(g.tape); assertTrue(g.pins.isEmpty()); assertTrue(g.horizon.isEmpty())
        assertNull(plan(rec(fov = false), full.copy(showGrid = false)).graphics)
        assertTrue(p.lines.any { it.startsWith("AR overlay unavailable") })
    }

    @Test fun distancesSwitchUnitsWhereTheRoundedValueWould() {
        assertEquals("1.00 km", OverlayAr.distance(999.7, UnitSystem.METRIC))
        assertEquals("999 m", OverlayAr.distance(999.4, UnitSystem.METRIC))
        assertEquals("0.25 mi", OverlayAr.distance(402.4, UnitSystem.IMPERIAL))
        assertEquals("1319 ft", OverlayAr.distance(402.0, UnitSystem.IMPERIAL))
    }

    @Test fun nearVerticalSkipsHorizonButKeepsTheRest() {
        val g = plan(rec(elev = 85.0), full).graphics
        assertNotNull(g)
        assertTrue(g!!.horizon.isEmpty()); assertTrue(g.ladder.isEmpty())
    }

    @Test fun aPhotoElementSetReplacesTheStyleSwitches() {
        val r = rec().let { it.copy(user = it.user.copy(hudElements = setOf(HudElement.HEADING_TAPE))) }
        val p = plan(r, OverlayPresets.DETAILED)
        assertTrue(p.lines.isEmpty())
        assertNull(p.crosshair)
        assertNotNull(p.graphics!!.tape)
        assertTrue(p.graphics!!.horizon.isEmpty())
    }

    @Test fun applyAndOfAreInverse() {
        for (p in OverlayPresets.ALL) assertEquals(HudElements.of(p), HudElements.of(HudElements.apply(OverlayPresets.DETAILED, HudElements.of(p))))
    }

    @Test fun newSwitchesAndPhotoElementsSurviveJson() {
        val c = full.copy(name = "Mine", showSkyPins = false)
        assertEquals(c, OverlayConfigJson.decode(OverlayConfigJson.encode(c)))
        val r = rec().let { it.copy(user = it.user.copy(hudElements = setOf(HudElement.GRID, HudElement.TITLE))) }
        assertEquals(r, CaptureJson.decode(CaptureJson.encode(r)))
        assertFalse(CaptureJson.encode(rec()).contains("hud_elements"))
        assertEquals(emptySet<HudElement>(), CaptureJson.decode(CaptureJson.encode(rec().let { it.copy(user = it.user.copy(hudElements = emptySet())) })).user.hudElements)
    }
}

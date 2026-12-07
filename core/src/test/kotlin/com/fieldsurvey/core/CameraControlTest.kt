package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraControlTest {
    // Galaxy S22+-like specs (approximate; only the ratios matter for these tests)
    private val ultra = LensSpec("2", focalLengthMm = 2.2, sensorWidthMm = 4.0, sensorHeightMm = 3.0, maxZoomRatio = 4.0)      // ~13 mm equiv
    private val main = LensSpec("0", focalLengthMm = 5.4, sensorWidthMm = 8.16, sensorHeightMm = 6.12, maxZoomRatio = 10.0)    // ~23 mm equiv
    private val tele = LensSpec("3", focalLengthMm = 6.3, sensorWidthMm = 3.84, sensorHeightMm = 2.88, maxZoomRatio = 10.0)    // ~57 mm equiv

    // ---- lens maths -------------------------------------------------------------------------------------------------
    @Test fun equivalentFocalLengthUsesTheDiagonal() {
        // full-frame sensor maps to itself
        assertEquals(50.0, LensMath.equivalentFocalMm(50.0, 36.0, 24.0), 1e-9)
        assertEquals(22.9, main.equivalentFocalMm, 0.1)
    }

    @Test fun horizontalFieldOfView() {
        assertEquals(90.0, LensMath.fovDeg(18.0, 36.0), 1e-9)
    }

    // ---- switched-lens zoom planning ----------------------------------------------------------------------------------
    private val planner = ZoomPlanner(listOf(tele, ultra, main), main)

    @Test fun stopsAreRelativeToTheMainLens() {
        val stops = planner.stops.map { it.second }
        assertEquals(3, stops.size)
        assertEquals(ultra.equivalentFocalMm / main.equivalentFocalMm, stops[0], 1e-9)
        assertEquals(1.0, stops[1], 1e-9)
        assertEquals(tele.equivalentFocalMm / main.equivalentFocalMm, stops[2], 1e-9)
        assertEquals(stops[0], planner.minZoom, 1e-9)
        assertEquals(stops[2] * 10.0, planner.maxZoom, 1e-9)
    }

    @Test fun picksTheLongestLensThatDoesNotNeedDigitalZoomBelowOne() {
        val tb = planner.baseOf(tele)
        assertEquals("2", planner.plan(0.7, null).lens.cameraId)
        assertEquals("0", planner.plan(1.0, null).lens.cameraId)
        assertEquals("0", planner.plan(tb - 0.01, null).lens.cameraId)
        val t = planner.plan(tb * 2, null)
        assertEquals("3", t.lens.cameraId); assertEquals(2.0, t.digitalRatio, 1e-9); assertEquals(tb * 2, t.effectiveZoom, 1e-9)
        val m = planner.plan(1.8, null)
        assertEquals(1.8, m.digitalRatio, 1e-9)
    }

    @Test fun hysteresisKeepsTheLongerLensJustBelowItsBaseInsteadOfFlapping() {
        val tb = planner.baseOf(tele)
        val stay = planner.plan(tb * 0.97, current = tele)
        assertEquals("3", stay.lens.cameraId)
        assertEquals(1.0, stay.digitalRatio, 1e-9)          // clamped at the tele lens's own 1x
        assertEquals(tb, stay.effectiveZoom, 1e-9)
        assertEquals("0", planner.plan(tb * 0.85, current = tele).lens.cameraId)   // clearly zoomed out: switch down
    }

    @Test fun zoomIsClampedToTheRange() {
        assertEquals(planner.minZoom, planner.plan(0.1, null).effectiveZoom, 1e-9)
        assertEquals(planner.maxZoom, planner.plan(1000.0, null).effectiveZoom, 1e-9)
    }

    @Test fun singleLensPlannerIsPlainDigitalZoom() {
        val p = ZoomPlanner(listOf(main), main)
        val t = p.plan(4.0, null)
        assertEquals("0", t.lens.cameraId); assertEquals(4.0, t.digitalRatio, 1e-9)
    }

    @Test fun logicalCameraChipsIncludeUltraWideAndTele() {
        val chips = ZoomChips.forLogical(minZoom = 0.6, maxZoom = 30.0, mainEquivMm = 23.0, physicalEquivMm = listOf(13.0, 23.0, 70.0))
        assertEquals(listOf(0.6, 1.0, 70.0 / 23.0), chips)
        // no physical info: still offers min, 1x
        assertEquals(listOf(0.6, 1.0), ZoomChips.forLogical(0.6, 10.0, null, emptyList()))
        assertEquals(listOf(1.0), ZoomChips.forLogical(1.0, 8.0, null, emptyList()))
    }

    // ---- resolution catalogue -----------------------------------------------------------------------------------------
    private fun sz(w: Int, h: Int) = PixelSize(w, h)

    @Test fun nativeSizesFirstThenScaledThenCropped() {
        val list = ResolutionCatalog.build(
            activeArray = sz(4080, 3060), maxResolutionArray = sz(8160, 6120),
            normal = listOf(sz(1920, 1080), sz(4080, 3060), sz(3264, 2448), sz(4080, 2296), sz(640, 480)),
            highResolution = listOf(sz(8160, 6120)),
        )
        assertEquals(sz(4080, 3060), list[0].size); assertEquals(SizeKind.NATIVE, list[0].kind)
        assertEquals(sz(8160, 6120), list[1].size); assertEquals(SizeKind.NATIVE_MAX, list[1].kind); assertTrue(list[1].highResolution)
        assertEquals(sz(3264, 2448), list[2].size); assertEquals(SizeKind.SCALED, list[2].kind)
        assertEquals(sz(640, 480), list[3].size)
        assertEquals(SizeKind.CROPPED, list[4].kind)                  // 16:9 crops of a 4:3 sensor
        assertEquals(sz(4080, 2296), list[4].size)
        assertEquals(sz(1920, 1080), list[5].size)
        assertEquals("12.5 MP 4080×3060 native", list[0].label)
        assertTrue(list[4].label, list[4].label.contains("crop"))
    }

    @Test fun defaultIsTheFastNativeModeAndUnknownChoiceFallsBack() {
        val list = ResolutionCatalog.build(sz(4080, 3060), sz(8160, 6120), listOf(sz(4080, 3060), sz(1920, 1080)), listOf(sz(8160, 6120)))
        assertEquals(sz(4080, 3060), ResolutionCatalog.choose(list, null)!!.size)
        assertEquals(sz(8160, 6120), ResolutionCatalog.choose(list, "8160x6120")!!.size)
        assertEquals(sz(4080, 3060), ResolutionCatalog.choose(list, "1234x567")!!.size)
        assertNull(ResolutionCatalog.choose(emptyList(), null))
        assertEquals(PixelSize(8160, 6120), PixelSize.parse("8160x6120")); assertNull(PixelSize.parse("junk"))
    }

    @Test fun duplicateSizesAreListedOnce() {
        val list = ResolutionCatalog.build(sz(4000, 3000), null, listOf(sz(4000, 3000), sz(4000, 3000)), listOf(sz(4000, 3000)))
        assertEquals(1, list.size)
    }

    // ---- camera settings in the record -----------------------------------------------------------------------------
    @Test fun cameraSettingsRoundTripAndOldRecordsReadAsNull() {
        val r = TestRecords.make()
        val withSettings = r.copy(camera = r.camera.copy(lensLabel = "tele", equivalentFocalMm = 70.0, exposureMode = "manual",
            focusMode = "manual", focusDistanceDiopters = 0.0, whiteBalance = "daylight", flashMode = "off", captureMode = "minimize_latency"))
        assertEquals(withSettings, CaptureJson.decode(CaptureJson.encode(withSettings)))
        val back = CaptureJson.decode(CaptureJson.encode(r))
        assertNull(back.camera.lensLabel); assertNull(back.camera.focusDistanceDiopters)
    }
}

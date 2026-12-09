package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.atan

class FovCalcTest {
    private fun deg(halfTan: Double) = Math.toDegrees(2 * atan(halfTan))
    // 6.4 x 4.8 mm sensor, 4000 x 3000 px, f = 4.8 mm => full-frame 67.38° x 53.13°
    private fun inp(
        crop: List<Int>? = listOf(0, 0, 4000, 3000), zoom: Double? = 1.0, requested: Double? = null, stored: Pair<Int, Int> = 4000 to 3000,
        exif: Int = 1, intrinsics: List<Double>? = null, matches: Boolean = true, focal: Double? = 4.8,
    ) = FovInputs(focal, 6.4, 4.8, listOf(4000, 3000), listOf(0, 0, 4000, 3000), listOf(0, 0, 4000, 3000), intrinsics,
        crop, zoom, requested, stored.first, stored.second, exif, matches)

    @Test fun fullFrameFromReportedCharacteristics() {
        val r = FovCalc.compute(inp())
        assertEquals(deg(6.4 / 9.6), r.horizontalDeg!!, 1e-6)
        assertEquals(deg(4.8 / 9.6), r.verticalDeg!!, 1e-6)
        assertEquals(deg(Math.hypot(6.4 / 9.6, 4.8 / 9.6)), r.diagonalDeg!!, 1e-6)
        assertEquals(FovMethod.CALCULATED, r.method)
        assertEquals(r.horizontalDeg!!, r.nativeHorizontalDeg!!, 1e-9)
    }

    @Test fun uprightPortraitSwapsTheAxes() {
        val r = FovCalc.compute(inp(exif = 6))
        assertEquals(deg(4.8 / 9.6), r.horizontalDeg!!, 1e-6)
        assertEquals(deg(6.4 / 9.6), r.verticalDeg!!, 1e-6)
    }

    @Test fun zoomNarrowsTheSensorWidthNotTheAngle() {
        val r = FovCalc.compute(inp(zoom = 2.0))
        assertEquals(deg(3.2 / 9.6), r.horizontalDeg!!, 1e-6)              // 36.87°, not 67.38 / 2 = 33.69°
        assertTrue(abs(r.horizontalDeg!! - deg(6.4 / 9.6) / 2) > 2.0)
        assertEquals(deg(6.4 / 9.6), r.nativeHorizontalDeg!!, 1e-6)
    }

    @Test fun zoomRatioAndALegacyCropRegionAreNotCountedTwice() {
        val viaRatio = FovCalc.compute(inp(crop = listOf(0, 0, 4000, 3000), zoom = 2.0))
        val viaCrop = FovCalc.compute(inp(crop = listOf(1000, 750, 2000, 1500), zoom = null))
        assertEquals(viaRatio.horizontalDeg!!, viaCrop.horizontalDeg!!, 1e-9)
    }

    @Test fun a16by9OutputCropsTheShortSideOnly() {
        val r = FovCalc.compute(inp(stored = 4000 to 2250))
        assertEquals(deg(6.4 / 9.6), r.horizontalDeg!!, 1e-6)
        assertEquals(deg(3.6 / 9.6), r.verticalDeg!!, 1e-6)
    }

    @Test fun intrinsicsArePreferredAndClassifiedCalibrated() {
        val r = FovCalc.compute(inp(intrinsics = listOf(2900.0, 2900.0, 2000.0, 1500.0, 0.0)))
        assertEquals(FovMethod.CALIBRATED, r.method)
        assertEquals(deg(4000.0 / 5800.0), r.horizontalDeg!!, 1e-6)
    }

    @Test fun withoutACropRegionTheResultIsOnlyEstimated() {
        val r = FovCalc.compute(inp(crop = null, zoom = null, requested = 2.0))
        assertEquals(FovMethod.ESTIMATED, r.method)
        assertEquals(deg(3.2 / 9.6), r.horizontalDeg!!, 1e-6)
    }

    @Test fun geometryOfAnotherLensIsOnlyEstimated() {
        assertEquals(FovMethod.ESTIMATED, FovCalc.compute(inp(matches = false)).method)
    }

    @Test fun missingFocalLengthIsUnknownNotGuessed() {
        val r = FovCalc.compute(inp(focal = null))
        assertEquals(FovMethod.UNKNOWN, r.method)
        assertNull(r.horizontalDeg); assertNull(r.nativeHorizontalDeg)
    }

    @Test fun opticsSurviveTheSidecarAndOldRecordsHaveNone() {
        val o = CameraOptics(
            manufacturer = "samsung", model = "SM-S906U",
            requested = OpticsRequested("physical_lens_locked", "4", 1.0),
            reported = OpticsReported("0", "4", 7.4, 1.0, listOf(0, 0, 4000, 3000), "physical_result", listOf(1.0, 2.0, 3.0, 4.0, 0.0), null, "ON", "OFF", "FAST"),
            sensor = OpticsSensor("4", "physical", 3.2, 2.4, listOf(4000, 3000), listOf(0, 0, 4000, 3000), null, null, listOf(0.01, 0.0, 0.0, 0.0, 0.0),
                listOf(0.0, 0.0, 0.0, 1.0), listOf(0.01, 0.0, 0.0), "PRIMARY_CAMERA", listOf(7.4)),
            calculated = OpticsCalculated("TELEPHOTO", 3.0, 1.0, 3.0, 69.0, true, true,
                FovResult(24.0, 18.0, 29.0, 24.0, 18.0, FovMethod.CALCULATED, "physical capture result crop")),
            notes = listOf("a note"),
        )
        val r = TestRecords.make().let { it.copy(camera = it.camera.copy(optics = o)) }
        assertEquals(r, CaptureJson.decode(CaptureJson.encode(r)))
        assertFalse(CaptureJson.encode(TestRecords.make()).contains("\"optics\""))
        assertNull(CaptureJson.decode(CaptureJson.encode(TestRecords.make())).camera.optics)
    }

    private fun abs(d: Double) = kotlin.math.abs(d)
}

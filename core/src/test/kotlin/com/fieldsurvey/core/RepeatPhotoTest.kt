package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class RepeatPhotoTest {
    private fun near(expected: Double, actual: Double?, tol: Double = 1e-6) {
        assertNotNull(actual); assertTrue("expected $expected got $actual", abs(expected - actual!!) <= tol)
    }

    private fun withFov(r: CaptureRecord, h: Double, v: Double, eq: Double? = 26.0) =
        r.copy(camera = r.camera.copy(horizontalFovDeg = h, verticalFovDeg = v, equivalentFocalMm = eq))

    // ---- sidecar link + comparison -------------------------------------------------------------------------------------
    @Test fun compareGivesSignedWrappedDeltasCurrentMinusReference() {
        val ref = TestRecords.make(base = "ref", heading = 358.0, elev = 10.0, roll = 2.0)
        val cur = TestRecords.make(base = "cur", heading = 3.0, elev = 12.5, roll = -1.0)
        val s = RepeatPhoto.compare(ref, cur)
        assertEquals("id-ref", s.referenceCaptureId)
        assertEquals("ref.jpg", s.referenceFilename)
        assertEquals("visual", s.alignmentMethod)
        near(5.0, s.bearingDeltaDeg, 1e-3)              // wraps through north: +5, not -355
        assertEquals("true", s.bearingReference)
        near(2.5, s.elevationDeltaDeg, 1e-3)
        near(-3.0, s.rollDeltaDeg, 1e-3)
        near(0.0, s.horizontalOffsetM, 1e-6)            // same GPS fix in both fixtures
    }

    @Test fun compareFallsBackToMagneticWhenEitherLacksTrueBearing() {
        val ref = TestRecords.make(base = "ref", heading = 100.0, declination = null)
        val cur = TestRecords.make(base = "cur", heading = 90.0)
        val s = RepeatPhoto.compare(ref, cur)
        assertEquals("magnetic", s.bearingReference)
        near(-10.0, s.bearingDeltaDeg, 1e-3)
    }

    @Test fun compareLeavesUnavailableValuesNullNeverGuessed() {
        val ref = TestRecords.make(base = "ref", heading = null, location = null)
        val cur = TestRecords.make(base = "cur")
        val s = RepeatPhoto.compare(ref, cur)
        assertNull(s.bearingDeltaDeg); assertNull(s.bearingReference)
        assertNull(s.elevationDeltaDeg); assertNull(s.rollDeltaDeg)
        assertNull(s.horizontalOffsetM); assertNull(s.offsetBearingDeg)
    }

    @Test fun compareMeasuresGpsOffsetFromReferenceToRepeat() {
        val north = LocationFix(38.9 + 10.0 / 111_000.0, -120.8, 800.0, 6.0, 9.0, "gps", 9_000 * 1_000_000L, 1_700_000_000_000L)
        val s = RepeatPhoto.compare(TestRecords.make(base = "ref"), TestRecords.make(base = "cur", location = north))
        near(10.0, s.horizontalOffsetM, 0.2)
        near(0.0, s.offsetBearingDeg, 0.5)
        near(6.0 * kotlin.math.sqrt(2.0), s.offsetUncertaintyM, 1e-9)     // both fixes ±6 m, combined
    }

    @Test fun noGpsOffsetWhenEitherFixIsLastKnown() {
        val north = LocationFix(38.9 + 10.0 / 111_000.0, -120.8, 800.0, 6.0, 9.0, "gps", 9_000 * 1_000_000L, 1_700_000_000_000L)
        val stale = TestRecords.make(base = "cur", location = north).let { it.copy(location = it.location.copy(isLastKnown = true, status = "last_known")) }
        val s = RepeatPhoto.compare(TestRecords.make(base = "ref"), stale)
        assertNull(s.horizontalOffsetM); assertNull(s.offsetBearingDeg); assertNull(s.offsetUncertaintyM)
        assertNotNull(s.bearingDeltaDeg)                                  // the angles do not depend on the position
        val staleRef = TestRecords.make(base = "ref").let { it.copy(location = it.location.copy(isLastKnown = true, status = "last_known")) }
        assertNull(RepeatPhoto.compare(staleRef, TestRecords.make(base = "cur", location = north)).horizontalOffsetM)
    }

    @Test fun repeatSectionSurvivesJsonRoundTripAndOlderRecordsReadAsNull() {
        val ref = TestRecords.make(base = "ref")
        val cur = TestRecords.make(base = "cur", heading = 95.0).let { it.copy(repeat = RepeatPhoto.compare(ref, it)) }
        val back = CaptureJson.decode(CaptureJson.encode(cur))
        assertEquals(cur.repeat, back.repeat)
        assertTrue(CaptureJson.encode(cur).contains("\"repeat_of\""))
        val plain = TestRecords.make(base = "plain")
        assertNull(CaptureJson.decode(CaptureJson.encode(plain)).repeat)
    }

    @Test fun textEditAndRecalibrationKeepTheLink() {
        val ref = TestRecords.make(base = "ref")
        val cur = TestRecords.make(base = "cur").let { it.copy(repeat = RepeatPhoto.compare(ref, it)) }
        assertEquals(cur.repeat, cur.withText("t", "n", "p").repeat)
        assertEquals(cur.repeat?.referenceCaptureId, cur.recalibrated(CalibrationOffsets(1.0, 0.0, 0.0)).repeat?.referenceCaptureId)
    }

    // ---- overlay geometry ----------------------------------------------------------------------------------------------
    @Test fun sameFieldOfViewFillsThePreviewExactly() {
        val ref = withFov(TestRecords.make(), 50.0, 66.0)
        val (w, h) = RepeatPhoto.overlaySize(ref, 50.0 to 66.0, 0.75)
        near(1.0, w); near(1.0, h)
    }

    @Test fun referenceAtHalfTheZoomCoversMoreThanThePreview() {
        // reference wider (shorter lens): drawn larger than the preview, by the ratio of tangents (pinhole), not of angles
        val ref = withFov(TestRecords.make(), 70.0, 55.0)
        val (w, h) = RepeatPhoto.overlaySize(ref, 40.0 to 30.0, 4.0 / 3)
        near(kotlin.math.tan(Math.toRadians(35.0)) / kotlin.math.tan(Math.toRadians(20.0)), w)
        near(kotlin.math.tan(Math.toRadians(27.5)) / kotlin.math.tan(Math.toRadians(15.0)), h)
        assertTrue(w > 1.0 && h > 1.0)
    }

    @Test fun sixteenByNineReferenceOverFourByThreePreviewIsShorterNotNarrower() {
        // same lens and zoom, landscape: 16:9 is a crop of the 4:3 sensor, same width, less height
        val eq = 26.0
        val (h43, v43) = ViewGeometry.fovForImage(eq, 4000, 3000, 4.0 / 3)
        val (h169, v169) = ViewGeometry.fovForImage(eq, 4000, 2250, 4.0 / 3)
        val ref = withFov(TestRecords.make(), h169, v169, eq)
        val (w, h) = RepeatPhoto.overlaySize(ref, h43 to v43, 4.0 / 3)
        near(1.0, w, 1e-9)
        near(0.75, h, 1e-9)                          // 16:9 uses 2.25 of the 4:3 sensor's 3 height units
    }

    @Test fun withoutFieldOfViewTheLongSidesAreMatched() {
        val ref = TestRecords.make()                 // 4000x3000 stored, EXIF 6 -> 3000x4000 upright portrait, no FOV
        assertNull(ref.camera.horizontalFovDeg)
        val same = RepeatPhoto.overlaySize(ref, null, 0.75)
        near(1.0, same.first); near(1.0, same.second)
        // portrait reference while the preview is held landscape 4:3: its long (vertical) side spans the preview's long side
        val (w, h) = RepeatPhoto.overlaySize(ref, null, 4.0 / 3)
        near(0.75, w, 1e-9)                          // (3/4 of the long side) / preview width
        near(4.0 / 3, h, 1e-9)                       // overflows top and bottom: it saw more of the vertical
    }

    @Test fun quarterTurnsRotateTheUprightReferenceIntoTheDisplay() {
        assertEquals(0, RepeatPhoto.quarterTurns(ScreenRotation.ROT_90, ScreenRotation.ROT_90))
        assertEquals(1, RepeatPhoto.quarterTurns(ScreenRotation.ROT_90, ScreenRotation.ROT_0))     // auto-rotate off, phone turned left
        assertEquals(3, RepeatPhoto.quarterTurns(ScreenRotation.ROT_270, ScreenRotation.ROT_0))
        assertEquals(2, RepeatPhoto.quarterTurns(ScreenRotation.ROT_180, ScreenRotation.ROT_0))
    }

    @Test fun targetZoomReproducesTheSavedEquivalentFocalLength() {
        val ref = withFov(TestRecords.make(), 50.0, 66.0, eq = 78.0)
        near(3.0, RepeatPhoto.targetZoom(ref, mainEquivalentMm = 26.0))
        assertNull(RepeatPhoto.targetZoom(TestRecords.make(), 26.0))      // no saved equivalent focal: leave zoom alone
        assertNull(RepeatPhoto.targetZoom(ref, null))
    }

    // ---- camera settings display -------------------------------------------------------------------------------------
    private val cam = CameraSection("0", "back", null, 5.4, 1.0, 90, 1.0 / 250, 100, 1.8, lensLabel = "main", equivalentFocalMm = 26.0,
        exposureMode = "manual", focusMode = "manual", focusDistanceDiopters = 0.0, whiteBalance = "daylight")

    @Test fun cameraSettingsLineShowsOnlyChosenItems() {
        assertEquals("main 26 mm 1.0×", CameraSettingsText.line(setOf(CameraDisplayItem.LENS_ZOOM), cam, zoom = 1.0))
        assertEquals("ISO 100 1/250 s (manual)", CameraSettingsText.line(setOf(CameraDisplayItem.EXPOSURE), cam, zoom = null))
        assertEquals("focus ∞ (manual)", CameraSettingsText.line(setOf(CameraDisplayItem.FOCUS), cam, zoom = null))
        assertEquals("WB daylight", CameraSettingsText.line(setOf(CameraDisplayItem.WHITE_BALANCE), cam, zoom = null))
        assertEquals("main 26 mm · ISO 100 1/250 s (manual) · focus ∞ (manual) · WB daylight", CameraSettingsText.line(CameraDisplayItem.values().toSet(), cam, zoom = null))
        assertEquals("", CameraSettingsText.line(emptySet(), cam, zoom = 1.0))
    }

    @Test fun cameraSettingsLineMarksUnknownValuesInsteadOfInventingThem() {
        val bare = CameraSection(null, null, null, null, null, null, null, null, null)
        assertEquals("lens — · ISO — — · focus — · WB —", CameraSettingsText.line(CameraDisplayItem.values().toSet(), bare, zoom = null))
        assertEquals("focus 2.00 m (manual)", CameraSettingsText.line(setOf(CameraDisplayItem.FOCUS), cam.copy(focusDistanceDiopters = 0.5), zoom = null))
        assertEquals("ISO 100 2.0 s (manual)", CameraSettingsText.line(setOf(CameraDisplayItem.EXPOSURE), cam.copy(exposureTimeS = 2.0), zoom = null))
    }

    @Test fun displayItemsParseAndIgnoreUnknownNames() {
        assertEquals(setOf(CameraDisplayItem.FOCUS, CameraDisplayItem.LENS_ZOOM), CameraDisplayItem.parse("FOCUS,bogus,LENS_ZOOM"))
        assertEquals(CameraDisplayItem.values().toSet(), CameraDisplayItem.parse(CameraDisplayItem.encode(CameraDisplayItem.values().toSet())))
    }
}

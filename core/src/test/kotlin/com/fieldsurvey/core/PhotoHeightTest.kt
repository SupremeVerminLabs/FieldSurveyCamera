package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.math.tan

/** Photographic height (docs/UNCERTAINTY_MODEL_DESIGN.md 5.1, 5.2, 6.2, 7, 8.2). Geometry is built with plain trigonometry, not with the code under test. */
class PhotoHeightTest {
    private val hFov = 40.0; private val vFov = 60.0
    private val camH = 1.6

    /** A portrait photo, camera aimed [elev] degrees up, with a field of view; upright size 3000 x 4000. */
    private fun photo(elev: Double = 7.5, offsets: CalibrationOffsets = CalibrationOffsets.NONE, fov: Pair<Double, Double>? = hFov to vFov) =
        TestRecords.make(heading = 40.0, elev = elev, calibration = offsets, fov = fov)

    /** Pixel v of a point [deltaDeg] above the optical axis, on the vertical centre line, roll 0, for a [vf]-degree vertical field of view. */
    private fun v(deltaDeg: Double, vf: Double = vFov) = tan(Math.toRadians(deltaDeg)) / tan(Math.toRadians(vf / 2))

    private val vBase get() = v(-5.0 - 7.5); private val vTop get() = v(20.0 - 7.5)
    private val dGround = camH / tan(Math.toRadians(5.0))
    private val nominalH = dGround * (tan(Math.toRadians(20.0)) + tan(Math.toRadians(5.0)))

    private fun ok(r: HeightResult): HeightEstimate = (r as? HeightResult.Ok)?.estimate ?: throw AssertionError("expected a height, got $r")
    private fun refused(r: HeightResult): String = (r as? HeightResult.Refused)?.reasons?.joinToString("; ") ?: throw AssertionError("expected a refusal, got $r")
    private fun height(rec: CaptureRecord = photo(), d: HeightDistance, vb: Double = vBase, vt: Double = vTop) = PhotoHeight.estimate(rec, 0.0, vb, 0.0, vt, d)

    // ---- the design's worked example (section 5.2) --------------------------------------------------------------------
    @Test fun groundPlaneHeightMatchesTheWorkedExample() {
        val e = ok(height(d = HeightDistance.GroundPlane(camH)))
        assertEquals(8.256, nominalH, 0.001)
        assertEquals(nominalH, e.heightM, 1e-3); assertEquals(dGround, e.horizontalDistanceM, 1e-3)
        assertEquals("GROUND_PLANE", e.distanceSource); assertEquals(camH, e.cameraHeightM!!, 0.0)
    }

    @Test fun anElevationOffsetBarelyMovesAHeightWithATypedDistanceButMovesAGroundPlaneHeightALot() {
        val off = CalibrationOffsets(0.0, 0.5, 0.0)
        val typed = ok(height(photo(offsets = off), HeightDistance.UserEntered(dGround, RangeKind.HORIZONTAL, 0.5)))
        assertEquals("+0.2% in the design table", 0.002, typed.heightM / nominalH - 1, 0.001)
        val ground = ok(height(photo(offsets = off), HeightDistance.GroundPlane(camH)))
        assertEquals("+11% in the design table", 0.11, ground.heightM / nominalH - 1, 0.005)
    }

    @Test fun cameraHeightErrorAndFovErrorMoveTheGroundPlaneHeightAsTheDesignTableSays() {
        assertEquals(8.77, ok(height(d = HeightDistance.GroundPlane(1.7))).heightM, 0.02)
        val wide = ok(height(photo(fov = hFov * 1.02 to vFov * 1.02), HeightDistance.GroundPlane(camH))).heightM
        assertTrue("a 2% wider assumed field changes the height by a few percent", abs(wide / nominalH - 1) in 0.01..0.04)
    }

    // ---- distance sources -----------------------------------------------------------------------------------------------
    @Test fun slantDistanceIsConvertedToHorizontalAlongTheBaseDirection() {
        val slant = dGround / Math.cos(Math.toRadians(5.0))
        val e = ok(height(d = HeightDistance.UserEntered(slant, RangeKind.SLANT, 0.5)))
        assertEquals(dGround, e.horizontalDistanceM, 1e-3); assertEquals(nominalH, e.heightM, 1e-3)
        assertEquals("SLANT", e.enteredKind); assertEquals(slant, e.enteredDistanceM!!, 0.0)
        assertEquals("the user's ± is on the slant range", 0.5 * Math.cos(Math.toRadians(5.0)), e.distanceSigmaM!!, 1e-3)
    }

    @Test fun aTypedDistanceWithoutAnUncertaintySaysSoAndLeavesItOutOfTheBudget() {
        val e = ok(height(d = HeightDistance.UserEntered(dGround, RangeKind.HORIZONTAL, null)))
        assertNull(e.distanceSigmaM)
        assertTrue(e.flags.any { it.contains("Distance uncertainty not given") })
        assertTrue(e.budget.none { it.name.startsWith("Distance") })
        val given = ok(height(d = HeightDistance.UserEntered(dGround, RangeKind.HORIZONTAL, 0.5)))
        assertTrue("stating a distance error can only add to the total", given.sigmaM > e.sigmaM)
    }

    // ---- budget and display ---------------------------------------------------------------------------------------------
    @Test fun totalIsTheRootSumOfSquaresOfTheBudgetTermsListedLargestFirst() {
        val e = ok(height(d = HeightDistance.GroundPlane(camH)))
        assertEquals(sqrt(e.budget.sumOf { it.sigmaM * it.sigmaM }), e.sigmaM, 1e-12)
        assertEquals(e.budget.map { it.sigmaM }.sortedDescending(), e.budget.map { it.sigmaM })
        assertEquals("elevation offset dominates a ground-plane height", "Elevation zero offset", e.budget.first().name)
        assertTrue(e.budget.any { it.name == "Camera height" })
    }

    @Test fun withATypedDistanceTheDistanceTermLeadsAndElevationOffsetIsSmall() {
        val e = ok(height(d = HeightDistance.UserEntered(dGround, RangeKind.HORIZONTAL, 1.0)))
        assertEquals("Distance (your stated ±)", e.budget.first().name)
        assertEquals(nominalH / dGround * 1.0, e.budget.first().sigmaM, 1e-3)    // dH/dD = H/D
        assertTrue(e.budget.first { it.name == "Elevation zero offset" }.sigmaM < 0.01 * e.heightM)
        assertTrue(e.budget.none { it.name == "Camera height" })
    }

    @Test fun everyTermNamesWhoSharesIt() {
        val e = ok(height(d = HeightDistance.GroundPlane(camH)))
        assertTrue(e.budget.all { it.sharedWith.isNotBlank() })
        assertTrue(e.budget.first { it.name.startsWith("Elevation") }.sharedWith.contains("phone"))
        assertTrue(e.budget.first { it.name == "Tap placement" }.sharedWith.contains("photo"))
    }

    @Test fun textShowsTheConfidenceLevelAndTheDefaultsBannerAndNeverCallsItAccurate() {
        val e = ok(height(d = HeightDistance.UserEntered(dGround, RangeKind.HORIZONTAL, 0.5)))
        val text = HeightText.summary(e)
        assertTrue(text, text.contains("1σ, about 68%") && text.contains("ESTIMATED"))
        assertEquals(HeightText.DEFAULTS_BANNER, HeightText.banner(e))
        assertNull(HeightText.banner(e.copy(defaultsUsed = false)))
        val all = (listOf(text) + HeightText.budgetLines(e) + e.assumptions + e.flags).joinToString(" ").lowercase()
        for (w in listOf("accurate", "verified", "confirmed")) assertFalse("never says '$w'", all.contains(w))
        assertTrue("assumptions are listed", e.assumptions.any { it.contains("top is directly above the base") })
    }

    @Test fun valuesAreRoundedToWhatTheUncertaintySupports() {
        assertEquals("8.26", UncertaintyFormat.value(8.2634, 0.87)); assertEquals("0.87", UncertaintyFormat.sigma(0.8712))
        assertEquals("38.4", UncertaintyFormat.value(38.43, 9.4)); assertEquals("9.4", UncertaintyFormat.sigma(9.42))
        assertEquals("8260", UncertaintyFormat.value(8263.0, 130.0)); assertEquals("130", UncertaintyFormat.sigma(131.0))
        assertEquals("12", UncertaintyFormat.value(12.4, 38.0))
    }

    // ---- refusals (section 6.2) -----------------------------------------------------------------------------------------
    @Test fun refusesWithoutFieldOfViewMeasuredElevationOrRoll() {
        assertTrue(refused(height(photo(fov = null), HeightDistance.GroundPlane(camH))).contains("field of view"))
        val stale = photo().let { it.copy(validity = it.validity.copy(elevation = "STALE")) }
        assertTrue(refused(height(stale, HeightDistance.GroundPlane(camH))).contains("elevation"))
        val noRoll = photo().let { it.copy(validity = it.validity.copy(roll = "UNAVAILABLE")) }
        assertTrue(refused(height(noRoll, HeightDistance.GroundPlane(camH))).contains("roll"))
        val noOrientation = TestRecords.make(heading = null, fov = hFov to vFov)
        assertTrue(refused(height(noOrientation, HeightDistance.GroundPlane(camH))).contains("elevation"))
    }

    @Test fun refusesTapsNearStraightUpOrDown() {
        val steep = photo(elev = 75.0, fov = 40.0 to 60.0)
        val why = refused(PhotoHeight.estimate(steep, 0.0, v(-10.0), 0.0, v(20.0), HeightDistance.UserEntered(20.0, RangeKind.HORIZONTAL, 0.5)))
        assertTrue(why, why.contains("straight up or down"))
    }

    @Test fun refusesWhenTheAngleBetweenTapsIsTooSmallToMeasure() {
        val why = refused(PhotoHeight.estimate(photo(), 0.0, 0.0, 0.0, 0.0005, HeightDistance.UserEntered(20.0, RangeKind.HORIZONTAL, 0.5)))
        assertTrue(why, why.contains("too small to measure"))
        ok(PhotoHeight.estimate(photo(), 0.0, 0.0, 0.0, 0.2, HeightDistance.UserEntered(20.0, RangeKind.HORIZONTAL, 0.5)))
    }

    @Test fun refusesATopThatIsNotAboveTheBaseAndTapsOutsideTheImage() {
        assertTrue(refused(height(d = HeightDistance.UserEntered(20.0, RangeKind.HORIZONTAL, 0.5), vb = vTop, vt = vBase)).contains("not above"))
        assertTrue(refused(PhotoHeight.estimate(photo(), 0.0, -1.2, 0.0, 0.3, HeightDistance.UserEntered(20.0, RangeKind.HORIZONTAL, 0.5))).contains("outside the image"))
        assertTrue(refused(PhotoHeight.estimate(photo(), Double.NaN, -0.3, 0.0, 0.3, HeightDistance.UserEntered(20.0, RangeKind.HORIZONTAL, 0.5))).contains("outside the image"))
    }

    @Test fun refusesBadTypedDistancesAndCameraHeights() {
        for (bad in listOf(0.0, -3.0, Double.NaN, TargetEstimator.MAX_RANGE_M + 1)) assertTrue("$bad", refused(height(d = HeightDistance.UserEntered(bad, RangeKind.HORIZONTAL, 0.5))).contains("distance", ignoreCase = true))
        assertTrue(refused(height(d = HeightDistance.UserEntered(20.0, RangeKind.HORIZONTAL, -1.0))).contains("uncertainty"))
        assertTrue(refused(height(d = HeightDistance.GroundPlane(0.0))).contains("Camera height"))
        assertTrue(refused(height(d = HeightDistance.GroundPlane(-1.0))).contains("Camera height"))
    }

    @Test fun refusesAGroundPlaneDistanceWhenTheBaseIsNearTheHorizon() {
        val why = refused(height(d = HeightDistance.GroundPlane(camH), vb = v(-0.5 - 7.5)))
        assertTrue(why, why.contains("enter a measured distance"))
    }

    @Test fun refusesAGroundPlaneDistanceThatIsTooUncertainEvenWithTheBaseWellBelowTheHorizon() {
        // base 2 degrees below the horizon: past the 1 degree minimum, but the distance is uncertain by more than a quarter
        val why = refused(height(d = HeightDistance.GroundPlane(camH), vb = v(-2.0 - 7.5)))
        assertTrue(why, why.contains("uncertain by about"))
        // the same photo with a typed distance is fine
        ok(height(d = HeightDistance.UserEntered(45.0, RangeKind.HORIZONTAL, 1.0), vb = v(-2.0 - 7.5)))
    }

    // ---- flags ----------------------------------------------------------------------------------------------------------
    @Test fun warnsAboutTapsNearTheEdgeButStillGivesAHeight() {
        val e = ok(PhotoHeight.estimate(photo(), 0.9, vBase, 0.9, vTop, HeightDistance.UserEntered(dGround, RangeKind.HORIZONTAL, 0.5)))
        assertTrue(e.flags.any { it.contains("image edge") })
        assertFalse(ok(height(d = HeightDistance.UserEntered(dGround, RangeKind.HORIZONTAL, 0.5))).flags.any { it.contains("image edge") })
    }

    @Test fun warnsWhenBaseAndTopAreNotVerticallyAligned() {
        val e = ok(PhotoHeight.estimate(photo(), -0.5, vBase, 0.5, vTop, HeightDistance.UserEntered(dGround, RangeKind.HORIZONTAL, 0.5)))
        assertTrue(e.flags.any { it.contains("not vertically aligned") })
    }

    @Test fun aLargeRelativeUncertaintyIsShownAsRoughNotHidden() {
        val e = ok(height(d = HeightDistance.UserEntered(dGround, RangeKind.HORIZONTAL, dGround * 0.8)))
        assertTrue(e.rough); assertTrue(e.flags.any { it.startsWith("Rough") }); assertTrue(HeightText.summary(e).contains("rough"))
        assertFalse(ok(height(d = HeightDistance.UserEntered(dGround, RangeKind.HORIZONTAL, 0.5))).rough)
    }

    @Test fun longRangeIsFlaggedBecauseCurvatureAndRefractionAreNotApplied() {
        val e = ok(PhotoHeight.estimate(photo(), 0.0, v(-1.0 - 7.5), 0.0, v(1.0 - 7.5), HeightDistance.UserEntered(1500.0, RangeKind.HORIZONTAL, 20.0)))
        assertTrue(e.flags.any { it.contains("curvature") })
    }

    // ---- preservation (section 8.2) -------------------------------------------------------------------------------------
    @Test fun theResultIsStoredWithEveryInputAndTheParametersAndRoundTripsThroughTheSidecar() {
        val rec = photo()
        val e = ok(PhotoHeight.estimate(rec, 0.0, vBase, 0.0, vTop, HeightDistance.GroundPlane(camH), computedUtcIso = "2026-12-09T20:00:00Z", label = " Tower "))
        assertEquals("hmodel-1", e.modelVersion); assertEquals("Tower", e.label)
        assertEquals(rec.orientation.elevationCorrectedDeg!!, e.cameraElevationDeg, 0.0)
        assertEquals(hFov, e.horizontalFovDeg, 0.0); assertEquals(vFov, e.verticalFovDeg, 0.0)
        assertEquals(HeightParameters().asMap(), e.parameters)
        val stored = rec.copy(heights = listOf(e))
        val text = CaptureJson.encode(stored)
        assertTrue(text.contains("height_estimates") && text.contains("1 sigma, about 68%"))
        val back = CaptureJson.decode(text)
        assertEquals(stored.heights, back.heights)
        assertEquals("the measurements are untouched", rec.orientation, back.orientation)
    }

    @Test fun recalibrationDropsHeightsLikeTappedPointsButSameOffsetsKeepThem() {
        val rec = photo()
        val e = ok(height(rec, HeightDistance.GroundPlane(camH)))
        val stored = rec.copy(heights = listOf(e))
        assertTrue(stored.recalibrated(CalibrationOffsets(0.0, 0.3, 0.0)).heights.isEmpty())
        assertEquals(listOf(e), stored.recalibrated(stored.calibration.offsets).heights)
    }

    @Test fun decodeToleratesDamagedAndFutureHeightEntries() {
        val rec = photo(); val e = ok(height(rec, HeightDistance.GroundPlane(camH)))
        val json = CaptureJson.encode(rec.copy(heights = listOf(e)))
        val damaged = json.replace("\"height_m\"", "\"height_x\"")                       // entry loses its height: skipped, record still reads
        assertTrue(CaptureJson.decode(damaged).heights.isEmpty())
        val future = json.replace("\"model_version\": \"hmodel-1\"", "\"model_version\": \"hmodel-9\", \"new_key\": 1")
        assertEquals("hmodel-9", CaptureJson.decode(future).heights.single().modelVersion)
    }

    @Test fun theCompassPlaysNoPartInAHeight() {
        // same photo with a wild heading offset or no declination: the height cannot change
        val a = ok(height(photo(offsets = CalibrationOffsets(0.0, 0.0, 0.0)), HeightDistance.GroundPlane(camH))).heightM
        val b = ok(height(photo(offsets = CalibrationOffsets(37.0, 0.0, 0.0)), HeightDistance.GroundPlane(camH))).heightM
        assertEquals(a, b, 1e-9)
        val noDeclination = TestRecords.make(heading = 40.0, elev = 7.5, declination = null, fov = hFov to vFov)
        assertEquals(a, ok(height(noDeclination, HeightDistance.GroundPlane(camH))).heightM, 1e-9)
    }
}

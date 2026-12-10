package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.atan
import kotlin.math.tan

/** H2: height of a top from two spots on a line (design 5.3). */
class TwoSpotHeightTest {
    /** A photo aimed straight at the top (tapped at the centre), elevation [elevDeg]. */
    private fun photo(id: String, elevDeg: Double, phone: String? = "samsung|sm-s906u|cal-a", lens: String? = "samsung|sm-s906u|0", bearing: Double? = 90.0) =
        TwoSpotPhoto(id, "$id.jpg", PhotoHeight.Input(elevDeg, 0.0, 66.0, 52.0, 4000), 0.0, 0.0, phone, lens, bearing)

    private fun deg(rise: Double, run: Double) = Math.toDegrees(atan(rise / run))
    private fun ok(r: TwoSpotResult) = (r as? TwoSpotResult.Ok)?.estimate ?: throw AssertionError("expected Ok, got $r")
    private fun refused(r: TwoSpotResult) = (r as? TwoSpotResult.Refused)?.reasons ?: throw AssertionError("expected Refused, got $r")

    // top 20 m above the eye, nearer spot 30 m away, farther spot 20 m further back
    private val near = photo("near", deg(20.0, 30.0)); private val far = photo("far", deg(20.0, 50.0))

    @Test fun recoversTheTopAndTheDistanceInEitherOrder() {
        for ((a, b) in listOf(near to far, far to near)) {
            val e = ok(TwoSpotHeight.estimate(a, b, 20.0, 0.1))
            assertEquals(20.0, e.aboveEyeM, 1e-6); assertEquals(30.0, e.distanceM, 1e-6)
            assertEquals("near", e.near.captureId); assertNull(e.aboveGroundM)
            assertTrue(e.aboveEyeSigmaM > 0 && e.distanceSigmaM > 0)
        }
    }

    @Test fun aHigherNearerSpotIsAllowedFor() {
        // nearer camera 2 m higher: the top is 20 m above it and 22 m above the farther camera
        val e = ok(TwoSpotHeight.estimate(photo("n", deg(20.0, 30.0)), photo("f", deg(22.0, 50.0)), 20.0, 0.1, riseM = 2.0, riseSigmaM = 0.2))
        assertEquals(20.0, e.aboveEyeM, 1e-6)
        assertTrue(e.budget.any { it.name.startsWith("Height difference") })
        // ignoring the rise gives a different (wrong) answer: the input matters
        assertTrue(kotlin.math.abs(ok(TwoSpotHeight.estimate(photo("n", deg(20.0, 30.0)), photo("f", deg(22.0, 50.0)), 20.0, 0.1)).aboveEyeM - 20.0) > 1.0)
    }

    @Test fun cameraHeightGivesHeightAboveGroundWithItsOwnTerm() {
        val e = ok(TwoSpotHeight.estimate(near, far, 20.0, 0.1, cameraHeightM = 1.6))
        assertEquals(21.6, e.aboveGroundM!!, 1e-6); assertEquals(21.6, e.headlineM, 1e-6)
        assertTrue(e.aboveGroundSigmaM!! > e.aboveEyeSigmaM)
        assertTrue(TwoSpotText.summary(e).contains("above the ground at the nearer spot"))
    }

    @Test fun sharedElevationOffsetMatchesAHandCalculation() {
        val e = ok(TwoSpotHeight.estimate(near, far, 20.0, null))
        val t = e.budget.single { it.name.startsWith("Elevation zero offset (same phone") }
        fun h(en: Double, ef: Double): Double { val tn = tan(Math.toRadians(en)); val tf = tan(Math.toRadians(ef)); return 20.0 * tf / (tn - tf) * tn }
        val byHand = h(near.input.elevationDeg + 0.5, far.input.elevationDeg + 0.5) - h(near.input.elevationDeg, far.input.elevationDeg)
        assertEquals(kotlin.math.abs(byHand), t.sigmaM, 1e-3)
        assertTrue(e.flags.any { it.contains("uncertainty not given") })
    }

    @Test fun differentPhonesKeepSeparateOffsetsAndSaySo() {
        val e = ok(TwoSpotHeight.estimate(near, photo("far", deg(20.0, 50.0), phone = "pixel|cal-b", lens = "pixel|0"), 20.0, 0.1))
        assertEquals(2, e.budget.count { it.name.startsWith("Elevation zero offset,") })
        assertEquals(2, e.budget.count { it.name.startsWith("Field-of-view scale,") })
        assertTrue(e.flags.any { it.contains("different phones") })
    }

    @Test fun nearlyEqualAnglesAreRefused() {
        // 500 m away, spots 2 m apart: the angles differ by a few hundredths of a degree
        val r = refused(TwoSpotHeight.estimate(photo("n", deg(20.0, 500.0)), photo("f", deg(20.0, 502.0)), 2.0, 0.1))
        assertTrue(r.single().contains("almost the same angle"))
    }

    @Test fun badInputsAreRefusedPlainly() {
        assertTrue(refused(TwoSpotHeight.estimate(near, near, 20.0, 0.1)).single().contains("two different"))
        assertTrue(refused(TwoSpotHeight.estimate(near, far, 0.0, 0.1)).single().contains("positive"))
        // a rise so large the lines cannot meet in front
        assertTrue(refused(TwoSpotHeight.estimate(near, far, 20.0, 0.1, riseM = 50.0)).single().contains("do not meet"))
    }

    @Test fun photosPointingDifferentWaysAreFlaggedNotRefused() {
        val e = ok(TwoSpotHeight.estimate(near, photo("far", deg(20.0, 50.0), bearing = 120.0), 20.0, 0.1))
        assertTrue(e.flags.any { it.contains("one line") })
    }

    @Test fun storedOnThePhotoDroppedOnRecalibrationAndStaleWhenTheOtherChanges() {
        val fov = 66.0 to 52.0
        val a = TestRecords.make("20261210_120000", elev = deg(20.0, 30.0), fov = fov)
        val b = TestRecords.make("20261210_120100", elev = deg(20.0, 50.0), fov = fov)
        val pa = TwoSpotHeight.photoOf(a, 0.0, 0.0).first!!; val pb = TwoSpotHeight.photoOf(b, 0.0, 0.0).first!!
        val e = ok(TwoSpotHeight.estimate(pa, pb, 20.0, 0.1, label = "headframe"))
        assertEquals(20.0, e.aboveEyeM, 0.05)
        val withIt = a.copy(twoSpotHeights = listOf(e))
        val back = CaptureJson.decode(CaptureJson.encode(withIt))
        assertEquals(1, back.twoSpotHeights.size); assertEquals(e.aboveEyeM, back.twoSpotHeights[0].aboveEyeM, 1e-9)
        assertEquals("headframe", back.twoSpotHeights[0].label); assertEquals(e.budget.size, back.twoSpotHeights[0].budget.size)
        assertTrue(!CaptureJson.encode(a).contains("two_spot_height_estimates"))
        assertTrue(withIt.recalibrated(CalibrationOffsets(0.0, 1.0, 0.0)).twoSpotHeights.isEmpty())
        assertNull(TwoSpotHeight.otherChanged(e, a.captureId, b))
        assertNotNull(TwoSpotHeight.otherChanged(e, a.captureId, b.recalibrated(CalibrationOffsets(0.0, 1.0, 0.0))))
        assertNotNull(TwoSpotHeight.otherChanged(e, a.captureId, null))
    }
}

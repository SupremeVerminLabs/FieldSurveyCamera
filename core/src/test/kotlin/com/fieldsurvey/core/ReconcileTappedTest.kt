package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Two-photo fix from a point TAPPED in each photo (not the photo centre). */
class ReconcileTappedTest {
    private val ms = 1_000_000L
    private val fov = 66.0 to 52.0
    private fun fix(lat: Double, lon: Double) = LocationFix(lat, lon, 800.0, 4.0, 6.0, "gps", 9_000 * ms, 1_700_000_000_000L)

    /** A photo from [at] with the camera pointing [headingMag] (magnetic), and where the target appears in it. */
    private fun shot(id: String, at: Pair<Double, Double>, headingMag: Double, target: Pair<Double, Double>): Reconcile.Tapped {
        val r = TestRecords.make(base = id, captureId = id, heading = headingMag, elev = 2.0, location = fix(at.first, at.second), fov = fov)
        val (_, b) = Geo.distanceBearing(at.first, at.second, target.first, target.second)
        val (u, v) = ViewGeometry.project(r.orientation.trueBearingCorrectedDeg!!, r.orientation.elevationCorrectedDeg!!, r.orientation.rollCorrectedDeg ?: 0.0,
            r.camera.horizontalFovDeg!!, r.camera.verticalFovDeg!!, b, 1.0)!!
        return Reconcile.Tapped(r, u, v)
    }

    @Test fun tappedPointsCrossAtTheTargetEvenWhenItIsOffCentre() {
        val t = Geo.offset(38.9, -120.8, 0.0, 200.0)
        val a = Geo.offset(38.9, -120.8, 0.0, 0.0); val b = Geo.offset(38.9, -120.8, 90.0, 200.0)
        // both cameras point well away from the target (it sits near the side of each frame)
        val ta = shot("a", a, -30.0, t); val tb = shot("b", b, 290.0, t)
        assertTrue("target must be off-centre", kotlin.math.abs(ta.u) > 0.3 && kotlin.math.abs(tb.u) > 0.3)
        val e = (Reconcile.reconcileTapped(listOf(ta, tb), computedUtcIso = "2026-12-11T00:00:00Z") as ReconcileResult.Ok).estimate
        val (miss, _) = Geo.distanceBearing(e.latitude, e.longitude, t.first, t.second)
        assertTrue("missed by $miss m", miss < 0.5)
        // the centre-bearing fix would land somewhere else entirely
        val centre = Reconcile.reconcile(listOf(ta.record, tb.record))
        if (centre is ReconcileResult.Ok) assertTrue(Geo.distanceBearing(centre.estimate.latitude, centre.estimate.longitude, t.first, t.second).first > 20.0)
        assertEquals(FeatureSize.POINT, e.featureSize)
    }

    @Test fun badTapsAreRefusedWithAReason() {
        val r = TestRecords.make(fov = fov)
        assertEquals("the tapped point lies outside the image", Reconcile.inputOfTapped(r, 1.5, 0.0).second)
        assertTrue(Reconcile.inputOfTapped(TestRecords.make(fov = null), 0.0, 0.0).second!!.contains("field of view"))
        assertEquals("no position", Reconcile.inputOfTapped(TestRecords.make(location = null, fov = fov), 0.0, 0.0).second)
    }

    @Test fun aTapAtTheCentreMatchesTheCentreBearing() {
        val r = TestRecords.make(fov = fov)
        assertEquals(Reconcile.inputOf(r).first!!.bearingTrueDeg, Reconcile.inputOfTapped(r, 0.0, 0.0).first!!.bearingTrueDeg, 1e-6)
    }
}

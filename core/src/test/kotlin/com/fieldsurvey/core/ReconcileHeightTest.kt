package com.fieldsurvey.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.hypot

/** Height of the reconciled target (design 4.4). */
class ReconcileHeightTest {
    private val lat0 = 38.9; private val lon0 = -120.8
    private val mN = GeoLocal.meridianRadius(lat0)
    private val mE = GeoLocal.primeVerticalRadius(lat0) * Math.cos(Math.toRadians(lat0))
    private fun lat(y: Double) = lat0 + Math.toDegrees(y / mN)
    private fun lon(x: Double) = lon0 + Math.toDegrees(x / mE)
    private val curv = (1 - TargetEstimator.REFRACTION_K) / (2 * TargetEstimator.EARTH_RADIUS_M)

    /** A photo at (x, y, z) aimed at the target (tx, ty, tz), with errors added to the bearing, elevation and altitude. */
    private fun obs(
        id: String, x: Double, y: Double, z: Double, tx: Double = 40.0, ty: Double = 500.0, tz: Double = 1000.0,
        bErr: Double = 0.0, eErr: Double = 0.0, zErr: Double = 0.0, device: String = "samsung|sm-s906u|cal-a", hasElev: Boolean = true,
    ): ReconcileObservation {
        val d = hypot(tx - x, ty - y)
        val elev = Math.toDegrees(atan((tz - z - curv * d * d) / d))
        return ReconcileObservation(id, "$id.jpg", lat(y), lon(x), 3.0,
            Angles.normalize360(Math.toDegrees(atan2(tx - x, ty - y)) + bErr), BearingSigma(1.5, 3.0), device, device,
            elevationDeg = if (hasElev) elev + eErr else null, stationMslM = z + zErr, altitudeSigmaM = 5.0)
    }

    private fun ok(r: ReconcileResult) = (r as ReconcileResult.Ok).estimate
    private fun term(h: ReconcileHeight, prefix: String) = h.budget.filter { it.name.startsWith(prefix) }

    @Test fun exactInputsGiveTheTargetHeight() {
        val e = ok(Reconcile.solve(listOf(obs("a", -150.0, 0.0, 900.0), obs("b", 150.0, 0.0, 880.0), obs("c", 300.0, 250.0, 950.0))))
        val h = e.height!!
        assertEquals(1000.0, h.heightMslM, 0.01)
        assertEquals(3, h.inputs.size)
        h.inputs.forEach { assertEquals(0.0, it.residualM, 0.01) }
        assertTrue(h.sigmaM > 0)
    }

    @Test fun noElevationMeansNoHeightAndSaysWhy() {
        val e = ok(Reconcile.solve(listOf(obs("a", -150.0, 0.0, 900.0, hasElev = false), obs("b", 150.0, 0.0, 900.0, hasElev = false))))
        assertNull(e.height); assertTrue(e.heightNote!!.contains("elevation"))
        assertEquals(e.heightNote, ReconcileText.heightSummary(e))
    }

    @Test fun oneUsablePhotoStillGivesAHeightButSaysThereIsNoCheck() {
        val e = ok(Reconcile.solve(listOf(obs("a", -150.0, 0.0, 900.0), obs("b", 150.0, 0.0, 900.0, hasElev = false))))
        assertEquals(1, e.height!!.inputs.size)
        assertTrue(e.height!!.flags.any { it.contains("no check") })
        assertTrue(e.height!!.flags.any { it.contains("left out") })
    }

    @Test fun budgetMatchesASharedCompassRotationWorkedOutByHand() {
        // A +3° shared offset (its sigma) rotates every bearing. Re-solving with rotated bearings moves the fix, the ranges and so the height;
        // that change must match the linear budget term for the shared compass offset.
        val base = listOf(obs("a", -150.0, 0.0, 700.0), obs("b", 150.0, 0.0, 700.0))
        val p = ReconcileParameters(localDisturbanceDeg = 0.0, declinationSigmaDeg = 0.0)
        val h0 = ok(Reconcile.solve(base, params = p)).height!!
        // central difference (+3° and -3°) so the second-order bend of the geometry cancels
        fun rot(deg: Double) = ok(Reconcile.solve(base.map { it.copy(bearingTrueDeg = Angles.normalize360(it.bearingTrueDeg + deg)) }, params = p)).height!!.heightMslM
        val central = kotlin.math.abs(rot(3.0) - rot(-3.0)) / 2
        val linear = term(h0, "Range from the fix: shared compass").single().sigmaM
        assertEquals(central, linear, 0.05 * linear)
        assertTrue(term(h0, "Range from the fix: shared compass").single().note!!.contains("will not reduce"))
        // the +-3° sides differ by about a third here, and the result says so
        assertTrue(h0.flags.toString(), h0.flags.any { it.contains("unevenly") })
    }

    @Test fun moreStationsShrinkTheRandomElevationButNotThePhoneOffset() {
        fun run(k: Int) = ok(Reconcile.solve((0 until k).map { obs("p$it", -150.0 + it * 300.0 / (k - 1), 0.0, 900.0) })).height!!
        val two = run(2); val ten = run(10)
        assertTrue(term(ten, "Elevation angle, random").single().sigmaM < 0.6 * term(two, "Elevation angle, random").single().sigmaM)
        val off2 = term(two, "Elevation zero offset").single().sigmaM; val off10 = term(ten, "Elevation zero offset").single().sigmaM
        assertEquals(off2, off10, 0.15 * off2)
    }

    @Test fun twoPhonesGetSeparateElevationOffsets() {
        val e = ok(Reconcile.solve(listOf(obs("a", -150.0, 0.0, 900.0, device = "p1"), obs("b", 150.0, 0.0, 900.0, device = "p2"))))
        assertEquals(2, term(e.height!!, "Elevation zero offset").size)
    }

    @Test fun aPhotoWithAWrongAltitudeIsNamed() {
        val e = ok(Reconcile.solve(listOf(obs("a", -150.0, 0.0, 900.0), obs("b", 150.0, 0.0, 900.0), obs("c", 0.0, -100.0, 900.0, zErr = 80.0))))
        assertTrue(e.height!!.flags.toString(), e.height!!.flags.any { it.startsWith("c.jpg") && it.contains("above") })
    }

    @Test fun heightSurvivesSavingAndStaysOutOfOldSavedEstimates() {
        val e = ok(Reconcile.solve(listOf(obs("a", -150.0, 0.0, 900.0), obs("b", 150.0, 0.0, 880.0)), computedUtcIso = "2026-12-10T18:00:00Z"))
        val saved = StoredReconcile("r1", "2026-12-10T18:00:00Z", e)
        val text = ReconcileJson.encode(saved).toString()
        val back = ReconcileJson.decode(Json.parseToJsonElement(text) as JsonObject)!!
        val h = back.estimate.height!!
        assertEquals(e.height!!.heightMslM, h.heightMslM, 1e-9); assertEquals(e.height!!.sigmaM, h.sigmaM, 1e-9)
        assertEquals(e.height!!.budget.size, h.budget.size); assertEquals(2, h.inputs.size)
        assertEquals(900.0, back.estimate.inputs.first { it.observation.id == "a" }.observation.stationMslM!!, 1e-9)
        // an estimate saved before heights existed has no height keys: decoding gives no height and no note
        val old = Json.parseToJsonElement(text.replace("\"height\"", "\"x_height\"")) as JsonObject
        assertNull(ReconcileJson.decode(old)!!.estimate.height)
    }

    @Test fun elevationAndAltitudeChangesOnlyMatterWhenTheEstimateHasAHeight() {
        val a = obs("a", -150.0, 0.0, 900.0); val changed = a.copy(elevationDeg = a.elevationDeg!! + 0.5)
        assertTrue(ReconcileStale.same(a, changed, withHeight = false))
        assertTrue(!ReconcileStale.same(a, changed, withHeight = true))
        assertTrue(!ReconcileStale.same(a, a.copy(stationMslM = 950.0), withHeight = true))
    }

    @Test fun summaryLeadsWithFeetWhenImperialAndKeepsMetres() {
        val e = ok(Reconcile.solve(listOf(obs("a", -150.0, 0.0, 900.0), obs("b", 150.0, 0.0, 880.0))))
        val m = ReconcileText.heightSummary(e)!!; val ft = ReconcileText.heightSummary(e, UnitSystem.IMPERIAL)!!
        assertTrue(m, m.startsWith("Height above sea level ≈ 1000") && m.contains("1σ"))
        assertTrue(ft, ft.contains(" ft ") && ft.contains("metric 1000"))
        assertNotNull(ReconcileText.heightBudgetLines(e).firstOrNull())
    }
}

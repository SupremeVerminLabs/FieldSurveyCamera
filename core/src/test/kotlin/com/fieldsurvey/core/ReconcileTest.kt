package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

class ReconcileTest {
    private val lat0 = 38.9; private val lon0 = -120.8
    private val mN = GeoLocal.meridianRadius(lat0)
    private val mE = GeoLocal.primeVerticalRadius(lat0) * Math.cos(Math.toRadians(lat0))
    private fun lat(y: Double) = lat0 + Math.toDegrees(y / mN)
    private fun lon(x: Double) = lon0 + Math.toDegrees(x / mE)
    private fun yOf(la: Double) = Math.toRadians(la - lat0) * mN
    private fun xOf(lo: Double) = Math.toRadians(lo - lon0) * mE

    /** A photo at local (x, y) metres looking at local target (tx, ty), with [errDeg] added to the bearing. */
    private fun obs(
        id: String, x: Double, y: Double, tx: Double, ty: Double, errDeg: Double = 0.0,
        sigma: BearingSigma = BearingSigma(1.5, 3.0), pos: Double? = 3.0, device: String? = "samsung|sm-s906u|cal-a",
        lastKnown: Boolean = false, band: MagneticBand = MagneticBand.WITHIN_EARTH_RANGE,
    ) = ReconcileObservation(id, "$id.jpg", lat(y), lon(x), pos,
        Angles.normalize360(Math.toDegrees(atan2(tx - x, ty - y)) + errDeg), sigma, device, device ?: "unknown phone", lastKnown, band)

    private val noExtras = ReconcileParameters(localDisturbanceDeg = 0.0, declinationSigmaDeg = 0.0)

    private fun ok(r: ReconcileResult): ReconcileEstimate { assertTrue("expected Ok, got $r", r is ReconcileResult.Ok); return (r as ReconcileResult.Ok).estimate }
    private fun refused(r: ReconcileResult): String { assertTrue("expected Refused, got $r", r is ReconcileResult.Refused); return (r as ReconcileResult.Refused).reason }
    private fun term(e: ReconcileEstimate, prefix: String) = e.budget.filter { it.name.startsWith(prefix) }
    private fun shift(t: BudgetTerm) = hypot(t.shiftEastM!!, t.shiftNorthM!!)

    // ---- the fix itself ------------------------------------------------------------------------------------------------
    @Test fun twoExactBearingsGiveTheTargetAndSayThereIsNoCheck() {
        val e = ok(Reconcile.solve(listOf(obs("a", -150.0, 0.0, 40.0, 500.0), obs("b", 150.0, 0.0, 40.0, 500.0))))
        assertEquals(40.0, xOf(e.longitude), 0.01); assertEquals(500.0, yOf(e.latitude), 0.01)
        assertTrue(ReconcileFlag.NO_CHECK in e.flags); assertNull(e.chi2); assertEquals(0, e.dof)
        assertTrue(ReconcileFlag.DEFAULTS_USED in e.flags); assertEquals("umodel-1", e.modelVersion)
    }

    @Test fun reproducesTheDesignWorkedExample() {
        // tools/uncertainty_examples.py: target (0,500), random 1.5°, shared 3°, GPS/aiming/local/declination switched off
        fun run(st: List<Pair<Double, Double>>) = ok(Reconcile.solve(st.mapIndexed { i, (x, y) -> obs("p$i", x, y, 0.0, 500.0, pos = 1e-4) }, params = noExtras))
        val side = run(listOf(-150.0 to 0.0, 150.0 to 0.0))
        assertEquals(33.6, term(side, "random").single().semiMajorM, 0.15)
        assertEquals(28.5, shift(term(side, "shared compass").single()), 0.15)
        val ten = run((0 until 10).map { -150.0 + it * 300.0 / 9 to 0.0 })
        assertEquals(23.0, term(ten, "random").single().semiMajorM, 0.15)
        assertEquals(27.1, shift(term(ten, "shared compass").single()), 0.15)
        val cross = run(listOf(-500.0 to 500.0, 0.0 to 0.0))
        assertEquals(13.1, term(cross, "random").single().semiMajorM, 0.15)
        assertEquals(37.0, shift(term(cross, "shared compass").single()), 0.15)
    }

    @Test fun morePhotosFromOnePhoneDoNotShrinkTheSharedOffset() {
        fun run(k: Int) = ok(Reconcile.solve((0 until k).map { obs("p$it", -150.0 + it * 300.0 / (k - 1), 0.0, 0.0, 500.0) }))
        val two = run(2); val ten = run(10)
        assertTrue(term(ten, "random").single().semiMajorM < 0.75 * term(two, "random").single().semiMajorM)
        assertTrue(term(ten, "shared compass").single().semiMajorM > 0.9 * term(two, "shared compass").single().semiMajorM)
        assertFalse(term(ten, "shared compass").single().reducibleByMorePhotos)
    }

    @Test fun photosFromOneSpotCountAsOneStation() {
        val base = listOf(obs("a", -150.0, 0.0, 0.0, 500.0), obs("b", 150.0, 0.0, 0.0, 500.0))
        val dup = base + obs("a2", -148.0, 1.0, 0.0, 500.0)
        val e1 = ok(Reconcile.solve(base)); val e2 = ok(Reconcile.solve(dup))
        assertEquals(2, e2.stations); assertTrue(ReconcileFlag.SAME_STATION in e2.flags)
        // the duplicate shares the station's GPS error, so the GPS term barely changes
        val g1 = term(e1, "GPS").single().semiMajorM; val g2 = term(e2, "GPS").single().semiMajorM
        assertEquals(g1, g2, 0.15 * g1)
    }

    @Test fun twoPhonesGetSeparateCompassOffsets() {
        val e = ok(Reconcile.solve(listOf(
            obs("a", -150.0, 0.0, 0.0, 500.0, device = "samsung|sm-s906u|cal-a"), obs("b", 150.0, 0.0, 0.0, 500.0, device = "samsung|sm-g781u|cal-b"),
            obs("c", 0.0, -100.0, 0.0, 500.0, device = "samsung|sm-g781u|cal-b"))))
        assertEquals(2, term(e, "shared compass").size)
        assertFalse(ReconcileFlag.UNKNOWN_PHONE in e.flags)
    }

    @Test fun unknownPhonesAreGroupedTogetherAndFlagged() {
        val e = ok(Reconcile.solve(listOf(obs("a", -150.0, 0.0, 0.0, 500.0, device = null), obs("b", 150.0, 0.0, 0.0, 500.0, device = null))))
        assertEquals(1, term(e, "shared compass").size); assertTrue(ReconcileFlag.UNKNOWN_PHONE in e.flags)
    }

    // ---- consistency ---------------------------------------------------------------------------------------------------
    @Test fun consistentPhotosPassTheCheck() {
        val e = ok(Reconcile.solve(listOf(obs("a", -150.0, 0.0, 0.0, 500.0, 0.5), obs("b", 150.0, 0.0, 0.0, 500.0, -0.4), obs("c", 400.0, 300.0, 0.0, 500.0, 0.3))))
        assertTrue(e.dof >= 1); assertNotNull(e.chi2); assertFalse(ReconcileFlag.DISAGREE in e.flags); assertEquals(1.0, e.inflation, 0.0)
    }

    @Test fun aBadPhotoIsFlaggedAndNamedButNotDropped() {
        val e = ok(Reconcile.solve(listOf(obs("a", -300.0, 0.0, 0.0, 500.0), obs("b", 300.0, 0.0, 0.0, 500.0),
            obs("c", 500.0, 400.0, 0.0, 500.0), obs("d", 0.0, -200.0, 0.0, 500.0), obs("e", 450.0, 800.0, 0.0, 500.0),
            obs("bad", -500.0, 400.0, 0.0, 500.0, 20.0))))
        assertTrue(ReconcileFlag.DISAGREE in e.flags); assertTrue(e.inflation > 1.0)
        assertEquals(6, e.inputs.count { it.included })
        val worst = e.inputs.maxByOrNull { kotlin.math.abs(it.normalizedResidual ?: 0.0) }!!
        assertEquals("bad", worst.observation.id)
    }

    @Test fun chiSquareQuantileMatchesTables() {
        assertEquals(6.635, Reconcile.chi2Quantile(1, 0.99), 0.1)
        assertEquals(9.210, Reconcile.chi2Quantile(2, 0.99), 0.1)
        assertEquals(23.21, Reconcile.chi2Quantile(10, 0.99), 0.15)
        assertEquals(1.959964, Reconcile.normalQuantile(0.975), 1e-4)
    }

    // ---- refusals and exclusions (6.1) -----------------------------------------------------------------------------------
    @Test fun refusesOneSpot() {
        val r = refused(Reconcile.solve(listOf(obs("a", 0.0, 0.0, 0.0, 500.0), obs("b", 4.0, 3.0, 50.0, 500.0))))
        assertTrue(r.contains("one spot"))
    }

    @Test fun refusesWeakGeometry() {
        assertTrue(refused(Reconcile.solve(listOf(obs("a", -20.0, 0.0, 0.0, 2000.0), obs("b", 20.0, 0.0, 0.0, 2000.0)))).contains("too weak"))
    }

    @Test fun refusesAFixBehindACamera() {
        // b looks away from where a's line crosses it
        val a = obs("a", 0.0, 0.0, 0.0, 500.0)
        val b = obs("b", 300.0, 0.0, 0.0, 500.0).copy(bearingTrueDeg = 60.0)   // a's line (north from the origin) is behind b
        assertTrue(refused(Reconcile.solve(listOf(a, b))).contains("behind the camera of"))
    }

    @Test fun refusesBeyondFiftyKilometres() {
        assertTrue(refused(Reconcile.solve(listOf(obs("a", -30000.0, 0.0, 0.0, 60000.0), obs("b", 30000.0, 0.0, 0.0, 60000.0)))).contains("km away"))
    }

    @Test fun lastKnownAndAbnormalAreLeftOutUnlessIncluded() {
        val ps = listOf(obs("a", -150.0, 0.0, 0.0, 500.0), obs("b", 150.0, 0.0, 0.0, 500.0, lastKnown = true),
            obs("c", 0.0, -200.0, 0.0, 500.0, band = MagneticBand.ABNORMAL))
        val r = Reconcile.solve(ps) as ReconcileResult.Refused
        assertTrue(r.reason.contains("at least 2"))
        assertTrue(r.inputs.first { it.observation.id == "b" }.exclusion!!.reason.contains("last-known"))
        assertFalse(r.inputs.first { it.observation.id == "c" }.exclusion!!.byUser)
        val e = ok(Reconcile.solve(ps, overrides = ReconcileOverrides(includeLastKnown = setOf("b"), includeAbnormal = setOf("c"))))
        assertTrue(ReconcileFlag.LAST_KNOWN_INCLUDED in e.flags); assertTrue(ReconcileFlag.ABNORMAL_INCLUDED in e.flags)
    }

    @Test fun userExclusionIsRecordedWithItsReason() {
        val ps = listOf(obs("a", -150.0, 0.0, 0.0, 500.0), obs("b", 150.0, 0.0, 0.0, 500.0), obs("c", 0.0, -200.0, 0.0, 500.0, 20.0))
        val e = ok(Reconcile.solve(ps, overrides = ReconcileOverrides(excluded = mapOf("c" to "aimed at the wrong tree"))))
        val c = e.inputs.first { it.observation.id == "c" }
        assertFalse(c.included); assertTrue(c.exclusion!!.byUser); assertEquals("aimed at the wrong tree", c.exclusion!!.reason)
        assertTrue(ReconcileFlag.NO_CHECK in e.flags)
    }

    @Test fun recordsBecomeObservationsOnlyWhenUsable() {
        val r = TestRecords.make(heading = 90.0, elev = 5.0, device = DeviceInfo("samsung", "SM-S906U", 34), epochId = "cal-x")
        val (o, why) = Reconcile.inputOf(r)
        assertNull(why); assertEquals("samsung|sm-s906u|cal-x", o!!.deviceGroup)
        assertEquals(r.orientation.trueBearingCorrectedDeg!!, o.bearingTrueDeg, 1e-9)
        assertEquals("no position", Reconcile.inputOf(TestRecords.make(location = null)).second)
        assertTrue(Reconcile.inputOf(TestRecords.make(heading = null)).second != null)
    }

    // ---- wording (7) -----------------------------------------------------------------------------------------------------
    @Test fun textStatesTheLevelBudgetAndCaveat() {
        val e = ok(Reconcile.solve(listOf(obs("a", -150.0, 0.0, 0.0, 500.0), obs("b", 150.0, 0.0, 0.0, 500.0))))
        val all = (listOf(ReconcileText.summary(e)) + ReconcileText.budgetLines(e) + ReconcileText.residualLines(e) + ReconcileText.flagLines(e)).joinToString("\n")
        assertTrue(all.contains("1σ, about 68%")); assertTrue(all.contains("95% ellipse"))
        assertTrue(all.contains("more photos will not reduce this")); assertTrue(all.contains(ReconcileText.AGREEMENT_CAVEAT))
        for (w in listOf("accurate", "confirmed", "verified")) assertFalse(w, all.lowercase().contains(w))
    }

    // ---- coverage: the stated uncertainty must be honest (section 10) ----------------------------------------------------
    private class Station(val x: Double, val y: Double, val photos: List<Pair<String, BearingSigma>>, val gps: Double)

    /** Fraction of simulated fixes inside the stated 1-sigma and 95% ellipses, with every error drawn from the stated model. */
    private fun coverage(stations: List<Station>, tx: Double, ty: Double, size: FeatureSize, trials: Int, seed: Long): Pair<Double, Double> {
        val rnd = java.util.Random(seed); val p = ReconcileParameters()
        var in1 = 0; var in95 = 0; var n = 0
        repeat(trials) {
            val devOffset = HashMap<String, Double>(); val decl = rnd.nextGaussian() * p.declinationSigmaDeg
            val list = ArrayList<ReconcileObservation>()
            for ((si, s) in stations.withIndex()) {
                val gx = rnd.nextGaussian() * s.gps; val gy = rnd.nextGaussian() * s.gps
                val r = hypot(tx - s.x, ty - s.y)
                val aim = Math.toDegrees(rnd.nextGaussian() * size.widthM / 2 / r)
                val local = rnd.nextGaussian() * p.localDisturbanceDeg
                for ((pi, ph) in s.photos.withIndex()) {
                    val (dev, sig) = ph
                    val off = devOffset.getOrPut(dev) { rnd.nextGaussian() * sig.sharedDeg }
                    val err = rnd.nextGaussian() * sig.randomDeg + off + aim + local + decl
                    list += obs("s${si}p$pi", s.x + gx, s.y + gy, tx, ty, 0.0, sig, s.gps, dev).let {
                        // bearing measured from the TRUE station; the record holds the GPS-shifted position
                        it.copy(bearingTrueDeg = Angles.normalize360(Math.toDegrees(atan2(tx - s.x, ty - s.y)) + err))
                    }
                }
            }
            val res = Reconcile.solve(list, size)
            if (res is ReconcileResult.Ok) {
                val e = res.estimate; n++
                val dx = xOf(e.longitude) - tx; val dy = yOf(e.latitude) - ty
                val det = e.covEE * e.covNN - e.covEN * e.covEN
                val d2 = (e.covNN * dx * dx - 2 * e.covEN * dx * dy + e.covEE * dy * dy) / det
                if (d2 <= 1.0) in1++
                if (d2 <= Ellipse.K95 * Ellipse.K95) in95++
            }
        }
        assertTrue("too many refusals: $n of $trials", n > trials * 0.95)
        return in1.toDouble() / n to in95.toDouble() / n
    }

    private val hi = BearingSigma.defaultFor(CompassAccuracy.HIGH)

    @Test fun coverageCrossingGeometryOnePhone() {
        // the case where "all independent" understates badly (section 3.3)
        val (c1, c95) = coverage(listOf(Station(-500.0, 500.0, listOf("s22" to hi), 5.0), Station(0.0, 0.0, listOf("s22" to hi), 5.0)),
            0.0, 500.0, FeatureSize.POINT, 1500, 11L)
        assertEquals(0.393, c1, 0.05); assertEquals(0.95, c95, 0.03)
    }

    @Test fun coverageSideBySideMixedPhonesAndADuplicateSpot() {
        val med = BearingSigma.defaultFor(CompassAccuracy.MEDIUM)
        val (c1, c95) = coverage(listOf(
            Station(-200.0, 0.0, listOf("s22" to hi, "s22" to hi), 6.0),
            Station(150.0, -50.0, listOf("s20" to med), 10.0),
            Station(300.0, 250.0, listOf("s22" to hi), 4.0),
            Station(-350.0, 300.0, listOf("s20" to med), 8.0)), 0.0, 600.0, FeatureSize.SMALL_STRUCTURE, 1500, 23L)
        assertEquals(0.393, c1, 0.05); assertEquals(0.95, c95, 0.03)
    }
}

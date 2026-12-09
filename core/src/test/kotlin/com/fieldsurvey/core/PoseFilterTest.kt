package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PoseFilterTest {
    private val dtNs = 10_000_000L      // 100 Hz sensor, as the app requests
    private fun wrapDiff(a: Double, b: Double): Double { var d = (a - b) % 360.0; if (d > 180) d -= 360; if (d < -180) d += 360; return d }

    @Test fun fastPassesTheSensorThroughUntouched() {
        val f = PoseFilter(HudTracking.FAST)
        f.update(0, 10.0, 5.0, 1.0)
        val p = f.update(dtNs, 11.3, 5.4, 0.7)!!
        assertEquals(11.3, p.bearingDeg!!, 0.0); assertEquals(5.4, p.elevationDeg!!, 0.0); assertEquals(0.7, p.rollDeg!!, 0.0)
    }

    @Test fun smoothHoldsASteadyValueExactly() {
        val f = PoseFilter(HudTracking.SMOOTH)
        var p: PoseFilter.Pose? = null
        for (i in 0 until 200) p = f.update(i * dtNs, 123.4, 12.0, -3.0)
        assertEquals(123.4, p!!.bearingDeg!!, 1e-9); assertEquals(12.0, p.elevationDeg!!, 1e-9); assertEquals(-3.0, p.rollDeg!!, 1e-9)
    }

    @Test fun smoothRemovesSensorJitterAtRest() {
        val f = PoseFilter(HudTracking.SMOOTH)
        var worst = 0.0
        for (i in 0 until 400) {
            val noise = if (i % 2 == 0) 0.2 else -0.2            // 0.4 degree peak-to-peak flicker at 100 Hz
            val p = f.update(i * dtNs, 90.0 + noise, 10.0 + noise, noise)!!
            if (i > 100) worst = maxOf(worst, abs(p.bearingDeg!! - 90.0), abs(p.elevationDeg!! - 10.0))
        }
        assertTrue("residual jitter $worst deg", worst < 0.05)
    }

    @Test fun smoothStillFollowsAFastSwingClosely() {
        // 200 degrees per second is a brisk pan; the filter must not trail the true value by more than a couple of degrees
        val f = PoseFilter(HudTracking.SMOOTH)
        var lag = 0.0
        for (i in 0 until 150) {
            val truth = 100.0 + 200.0 * (i * 0.01)
            val p = f.update(i * dtNs, truth, 0.0, 0.0)!!
            if (i > 100) lag = maxOf(lag, abs(wrapDiff(truth, p.bearingDeg!!)))
        }
        assertTrue("lags the swing by $lag deg", lag < 1.0)
    }

    @Test fun smoothHandlesTheNorthWrapWithoutSwingingThroughSouth() {
        val f = PoseFilter(HudTracking.SMOOTH)
        var worst = 0.0
        for (i in 0 until 100) {
            val truth = (355.0 + 0.2 * i + 360.0) % 360.0         // 355 -> 375 = 15 degrees, crossing 0
            val p = f.update(i * dtNs, truth, 0.0, 0.0)!!
            worst = maxOf(worst, abs(wrapDiff(truth, p.bearingDeg!!)))
            assertTrue("bearing ${p.bearingDeg} out of range", p.bearingDeg!! >= 0.0 && p.bearingDeg!! < 360.0)
        }
        assertTrue("error across north $worst", worst < 1.0)
    }

    @Test fun rollStaysWithinPlusMinus180() {
        val f = PoseFilter(HudTracking.SMOOTH)
        for (i in 0 until 50) {
            val p = f.update(i * dtNs, 0.0, 0.0, if (i < 25) 179.0 else -179.0)!!
            assertTrue(p.rollDeg!! >= -180.0 && p.rollDeg!! <= 180.0)
        }
    }

    @Test fun aLongGapRestartsInsteadOfDraggingTheOldValue() {
        val f = PoseFilter(HudTracking.SMOOTH)
        for (i in 0 until 20) f.update(i * dtNs, 10.0, 0.0, 0.0)
        val p = f.update(10_000_000_000L, 200.0, 0.0, 0.0)!!      // 10 s later (screen was off)
        assertEquals(200.0, p.bearingDeg!!, 1e-9)
    }

    @Test fun missingChannelsComeBackMissingAndDoNotPoisonTheRest() {
        val f = PoseFilter(HudTracking.SMOOTH)
        f.update(0, 10.0, 5.0, 1.0)
        val p = f.update(dtNs, null, 5.0, 1.0)!!
        assertNull(p.bearingDeg); assertNotNull(p.elevationDeg)
        val q = f.update(2 * dtNs, 12.0, 5.0, 1.0)!!
        assertEquals(12.0, q.bearingDeg!!, 1e-9)                   // restarted cleanly after the gap in that channel
    }

    @Test fun preciseTrackingGraphicsMoveLikeSmooth() {
        val a = PoseFilter(HudTracking.SMOOTH); val b = PoseFilter(HudTracking.PRECISE)
        for (i in 0 until 50) {
            val pa = a.update(i * dtNs, i * 1.0, 0.0, 0.0)!!; val pb = b.update(i * dtNs, i * 1.0, 0.0, 0.0)!!
            assertEquals(pa.bearingDeg!!, pb.bearingDeg!!, 1e-12)
        }
    }

    @Test fun resetForgetsHistory() {
        val f = PoseFilter(HudTracking.SMOOTH)
        for (i in 0 until 20) f.update(i * dtNs, 10.0, 0.0, 0.0)
        f.reset()
        assertEquals(300.0, f.update(21 * dtNs, 300.0, 0.0, 0.0)!!.bearingDeg!!, 1e-9)
    }

    @Test fun trackingNamesRoundTrip() {
        assertEquals(HudTracking.SMOOTH, HudTracking.parse(null)); assertEquals(HudTracking.SMOOTH, HudTracking.parse("nonsense"))
        for (m in HudTracking.values()) assertEquals(m, HudTracking.parse(m.name))
    }
}

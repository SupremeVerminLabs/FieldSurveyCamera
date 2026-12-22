package com.fieldsurvey.core

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class PointAverageTest {
    private fun fix(lat: Double, lon: Double, acc: Double, t: Long, alt: Double? = 600.0) =
        LocationFix(lat, lon, null, acc, null, "gps", t * 1_000_000_000L, 1_700_000_000_000L + t * 1000, alt)

    @Test fun averagesScatterAndStatesAnHonestUncertainty() {
        val rnd = Random(4)
        val a = PointAverager()
        // 3 minutes of 1 Hz fixes scattered about 4 m around a true point
        for (t in 0 until 180) a.add(fix(38.9 + rnd.nextDouble(-4.0, 4.0) / 111_320, -120.8 + rnd.nextDouble(-4.0, 4.0) / 86_700, 5.0, t.toLong()))
        val r = a.result()!!
        assertEquals(38.9, r.latitude, 1.0 / 111_320)            // within a metre
        assertEquals(-120.8, r.longitude, 1.0 / 86_700)
        assertEquals(180, r.used)
        assertTrue(r.spreadM in 2.0..4.0)
        // 179 s is about 6 independent samples, so roughly single-fix accuracy / sqrt(6), not / sqrt(180)
        assertTrue(r.estimateM > 1.5 && r.estimateM < 3.0)
        assertEquals(600.0, r.altitudeMslM!!, 1e-9)
    }

    @Test fun aJumpIsDroppedAndPoorOrRepeatedFixesAreNotUsed() {
        val a = PointAverager()
        for (t in 0 until 20) a.add(fix(38.9, -120.8, 4.0, t.toLong()))
        assertTrue(a.add(fix(38.9 + 80.0 / 111_320, -120.8, 4.0, 20)))   // an 80 m multipath jump
        assertFalse(a.add(fix(38.9, -120.8, 4.0, 20)))                   // same time as the last
        assertFalse(a.add(fix(38.9, -120.8, 60.0, 21)))                  // too poor
        val r = a.result()!!
        assertEquals(20, r.used)
        assertEquals(2, r.rejected)
        assertEquals(38.9, r.latitude, 1e-9)
        assertEquals(PointAverager.FLOOR_M.coerceAtLeast(4.0 / Math.sqrt(1.0)), r.estimateM, 1e-9)   // 19 s: one independent sample
    }

    @Test fun needsTwoFixes() {
        val a = PointAverager(); a.add(fix(38.9, -120.8, 4.0, 0))
        assertNull(a.result())
    }
}

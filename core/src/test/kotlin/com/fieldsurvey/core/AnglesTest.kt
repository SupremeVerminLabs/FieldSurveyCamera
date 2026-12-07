package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AnglesTest {
    private val eps = 1e-9

    @Test fun normalize360_wrapsNegativeAndLarge() {
        assertEquals(350.0, Angles.normalize360(-10.0), eps)
        assertEquals(10.0, Angles.normalize360(370.0), eps)
        assertEquals(0.0, Angles.normalize360(360.0), eps)
        assertEquals(0.0, Angles.normalize360(-720.0), eps)
        assertEquals(359.5, Angles.normalize360(-0.5), eps)
    }

    @Test fun normalize360_neverReturns360ForTinyNegative() {
        val v = Angles.normalize360(-1e-15)
        assert(v >= 0.0 && v < 360.0) { "got $v" }
    }

    @Test fun normalize180_range() {
        assertEquals(-170.0, Angles.normalize180(190.0), eps)
        assertEquals(170.0, Angles.normalize180(-190.0), eps)
        assertEquals(180.0, Angles.normalize180(180.0), eps)
        assertEquals(0.0, Angles.normalize180(360.0), eps)
    }

    @Test fun signedDifference_shortestPathAcrossNorth() {
        assertEquals(20.0, Angles.signedDifference(350.0, 10.0), eps)
        assertEquals(-20.0, Angles.signedDifference(10.0, 350.0), eps)
        assertEquals(0.0, Angles.signedDifference(90.0, 90.0), eps)
    }

    @Test fun lerp_interpolatesAcrossWrap() {
        assertEquals(0.0, Angles.lerp(350.0, 10.0, 0.5), eps)
        assertEquals(355.0, Angles.lerp(350.0, 10.0, 0.25), eps)
        assertEquals(350.0, Angles.lerp(350.0, 10.0, 0.0), eps)
        assertEquals(10.0, Angles.lerp(350.0, 10.0, 1.0), eps)
    }

    @Test fun lowPass_convergesAcrossWrapWithoutSwingingThroughSouth() {
        var s = 359.0
        repeat(200) { s = Angles.lowPass(s, 1.0, 0.1) }
        assertEquals(1.0, Angles.signedDifference(s, 1.0).let { 1.0 + it }, 1e-3)
        // never jumped through 180 on the way
        var v = 359.0
        repeat(50) { v = Angles.lowPass(v, 1.0, 0.1); assert(v > 300.0 || v < 60.0) { "swung to $v" } }
    }

    @Test fun cardinal_eightAndSixteenPoint() {
        assertEquals("N", Angles.cardinal8(0.0))
        assertEquals("N", Angles.cardinal8(359.9))
        assertEquals("N", Angles.cardinal8(22.4))
        assertEquals("NE", Angles.cardinal8(22.6))
        assertEquals("E", Angles.cardinal8(90.0))
        assertEquals("S", Angles.cardinal8(180.0))
        assertEquals("W", Angles.cardinal8(270.0))
        assertEquals("NW", Angles.cardinal8(315.0))
        assertEquals("NNE", Angles.cardinal16(22.5))
        assertEquals("N", Angles.cardinal16(-5.0))
    }

    @Test fun cardinal_nullForNull() {
        assertNull(Angles.cardinal8OrNull(null))
        assertEquals("E", Angles.cardinal8OrNull(91.0))
    }

    @Test fun circularMean_ofStraddlingValues() {
        assertEquals(0.0, Angles.signedDifference(0.0, Angles.circularMean(listOf(350.0, 10.0))), 1e-9)
    }

    @Test fun degToGrade() {
        assertEquals(100.0, Angles.gradePercent(45.0), 1e-9)
        assertEquals(-100.0, Angles.gradePercent(-45.0), 1e-9)
        assertEquals(0.0, Angles.gradePercent(0.0), 1e-9)
        assertNull(Angles.gradePercentOrNull(null))
    }
}

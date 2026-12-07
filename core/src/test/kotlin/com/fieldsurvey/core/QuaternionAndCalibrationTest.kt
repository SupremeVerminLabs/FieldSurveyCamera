package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class QuaternionAndCalibrationTest {
    private val eps = 1e-9

    @Test fun identityRotationVectorGivesIdentityMatrix() {
        val q = Quaternion.fromRotationVector(0f, 0f, 0f, null)
        val m = q.toRotationMatrix()
        val id = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
        for (i in 0..8) assertEquals(id[i], m[i], eps)
    }

    @Test fun rotationVector_90degAboutZ_matchesAndroidMatrix() {
        // Android: rotation vector = axis*sin(theta/2); right-hand about world Z (Up): device top (0,1,0) -> (-1,0,0)
        val s = sin(PI / 4).toFloat()
        val q = Quaternion.fromRotationVector(0f, 0f, s, null)  // w derived
        val m = q.toRotationMatrix()
        // column 1 (device Y in world) == (-1, 0, 0)
        assertEquals(-1.0, m[1], 1e-6); assertEquals(0.0, m[4], 1e-6); assertEquals(0.0, m[7], 1e-6)
        // column 0 (device X in world) == (0, 1, 0)
        assertEquals(0.0, m[0], 1e-6); assertEquals(1.0, m[3], 1e-6)
    }

    @Test fun explicitWIsUsedWhenProvided() {
        val q = Quaternion.fromRotationVector(0f, 0f, sin(PI / 4).toFloat(), cos(PI / 4).toFloat())
        assertEquals(cos(PI / 4), q.w, 1e-6)
    }

    @Test fun normalizedAndSlerpEndpoints() {
        val a = Quaternion(1.0, 0.0, 0.0, 0.0)
        val b = Quaternion(cos(PI / 8), 0.0, 0.0, sin(PI / 8))  // 45 deg about Z
        val mid = Quaternion.slerp(a, b, 0.5)
        assertEquals(1.0, sqrt(mid.w * mid.w + mid.x * mid.x + mid.y * mid.y + mid.z * mid.z), 1e-9)
        assertEquals(cos(PI / 16), mid.w, 1e-9); assertEquals(sin(PI / 16), mid.z, 1e-9)
        val s0 = Quaternion.slerp(a, b, 0.0); val s1 = Quaternion.slerp(a, b, 1.0)
        assertEquals(a.w, s0.w, eps); assertEquals(b.z, s1.z, eps)
    }

    @Test fun slerpTakesShortestPathWhenSignsDiffer() {
        val a = Quaternion(1.0, 0.0, 0.0, 0.0)
        val bNeg = Quaternion(-cos(PI / 8), 0.0, 0.0, -sin(PI / 8))   // same rotation as +b
        val mid = Quaternion.slerp(a, bNeg, 0.5)
        val m = mid.toRotationMatrix()
        // 22.5 degrees about Z: m[0] = cos(22.5deg)
        assertEquals(cos(PI / 8), m[0], 1e-9)
    }

    // ---- calibration ----
    @Test fun applyOffsets_wrapAndClamp() {
        val c = CalibrationOffsets(headingDeg = 10.0, elevationDeg = 5.0, rollDeg = -3.0)
        assertEquals(5.0, c.correctHeading(355.0)!!, eps)
        assertEquals(355.0, CalibrationOffsets(-10.0, 0.0, 0.0).correctHeading(5.0)!!, eps)
        assertEquals(90.0, c.correctElevation(88.0), eps)          // clamped
        assertEquals(-90.0, CalibrationOffsets(0.0, -10.0, 0.0).correctElevation(-88.0), eps)
        assertEquals(-179.0, CalibrationOffsets(0.0, 0.0, 2.0).correctRoll(179.0)!!, eps)
    }

    @Test fun nullsStayNull_neverFabricated() {
        val c = CalibrationOffsets(10.0, 10.0, 10.0)
        assertNull(c.correctHeading(null)); assertNull(c.correctRoll(null))
    }

    @Test fun zeroOffsetsAreIdentity_andFlagged() {
        assertTrue(CalibrationOffsets.NONE.isIdentity)
        assertEquals(123.4, CalibrationOffsets.NONE.correctHeading(123.4)!!, eps)
    }

    @Test fun trueBearingFromMagneticAndDeclination() {
        assertEquals(15.0, Declination.trueBearing(0.0, 15.0)!!, eps)
        assertEquals(355.0, Declination.trueBearing(0.0, -5.0)!!, eps)
        assertEquals(5.0, Declination.trueBearing(350.0, 15.0)!!, eps)
        assertNull(Declination.trueBearing(10.0, null))
        assertNull(Declination.trueBearing(null, 10.0))
    }
}

package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Synthetic test vectors. Conventions under test (also in docs/COORDINATE_CONVENTIONS.md):
 *  - R is Android's device->world rotation matrix, row-major (SensorManager.getRotationMatrixFromVector).
 *    World: X=East, Y=magnetic North, Z=Up. Device: X=right, Y=top edge, Z=out of screen toward the user.
 *  - Rear camera optical axis (device) = -Z, so world view vector = -(third column of R).
 */
class CameraPoseTest {
    private val eps = 1e-6
    private fun rad(d: Double) = d * PI / 180.0

    /** Portrait pose with the camera at [heading], [elevation] and [roll] (roll = clockwise as seen by the photographer). */
    private fun portraitMatrix(heading: Double, elevation: Double, roll: Double = 0.0): DoubleArray {
        val h = rad(heading); val e = rad(elevation)
        val a = doubleArrayOf(sin(h) * cos(e), cos(h) * cos(e), sin(e))             // optical axis (world)
        val up0 = doubleArrayOf(-sin(h) * sin(e), -cos(h) * sin(e), cos(e))        // top edge before roll
        val right0 = cross(up0, doubleArrayOf(-a[0], -a[1], -a[2]))                  // X = Y x Z
        val r = rad(roll)
        // rotate right/up about the optical axis by +roll (right-hand rule about axis pointing away from the photographer = clockwise)
        val right = rodrigues(right0, a, r); val up = rodrigues(up0, a, r)
        val z = doubleArrayOf(-a[0], -a[1], -a[2])
        // columns are device axes in world coordinates -> row-major matrix
        return doubleArrayOf(
            right[0], up[0], z[0],
            right[1], up[1], z[1],
            right[2], up[2], z[2],
        )
    }
    private fun cross(a: DoubleArray, b: DoubleArray) = doubleArrayOf(
        a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
    private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    private fun rodrigues(v: DoubleArray, k: DoubleArray, t: Double): DoubleArray {
        val c = cross(k, v); val d = dot(k, v)
        return DoubleArray(3) { v[it] * cos(t) + c[it] * sin(t) + k[it] * d * (1 - cos(t)) }
    }

    // ---- hand-written absolute vectors (independent of the helper above) ----

    @Test fun phoneUprightFacingNorth() {
        val r = doubleArrayOf(1.0, 0.0, 0.0,   0.0, 0.0, -1.0,   0.0, 1.0, 0.0)
        val p = CameraPose.compute(r, ScreenRotation.ROT_0)
        assertEquals(0.0, p.bearingDeg!!, eps); assertEquals(0.0, p.elevationDeg, eps); assertEquals(0.0, p.rollDeg!!, eps)
        assertEquals(BearingStatus.MEASURED, p.bearingStatus)
    }

    @Test fun phoneFlatScreenUpTopNorth_cameraPointsStraightDown() {
        val r = doubleArrayOf(1.0, 0.0, 0.0,  0.0, 1.0, 0.0,  0.0, 0.0, 1.0)
        val p = CameraPose.compute(r, ScreenRotation.ROT_0)
        assertEquals(-90.0, p.elevationDeg, eps)
        assertEquals(BearingStatus.ESTIMATED, p.bearingStatus)
        // top edge points north and tilt-down continuity says the camera "faces" north
        assertEquals(0.0, p.bearingDeg!!, eps)
        assertNull(p.rollDeg)
    }

    @Test fun phoneFacingEastUpright() {
        // X_dev=South, Y_dev=Up, Z_dev=West  (columns)
        val r = doubleArrayOf(0.0, 0.0, -1.0,   -1.0, 0.0, 0.0,   0.0, 1.0, 0.0)
        val p = CameraPose.compute(r, ScreenRotation.ROT_0)
        assertEquals(90.0, p.bearingDeg!!, eps)
        assertEquals(0.0, p.elevationDeg, eps)
    }

    @Test fun landscapeRotatedCcw_sameViewingDirectionAsPortrait() {
        // Facing north; device rotated 90 deg CCW (top edge to the viewer's left/West). Columns: X=Up, Y=West, Z=South.
        val r = doubleArrayOf(0.0, -1.0, 0.0,   0.0, 0.0, -1.0,   1.0, 0.0, 0.0)
        val p = CameraPose.compute(r, ScreenRotation.ROT_90)
        assertEquals(0.0, p.bearingDeg!!, eps)
        assertEquals(0.0, p.elevationDeg, eps)
        assertEquals(0.0, p.rollDeg!!, eps)
    }

    // ---- parametrised through the helper ----

    @Test fun headingAcrossFullCircle() {
        for (h in listOf(0.0, 1.0, 45.0, 90.0, 135.0, 180.0, 225.0, 270.0, 359.0)) {
            val p = CameraPose.compute(portraitMatrix(h, 0.0), ScreenRotation.ROT_0)
            assertEquals("heading $h", 0.0, Angles.signedDifference(h, p.bearingDeg!!), 1e-6)
        }
    }

    @Test fun elevationSign_upPositiveDownNegative() {
        assertEquals(30.0, CameraPose.compute(portraitMatrix(40.0, 30.0), ScreenRotation.ROT_0).elevationDeg, 1e-6)
        assertEquals(-30.0, CameraPose.compute(portraitMatrix(40.0, -30.0), ScreenRotation.ROT_0).elevationDeg, 1e-6)
        assertEquals(40.0, CameraPose.compute(portraitMatrix(40.0, 30.0), ScreenRotation.ROT_0).bearingDeg!!, 1e-6)
    }

    @Test fun rollSign_clockwiseAsSeenByPhotographerIsPositive() {
        assertEquals(10.0, CameraPose.compute(portraitMatrix(0.0, 0.0, 10.0), ScreenRotation.ROT_0).rollDeg!!, 1e-6)
        assertEquals(-10.0, CameraPose.compute(portraitMatrix(0.0, 0.0, -10.0), ScreenRotation.ROT_0).rollDeg!!, 1e-6)
        // roll must not disturb heading / elevation
        val p = CameraPose.compute(portraitMatrix(123.0, 20.0, 15.0), ScreenRotation.ROT_0)
        assertEquals(123.0, p.bearingDeg!!, 1e-6); assertEquals(20.0, p.elevationDeg, 1e-6); assertEquals(15.0, p.rollDeg!!, 1e-6)
    }

    @Test fun hand_rightEdgeDipsDownGivesPositiveRoll() {
        // Spec check of the sign without the helper: X_dev=(cos,0,-sin) (right edge dips), Y_dev=(sin,0,cos), Z_dev=South
        val t = rad(10.0)
        val r = doubleArrayOf(cos(t), sin(t), 0.0,   0.0, 0.0, -1.0,   -sin(t), cos(t), 0.0)
        val p = CameraPose.compute(r, ScreenRotation.ROT_0)
        assertEquals(10.0, p.rollDeg!!, 1e-6); assertEquals(0.0, p.bearingDeg!!, 1e-6)
    }

    @Test fun displayRotation_doesNotChangeHeadingOrElevation_andRollIsRelativeToImageUp() {
        // Same camera pose; rotate the *phone* about its optical axis by 90 deg CCW (portrait -> landscape).
        val portrait = portraitMatrix(75.0, 20.0, 0.0)
        val landscape = portraitMatrix(75.0, 20.0, -90.0)   // CCW 90 as seen by photographer == roll -90 about axis
        val pp = CameraPose.compute(portrait, ScreenRotation.ROT_0)
        val pl = CameraPose.compute(landscape, ScreenRotation.ROT_90)
        assertEquals(pp.bearingDeg!!, pl.bearingDeg!!, 1e-6)
        assertEquals(pp.elevationDeg, pl.elevationDeg, 1e-6)
        assertEquals(0.0, pl.rollDeg!!, 1e-6)
        val pl270 = CameraPose.compute(portraitMatrix(75.0, 20.0, 90.0), ScreenRotation.ROT_270)
        assertEquals(75.0, pl270.bearingDeg!!, 1e-6); assertEquals(0.0, pl270.rollDeg!!, 1e-6)
        val pl180 = CameraPose.compute(portraitMatrix(75.0, 20.0, 180.0), ScreenRotation.ROT_180)
        assertEquals(0.0, Angles.signedDifference(0.0, pl180.rollDeg!!), 1e-6)
    }

    @Test fun nearVertical_bearingIsEstimatedNotMeasured_andContinuousWithTrueHeading() {
        for (e in listOf(81.0, 85.0, 89.0, 90.0, -81.0, -89.0, -90.0)) {
            val p = CameraPose.compute(portraitMatrix(200.0, e), ScreenRotation.ROT_0)
            assertEquals("elev $e", BearingStatus.ESTIMATED, p.bearingStatus)
            assertEquals("elev $e", 0.0, Angles.signedDifference(200.0, p.bearingDeg!!), 1e-4)
            assertNull("roll undefined near vertical, elev $e", p.rollDeg)
            assertEquals(e, p.elevationDeg, 1e-4)
        }
    }

    @Test fun justBelowThreshold_isStillMeasured() {
        val p = CameraPose.compute(portraitMatrix(10.0, 79.0, 5.0), ScreenRotation.ROT_0)
        assertEquals(BearingStatus.MEASURED, p.bearingStatus)
        assertNotNull(p.rollDeg)
    }

    @Test fun opticalAxisIsReported() {
        val p = CameraPose.compute(portraitMatrix(90.0, 0.0), ScreenRotation.ROT_0)
        assertEquals(1.0, p.viewVectorEnu[0], 1e-9); assertEquals(0.0, p.viewVectorEnu[1], 1e-9); assertEquals(0.0, p.viewVectorEnu[2], 1e-9)
    }

    @Test fun badMatrixSizeRejected() {
        var threw = false
        try { CameraPose.compute(doubleArrayOf(1.0, 0.0), ScreenRotation.ROT_0) } catch (e: IllegalArgumentException) { threw = true }
        assertTrue(threw)
    }
}

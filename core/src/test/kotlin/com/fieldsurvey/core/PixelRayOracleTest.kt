package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Independent oracle: a pixel's world direction computed straight from the device->world matrix (device-frame ray through the
 * pinhole, rotated into the world), with NO bearing/elevation/roll decomposition in between. Compared with
 * CameraPose.compute -> ViewGeometry.direction for arbitrary physical phone orientations in all four capture rotations.
 * The two paths share nothing but the matrix, so agreement is real evidence that the angle conventions are consistent.
 */
class PixelRayOracleTest {
    private fun mul(a: DoubleArray, b: DoubleArray) = DoubleArray(9) { i -> val r = i / 3; val c = i % 3; a[r * 3] * b[c] + a[r * 3 + 1] * b[3 + c] + a[r * 3 + 2] * b[6 + c] }
    private fun rotX(d: Double) = Math.toRadians(d).let { t -> doubleArrayOf(1.0, 0.0, 0.0, 0.0, cos(t), -sin(t), 0.0, sin(t), cos(t)) }
    private fun rotY(d: Double) = Math.toRadians(d).let { t -> doubleArrayOf(cos(t), 0.0, sin(t), 0.0, 1.0, 0.0, -sin(t), 0.0, cos(t)) }
    private fun rotZ(d: Double) = Math.toRadians(d).let { t -> doubleArrayOf(cos(t), -sin(t), 0.0, sin(t), cos(t), 0.0, 0.0, 0.0, 1.0) }

    /**
     * Device->world matrix of a phone built from physical moves, in the order a person would make them:
     * start flat on a table, screen up, top edge north (device axes = world axes); [spin] about the device's own screen normal
     * (how the phone is turned in the hand: 0 portrait, -90 = top edge to the left = landscape with ROT_90), then raise the camera
     * to the horizon and beyond with [pitch] about the world East axis, then turn to [yaw] about world Up.
     */
    private fun matrix(yaw: Double, pitch: Double, spin: Double): DoubleArray = mul(rotZ(-yaw), mul(rotX(pitch), rotZ(spin)))

    /** Device-frame unit vectors of the image's right and up for a capture rotation (Surface rotation semantics). */
    private fun imageAxesDevice(rot: ScreenRotation): Pair<DoubleArray, DoubleArray> = when (rot) {
        ScreenRotation.ROT_0 -> doubleArrayOf(1.0, 0.0, 0.0) to doubleArrayOf(0.0, 1.0, 0.0)
        ScreenRotation.ROT_90 -> doubleArrayOf(0.0, -1.0, 0.0) to doubleArrayOf(1.0, 0.0, 0.0)
        ScreenRotation.ROT_180 -> doubleArrayOf(-1.0, 0.0, 0.0) to doubleArrayOf(0.0, -1.0, 0.0)
        ScreenRotation.ROT_270 -> doubleArrayOf(0.0, 1.0, 0.0) to doubleArrayOf(-1.0, 0.0, 0.0)
    }

    private fun toWorld(r: DoubleArray, v: DoubleArray) = DoubleArray(3) { i -> r[i * 3] * v[0] + r[i * 3 + 1] * v[1] + r[i * 3 + 2] * v[2] }

    /** Oracle: (bearing, elevation) of upright-image point (u, v). */
    private fun oracle(r: DoubleArray, rot: ScreenRotation, hFov: Double, vFov: Double, u: Double, v: Double): Pair<Double, Double> {
        val (right, up) = imageAxesDevice(rot)
        val tx = tan(Math.toRadians(hFov / 2)) * u; val ty = tan(Math.toRadians(vFov / 2)) * v
        val dev = DoubleArray(3) { -(if (it == 2) 1.0 else 0.0) + tx * right[it] + ty * up[it] }    // optical axis is device -Z
        val w = toWorld(r, dev)
        val n = sqrt(w[0] * w[0] + w[1] * w[1] + w[2] * w[2])
        return Angles.normalize360(Math.toDegrees(atan2(w[0], w[1]))) to Math.toDegrees(asin(w[2] / n))
    }

    private fun angleDiff(a: Double, b: Double): Double { var d = (a - b) % 360.0; if (d > 180) d -= 360; if (d < -180) d += 360; return abs(d) }

    private val hFov = 66.0; private val vFov = 50.0
    private val points = listOf(0.0 to 0.0, 1.0 to 0.0, -1.0 to 0.0, 0.0 to 1.0, 0.0 to -1.0, 0.8 to 0.6, -0.7 to -0.9, 0.3 to -0.4)

    private fun check(yaw: Double, pitch: Double, spin: Double, rot: ScreenRotation) {
        val r = matrix(yaw, pitch, spin)
        val pose = CameraPose.compute(r, rot)
        assertEquals("pose should be MEASURED for yaw=$yaw pitch=$pitch spin=$spin", BearingStatus.MEASURED, pose.bearingStatus)
        for ((u, v) in points) {
            val (ob, oe) = oracle(r, rot, hFov, vFov, u, v)
            val (b, e) = ViewGeometry.direction(pose.bearingDeg!!, pose.elevationDeg, pose.rollDeg!!, hFov, vFov, u, v)
            val msg = "yaw=$yaw pitch=$pitch spin=$spin rot=$rot (u=$u v=$v): oracle ($ob, $oe) vs angles ($b, $e); pose roll=${pose.rollDeg}"
            assertEquals(msg, 0.0, angleDiff(ob, b), 1e-6)
            assertEquals(msg, oe, e, 1e-6)
        }
    }

    @Test fun portraitLevelAndPitched() {
        for (yaw in listOf(0.0, 37.0, 180.0, 271.5)) for (pitch in listOf(90.0, 60.0, 120.0)) check(yaw, pitch, 0.0, ScreenRotation.ROT_0)
    }

    @Test fun landscapeBothWaysWithMatchingCaptureRotation() {
        // top edge turned to the LEFT (counter-clockwise, spin +90) is Surface ROTATION_90; to the right is ROTATION_270
        for (yaw in listOf(10.0, 200.0)) for (pitch in listOf(90.0, 75.0, 100.0)) {
            check(yaw, pitch, 90.0, ScreenRotation.ROT_90)
            check(yaw, pitch, -90.0, ScreenRotation.ROT_270)
        }
    }

    @Test fun upsideDown() { check(123.0, 95.0, 180.0, ScreenRotation.ROT_180) }

    @Test fun rolledPhoneInEveryRotation() {
        // physical roll of 15° either way on top of each nominal holding; the capture rotation stays the nominal one
        for ((spin, rot) in listOf(0.0 to ScreenRotation.ROT_0, 90.0 to ScreenRotation.ROT_90, 180.0 to ScreenRotation.ROT_180, -90.0 to ScreenRotation.ROT_270))
            for (dRoll in listOf(15.0, -15.0, 40.0)) check(77.0, 85.0, spin + dRoll, rot)
    }

    @Test fun rollSignMatchesTheDocumentedConvention() {
        // Portrait, level, facing north; turn the phone clockwise as seen by the photographer (right edge dips).
        // Looking at the screen from behind the phone... the photographer looks along -Z of the device; a clockwise turn for them is a
        // positive rotation about the device +Z axis seen from the front, i.e. spin < 0 in our construction? Decide by geometry:
        // after the turn, the image's RIGHT edge must point DOWN in the world.
        val r = matrix(0.0, 90.0, -20.0)
        val (right, _) = imageAxesDevice(ScreenRotation.ROT_0)
        val rightWorld = toWorld(r, right)
        val pose = CameraPose.compute(r, ScreenRotation.ROT_0)
        if (rightWorld[2] < 0) assertTrue("right edge dips => roll should be positive, was ${pose.rollDeg}", pose.rollDeg!! > 0)
        else assertTrue("right edge rises => roll should be negative, was ${pose.rollDeg}", pose.rollDeg!! < 0)
        assertEquals(20.0, abs(pose.rollDeg!!), 1e-9)
    }

    @Test fun nearVerticalIsFlaggedNotSilentlyWrong() {
        val r = matrix(45.0, 5.0, 0.0)                 // camera pointing almost straight down
        val pose = CameraPose.compute(r, ScreenRotation.ROT_0)
        assertEquals(BearingStatus.ESTIMATED, pose.bearingStatus)
        assertTrue(pose.elevationDeg < -80)
    }
}

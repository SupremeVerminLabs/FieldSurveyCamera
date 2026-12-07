package com.fieldsurvey.core

/**
 * Which rotation a still should be taken in, from how the phone is physically held (OrientationEventListener angle),
 * independent of whether the display auto-rotates. This is the CameraX-recommended way to set ImageCapture target
 * rotation, and it is also the reference the record's roll is measured against.
 *
 * Angle convention (OrientationEventListener): 0 = natural portrait, increasing CLOCKWISE; 90 = top edge turned to the right.
 * A device turned clockwise needs Surface.ROTATION_270, so 90 -> ROT_270 and 270 -> ROT_90.
 */
object CaptureRotation {
    /** Degrees beyond a 45° sector boundary needed before switching, so a phone held near the diagonal does not flip-flop. */
    const val HYSTERESIS_DEG = 10

    /** @param angle OrientationEventListener angle in [0, 360), or -1 (ORIENTATION_UNKNOWN, e.g. lying flat) which keeps [previous]. */
    fun fromDeviceAngle(angle: Int, previous: ScreenRotation): ScreenRotation {
        if (angle < 0) return previous
        val a = ((angle % 360) + 360) % 360
        val candidate = forAngle(a)
        if (candidate == previous) return previous
        // distance from the centre of the candidate sector must leave HYSTERESIS_DEG of margin inside the sector
        val centre = clockwiseCentre(candidate)
        val d = minOf(Math.floorMod(a - centre, 360), Math.floorMod(centre - a, 360))
        return if (d <= 45 - HYSTERESIS_DEG) candidate else previous
    }

    private fun forAngle(a: Int): ScreenRotation = when (a) {
        in 45 until 135 -> ScreenRotation.ROT_270
        in 135 until 225 -> ScreenRotation.ROT_180
        in 225 until 315 -> ScreenRotation.ROT_90
        else -> ScreenRotation.ROT_0
    }

    private fun clockwiseCentre(r: ScreenRotation): Int = when (r) {
        ScreenRotation.ROT_0 -> 0
        ScreenRotation.ROT_270 -> 90
        ScreenRotation.ROT_180 -> 180
        ScreenRotation.ROT_90 -> 270
    }
}

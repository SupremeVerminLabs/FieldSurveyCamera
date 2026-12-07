package com.fieldsurvey.core

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.hypot

/** Display rotation as reported by Surface.ROTATION_*: 0, 90 (CCW from natural portrait), 180, 270. */
enum class ScreenRotation(val degrees: Int) {
    ROT_0(0), ROT_90(90), ROT_180(180), ROT_270(270);

    /** The matching android.view.Surface.ROTATION_* constant (0..3). */
    val surfaceRotation: Int get() = ordinal

    companion object {
        fun fromSurfaceRotation(surfaceRotation: Int): ScreenRotation = when (surfaceRotation) {
            0 -> ROT_0
            1 -> ROT_90
            2 -> ROT_180
            3 -> ROT_270
            else -> throw IllegalArgumentException("Unknown Surface rotation $surfaceRotation")
        }
    }
}

/** How trustworthy the horizontal bearing is. UNAVAILABLE means no bearing value is reported (null). */
enum class BearingStatus { MEASURED, ESTIMATED, UNAVAILABLE }

/**
 * Pose of the rear camera's optical axis, derived from a device->world rotation matrix.
 *
 *  - bearingDeg: magnetic bearing of the optical axis (NOT of the phone's top edge), [0,360); null if unavailable.
 *  - bearingStatus: MEASURED when the axis is within [maxBearingElevationDeg] of the horizon; ESTIMATED when near
 *    vertical (see [compute]); UNAVAILABLE if even the estimate is degenerate.
 *  - elevationDeg: +up / -down from the local horizontal plane, [-90, 90].
 *  - rollDeg: rotation of the image about the optical axis relative to the level horizon, (-180,180];
 *    positive = camera rotated clockwise as seen by the photographer (the right edge of the image dips).
 *    Measured relative to the *upright image* for the supplied display rotation. Null near vertical (undefined).
 *  - viewVectorEnu: unit optical axis in world East/North/Up coordinates.
 */
class CameraPose(
    val bearingDeg: Double?,
    val bearingStatus: BearingStatus,
    val elevationDeg: Double,
    val rollDeg: Double?,
    val viewVectorEnu: DoubleArray,
) {
    companion object {
        const val DEFAULT_MAX_BEARING_ELEVATION_DEG = 80.0

        /**
         * @param r row-major 3x3 device->world matrix (world: X=East, Y=magnetic North, Z=Up; device: X right, Y top, Z out of screen).
         * @param rotation display/capture rotation used to decide which device edge is "up" in the image.
         *
         * Optical axis (device) = -Z, so view vector (world) = -(third column of r).
         *
         * Near vertical the horizontal component of the view vector vanishes and atan2 becomes noise. Instead the
         * bearing is *estimated* from the device's top-edge direction, with the sign chosen so it is continuous with
         * the optical-axis heading as the camera is tilted through the vertical (tilting the camera up swings the top
         * edge backwards toward the photographer; tilting down swings it forwards). Roll is undefined and reported null.
         */
        fun compute(
            r: DoubleArray,
            rotation: ScreenRotation,
            maxBearingElevationDeg: Double = DEFAULT_MAX_BEARING_ELEVATION_DEG,
        ): CameraPose {
            require(r.size == 9) { "rotation matrix must have 9 elements, got ${r.size}" }
            val vx = -r[2]; val vy = -r[5]; val vz = -r[8]
            val elevation = Math.toDegrees(asin(vz.coerceIn(-1.0, 1.0)))
            val view = doubleArrayOf(vx, vy, vz)

            if (abs(elevation) <= maxBearingElevationDeg) {
                val bearing = Angles.normalize360(Math.toDegrees(atan2(vx, vy)))
                // gravity "up" expressed in device axes = third ROW of r
                val ux = r[6]; val uy = r[7]
                val (upX, upY, rightX, rightY) = imageAxes(rotation)
                val u = ux * upX + uy * upY
                val rt = ux * rightX + uy * rightY
                val roll = Math.toDegrees(atan2(-rt, u))
                return CameraPose(bearing, BearingStatus.MEASURED, elevation, Angles.normalize180(roll), view)
            }

            // Near vertical: device top-edge (column 1) horizontal direction.
            val yhx = r[1]; val yhy = r[4]
            if (hypot(yhx, yhy) < 1e-6) return CameraPose(null, BearingStatus.UNAVAILABLE, elevation, null, view)
            val sign = if (elevation > 0) -1.0 else 1.0
            val bearing = Angles.normalize360(Math.toDegrees(atan2(sign * yhx, sign * yhy)))
            return CameraPose(bearing, BearingStatus.ESTIMATED, elevation, null, view)
        }

        /** (upX, upY, rightX, rightY): the image's up/right directions in device X/Y components. */
        private data class ImageAxes(val upX: Double, val upY: Double, val rightX: Double, val rightY: Double)
        private fun imageAxes(rotation: ScreenRotation): ImageAxes = when (rotation) {
            ScreenRotation.ROT_0 -> ImageAxes(0.0, 1.0, 1.0, 0.0)
            ScreenRotation.ROT_90 -> ImageAxes(1.0, 0.0, 0.0, -1.0)
            ScreenRotation.ROT_180 -> ImageAxes(0.0, -1.0, -1.0, 0.0)
            ScreenRotation.ROT_270 -> ImageAxes(-1.0, 0.0, 0.0, 1.0)
        }
    }
}

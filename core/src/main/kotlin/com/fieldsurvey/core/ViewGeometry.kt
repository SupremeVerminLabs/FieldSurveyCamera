package com.fieldsurvey.core

import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** A corner of a photo's ground footprint; [clipped] = the corner ray never meets the ground (drawn at max range instead). */
data class FootprintCorner(val latitude: Double, val longitude: Double, val clipped: Boolean)

/**
 * Geometry of what a photo shows: field of view, the direction of any pixel, the view cone and the ground footprint.
 * Pixel coordinates are for the UPRIGHT image: u = -1 (left edge) .. +1 (right edge), v = -1 (bottom) .. +1 (top). Rectilinear
 * (pinhole) lens model; real lenses are distortion-corrected by the phone, residual error is typically under 1 % of the field.
 */
object ViewGeometry {
    /** (horizontal, vertical) field of view of the upright image from the 35 mm-equivalent focal length (diagonal-based). */
    fun fovForImage(equivalentFocalMm: Double, uprightWidth: Int, uprightHeight: Int): Pair<Double, Double> {
        val diag = hypot(uprightWidth.toDouble(), uprightHeight.toDouble())
        val wMm = LensMath.FULL_FRAME_DIAGONAL_MM * uprightWidth / diag
        val hMm = LensMath.FULL_FRAME_DIAGONAL_MM * uprightHeight / diag
        return LensMath.fovDeg(equivalentFocalMm, wMm) to LensMath.fovDeg(equivalentFocalMm, hMm)
    }

    /**
     * Bearing (deg, same reference as [bearingDeg]) and elevation (deg) of the ray through image point (u, v) for a camera
     * pointing at [bearingDeg]/[elevationDeg] with [rollDeg] (clockwise as seen by the photographer positive).
     */
    fun direction(bearingDeg: Double, elevationDeg: Double, rollDeg: Double, hFovDeg: Double, vFovDeg: Double, u: Double, v: Double): Pair<Double, Double> {
        val b = Math.toRadians(bearingDeg); val e = Math.toRadians(elevationDeg); val rho = Math.toRadians(rollDeg)
        // world frame: x East, y North, z Up
        val f = doubleArrayOf(sin(b) * cos(e), cos(b) * cos(e), sin(e))
        val r0 = doubleArrayOf(cos(b), -sin(b), 0.0)
        val u0 = doubleArrayOf(-sin(b) * sin(e), -cos(b) * sin(e), cos(e))
        val up = DoubleArray(3) { u0[it] * cos(rho) + r0[it] * sin(rho) }
        val right = DoubleArray(3) { r0[it] * cos(rho) - u0[it] * sin(rho) }
        val tx = tan(Math.toRadians(hFovDeg / 2)) * u; val ty = tan(Math.toRadians(vFovDeg / 2)) * v
        val d = DoubleArray(3) { f[it] + tx * right[it] + ty * up[it] }
        val n = sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2])
        return Angles.normalize360(Math.toDegrees(atan2(d[0], d[1]))) to Math.toDegrees(asin((d[2] / n).coerceIn(-1.0, 1.0)))
    }

    /** Direction of an upright-image point in a record (corrected TRUE bearing); null without FOV, true bearing or elevation. */
    fun forRecord(r: CaptureRecord, u: Double, v: Double): Pair<Double, Double>? {
        val h = r.camera.horizontalFovDeg ?: return null; val vf = r.camera.verticalFovDeg ?: return null
        val b = r.orientation.trueBearingCorrectedDeg ?: return null; val e = r.orientation.elevationCorrectedDeg ?: return null
        if (r.orientation.bearingStatus != BearingStatus.MEASURED.name) return null
        return direction(b, e, r.orientation.rollCorrectedDeg ?: 0.0, h, vf, u, v)
    }

    /** (left, right) TRUE bearings of the image's side edges through its centre row. */
    fun coneEdges(r: CaptureRecord): Pair<Double, Double>? {
        if (r.location.latitude == null) return null
        val l = forRecord(r, -1.0, 0.0) ?: return null; val rt = forRecord(r, 1.0, 0.0) ?: return null
        return l.first to rt.first
    }

    /** Ground footprint on flat ground [cameraHeightM] below the camera: corners top-left, top-right, bottom-right, bottom-left. */
    fun groundFootprint(r: CaptureRecord, cameraHeightM: Double, maxRangeM: Double): List<FootprintCorner>? {
        val lat = r.location.latitude ?: return null; val lon = r.location.longitude ?: return null
        return listOf(-1.0 to 1.0, 1.0 to 1.0, 1.0 to -1.0, -1.0 to -1.0).map { (u, v) ->
            val (b, e) = forRecord(r, u, v) ?: return null
            val d = if (e < -0.2) minOf(cameraHeightM / tan(Math.toRadians(-e)), maxRangeM) else maxRangeM
            val clipped = e >= -0.2 || cameraHeightM / tan(Math.toRadians(-e)) > maxRangeM
            val (la, lo) = Geo.offset(lat, lon, b, d)
            FootprintCorner(la, lo, clipped)
        }
    }
}

/** Stadiametric ranging: an object of known size and its measured angular size give the distance, and vice versa. */
object Stadia {
    /** One NATO mil (1/6400 of a turn) in degrees. */
    const val MIL_DEG = 360.0 / 6400.0

    fun distanceM(sizeM: Double, angleDeg: Double): Double = sizeM / (2 * tan(Math.toRadians(angleDeg) / 2))
    fun sizeM(distanceM: Double, angleDeg: Double): Double = 2 * distanceM * tan(Math.toRadians(angleDeg) / 2)

    /** Angle between two directions (bearing, elevation pairs), degrees. */
    fun angleBetweenDeg(b1: Double, e1: Double, b2: Double, e2: Double): Double {
        fun vec(b: Double, e: Double) = doubleArrayOf(sin(Math.toRadians(b)) * cos(Math.toRadians(e)), cos(Math.toRadians(b)) * cos(Math.toRadians(e)), sin(Math.toRadians(e)))
        val a = vec(b1, e1); val c = vec(b2, e2)
        val cross = doubleArrayOf(a[1] * c[2] - a[2] * c[1], a[2] * c[0] - a[0] * c[2], a[0] * c[1] - a[1] * c[0])
        val dot = a[0] * c[0] + a[1] * c[1] + a[2] * c[2]
        return Math.toDegrees(atan2(sqrt(cross[0] * cross[0] + cross[1] * cross[1] + cross[2] * cross[2]), dot))
    }
}


package com.fieldsurvey.core

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.tan

/** Angle helpers. All angles are degrees. Compass bearings are clockwise from north in [0,360). */
object Angles {
    /** Normalises to [0, 360). Never returns 360.0 (floating-point edge cases are mapped to 0). */
    fun normalize360(deg: Double): Double {
        var v = deg % 360.0
        if (v < 0.0) v += 360.0
        if (v >= 360.0) v = 0.0
        return v
    }

    /** Normalises to (-180, 180]. */
    fun normalize180(deg: Double): Double {
        val v = normalize360(deg)
        return if (v > 180.0) v - 360.0 else v
    }

    /** Signed shortest rotation from [from] to [to]; positive = clockwise. */
    fun signedDifference(from: Double, to: Double): Double = normalize180(to - from)

    /** Interpolates along the shortest arc. */
    fun lerp(a: Double, b: Double, t: Double): Double = normalize360(a + signedDifference(a, b) * t)

    /** Exponential low-pass for circular values (display smoothing only; never used for stored captures). */
    fun lowPass(previous: Double, next: Double, alpha: Double): Double = lerp(previous, next, alpha)

    fun circularMean(values: List<Double>): Double {
        require(values.isNotEmpty())
        var s = 0.0; var c = 0.0
        for (v in values) { val r = Math.toRadians(v); s += sin(r); c += cos(r) }
        return normalize360(Math.toDegrees(atan2(s, c)))
    }

    private val C8 = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
    private val C16 = arrayOf("N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE", "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW")

    fun cardinal8(bearing: Double): String = C8[(floor((normalize360(bearing) + 22.5) / 45.0).toInt()) % 8]
    fun cardinal16(bearing: Double): String = C16[(floor((normalize360(bearing) + 11.25) / 22.5).toInt()) % 16]
    fun cardinal8OrNull(bearing: Double?): String? = bearing?.let { cardinal8(it) }

    /** Slope in percent for an inclination angle (tan * 100). Meaningless close to +/-90 degrees. */
    fun gradePercent(deg: Double): Double = tan(Math.toRadians(deg)) * 100.0
    fun gradePercentOrNull(deg: Double?): Double? = deg?.let { gradePercent(it) }
}

package com.fieldsurvey.core

/**
 * Which way "heading up" turns the map. While moving, the GPS course (direction of travel) is used, because the compass
 * is thrown off by a car's metal and the phone may not face the way you are going. After stopping, the last course is kept
 * for [holdMs] so the map does not swing at a stop sign, then the compass takes over. With no compass, the last direction stays.
 */
class TravelHeading(
    private val minSpeedMps: Double = 1.5,
    private val maxFixAgeMs: Long = 3_000,
    private val holdMs: Long = 10_000,
) {
    enum class Source(val label: String) { TRAVEL("travel"), HOLD("travel"), COMPASS("compass"), LAST("last"), NONE("") }

    private var lastDeg: Double? = null
    private var courseDeg: Double? = null
    private var courseAtMs = Long.MIN_VALUE
    var source = Source.NONE; private set

    /**
     * @param speedMps / [courseDeg] from the latest fix (null when the receiver gave none)
     * @param fixAgeMs how old that fix is
     * @param compassDeg true compass heading, or null when there is no usable reading
     * @return true bearing for the top of the map, or null when nothing is known yet
     */
    fun update(speedMps: Double?, courseDeg: Double?, fixAgeMs: Long, compassDeg: Double?, nowMs: Long): Double? {
        val moving = speedMps != null && speedMps >= minSpeedMps && courseDeg != null && fixAgeMs in 0..maxFixAgeMs
        val deg: Double?
        if (moving) {
            this.courseDeg = Angles.normalize360(courseDeg!!); courseAtMs = nowMs
            deg = this.courseDeg; source = Source.TRAVEL
        } else if (this.courseDeg != null && nowMs - courseAtMs <= holdMs) {
            deg = this.courseDeg; source = Source.HOLD
        } else if (compassDeg != null) {
            deg = Angles.normalize360(compassDeg); source = Source.COMPASS
        } else {
            deg = lastDeg; source = if (deg == null) Source.NONE else Source.LAST
        }
        lastDeg = deg
        return deg
    }
}

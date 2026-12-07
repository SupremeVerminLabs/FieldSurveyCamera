package com.fieldsurvey.core

/**
 * User calibration offsets (degrees). Corrected = raw + offset. Raw values are always stored separately; these are
 * applied on read, so offsets can be changed after capture without destroying measurements.
 * A calibration offset corrects a *systematic* sensor/mounting error. It does not remove local magnetic interference.
 */
data class CalibrationOffsets(val headingDeg: Double = 0.0, val elevationDeg: Double = 0.0, val rollDeg: Double = 0.0) {
    val isIdentity: Boolean get() = headingDeg == 0.0 && elevationDeg == 0.0 && rollDeg == 0.0

    fun correctHeading(raw: Double?): Double? = raw?.let { Angles.normalize360(it + headingDeg) }
    fun correctElevation(raw: Double): Double = (raw + elevationDeg).coerceIn(-90.0, 90.0)
    fun correctElevation(raw: Double?): Double? = raw?.let { correctElevation(it) }
    fun correctRoll(raw: Double?): Double? = raw?.let { Angles.normalize180(it + rollDeg) }

    companion object { val NONE = CalibrationOffsets() }
}

/** Magnetic declination: angle from true north to magnetic north, positive east. true = magnetic + declination. */
object Declination {
    fun trueBearing(magneticBearing: Double?, declinationDeg: Double?): Double? {
        if (magneticBearing == null || declinationDeg == null) return null
        return Angles.normalize360(magneticBearing + declinationDeg)
    }
}

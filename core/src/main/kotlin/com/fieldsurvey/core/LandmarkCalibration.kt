package com.fieldsurvey.core

import kotlin.math.abs
import kotlin.math.atan2

/** A proposed compass (heading) offset from aiming at a landmark of known position. Never applied automatically. */
data class LandmarkProposal(
    /** Offset to ADD to raw bearings so the landmark reads its expected true bearing (wrapped to -180..180). */
    val headingOffsetDeg: Double,
    val measuredTrueBearingDeg: Double,
    val expectedBearingDeg: Double,
    /** Angle that the position error alone could account for (GPS accuracies over the distance): the offset is not trustworthy below this. */
    val uncertaintyDeg: Double?,
    /** Largest deviation of any sample from the mean: how steady the phone was. */
    val spreadDeg: Double,
    val distanceM: Double,
    val warnings: List<String>,
)

sealed interface LandmarkResult {
    data class Ok(val proposal: LandmarkProposal) : LandmarkResult
    data class Rejected(val reason: String) : LandmarkResult
}

/**
 * Heading offset from one landmark. Heading only: elevation/roll would need the phone's height above the ground and the landmark's
 * surveyed height, whose errors are far larger than the angle being corrected, so they are deliberately not proposed.
 * Inputs are RAW true bearings (magnetic + declination, no calibration offset applied) of the crosshair, sampled while held steady.
 */
object LandmarkCalibration {
    const val MIN_SAMPLES = 5
    const val MIN_DISTANCE_M = 50.0
    const val MAX_SPREAD_DEG = 2.0
    const val LARGE_OFFSET_DEG = 20.0

    fun propose(rawTrueBearings: List<Double>, expectedBearingDeg: Double, distanceM: Double, gpsAccuracyM: Double?, landmarkAccuracyM: Double? = null): LandmarkResult {
        if (rawTrueBearings.size < MIN_SAMPLES) return LandmarkResult.Rejected("Not enough compass samples (${rawTrueBearings.size}); hold the phone still on the landmark")
        if (!distanceM.isFinite() || distanceM < MIN_DISTANCE_M)
            return LandmarkResult.Rejected("The landmark is only ${Math.round(distanceM)} m away; use one at least ${MIN_DISTANCE_M.toInt()} m away so GPS error does not swamp the angle")
        val mean = Angles.circularMean(rawTrueBearings)
        val spread = rawTrueBearings.maxOf { abs(Angles.signedDifference(mean, it)) }
        val offset = Angles.normalize180(expectedBearingDeg - mean)
        val posErr = listOfNotNull(gpsAccuracyM, landmarkAccuracyM).takeIf { it.isNotEmpty() }?.let { kotlin.math.sqrt(it.sumOf { a -> a * a }) }
        val unc = posErr?.let { Math.toDegrees(atan2(it, distanceM)) }
        val w = ArrayList<String>()
        if (spread > MAX_SPREAD_DEG) w += "Phone was not steady (±${"%.1f".format(java.util.Locale.ROOT, spread)}°): repeat holding it still"
        if (abs(offset) > LARGE_OFFSET_DEG) w += "Offset is large (${"%.0f".format(java.util.Locale.ROOT, offset)}°): check you aimed at the right landmark and are away from metal or magnets"
        if (unc != null && unc > abs(offset)) w += "Position error alone could explain this offset (±${"%.1f".format(java.util.Locale.ROOT, unc)}°): a farther landmark gives a better result"
        if (unc == null) w += "GPS accuracy unknown: the uncertainty of this offset cannot be stated"
        return LandmarkResult.Ok(LandmarkProposal(offset, mean, Angles.normalize360(expectedBearingDeg), unc, spread, distanceM, w))
    }
}

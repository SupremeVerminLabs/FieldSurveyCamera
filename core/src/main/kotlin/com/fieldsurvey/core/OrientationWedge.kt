package com.fieldsurvey.core

import java.util.Locale

/**
 * Words and numbers for the live heading wedge on the map. The wedge is the phone's heading plus or minus a DEFAULT compass uncertainty for the sensor's
 * reported accuracy level; it is an estimate, not a measured error for this phone, and it does not include local magnetic disturbance.
 */
object OrientationWedge {
    /** Half-width of the wedge: the same default 1-sigma the target estimates use for this accuracy level. */
    fun halfWidthDeg(accuracy: CompassAccuracy?): Double = TargetEstimator.bearingSigmaFor(accuracy)

    fun label(headingTrueDeg: Double, accuracy: CompassAccuracy?): String =
        String.format(Locale.ROOT, "heading %.0f°T ±%.0f° (estimated)", headingTrueDeg, halfWidthDeg(accuracy))

    /** One sentence for the map's info panel. Never calls the heading accurate; a quiet magnetic reading would not change that. */
    const val CAVEAT = "Wedge = phone heading ± a default compass uncertainty for its reported accuracy level (about 68%). Not validated on this phone; local magnetic disturbance is not included."
}

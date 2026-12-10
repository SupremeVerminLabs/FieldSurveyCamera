package com.fieldsurvey.core

import java.util.UUID
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Which phone made a photo. Compass offset, level offset and field-of-view errors belong to a phone (and its case), so results that combine
 * photos must be able to tell phones apart (docs/UNCERTAINTY_MODEL_DESIGN.md section 9). Camera id and lens label are already in the camera section.
 * Null fields mean "not recorded"; nothing is guessed.
 */
data class DeviceInfo(val manufacturer: String?, val model: String?, val androidSdk: Int? = null) {
    /** Stable grouping key: two photos with equal keys are treated as the same phone. Null when neither name is known (then nothing is assumed). */
    val key: String? get() {
        val m = manufacturer?.trim()?.lowercase().orEmpty(); val d = model?.trim()?.lowercase().orEmpty()
        return if (m.isEmpty() && d.isEmpty()) null else "$m|$d"
    }
    val label: String get() = listOfNotNull(manufacturer?.trim()?.takeIf { it.isNotEmpty() }, model?.trim()?.takeIf { it.isNotEmpty() }).joinToString(" ").ifEmpty { "unknown phone" }
}

/**
 * A calibration epoch is the period during which one set of calibration offsets was in force. Its id changes whenever the offsets change, so photos
 * with the same device and epoch share the same compass, level and roll offsets (error groups E4, E7 and E8) and photos from different epochs do not.
 * A null id means "no epoch recorded" (photos from before this existed, or before any calibration).
 */
object CalibrationEpoch {
    fun newId(): String = "cal-" + UUID.randomUUID().toString().replace("-", "").take(10)

    /** The epoch after changing offsets from [old] to [new]: unchanged offsets keep the epoch, any change starts a new one ([fresh]). */
    fun next(previous: String?, old: CalibrationOffsets, new: CalibrationOffsets, fresh: () -> String = ::newId): String? =
        if (old == new) previous else fresh()
}

/**
 * The 1-sigma compass error of one photo split into the part that is independent between photos ([randomDeg]: fusion noise, small field
 * changes, hand motion) and the part that every photo from the same phone and calibration shares ([sharedDeg]: device offset, local disturbance
 * not removed by calibration). More photos reduce only the random part. [totalDeg] is what single-photo estimates have always used.
 *
 * Every value here is a DEFAULT ASSUMPTION until landmark checks give measured ones ([measured] = false).
 */
data class BearingSigma(val randomDeg: Double, val sharedDeg: Double, val measured: Boolean = false) {
    val totalDeg: Double get() = hypot(randomDeg, sharedDeg)

    companion object {
        /** Assumed independent part (error source E3, 1-2 degrees in the design); never larger than the total. */
        const val DEFAULT_RANDOM_DEG = 1.5

        /** Splits the accuracy-level total from [TargetEstimator.bearingSigmaFor] so that the total is unchanged. */
        fun defaultFor(accuracy: CompassAccuracy?): BearingSigma {
            val total = TargetEstimator.bearingSigmaFor(accuracy)
            val random = minOf(DEFAULT_RANDOM_DEG, total)
            return BearingSigma(random, sqrt(total * total - random * random))
        }
    }
}

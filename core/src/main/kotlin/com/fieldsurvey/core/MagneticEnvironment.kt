package com.fieldsurvey.core

/** Coarse class of a measured magnetic field strength. It describes the field, never the compass: see [MagneticAssessment.CAVEAT]. */
enum class MagneticBand { NOT_MEASURED, WITHIN_EARTH_RANGE, CHECK_NEARBY, ABNORMAL }

/**
 * The magnetic environment at a capture: what the magnetometer measured, what the device's geomagnetic model expects at that place and
 * time, and how they differ. Stored with the photo so that a surprising bearing can be examined later. Nothing here corrects a bearing.
 *
 *  - [fieldUt]: MEASURED total field magnitude in microtesla (from the calibrated magnetometer), null when not measured.
 *  - [readingAgeMs]: how far the reading was from the capture instant.
 *  - [expectedUt]/[expectedSource]: CALCULATED expected total field from the geomagnetic model for the fix position; null without a position.
 *  - [deviationUt]/[deviationPct]: CALCULATED measured minus expected (and as a percentage of expected). No threshold is applied to these.
 *  - [band]: the coarse absolute-range class of [fieldUt].
 */
data class MagneticEnvironment(
    val fieldUt: Double?, val readingAgeMs: Long?,
    val expectedUt: Double?, val expectedSource: String?,
    val deviationUt: Double?, val deviationPct: Double?,
    val band: MagneticBand,
)

object MagneticAssessment {
    /** A magnetometer reading further than this from the capture instant is not attributed to the photo. */
    const val MAX_READING_AGE_MS = 2_000L

    /** Earth's field is 25-65 uT everywhere on the surface; outside about 20-75 something nearby is distorting it. */
    const val NORMAL_LOW = 25.0; const val NORMAL_HIGH = 65.0
    const val CAUTION_LOW = 20.0; const val CAUTION_HIGH = 75.0

    const val CAVEAT = "This does not show the compass is accurate: it cannot reveal a steady offset, and some local distortions leave the field strength looking normal."

    fun bandOf(fieldUt: Double?): MagneticBand = when {
        fieldUt == null || !fieldUt.isFinite() -> MagneticBand.NOT_MEASURED
        fieldUt in NORMAL_LOW..NORMAL_HIGH -> MagneticBand.WITHIN_EARTH_RANGE
        fieldUt in CAUTION_LOW..CAUTION_HIGH -> MagneticBand.CHECK_NEARBY
        else -> MagneticBand.ABNORMAL
    }

    fun assess(fieldUt: Double?, readingAgeMs: Long?, expectedUt: Double?, expectedSource: String?): MagneticEnvironment {
        val usable = fieldUt?.takeIf { it.isFinite() && it >= 0 && (readingAgeMs == null || readingAgeMs <= MAX_READING_AGE_MS) }
        val exp = expectedUt?.takeIf { it.isFinite() && it >= 0 }
        val dev = if (usable != null && exp != null) usable - exp else null
        return MagneticEnvironment(
            fieldUt = usable, readingAgeMs = if (usable != null) readingAgeMs else null,
            expectedUt = exp, expectedSource = if (exp != null) expectedSource else null,
            deviationUt = dev, deviationPct = if (dev != null && exp != null && exp > 0.0) dev / exp * 100.0 else null,
            band = bandOf(usable),
        )
    }

    /** One plain-language line for the photo details. Never calls the compass good. */
    fun summary(e: MagneticEnvironment): String {
        val f = e.fieldUt ?: return "Magnetic field not measured."
        val v = Math.round(f)
        val vs = e.deviationPct?.let { " (model expects ${Math.round(e.expectedUt!!)}, ${if (it >= 0) "+" else "-"}${Math.round(Math.abs(it))}%)" } ?: ""
        return when (e.band) {
            MagneticBand.WITHIN_EARTH_RANGE -> "Magnetic field $v µT$vs, within Earth's usual range. $CAVEAT"
            MagneticBand.CHECK_NEARBY -> "Magnetic field $v µT$vs, at the edge of Earth's range: metal may have been nearby. The bearing may be off."
            MagneticBand.ABNORMAL -> "Magnetic field $v µT$vs, outside Earth's range: the bearing may be wrong."
            MagneticBand.NOT_MEASURED -> "Magnetic field not measured."
        }
    }
}

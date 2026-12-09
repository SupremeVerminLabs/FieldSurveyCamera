package com.fieldsurvey.core

data class LocationFix(
    val latitude: Double,
    val longitude: Double,
    val altitudeM: Double?,
    val horizontalAccuracyM: Double?,
    val verticalAccuracyM: Double?,
    val provider: String?,
    /** Location.getElapsedRealtimeNanos(): when the fix was taken, in the SystemClock.elapsedRealtimeNanos timebase. */
    val fixElapsedRealtimeNs: Long,
    /** Location.getTime(): UTC epoch milliseconds of the fix. */
    val fixUtcMs: Long,
    /** Height above mean sea level (Android getMslAltitudeMeters / AltitudeConverter). Null when not provided: never copied from [altitudeM]. */
    val altitudeMslM: Double? = null,
    val altitudeMslAccuracyM: Double? = null,
    /** Android Location.isMock: true when another app supplied the position. Null when the platform did not say. */
    val isMock: Boolean? = null,
    /** Satellites used in the fix / in view, from the GNSS status callback at the time the fix arrived (approximate pairing); null if unknown. */
    val satellitesUsed: Int? = null,
    val satellitesInView: Int? = null,
)

enum class LocationStatus { CURRENT, LAST_KNOWN, NONE }

data class LocationAssessment(val fix: LocationFix?, val ageMs: Long?, val status: LocationStatus) {
    val isLastKnown: Boolean get() = status == LocationStatus.LAST_KNOWN
    val dataStatus: DataStatus get() = when (status) {
        LocationStatus.CURRENT -> DataStatus.MEASURED
        LocationStatus.LAST_KNOWN -> DataStatus.STALE
        LocationStatus.NONE -> DataStatus.UNAVAILABLE
    }
}

object LocationPolicy {
    const val DEFAULT_FRESH_MAX_AGE_MS = 10_000L

    /** A previous fix is never presented as current: older than [freshMaxAgeMs] it is labelled LAST_KNOWN with its age. */
    fun assess(fix: LocationFix?, captureElapsedRealtimeNs: Long, freshMaxAgeMs: Long = DEFAULT_FRESH_MAX_AGE_MS): LocationAssessment {
        if (fix == null) return LocationAssessment(null, null, LocationStatus.NONE)
        val age = maxOf(0L, (captureElapsedRealtimeNs - fix.fixElapsedRealtimeNs) / 1_000_000L)
        return LocationAssessment(fix, age, if (age <= freshMaxAgeMs) LocationStatus.CURRENT else LocationStatus.LAST_KNOWN)
    }
}

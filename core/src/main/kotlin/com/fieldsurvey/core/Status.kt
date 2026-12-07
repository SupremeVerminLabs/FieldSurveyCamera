package com.fieldsurvey.core

/** How a value should be interpreted. Missing measurements are UNAVAILABLE (null) and never fabricated. */
enum class DataStatus { MEASURED, CORRECTED, ESTIMATED, STALE, UNAVAILABLE }

/** Android SensorManager.SENSOR_STATUS_* mapped to something displayable. */
enum class CompassAccuracy(val label: String, val needsCalibration: Boolean) {
    HIGH("High", false), MEDIUM("Medium", false), LOW("Low", true), UNRELIABLE("Unreliable", true), UNAVAILABLE("Unavailable", false);

    companion object {
        fun fromAndroid(status: Int): CompassAccuracy = when (status) {
            3 -> HIGH
            2 -> MEDIUM
            1 -> LOW
            0 -> UNRELIABLE
            else -> UNAVAILABLE   // includes SENSOR_STATUS_NO_CONTACT (-1) and unknown values
        }
    }
}

enum class GpsAccuracyLevel {
    GOOD, FAIR, POOR, UNKNOWN;

    companion object {
        /** Thresholds are display heuristics on the 68%-confidence horizontal radius reported by Android, in metres. */
        fun of(horizontalAccuracyM: Double?): GpsAccuracyLevel = when {
            horizontalAccuracyM == null -> UNKNOWN
            horizontalAccuracyM <= 10.0 -> GOOD
            horizontalAccuracyM <= 30.0 -> FAIR
            else -> POOR
        }
    }
}

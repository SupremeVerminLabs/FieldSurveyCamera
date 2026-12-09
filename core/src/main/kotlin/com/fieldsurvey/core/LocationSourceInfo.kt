package com.fieldsurvey.core

/** Plain-language description of where a photo's position came from. Reports what was recorded; never upgrades a missing fact to a good one. */
object LocationSourceInfo {
    fun describe(l: LocationSection): String {
        if (l.latitude == null || l.longitude == null) return "No location was available."
        val provider = when (l.provider?.lowercase()) {
            "gps" -> "GPS (satellite receiver)"
            "network" -> "network location (cell towers / Wi-Fi, coarse)"
            "fused" -> "fused location (blended by the system)"
            "passive" -> "passive location (borrowed from another app's request)"
            null, "" -> "unknown provider"
            else -> l.provider
        }
        val parts = ArrayList<String>()
        parts += if (l.isLastKnown) "Last-known fix from $provider" + (l.fixAgeMs?.let { ", ${it / 1000} s old when the photo was taken" } ?: "") else "Fix from $provider"
        if (l.satellitesUsed != null && l.satellitesInView != null) parts += "${l.satellitesUsed} of ${l.satellitesInView} satellites in view used"
        l.horizontalAccuracyM?.let { parts += "horizontal accuracy ${Math.round(it)} m (the receiver's own estimate, not a measured error)" }
        parts += when (l.isMock) {
            true -> "MOCK location: supplied by another app, not a real GPS fix"
            false -> "not a mock location"
            null -> "mock status not recorded"
        }
        return parts.joinToString("; ") + "."
    }
}

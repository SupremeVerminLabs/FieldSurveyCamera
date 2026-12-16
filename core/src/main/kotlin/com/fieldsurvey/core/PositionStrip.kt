package com.fieldsurvey.core

import java.util.Locale
import kotlin.math.abs

/**
 * Text for the camera screen's position strip and GPS chip (Camping and Engineering displays). Pure formatting of the live fix:
 * nothing is calculated or filled in. A missing value shows a dash, mean-sea-level and ellipsoid heights are never mixed up,
 * and a last-known or old fix says so.
 */
data class StripReading(
    /** "MSL", "ELLIPSOID" or null when there is no height at all. */
    val heightReference: String?,
    /** "837 m" / "2,745 ft" or a dash. */
    val heightValue: String,
    /** One line per coordinate (latitude then longitude for decimal degrees), a single line for UTM, MGRS and the like. */
    val coordinateLines: List<String>,
    /** Which coordinate format the lines are in ("WGS 84" for degrees, otherwise the grid name). */
    val coordinateLabel: String,
    /** "GPS ±3 m · 1 s", "GPS last known", or "GPS —". */
    val gpsChip: String,
    /** True when the fix is last-known or older than [STALE_AFTER_MS]; the chip says which. */
    val stale: Boolean,
)

object PositionStrip {
    const val STALE_AFTER_MS = 10_000L

    fun of(l: LocationSection?, mode: CoordMode, units: UnitSystem): StripReading {
        if (l == null || l.latitude == null || l.longitude == null) {
            return StripReading(null, Units.NONE, listOf("No position fix"), "POSITION", "GPS —", stale = false)
        }
        val ref = when { l.altitudeMslM != null -> "MSL"; l.altitudeM != null -> "ELLIPSOID"; else -> null }
        val height = Units.formatLength(l.altitudeMslM ?: l.altitudeM, units)
        val lines = when (mode) {
            CoordMode.DECIMAL -> listOf(deg(l.latitude, true), deg(l.longitude, false))
            else -> listOf(CoordFormat.format(mode, l.latitude, l.longitude))
        }
        val label = when (mode) {
            CoordMode.DECIMAL, CoordMode.DMS, CoordMode.DDM -> "WGS 84"
            CoordMode.UTM -> "UTM"
            CoordMode.MGRS -> "MGRS"
            CoordMode.MAIDENHEAD -> "MAIDENHEAD"
        }
        val age = l.fixAgeMs
        val stale = l.isLastKnown || (age != null && age > STALE_AFTER_MS)
        val acc = l.horizontalAccuracyM?.let { "±" + Units.formatLength(it, units) }
        val chip = when {
            l.isLastKnown -> "GPS last known" + (acc?.let { " $it" } ?: "")
            else -> "GPS " + (acc ?: "—") + (age?.let { " · " + ageText(it) } ?: "")
        }
        return StripReading(ref, height, lines, label, chip, stale)
    }

    /** 5 decimals is about 1 m on the ground, matching what a phone fix can honestly give. */
    private fun deg(v: Double, lat: Boolean): String {
        val hemi = if (lat) (if (v >= 0) "N" else "S") else (if (v >= 0) "E" else "W")
        return String.format(Locale.ROOT, "%.5f° %s", abs(v), hemi)
    }

    private fun ageText(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return if (s < 120) "$s s" else "${s / 60} min"
    }
}

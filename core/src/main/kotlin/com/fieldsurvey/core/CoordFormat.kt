package com.fieldsurvey.core

import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

object CoordFormat {
    fun decimal(lat: Double, lon: Double, decimals: Int = 6): String =
        String.format(Locale.ROOT, "%.${decimals}f, %.${decimals}f", lat, lon)

    fun dms(deg: Double, isLatitude: Boolean): String {
        val hemi = if (isLatitude) (if (deg >= 0) "N" else "S") else (if (deg >= 0) "E" else "W")
        val total = Math.round(abs(deg) * 3600.0 * 100.0)      // hundredths of an arc-second; integer maths avoids "60"
        val d = total / 360000L
        val m = (total % 360000L) / 6000L
        val s = (total % 6000L) / 100.0
        return String.format(Locale.ROOT, "%d°%02d'%05.2f\"%s", d, m, s, hemi)
    }

    fun dmsPair(lat: Double, lon: Double) = dms(lat, true) + " " + dms(lon, false)
}

/** WGS84 UTM (standard zones; the Norway/Svalbard exceptions are intentionally not applied). Snyder series. */
data class Utm(val zone: Int, val band: Char, val easting: Double, val northing: Double) {
    val isSouthern: Boolean get() = band < 'N'
    fun format(): String = "$zone$band ${Math.round(easting)}E ${Math.round(northing)}N"

    companion object {
        private const val A = 6378137.0
        private const val F = 1.0 / 298.257223563
        private const val K0 = 0.9996
        private const val BANDS = "CDEFGHJKLMNPQRSTUVWX"

        fun fromLatLon(lat: Double, lon: Double): Utm? {
            if (lat < -80.0 || lat > 84.0 || lat.isNaN() || lon.isNaN()) return null
            val lonN = ((lon + 180.0) % 360.0 + 360.0) % 360.0 - 180.0
            val zone = floor((lonN + 180.0) / 6.0).toInt() + 1
            val band = BANDS[minOf(floor((lat + 80.0) / 8.0).toInt(), BANDS.length - 1)]
            val lon0 = Math.toRadians((zone - 1) * 6.0 - 180.0 + 3.0)

            val e2 = F * (2 - F)
            val ep2 = e2 / (1 - e2)
            val phi = Math.toRadians(lat)
            val lam = Math.toRadians(lonN)
            val sinP = sin(phi); val cosP = cos(phi); val tanP = tan(phi)
            val nn = A / sqrt(1 - e2 * sinP * sinP)
            val t = tanP * tanP
            val c = ep2 * cosP * cosP
            val a = (lam - lon0) * cosP
            val e4 = e2 * e2; val e6 = e4 * e2
            val m = A * ((1 - e2 / 4 - 3 * e4 / 64 - 5 * e6 / 256) * phi -
                (3 * e2 / 8 + 3 * e4 / 32 + 45 * e6 / 1024) * sin(2 * phi) +
                (15 * e4 / 256 + 45 * e6 / 1024) * sin(4 * phi) -
                (35 * e6 / 3072) * sin(6 * phi))
            val a2 = a * a; val a3 = a2 * a; val a4 = a2 * a2; val a5 = a4 * a; val a6 = a4 * a2
            val x = K0 * nn * (a + (1 - t + c) * a3 / 6 + (5 - 18 * t + t * t + 72 * c - 58 * ep2) * a5 / 120)
            val y = K0 * (m + nn * tanP * (a2 / 2 + (5 - t + 9 * c + 4 * c * c) * a4 / 24 +
                (61 - 58 * t + t * t + 600 * c - 330 * ep2) * a6 / 720))
            return Utm(zone, band, 500000.0 + x, if (lat < 0) y + 10_000_000.0 else y)
        }
    }
}

enum class UnitSystem { METRIC, IMPERIAL }
enum class GradeMode { DEGREES, PERCENT }

object Units {
    private const val FT_PER_M = 1.0 / 0.3048
    const val NONE = "—"

    fun metersToFeet(m: Double) = m * FT_PER_M

    fun formatLength(m: Double?, system: UnitSystem): String = when {
        m == null -> NONE
        system == UnitSystem.METRIC -> "${Math.round(m)} m"
        else -> "${Math.round(metersToFeet(m))} ft"
    }

    /** Rounds to one decimal first so tiny negative values print "+0.0", never "-0.0". */
    private fun tenth(v: Double): Double = Math.round(v * 10.0) / 10.0

    fun formatElevation(deg: Double?, mode: GradeMode): String = when {
        deg == null -> NONE
        mode == GradeMode.DEGREES -> String.format(Locale.ROOT, "%+.1f°", tenth(deg))
        else -> String.format(Locale.ROOT, "%+.1f%%", tenth(Angles.gradePercent(deg)))
    }

    fun formatBearing(deg: Double?): String {
        if (deg == null) return NONE
        var r = Math.round(Angles.normalize360(deg) * 10.0) / 10.0
        if (r >= 360.0) r = 0.0
        return String.format(Locale.ROOT, "%.1f°", r)
    }
}

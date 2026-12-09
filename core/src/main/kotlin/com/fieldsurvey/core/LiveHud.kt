package com.fieldsurvey.core

import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.tan

/**
 * Optional extra lines for the LIVE camera HUD. All are off by default (the default HUD stays under a quarter of the screen,
 * see [HudCoverage]). They are drawn on the live preview only: saved photos and HUD copies keep their own overlay settings.
 * Declaration order is the order lines appear. Names are stored in preferences: rename = migration.
 */
enum class LiveHudItem(val label: String, val blurb: String, val panelLines: Int, val panelChars: Int, val needsMagnetometer: Boolean = false) {
    MAG_WARNING("Magnetic interference", "Warns when the compass field is abnormal (metal, vehicles, power lines), so the bearing may be wrong.", 1, 42, needsMagnetometer = true),
    GPS_STATUS("GPS status", "Accuracy, how old the fix is, and satellites used / in view.", 1, 40),
    TRAVEL("Speed and heading of travel", "Walking speed and direction from GPS.", 1, 34),
    RETURN_TO("Return to last photo / guided marker", "Distance, bearing and the turn needed to get back.", 1, 42),
    CLOCK("Clock", "Local time and UTC.", 1, 38),
    SIGHT_SLOPE("Sight slope", "Slope of the line of sight at the crosshair, as % and degrees (calculated from the elevation angle).", 1, 34),
    LEVEL_READOUT("Big level readout", "Large pitch and roll numbers that turn green when level, for setting up on a tripod.", 0, 0),
    GRID_REF("Grid reference", "MGRS (or UTM when MGRS is already your coordinate format).", 1, 34),
    SUN_MOON("Sun and Moon bearing", "Where the Sun and Moon are, as text (calculated from clock and GPS).", 2, 42),
    DEBUG("HUD rate (debug)", "HUD frames per second and the sensor rate: shows what the tracking mode achieves on this phone.", 1, 44);

    companion object {
        fun encode(items: Set<LiveHudItem>): String = values().filter { it in items }.joinToString("|") { it.name }
        fun parse(text: String?): Set<LiveHudItem> =
            text.orEmpty().split('|').mapNotNull { n -> values().firstOrNull { it.name == n } }.toSet()
    }
}

/** A place to head back to: the last photo or the guided marker. */
data class ReturnPoint(val label: String, val latitude: Double, val longitude: Double)

/** Everything the extra HUD lines need. Null means "not available", and the line says so instead of guessing. */
data class LiveHudInputs(
    val nowMs: Long, val utcOffsetMinutes: Int,
    val latitude: Double?, val longitude: Double?,
    val accuracyM: Double?, val fixAgeMs: Long?, val satsUsed: Int?, val satsVisible: Int?,
    val speedMps: Double?, val courseDeg: Double?,
    val magneticFieldUt: Double?,
    val trueBearingDeg: Double?, val elevationDeg: Double?, val rollDeg: Double?,
    val returnPoint: ReturnPoint?,
    val hudFps: Double?, val sensorHz: Double?, val sensorAgeMs: Long?,
    val units: UnitSystem, val coordMode: CoordMode,
)

data class LiveHudLine(val text: String, val warn: Boolean = false)
data class LevelReadout(val pitch: String, val roll: String, val level: Boolean)

object LiveHud {
    /** Earth's field is 25-65 µT everywhere on the surface; outside about 20-75 something nearby is distorting it. */
    private const val NORMAL_LOW = 25.0; private const val NORMAL_HIGH = 65.0
    private const val CAUTION_LOW = 20.0; private const val CAUTION_HIGH = 75.0
    private const val POOR_ACCURACY_M = 20.0; private const val OLD_FIX_MS = 10_000L
    private const val MOVING_MPS = 0.5
    private const val LEVEL_DEG = 0.5

    fun lines(items: Set<LiveHudItem>, i: LiveHudInputs): List<LiveHudLine> {
        val out = ArrayList<LiveHudLine>()
        for (it in LiveHudItem.values()) {
            if (it !in items) continue
            when (it) {
                LiveHudItem.MAG_WARNING -> out += magnetic(i)
                LiveHudItem.GPS_STATUS -> out += gps(i)
                LiveHudItem.TRAVEL -> out += travel(i)
                LiveHudItem.RETURN_TO -> out += returnTo(i)
                LiveHudItem.CLOCK -> out += clock(i)
                LiveHudItem.SIGHT_SLOPE -> out += slope(i)
                LiveHudItem.LEVEL_READOUT -> {}                      // drawn large by the screen, see [level]
                LiveHudItem.GRID_REF -> out += grid(i)
                LiveHudItem.SUN_MOON -> out += sunMoon(i)
                LiveHudItem.DEBUG -> out += debug(i)
            }
        }
        return out
    }

    fun level(items: Set<LiveHudItem>, i: LiveHudInputs): LevelReadout? {
        if (LiveHudItem.LEVEL_READOUT !in items) return null
        val e = i.elevationDeg; val r = i.rollDeg
        return LevelReadout(Units.formatElevation(e, GradeMode.DEGREES), Units.formatElevation(r, GradeMode.DEGREES),
            level = e != null && r != null && abs(e) <= LEVEL_DEG && abs(r) <= LEVEL_DEG)
    }

    private fun magnetic(i: LiveHudInputs): LiveHudLine {
        val f = i.magneticFieldUt ?: return LiveHudLine("Magnetic field: no reading", warn = true)
        val v = Math.round(f)
        return when {
            f in NORMAL_LOW..NORMAL_HIGH -> LiveHudLine("Magnetic field $v µT (normal)")
            f in CAUTION_LOW..CAUTION_HIGH -> LiveHudLine("Magnetic field $v µT: check for metal nearby", warn = true)
            else -> LiveHudLine("Magnetic interference? $v µT (Earth is 25-65): bearing may be wrong", warn = true)
        }
    }

    private fun gps(i: LiveHudInputs): LiveHudLine {
        if (i.latitude == null || i.accuracyM == null && i.fixAgeMs == null) return LiveHudLine("GPS: no fix", warn = true)
        val parts = ArrayList<String>()
        i.accuracyM?.let { parts += "±" + Units.formatLength(it, i.units) }
        i.fixAgeMs?.let { parts += "fix " + age(it) + " old" }
        if (i.satsUsed != null && i.satsVisible != null) parts += "${i.satsUsed}/${i.satsVisible} sats"
        else if (i.satsUsed != null) parts += "${i.satsUsed} sats"
        val warn = (i.accuracyM ?: 0.0) > POOR_ACCURACY_M || (i.fixAgeMs ?: 0L) > OLD_FIX_MS
        return LiveHudLine("GPS " + parts.joinToString(" · "), warn)
    }

    private fun age(ms: Long): String = when {
        ms < 10_000 -> String.format(Locale.ROOT, "%.1f s", ms / 1000.0)
        ms < 60_000 -> "${ms / 1000} s"
        else -> "${ms / 60_000} min"
    }

    private fun travel(i: LiveHudInputs): LiveHudLine {
        val s = i.speedMps ?: return LiveHudLine("Travel: no speed from GPS")
        if (s < MOVING_MPS) return LiveHudLine("Travel: stationary")
        val speed = if (i.units == UnitSystem.METRIC) String.format(Locale.ROOT, "%.1f km/h", s * 3.6) else String.format(Locale.ROOT, "%.1f mph", s * 2.2369363)
        val c = i.courseDeg
        return LiveHudLine("Travel $speed" + (c?.let { " ${Math.round(Angles.normalize360(it)) % 360}° ${Angles.cardinal16(it)}" } ?: ""))
    }

    private fun returnTo(i: LiveHudInputs): LiveHudLine {
        val p = i.returnPoint ?: return LiveHudLine("Return: nothing to return to yet")
        val lat = i.latitude; val lon = i.longitude
        if (lat == null || lon == null) return LiveHudLine("Return to ${p.label}: waiting for GPS", warn = true)
        val (d, b) = Geo.distanceBearing(lat, lon, p.latitude, p.longitude)
        val turn = i.trueBearingDeg?.let { var t = (b - it) % 360.0; if (t > 180) t -= 360; if (t < -180) t += 360; t }
        return LiveHudLine("To ${p.label} ${Units.formatLength(d, i.units)} ${Math.round(b) % 360}° ${Angles.cardinal8(b)}" +
            (turn?.let { " (turn ${Math.round(abs(it))}° ${if (it >= 0) "R" else "L"})" } ?: ""))
    }

    private fun clock(i: LiveHudInputs): LiveHudLine {
        fun hms(ms: Long): String { val s = floor(ms / 1000.0).toLong().let { ((it % 86_400) + 86_400) % 86_400 }; return String.format(Locale.ROOT, "%02d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60) }
        val off = i.utcOffsetMinutes; val a = abs(off)
        val zone = String.format(Locale.ROOT, "UTC%s%02d:%02d", if (off < 0) "-" else "+", a / 60, a % 60)
        return LiveHudLine("${hms(i.nowMs + off * 60_000L)} ($zone) · UTC ${hms(i.nowMs)}")
    }

    private fun slope(i: LiveHudInputs): LiveHudLine {
        val e = i.elevationDeg ?: return LiveHudLine("Sight slope " + Units.NONE)
        if (abs(e) >= 89.0) return LiveHudLine("Sight slope steeper than ${if (e < 0) "-" else "+"}5700% (near vertical) calc.")
        return LiveHudLine("Sight slope " + Units.formatElevation(e, GradeMode.PERCENT) + " (" + Units.formatElevation(e, GradeMode.DEGREES) + ") calc.")
    }

    private fun grid(i: LiveHudInputs): LiveHudLine {
        val lat = i.latitude; val lon = i.longitude
        if (lat == null || lon == null) return LiveHudLine("Grid " + Units.NONE)
        return if (i.coordMode == CoordMode.MGRS) LiveHudLine("UTM " + (Utm.fromLatLon(lat, lon)?.format() ?: Units.NONE))
        else LiveHudLine("MGRS " + (Mgrs.format(lat, lon) ?: Units.NONE))
    }

    private fun sunMoon(i: LiveHudInputs): List<LiveHudLine> {
        val lat = i.latitude; val lon = i.longitude
        if (lat == null || lon == null) return listOf(LiveHudLine("Sun/Moon needs GPS", warn = true))
        return Celestial.positions(i.nowMs, lat, lon, includePlanets = false).map { b ->
            val az = "${Math.round(Angles.normalize360(b.azimuthDeg)) % 360}° ${Angles.cardinal16(b.azimuthDeg)}"
            val el = if (b.elevationDeg > 0.0) "${Math.round(b.elevationDeg)}° up" else "below horizon"
            LiveHudLine("${b.name} $az, $el (calc.)")
        }
    }

    private fun debug(i: LiveHudInputs): LiveHudLine {
        val fps = i.hudFps?.let { Math.round(it).toString() } ?: Units.NONE
        val hz = i.sensorHz?.let { Math.round(it).toString() } ?: Units.NONE
        return LiveHudLine("HUD $fps fps · sensor $hz Hz" + (i.sensorAgeMs?.let { " · sample $it ms old" } ?: ""))
    }
}

/**
 * Rough share of a portrait phone screen the HUD text, heading tape and extra lines cover, so Settings can show it and the default
 * can be held to [TARGET_PERCENT]. An ESTIMATE from typical line lengths (12 sp monospace); the thin horizon, ladder and reticle lines are not counted.
 * Title, notes and the calibration note only appear when set, so they are not counted either.
 */
object HudCoverage {
    const val TARGET_PERCENT = 25.0
    private const val CHAR_DP = 7.2; private const val PAD_W = 16.0; private const val LINE_DP = 15.0; private const val PAD_H = 10.0
    private const val PANEL_MAX_DP = 420.0; private const val SIDE_MARGIN_DP = 12.0
    private const val CHIPS_W = 100.0; private const val CHIPS_H = 64.0
    private const val TAPE_H = 36.0
    private const val LEVEL_W = 150.0; private const val LEVEL_H = 76.0

    private fun chars(f: HudField): Int = when (f) {
        HudField.LOCATION -> 20; HudField.BEARING -> 27; HudField.ELEVATION -> 17; HudField.ROLL -> 12; HudField.ALTITUDE -> 21
        HudField.GPS_ACCURACY -> 20; HudField.COMPASS_ACCURACY -> 22; HudField.DATE_TIME -> 32; HudField.LENS -> 38
        HudField.TITLE, HudField.NOTES, HudField.CALIBRATION -> 0
    }

    fun percent(style: OverlayConfig, items: Set<LiveHudItem>, tape: Boolean, widthDp: Double = 360.0, heightDp: Double = 800.0): Double {
        val lineChars = ArrayList<Int>()
        HudOrder.shownFields(style).map { chars(it) }.filter { it > 0 }.forEach { lineChars += it }
        for (it in items) repeat(it.panelLines) { _ -> lineChars += it.panelChars }
        val cap = minOf(PANEL_MAX_DP, widthDp - SIDE_MARGIN_DP - CHIPS_W)
        val inner = cap - PAD_W
        var rows = 0; var widest = 0.0
        for (c in lineChars) {
            val px = c * CHAR_DP
            rows += maxOf(1, Math.ceil(px / inner).toInt())
            widest = maxOf(widest, minOf(px, inner))
        }
        val panel = if (rows == 0) 0.0 else (widest + PAD_W) * (rows * LINE_DP + PAD_H)
        val level = if (LiveHudItem.LEVEL_READOUT in items) LEVEL_W * LEVEL_H else 0.0
        val tapeArea = if (tape) widthDp * TAPE_H else 0.0
        val chips = CHIPS_W * CHIPS_H
        return (100.0 * (panel + level + tapeArea + chips) / (widthDp * heightDp)).coerceIn(0.0, 100.0)
    }
}

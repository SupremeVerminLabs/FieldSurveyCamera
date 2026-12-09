package com.fieldsurvey.core

import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.tan

/** Every switchable part of the saved-photo HUD, text and graphics. A photo can carry its own set (UserSection.hudElements). */
enum class HudElement(val label: String, val graphic: Boolean = false) {
    TITLE("Title"), LOCATION("GPS position"), BEARING("Bearing"), CARDINAL("Bearing: cardinal (N, NE…)"), NORTH_REF("Bearing: north reference"),
    ELEVATION("Elevation angle"), ROLL("Roll"), ALTITUDE("Altitude"), GPS_ACCURACY("GPS accuracy"), COMPASS_ACCURACY("Compass accuracy"),
    DATE_TIME("Date and time"), CALIBRATION("Calibration note"), NOTES("Notes"), LENS("Lens, zoom, FOV"),
    CROSSHAIR("Crosshair", true), HEADING_TAPE("Compass heading tape", true), HORIZON("Horizon line", true), PITCH_LADDER("Pitch ladder", true),
    MARKER_PINS("Marker pins (AR)", true), SKY_PINS("Sun, Moon, planets (calculated)", true), GRID("Thirds grid", true),
}

object HudElements {
    fun of(c: OverlayConfig): Set<HudElement> = buildSet {
        if (c.showTitle) add(HudElement.TITLE); if (c.showLatLon) add(HudElement.LOCATION); if (c.showBearing) add(HudElement.BEARING)
        if (c.showCardinal) add(HudElement.CARDINAL); if (c.showNorthRef) add(HudElement.NORTH_REF); if (c.showElevation) add(HudElement.ELEVATION)
        if (c.showRoll) add(HudElement.ROLL); if (c.showAltitude) add(HudElement.ALTITUDE); if (c.showGpsAccuracy) add(HudElement.GPS_ACCURACY)
        if (c.showCompassAccuracy) add(HudElement.COMPASS_ACCURACY); if (c.showDateTime) add(HudElement.DATE_TIME)
        if (c.showCalibrationNote) add(HudElement.CALIBRATION); if (c.showNotes) add(HudElement.NOTES); if (c.showCrosshair) add(HudElement.CROSSHAIR)
        if (c.showHeadingTape) add(HudElement.HEADING_TAPE); if (c.showHorizon) add(HudElement.HORIZON); if (c.showPitchLadder) add(HudElement.PITCH_LADDER)
        if (c.showMarkerPins) add(HudElement.MARKER_PINS); if (c.showSkyPins) add(HudElement.SKY_PINS); if (c.showGrid) add(HudElement.GRID)
        if (c.showLens) add(HudElement.LENS)
    }

    /** [c] with exactly the elements in [e] switched on; look settings (colours, sizes, units, order) are kept. */
    fun apply(c: OverlayConfig, e: Set<HudElement>): OverlayConfig = c.copy(
        showTitle = HudElement.TITLE in e, showLatLon = HudElement.LOCATION in e, showBearing = HudElement.BEARING in e,
        showCardinal = HudElement.CARDINAL in e, showNorthRef = HudElement.NORTH_REF in e, showElevation = HudElement.ELEVATION in e,
        showRoll = HudElement.ROLL in e, showAltitude = HudElement.ALTITUDE in e, showGpsAccuracy = HudElement.GPS_ACCURACY in e,
        showCompassAccuracy = HudElement.COMPASS_ACCURACY in e, showDateTime = HudElement.DATE_TIME in e, showCalibrationNote = HudElement.CALIBRATION in e,
        showNotes = HudElement.NOTES in e, showCrosshair = HudElement.CROSSHAIR in e, showHeadingTape = HudElement.HEADING_TAPE in e,
        showHorizon = HudElement.HORIZON in e, showPitchLadder = HudElement.PITCH_LADDER in e, showMarkerPins = HudElement.MARKER_PINS in e,
        showSkyPins = HudElement.SKY_PINS in e, showGrid = HudElement.GRID in e, showLens = HudElement.LENS in e,
    )

    /** The style as it applies to this photo: the photo's own element set wins when it has one. */
    fun effective(r: CaptureRecord, c: OverlayConfig): OverlayConfig = r.user.hudElements?.let { apply(c, it) } ?: c

    fun parse(names: List<String>): Set<HudElement> = names.mapNotNull { n -> HudElement.values().firstOrNull { it.name == n } }.toSet()
}

/** What the AR parts of a saved overlay need besides the photo's record. [sky] null = calculate from the photo's time and place. */
data class OverlayExtras(val markers: List<Marker> = emptyList(), val rangeLimits: RangeLimits = RangeLimits(), val sky: List<SkyBody>? = null)

data class PlanPoint(val x: Double, val y: Double)
data class LadderMark(val x: Double, val y: Double, val halfLenPx: Double, val label: String?, val rotationDeg: Double)
data class TapeTick(val x: Double, val major: Boolean, val label: String?)
data class TapePlan(val heightPx: Double, val ticks: List<TapeTick>, val centerLabel: String, val marks: List<Pair<Double, PinKind>>)
enum class PinKind { MARKER, MARKER_NO_HEIGHT, SKY }
data class PinPlan(val x: Double, val y: Double, val label: String, val kind: PinKind)

/** AR graphics for a saved photo, in upright-image pixels. Everything is CALCULATED from the record; nothing is re-measured. */
data class OverlayGraphics(
    val horizon: List<PlanPoint>, val ladder: List<LadderMark>, val tape: TapePlan?, val pins: List<PinPlan>, val grid: Boolean,
    val strokePx: Double, val labelPx: Double,
)

object OverlayAr {
    fun wantsGraphics(c: OverlayConfig) = c.showHeadingTape || c.showHorizon || c.showPitchLadder || c.showMarkerPins || c.showSkyPins || c.showGrid

    /** (graphics or null, reason text when some requested AR part could not be drawn). */
    fun compute(r: CaptureRecord, c: OverlayConfig, uw: Int, uh: Int, extras: OverlayExtras): Pair<OverlayGraphics?, String?> {
        if (!wantsGraphics(c)) return null to null
        val short = min(uw, uh).toDouble()
        val stroke = maxOf(1.0, short * 0.003); val labelPx = maxOf(10.0, short * 0.024)
        val h = r.camera.horizontalFovDeg; val v = r.camera.verticalFovDeg
        val needsPose = c.showHeadingTape || c.showHorizon || c.showPitchLadder || c.showMarkerPins || c.showSkyPins
        if (needsPose && (h == null || v == null)) {
            return (if (c.showGrid) OverlayGraphics(emptyList(), emptyList(), null, emptyList(), true, stroke, labelPx) else null) to
                "AR overlay unavailable: no field of view recorded for this photo"
        }
        val e = r.orientation.elevationCorrectedDeg
        val roll = r.orientation.rollCorrectedDeg
        val tb = r.orientation.trueBearingCorrectedDeg?.takeIf { r.orientation.bearingStatus == BearingStatus.MEASURED.name }
        val missing = ArrayList<String>()
        fun px(uv: Pair<Double, Double>) = PlanPoint(uw / 2.0 + uv.first * uw / 2.0, uh / 2.0 - uv.second * uh / 2.0)
        fun inside(uv: Pair<Double, Double>) = abs(uv.first) <= 1.0 && abs(uv.second) <= 1.0

        // horizon and ladder need elevation and roll (roll is undefined near vertical)
        val horizon = ArrayList<PlanPoint>(); val ladder = ArrayList<LadderMark>()
        if ((c.showHorizon || c.showPitchLadder) && h != null && v != null) {
            if (e == null || roll == null) missing += "horizon (camera near vertical)"
            else {
                if (c.showHorizon) ScreenMapping.horizon(e, roll, h, v).forEach { horizon += px(it) }
                if (c.showPitchLadder) {
                    var a = -90
                    while (a <= 90) {
                        if (a != 0) ScreenMapping.pitchMark(0.0, e, roll, h, v, a.toDouble())?.takeIf { abs(it.second) < 0.9 && abs(it.first) < 1.0 }?.let { m ->
                            val p = px(m)
                            ladder += LadderMark(p.x, p.y, if (a % 10 == 0) uw * 0.06 else uw * 0.03, if (a % 10 == 0) String.format(Locale.ROOT, "%+d", a) else null, -roll)
                        }
                        a += 5
                    }
                }
            }
        }

        // tape and pins need a measured TRUE bearing
        val pose = if (tb != null && e != null && h != null && v != null) Triple(tb, e, roll ?: 0.0) else null
        if (pose == null && (c.showHeadingTape || c.showMarkerPins || c.showSkyPins)) missing += "compass tape and pins (no measured true bearing)"
        val pins = ArrayList<PinPlan>(); val tapeMarks = ArrayList<Pair<Double, PinKind>>()
        val lat = r.location.latitude; val lon = r.location.longitude
        val halfTan = h?.let { tan(Math.toRadians(it / 2)) }
        fun tapeX(az: Double): Double? {
            val b = pose?.first ?: return null
            var d = (az - b) % 360.0; if (d > 180) d -= 360; if (d < -180) d += 360
            if (abs(d) >= 89.0) return null
            val u = tan(Math.toRadians(d)) / halfTan!!
            return if (abs(u) <= 1.0) uw / 2.0 + u * uw / 2.0 else null
        }
        if (pose != null && (c.showMarkerPins || c.showSkyPins)) {
            if (lat == null || lon == null) missing += "pins (no GPS position)"
            else {
                if (c.showMarkerPins) for (m in extras.markers) {
                    val la = MarkerMath.lookAngle(lat, lon, r.location.altitudeMslM, m.latitude, m.longitude, m.altitudeMslM)
                    if (!extras.rangeLimits.isVisible(m, la.distanceM, false)) continue
                    val kind = if (la.elevationDeg == null) PinKind.MARKER_NO_HEIGHT else PinKind.MARKER
                    tapeX(la.bearingDeg)?.let { tapeMarks += it to kind }
                    val uv = ViewGeometry.project(pose.first, pose.second, pose.third, h!!, v!!, la.bearingDeg, la.elevationDeg ?: 0.0) ?: continue
                    if (!inside(uv)) continue
                    val p = px(uv)
                    pins += PinPlan(p.x, p.y, "${m.name} ${distance(la.distanceM, c.unitSystem)}" + if (la.elevationDeg == null) " (no height)" else "", kind)
                }
                if (c.showSkyPins) {
                    val bodies = extras.sky ?: Celestial.positions(r.time.epochMs, lat, lon, includePlanets = true)
                    for (b in bodies) {
                        if (b.elevationDeg <= -1.0) continue
                        tapeX(b.azimuthDeg)?.let { tapeMarks += it to PinKind.SKY }
                        val uv = ViewGeometry.project(pose.first, pose.second, pose.third, h!!, v!!, b.azimuthDeg, b.elevationDeg) ?: continue
                        if (!inside(uv)) continue
                        val p = px(uv)
                        pins += PinPlan(p.x, p.y, "${b.name} (calc) ${Math.round(b.elevationDeg)}°", PinKind.SKY)
                    }
                }
            }
        }

        val tape = if (c.showHeadingTape && pose != null) {
            val b = pose.first
            val halfSpan = Math.toDegrees(kotlin.math.atan(halfTan!!))
            val ticks = ArrayList<TapeTick>()
            var deg = floor((b - halfSpan) / 5.0) * 5.0
            while (deg <= b + halfSpan + 1e-9) {
                tapeX(deg)?.let { x ->
                    val n = Angles.normalize360(deg).let { if (it >= 359.5) 0.0 else it }
                    val major = Math.round(n) % 15 == 0L
                    val label = if (!major) null else if (Math.round(n) % 45 == 0L) Angles.cardinal16(n) else "${Math.round(n)}"
                    ticks += TapeTick(x, major, label)
                }
                deg += 5.0
            }
            TapePlan(labelPx * 2.8, ticks, Units.formatBearing(b) + " T " + Angles.cardinal16(b), tapeMarks)
        } else null

        val any = horizon.isNotEmpty() || ladder.isNotEmpty() || tape != null || pins.isNotEmpty() || c.showGrid ||
            (pose != null && (c.showMarkerPins || c.showSkyPins))
        val g = if (any) OverlayGraphics(horizon, ladder, tape, pins, c.showGrid, stroke, labelPx) else null
        return g to missing.takeIf { it.isNotEmpty() }?.joinToString("; ", prefix = "AR overlay: no ")
    }

    fun distance(m: Double, u: UnitSystem): String = when (u) {
        // switch on the ROUNDED value, so 999.7 m reads "1.00 km", never "1000 m"
        UnitSystem.METRIC -> if (Math.round(m) < 1000) "${Math.round(m)} m" else String.format(Locale.ROOT, "%.2f km", m / 1000)
        UnitSystem.IMPERIAL -> if (Math.round(Units.metersToFeet(m)) < 1320) "${Math.round(Units.metersToFeet(m))} ft" else String.format(Locale.ROOT, "%.2f mi", m / 1609.344)
    }
}

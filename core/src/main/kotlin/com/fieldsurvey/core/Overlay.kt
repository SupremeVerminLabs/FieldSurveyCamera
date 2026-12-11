package com.fieldsurvey.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlin.math.max
import kotlin.math.min

enum class NorthReference { TRUE, MAGNETIC }
enum class CoordMode { DECIMAL, DMS, DDM, UTM, MGRS, MAIDENHEAD }
enum class OverlayPlacement { TOP_LEFT, TOP_CENTER, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_CENTER, BOTTOM_RIGHT }

/** One HUD text line. Declaration order is the default order. Names are stored in JSON: rename = migration. */
enum class HudField(val label: String) {
    TITLE("Title"), LOCATION("GPS position"), BEARING("Bearing"), ELEVATION("Elevation"), ROLL("Roll"), ALTITUDE("Altitude"),
    GPS_ACCURACY("GPS accuracy"), COMPASS_ACCURACY("Compass accuracy"), DATE_TIME("Date and time"), CALIBRATION("Calibration note"), NOTES("Notes"), LENS("Lens, zoom, FOV"),
}

/**
 * Line order for the HUD. An order may be partial (only the fields someone moved): [resolve] puts those first and the rest after
 * in the default order, so new fields added in later versions always appear. Order never changes WHICH fields show.
 */
object HudOrder {
    fun resolve(partial: List<HudField>?): List<HudField> {
        val seen = LinkedHashSet<HudField>()
        partial?.forEach { seen += it }
        HudField.values().forEach { seen += it }
        return seen.toList()
    }

    /** Swap [f] with its neighbour ([delta] -1 = up, +1 = down); unchanged at either end. */
    fun move(order: List<HudField>, f: HudField, delta: Int): List<HudField> = moveAmong(order, order, f, delta)

    /** Like [move] but the neighbour is the next field in [visible], so moving past hidden fields takes one tap. */
    fun moveAmong(order: List<HudField>, visible: Collection<HudField>, f: HudField, delta: Int): List<HudField> {
        val full = resolve(order)
        val shown = full.filter { it in visible || it == f }
        val i = shown.indexOf(f); val j = i + delta
        if (i < 0 || j < 0 || j >= shown.size) return full
        val other = shown[j]
        return full.toMutableList().also { val a = it.indexOf(f); val b = it.indexOf(other); it[a] = other; it[b] = f }
    }

    fun toTop(order: List<HudField>, f: HudField): List<HudField> = listOf(f) + resolve(order).filter { it != f }

    /** Fields the style switches on (whether a line actually appears also depends on the photo, e.g. an empty title). */
    fun shownFields(c: OverlayConfig): Set<HudField> = buildSet {
        if (c.showTitle) add(HudField.TITLE)
        if (c.showLatLon) add(HudField.LOCATION)
        if (c.showBearing) add(HudField.BEARING)
        if (c.showElevation) add(HudField.ELEVATION)
        if (c.showRoll) add(HudField.ROLL)
        if (c.showAltitude) add(HudField.ALTITUDE)
        if (c.showGpsAccuracy) add(HudField.GPS_ACCURACY)
        if (c.showCompassAccuracy) add(HudField.COMPASS_ACCURACY)
        if (c.showDateTime) add(HudField.DATE_TIME)
        if (c.showCalibrationNote) add(HudField.CALIBRATION)
        if (c.showNotes) add(HudField.NOTES)
        if (c.showLens) add(HudField.LENS)
    }

    fun parse(names: List<String>): List<HudField> = names.mapNotNull { n -> HudField.values().firstOrNull { it.name == n } }.distinct()
}

/** What to draw and how. Size values are fractions of the upright image's SHORTER side so they scale with any resolution. */
data class OverlayConfig(
    val name: String = "Custom",
    val showCrosshair: Boolean = false,
    val showBearing: Boolean = false, val showCardinal: Boolean = false, val showNorthRef: Boolean = false,
    val showElevation: Boolean = false, val showRoll: Boolean = false,
    val showLatLon: Boolean = false, val showAltitude: Boolean = false, val showGpsAccuracy: Boolean = false, val showCompassAccuracy: Boolean = false,
    val showDateTime: Boolean = false, val showTitle: Boolean = false, val showNotes: Boolean = false, val showCalibrationNote: Boolean = false,
    /** AR graphics burned into the saved copy (calculated from the record): compass tape, horizon, pitch ladder, pins, grid. */
    val showHeadingTape: Boolean = false, val showHorizon: Boolean = false, val showPitchLadder: Boolean = false,
    val showMarkerPins: Boolean = false, val showSkyPins: Boolean = false, val showGrid: Boolean = false,
    /** Optional line: lens, effective zoom and horizontal field of view. */
    val showLens: Boolean = false,
    val northReference: NorthReference = NorthReference.TRUE,
    val coordinateMode: CoordMode = CoordMode.DECIMAL,
    val unitSystem: UnitSystem = UnitSystem.METRIC,
    val gradeMode: GradeMode = GradeMode.DEGREES,
    val textSizeFraction: Double = 0.03,
    val textColorArgb: Int = 0xFFFFFFFF.toInt(),
    val textOpacity: Double = 1.0,
    val placement: OverlayPlacement = OverlayPlacement.BOTTOM_LEFT,
    val backgroundShading: Boolean = true,
    val backgroundOpacity: Double = 0.5,
    val crosshairSizeFraction: Double = 0.06,
    val crosshairColorArgb: Int = 0xFFFFFF00.toInt(),
    val crosshairThicknessFraction: Double = 0.002,
    /** Line order for this style; empty = default. A photo's own order (UserSection.hudOrder) overrides it. */
    val fieldOrder: List<HudField> = emptyList(),
) {
    val isOriginal: Boolean get() = !(showCrosshair || showBearing || showCardinal || showNorthRef || showElevation || showRoll || showLatLon ||
        showAltitude || showGpsAccuracy || showCompassAccuracy || showDateTime || showTitle || showNotes || showCalibrationNote ||
        showHeadingTape || showHorizon || showPitchLadder || showMarkerPins || showSkyPins || showGrid || showLens)
}

object OverlayPresets {
    val ORIGINAL = OverlayConfig(name = "Original")
    val MINIMAL = OverlayConfig(name = "Minimal", showBearing = true, showCardinal = true, showNorthRef = true, showElevation = true)
    val SURVEY = OverlayConfig(name = "Survey", showLatLon = true, showBearing = true, showCardinal = true, showNorthRef = true,
        showElevation = true, showAltitude = true, showDateTime = true, showCalibrationNote = true)
    val DETAILED = OverlayConfig(name = "Detailed", showCrosshair = true, showBearing = true, showCardinal = true, showNorthRef = true, showElevation = true,
        showRoll = true, showLatLon = true, showAltitude = true, showGpsAccuracy = true, showCompassAccuracy = true, showDateTime = true,
        showTitle = true, showNotes = true, showCalibrationNote = true)
    /** Everything on: all text plus the full AR overlay. ORIGINAL is the other end (nothing). */
    val FULL_AR = DETAILED.copy(name = "Full AR", showHeadingTape = true, showHorizon = true, showPitchLadder = true,
        showMarkerPins = true, showSkyPins = true, showGrid = true, showLens = true)
    val ALL = listOf(ORIGINAL, MINIMAL, SURVEY, DETAILED, FULL_AR)
}

object OverlayColors {
    fun alphaByte(opacity: Double): Int = Math.round(opacity.coerceIn(0.0, 1.0) * 255.0).toInt()
    fun withOpacity(argb: Int, opacity: Double): Int = (alphaByte(opacity) shl 24) or (argb and 0x00FFFFFF)
}

object AgeFormat {
    fun short(ms: Long): String = when {
        ms < 60_000L -> "${ms / 1000}s"
        ms < 3_600_000L -> "${ms / 60_000L}m"
        ms < 48 * 3_600_000L -> "${ms / 3_600_000L}h"
        else -> "${ms / 86_400_000L}d"
    }
}

data class CrosshairPlan(
    /** Centre in UPRIGHT image coordinates (after applying EXIF orientation), pixels. */
    val centerX: Double, val centerY: Double,
    /** Same point in the STORED (un-rotated) bitmap coordinates. */
    val storedCenterX: Double, val storedCenterY: Double,
    val halfSizePx: Double, val thicknessPx: Double, val colorArgb: Int,
)

/**
 * Everything the platform renderer needs: all text content decided here (pure, tested), all sizes in upright-image pixels.
 * The renderer rotates the stored bitmap to upright, wraps text to [maxTextWidthPx], draws, and writes a NEW file.
 */
data class OverlayPlan(
    val uprightWidth: Int, val uprightHeight: Int,
    val lines: List<String>,
    val textSizePx: Double, val lineSpacingPx: Double, val marginPx: Double, val maxTextWidthPx: Double,
    val placement: OverlayPlacement,
    val textColorArgb: Int, val backgroundArgb: Int?,
    val crosshair: CrosshairPlan?,
    val graphics: OverlayGraphics? = null,
) {
    val isEmpty: Boolean get() = lines.isEmpty() && crosshair == null && graphics == null
}

object OverlayLayout {
    fun compute(r: CaptureRecord, c0: OverlayConfig, storedWidth: Int, storedHeight: Int, exifOrientation: Int, extras: OverlayExtras = OverlayExtras()): OverlayPlan {
        val c = HudElements.effective(r, c0)
        val (uw, uh) = ExifOrientation.uprightSize(storedWidth, storedHeight, exifOrientation)
        val short = min(uw, uh).toDouble()
        val textSize = max(12.0, short * c.textSizeFraction)
        val margin = textSize * 0.6

        val cross = if (c.showCrosshair) {
            val cx = uw / 2.0; val cy = uh / 2.0
            val (sx, sy) = ExifOrientation.uprightToStored(cx, cy, storedWidth.toDouble(), storedHeight.toDouble(), exifOrientation)
            CrosshairPlan(cx, cy, sx, sy, short * c.crosshairSizeFraction / 2.0, max(1.0, short * c.crosshairThicknessFraction),
                OverlayColors.withOpacity(c.crosshairColorArgb, 1.0))
        } else null

        val (graphics, arNote) = OverlayAr.compute(r, c, uw, uh, extras)
        return OverlayPlan(
            uprightWidth = uw, uprightHeight = uh, lines = lines(r, c) + listOfNotNull(arNote),
            textSizePx = textSize, lineSpacingPx = textSize * 1.25, marginPx = margin, maxTextWidthPx = uw - 2 * margin,
            placement = c.placement,
            textColorArgb = OverlayColors.withOpacity(c.textColorArgb, c.textOpacity),
            backgroundArgb = if (c.backgroundShading) OverlayColors.withOpacity(0xFF000000.toInt(), c.backgroundOpacity) else null,
            crosshair = cross, graphics = graphics,
        )
    }

    /** Prefers mean-sea-level height; an ellipsoid-only value is labelled as such so it is never mistaken for MSL. */
    private fun altitudeLine(l: LocationSection, c: OverlayConfig): String {
        val stale = if (l.isLastKnown) " (last known)" else ""
        return when {
            l.altitudeMslM != null -> "Altitude " + Units.formatLength(l.altitudeMslM, c.unitSystem) + " MSL" + stale
            l.altitudeM != null -> "Altitude " + Units.formatLength(l.altitudeM, c.unitSystem) + " (ellipsoid)" + stale
            else -> "Altitude " + Units.NONE
        }
    }

    fun lines(r: CaptureRecord, c0: OverlayConfig): List<String> {
        val c = HudElements.effective(r, c0)
        val out = mutableListOf<String>()
        val o = r.orientation; val l = r.location
        for (f in HudOrder.resolve(r.user.hudOrder ?: c.fieldOrder)) when (f) {
            HudField.TITLE -> if (c.showTitle && (!r.user.title.isNullOrBlank() || r.user.photoNumber != null)) out += PhotoNumbers.displayName(r)
            HudField.LOCATION -> if (c.showLatLon) out += locationLine(r, c)
            HudField.BEARING -> if (c.showBearing) out += bearingLine(r, c)
            HudField.ELEVATION -> if (c.showElevation) out += "Elevation " + Units.formatElevation(o.elevationCorrectedDeg, c.gradeMode) + flag(r.validity.elevation)
            HudField.ROLL -> if (c.showRoll) out += "Roll " + Units.formatElevation(o.rollCorrectedDeg, GradeMode.DEGREES) + flag(r.validity.roll)
            HudField.ALTITUDE -> if (c.showAltitude) out += altitudeLine(l, c)
            HudField.GPS_ACCURACY -> if (c.showGpsAccuracy) out += "GPS accuracy " + (l.horizontalAccuracyM?.let { "±" + Units.formatLength(it, c.unitSystem) } ?: Units.NONE)
            HudField.COMPASS_ACCURACY -> if (c.showCompassAccuracy) out += "Compass accuracy " + (o.sensorAccuracyLabel ?: Units.NONE)
            HudField.DATE_TIME -> if (c.showDateTime) out += dateTime(r)
            HudField.CALIBRATION -> if (c.showCalibrationNote && !r.calibration.offsets.isIdentity) {
                val k = r.calibration.offsets
                out += "Calibration: heading ${Units.formatElevation(k.headingDeg, GradeMode.DEGREES)}, elevation ${Units.formatElevation(k.elevationDeg, GradeMode.DEGREES)}, roll ${Units.formatElevation(k.rollDeg, GradeMode.DEGREES)}"
            }
            HudField.NOTES -> if (c.showNotes && !r.user.notes.isNullOrBlank()) out += r.user.notes!!.split('\n').filter { it.isNotBlank() }
            HudField.LENS -> if (c.showLens) lensLine(r)?.let { out += it }
        }
        return out
    }

    /** e.g. "Lens telephoto 3.0x, zoom 3.0x, HFOV 24.8°"; "(est.)" marks an estimated field of view. Null when nothing is known. */
    fun lensLine(r: CaptureRecord): String? {
        val k = r.camera.optics?.calculated
        val type = k?.lensType?.takeIf { it != "UNKNOWN" }?.lowercase() ?: r.camera.lensLabel
        val parts = listOfNotNull(
            type?.let { t -> "Lens $t" + (k?.nativeMagnification?.let { " " + LensCatalog.label(it) } ?: "") },
            (k?.effectiveMagnification ?: r.camera.zoomRatio)?.let { String.format(java.util.Locale.ROOT, "zoom %.1fx", it) },
            r.camera.horizontalFovDeg?.let { h ->
                val m = k?.fov?.method ?: FovMethod.ESTIMATED
                String.format(java.util.Locale.ROOT, "HFOV %.1f°", h) + if (m == FovMethod.ESTIMATED) " (est.)" else ""
            },
        )
        return if (parts.isEmpty()) null else parts.joinToString(", ")
    }

    private fun flag(validity: String) = when (validity) { "STALE" -> " (stale)"; "ESTIMATED" -> " (est.)"; else -> "" }

    private fun dateTime(r: CaptureRecord): String {
        val t = r.time.localIso
        return if (t.length >= 19) "${t.substring(0, 10)} ${t.substring(11, 19)} (UTC${r.time.utcOffset})" else t
    }

    private fun locationLine(r: CaptureRecord, c: OverlayConfig): String {
        val lat = r.location.latitude; val lon = r.location.longitude
        if (lat == null || lon == null) return "Location unavailable"
        val coords = when (c.coordinateMode) {
            CoordMode.DECIMAL -> CoordFormat.decimal(lat, lon)
            CoordMode.DMS -> CoordFormat.dmsPair(lat, lon)
            CoordMode.UTM -> Utm.fromLatLon(lat, lon)?.format() ?: CoordFormat.decimal(lat, lon)
            CoordMode.DDM -> CoordFormat.ddmPair(lat, lon)
            CoordMode.MGRS -> Mgrs.format(lat, lon) ?: CoordFormat.decimal(lat, lon)
            CoordMode.MAIDENHEAD -> Maidenhead.locator(lat, lon)
        }
        return if (r.location.isLastKnown) "$coords (LAST KNOWN, ${AgeFormat.short(r.location.fixAgeMs ?: 0L)} old)" else coords
    }

    private fun bearingLine(r: CaptureRecord, c: OverlayConfig): String {
        val o = r.orientation
        var value: Double? = null; var ref = ""
        when (c.northReference) {
            NorthReference.TRUE -> when {
                o.trueBearingCorrectedDeg != null -> { value = o.trueBearingCorrectedDeg; ref = " (true N)" }
                o.magneticBearingCorrectedDeg != null -> { value = o.magneticBearingCorrectedDeg; ref = " (magnetic N; true unavailable)" }
            }
            NorthReference.MAGNETIC -> if (o.magneticBearingCorrectedDeg != null) { value = o.magneticBearingCorrectedDeg; ref = " (magnetic N)" }
        }
        if (value == null) return "Bearing " + Units.NONE
        val sb = StringBuilder("Bearing ").append(Units.formatBearing(value))
        if (c.showCardinal) sb.append(' ').append(Angles.cardinal16(value))
        if (c.showNorthRef || ref.contains("unavailable")) sb.append(ref)
        sb.append(flag(r.validity.bearing))
        return sb.toString()
    }
}

/** Save/reuse overlay configurations. Unknown keys ignored; missing keys take the [OverlayConfig] defaults. */
object OverlayConfigJson {
    private val pretty = Json { prettyPrint = true }
    private fun b(v: Boolean) = JsonPrimitive(v)

    fun toJson(c: OverlayConfig): JsonObject = JsonObject(linkedMapOf<String, JsonElement>(
        "name" to JsonPrimitive(c.name),
        "show_crosshair" to b(c.showCrosshair), "show_bearing" to b(c.showBearing), "show_cardinal" to b(c.showCardinal), "show_north_ref" to b(c.showNorthRef),
        "show_elevation" to b(c.showElevation), "show_roll" to b(c.showRoll), "show_lat_lon" to b(c.showLatLon), "show_altitude" to b(c.showAltitude),
        "show_gps_accuracy" to b(c.showGpsAccuracy), "show_compass_accuracy" to b(c.showCompassAccuracy), "show_date_time" to b(c.showDateTime),
        "show_title" to b(c.showTitle), "show_notes" to b(c.showNotes), "show_calibration_note" to b(c.showCalibrationNote),
        "north_reference" to JsonPrimitive(c.northReference.name), "coordinate_mode" to JsonPrimitive(c.coordinateMode.name),
        "unit_system" to JsonPrimitive(c.unitSystem.name), "grade_mode" to JsonPrimitive(c.gradeMode.name),
        "text_size_fraction" to JsonPrimitive(c.textSizeFraction), "text_color_argb" to JsonPrimitive(c.textColorArgb), "text_opacity" to JsonPrimitive(c.textOpacity),
        "placement" to JsonPrimitive(c.placement.name), "background_shading" to b(c.backgroundShading), "background_opacity" to JsonPrimitive(c.backgroundOpacity),
        "crosshair_size_fraction" to JsonPrimitive(c.crosshairSizeFraction), "crosshair_color_argb" to JsonPrimitive(c.crosshairColorArgb),
        "crosshair_thickness_fraction" to JsonPrimitive(c.crosshairThicknessFraction),
        "field_order" to JsonArray(c.fieldOrder.map { JsonPrimitive(it.name) }),
        "show_heading_tape" to b(c.showHeadingTape), "show_horizon" to b(c.showHorizon), "show_pitch_ladder" to b(c.showPitchLadder),
        "show_marker_pins" to b(c.showMarkerPins), "show_sky_pins" to b(c.showSkyPins), "show_grid" to b(c.showGrid),
        "show_lens" to b(c.showLens),
    ))

    private inline fun <reified E : Enum<E>> JsonObject.enum(k: String, d: E): E =
        (this[k] as? JsonPrimitive)?.contentOrNull?.let { n -> enumValues<E>().firstOrNull { it.name == n } } ?: d

    fun fromJson(j: JsonObject): OverlayConfig {
        val d = OverlayConfig()
        fun bool(k: String, def: Boolean) = (j[k] as? JsonPrimitive)?.booleanOrNull ?: def
        fun dbl(k: String, def: Double) = (j[k] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: def
        fun int(k: String, def: Int) = (j[k] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()?.toInt() ?: def
        return OverlayConfig(
            name = (j["name"] as? JsonPrimitive)?.contentOrNull ?: d.name,
            showCrosshair = bool("show_crosshair", d.showCrosshair), showBearing = bool("show_bearing", d.showBearing), showCardinal = bool("show_cardinal", d.showCardinal),
            showNorthRef = bool("show_north_ref", d.showNorthRef), showElevation = bool("show_elevation", d.showElevation), showRoll = bool("show_roll", d.showRoll),
            showLatLon = bool("show_lat_lon", d.showLatLon), showAltitude = bool("show_altitude", d.showAltitude), showGpsAccuracy = bool("show_gps_accuracy", d.showGpsAccuracy),
            showCompassAccuracy = bool("show_compass_accuracy", d.showCompassAccuracy), showDateTime = bool("show_date_time", d.showDateTime),
            showTitle = bool("show_title", d.showTitle), showNotes = bool("show_notes", d.showNotes), showCalibrationNote = bool("show_calibration_note", d.showCalibrationNote),
            northReference = j.enum("north_reference", d.northReference), coordinateMode = j.enum("coordinate_mode", d.coordinateMode),
            unitSystem = j.enum("unit_system", d.unitSystem), gradeMode = j.enum("grade_mode", d.gradeMode),
            textSizeFraction = dbl("text_size_fraction", d.textSizeFraction), textColorArgb = int("text_color_argb", d.textColorArgb), textOpacity = dbl("text_opacity", d.textOpacity),
            placement = j.enum("placement", d.placement), backgroundShading = bool("background_shading", d.backgroundShading),
            backgroundOpacity = dbl("background_opacity", d.backgroundOpacity), crosshairSizeFraction = dbl("crosshair_size_fraction", d.crosshairSizeFraction),
            crosshairColorArgb = int("crosshair_color_argb", d.crosshairColorArgb), crosshairThicknessFraction = dbl("crosshair_thickness_fraction", d.crosshairThicknessFraction),
            showHeadingTape = bool("show_heading_tape", d.showHeadingTape), showHorizon = bool("show_horizon", d.showHorizon),
            showPitchLadder = bool("show_pitch_ladder", d.showPitchLadder), showMarkerPins = bool("show_marker_pins", d.showMarkerPins),
            showSkyPins = bool("show_sky_pins", d.showSkyPins), showGrid = bool("show_grid", d.showGrid), showLens = bool("show_lens", d.showLens),
            fieldOrder = HudOrder.parse((j["field_order"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()),
        )
    }

    fun encode(c: OverlayConfig): String = pretty.encodeToString(JsonElement.serializer(), toJson(c))
    fun decode(text: String): OverlayConfig = try {
        fromJson(Json.parseToJsonElement(text) as? JsonObject ?: throw InvalidRecordException("Overlay config must be a JSON object"))
    } catch (e: IllegalArgumentException) { throw InvalidRecordException("Invalid overlay config: ${e.message}", e) }

    fun encodeList(cs: List<OverlayConfig>): String = pretty.encodeToString(JsonElement.serializer(), JsonArray(cs.map { toJson(it) }))
    fun decodeList(text: String): List<OverlayConfig> = try {
        Json.parseToJsonElement(text).jsonArray.map { fromJson(it as JsonObject) }
    } catch (e: RuntimeException) { throw InvalidRecordException("Invalid overlay config list: ${e.message}", e) }
}

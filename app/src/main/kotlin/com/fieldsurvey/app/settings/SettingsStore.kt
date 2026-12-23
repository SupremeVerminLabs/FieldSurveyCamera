package com.fieldsurvey.app.settings

import android.content.Context
import android.content.SharedPreferences
import com.fieldsurvey.core.CalibrationOffsets
import com.fieldsurvey.core.CameraDisplayItem
import com.fieldsurvey.core.CoordMode
import com.fieldsurvey.core.GradeMode
import com.fieldsurvey.core.HudTracking
import com.fieldsurvey.core.InvalidRecordException
import com.fieldsurvey.core.LiveHudItem
import com.fieldsurvey.core.NorthReference
import com.fieldsurvey.core.OverlayConfig
import com.fieldsurvey.core.OverlayConfigJson
import com.fieldsurvey.core.OverlayPresets
import com.fieldsurvey.core.RangeLimits
import com.fieldsurvey.core.RangeLimitsJson
import com.fieldsurvey.core.UnitSystem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class ReticleStyle(val label: String) { SIMPLE("Simple cross"), WIRE("Full-screen wire"), RINGS("Degree rings"), NONE("None") }
/** How much the live camera display shows (Minimal / Standard / Detailed). Display only: saved photos and their records are not affected. */
enum class HudDensity(val label: String) { MINIMAL("Minimal"), STANDARD("Standard"), DETAILED("Detailed") }
enum class FlashSetting(val label: String) { OFF("Off"), AUTO("Auto"), ON("On") }
enum class TargetMethod(val label: String) { GROUND("Ground plane (camera height)"), KNOWN_ELEVATION("Known target elevation"), TERRAIN("Terrain tiles") }

/** Everything the user can change that is not part of a capture. Plain SharedPreferences; each value has a safe default. */
data class AppSettings(
    val jpegQuality: Int = 100,
    /** CameraX MINIMIZE_LATENCY (fast) vs MAXIMIZE_QUALITY (multi-frame processing, slower shutter). */
    val fastShutter: Boolean = true,
    /** Chosen JPEG size per camera id ("WxH"); missing = the camera's native default mode. */
    val resolutionByLens: Map<String, String> = emptyMap(),
    val keepScreenOn: Boolean = true,
    val showHud: Boolean = true,
    val hudDensity: HudDensity = HudDensity.STANDARD,
    /** Name of the OverlayConfig that drives the live HUD text, the gallery preview default and saved HUD copies. */
    val hudStyle: String = "Detailed",
    /** Write a `_HUD.jpg` in [hudStyle] after each capture (in the background; the original is never touched). */
    val saveHudCopy: Boolean = false,
    val reticle: ReticleStyle = ReticleStyle.SIMPLE,
    val showHeadingTape: Boolean = true,
    val showHorizon: Boolean = true,
    val showGrid: Boolean = false,
    /** Pitch ladder on the live horizon: true = marks out to ±90°, false = ±20°. */
    val wideElevationLadder: Boolean = true,
    /** Requested GPS track sampling (TrackPreset name). */
    val trackPreset: String = "STANDARD",
    /** In-app update channel (UpdateChannel name). Testers default to Alpha, the only channel that existed before. */
    val updateChannel: String = "ALPHA",
    /** Demo layers: calculated sky bodies drawn as AR pins. All off by default; labelled as calculated, never as survey markers. */
    val layerSun: Boolean = false,
    val layerMoon: Boolean = false,
    val layerPlanets: Boolean = false,
    /** Terrain skyline from the elevation data (with peaks and markers on it) and today's Sun path, over the live view. Off by default. */
    val layerSkyline: Boolean = false,
    val layerSunPath: Boolean = false,
    val timerSeconds: Int = 0,
    val volumeKeyShutter: Boolean = true,
    val flash: FlashSetting = FlashSetting.OFF,
    val northReference: NorthReference = NorthReference.TRUE,
    val coordinateMode: CoordMode = CoordMode.DECIMAL,
    val unitSystem: UnitSystem = UnitSystem.IMPERIAL,
    val gradeMode: GradeMode = GradeMode.DEGREES,
    /** Calibration applied to NEW captures. Raw values are always stored too, so this can be revised per photo later. */
    val calibration: CalibrationOffsets = CalibrationOffsets.NONE,
    /** Id of the calibration epoch in force (see CalibrationEpoch): changes whenever [calibration] changes, so photos record which offsets they share. */
    val calibrationEpochId: String? = null,
    val project: String = "",
    /** Survey info stamped on new photos and used on survey PDFs (blank = not recorded). */
    val surveyor: String = "",
    val organization: String = "",
    val jobNumber: String = "",
    val archiveTreeUri: String = "",                // SAF tree for the optional archive copy; empty = disabled
    /** Also write a separate .json next to exported and archived photos. The record is inside the JPEG either way. */
    val jsonCompanion: Boolean = false,
    val customOverlays: List<OverlayConfig> = emptyList(),
    // ---- crosshair target estimation (off by default; post-processing unless live is switched on) ----
    val targetEstimation: Boolean = false,
    val liveTargetEstimate: Boolean = false,
    val targetMethod: TargetMethod = TargetMethod.GROUND,
    val cameraHeightM: Double = 1.5,
    val knownTargetElevationM: Double? = null,
    /** One-tap field tags offered on the camera screen. */
    /** Show markers in the camera view (AR pins) and on the heading tape. Off by default; stored under "ar_spots" so installs that saved the old default (on) start off too. */
    val arMarkers: Boolean = false,
    /** Optional distance limits for AR pins, per marker, group or tag. Nothing is limited until a rule is added. */
    val rangeLimits: RangeLimits = RangeLimits(),
    /** Red low-brightness display for night use. */
    val nightMode: Boolean = false,
    /** Show the live camera settings as one line on the camera screen (and the reference's in Repeat Photo). */
    val cameraSettingsDisplay: Boolean = false,
    /** Show the live lens name ("main 26 mm") above the zoom buttons. Off by default: it is a diagnostic, not something needed on every shot. */
    val showActiveLens: Boolean = false,
    /** Colour chosen per live HUD graphic (palette key); a role with no entry keeps its built-in colour. Night mode ignores these. */
    val hudColors: Map<com.fieldsurvey.core.HudRole, String> = emptyMap(),
    val cameraDisplayItems: Set<CameraDisplayItem> = CameraDisplayItem.values().toSet(),
    /** How the live HUD follows the phone (graphics only; saved photos are unaffected). */
    val hudTracking: HudTracking = HudTracking.SMOOTH,
    /** Optional extra lines on the live HUD. None by default, to keep the HUD clear. */
    val liveHudItems: Set<LiveHudItem> = emptySet(),
    /** Viewfinder groups the user has hidden from the live camera screen (saved photos are unaffected). */
    val viewfinderHidden: Set<com.fieldsurvey.core.ViewfinderPart> = emptySet(),
    /** Clear view: everything but zoom, warnings and messages is folded away until the user taps Show info. */
    val viewfinderClear: Boolean = false,
    /** Set once the first-run "look in Settings" reminder has been shown. */
    val guideSeen: Boolean = false,
    val quickTags: List<String> = listOf("portal", "shaft", "adit", "tailings", "structure", "equipment", "trail", "check later"),
) {
    val allOverlays: List<OverlayConfig> get() = OverlayPresets.ALL + customOverlays
    fun overlayByName(name: String): OverlayConfig = allOverlays.firstOrNull { it.name == name } ?: OverlayPresets.ORIGINAL
    /** The HUD style with the user's display preferences applied to the built-in presets (custom overlays keep their own). */
    val hudConfig: OverlayConfig get() = displayed(overlayByName(hudStyle))

    fun displayed(o: OverlayConfig): OverlayConfig =
        if (OverlayPresets.ALL.any { it.name == o.name }) o.copy(northReference = northReference, coordinateMode = coordinateMode, unitSystem = unitSystem, gradeMode = gradeMode)
        else o
}

class SettingsStore(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<AppSettings> = _state
    val current: AppSettings get() = _state.value

    @Synchronized
    fun update(transform: (AppSettings) -> AppSettings) {
        val old = _state.value
        val changed = transform(old)
        // any change of the offsets, from any screen, starts a new calibration epoch (unless the caller already set one)
        val next = if (changed.calibration != old.calibration && changed.calibrationEpochId == old.calibrationEpochId)
            changed.copy(calibrationEpochId = com.fieldsurvey.core.CalibrationEpoch.newId()) else changed
        save(next)
        _state.value = next
    }

    private inline fun <reified E : Enum<E>> enumOf(key: String, def: E): E =
        prefs.getString(key, null)?.let { n -> enumValues<E>().firstOrNull { it.name == n } } ?: def

    private fun load(): AppSettings {
        val d = AppSettings()
        val custom = prefs.getString("custom_overlays", null)?.let {
            try { OverlayConfigJson.decodeList(it) } catch (e: InvalidRecordException) { emptyList() }
        } ?: emptyList()
        // Migration from 0.1.0: "auto_overlay" (render a HUD copy after capture) becomes HUD style + saveHudCopy.
        val legacyAuto = prefs.getString("auto_overlay", null)?.takeIf { it != "Original" }
        return AppSettings(
            jpegQuality = prefs.getInt("jpeg_quality", d.jpegQuality),
            fastShutter = prefs.getBoolean("fast_shutter", d.fastShutter),
            resolutionByLens = decodeMap(prefs.getString("resolution_by_lens", "") ?: ""),
            keepScreenOn = prefs.getBoolean("keep_screen_on", d.keepScreenOn),
            showHud = prefs.getBoolean("show_hud", d.showHud),
            hudDensity = enumOf("hud_density", d.hudDensity),
            hudStyle = prefs.getString("hud_style", null) ?: legacyAuto ?: d.hudStyle,
            saveHudCopy = prefs.getBoolean("save_hud_copy", legacyAuto != null),
            reticle = if (prefs.contains("reticle")) enumOf("reticle", d.reticle)
                else if (prefs.getBoolean("show_crosshair", true)) ReticleStyle.SIMPLE else ReticleStyle.NONE,
            showHeadingTape = prefs.getBoolean("heading_tape", d.showHeadingTape),
            showHorizon = prefs.getBoolean("horizon", d.showHorizon),
            showGrid = prefs.getBoolean("grid", d.showGrid),
            wideElevationLadder = prefs.getBoolean("wide_elevation_ladder", d.wideElevationLadder),
            trackPreset = prefs.getString("track_preset", d.trackPreset) ?: d.trackPreset,
            updateChannel = prefs.getString("update_channel", d.updateChannel) ?: d.updateChannel,
            layerSun = prefs.getBoolean("layer_sun", d.layerSun),
            layerMoon = prefs.getBoolean("layer_moon", d.layerMoon),
            layerSkyline = prefs.getBoolean("layer_skyline", d.layerSkyline),
            layerSunPath = prefs.getBoolean("layer_sun_path", d.layerSunPath),
            layerPlanets = prefs.getBoolean("layer_planets", d.layerPlanets),
            timerSeconds = prefs.getInt("timer_s", d.timerSeconds),
            volumeKeyShutter = prefs.getBoolean("volume_shutter", d.volumeKeyShutter),
            flash = enumOf("flash", d.flash),
            northReference = enumOf("north_ref", d.northReference),
            coordinateMode = enumOf("coord_mode", d.coordinateMode),
            unitSystem = enumOf("unit_system", d.unitSystem),
            gradeMode = enumOf("grade_mode", d.gradeMode),
            calibration = CalibrationOffsets(
                prefs.getFloat("cal_heading", 0f).toDouble(), prefs.getFloat("cal_elevation", 0f).toDouble(), prefs.getFloat("cal_roll", 0f).toDouble(),
            ),
            calibrationEpochId = prefs.getString("cal_epoch", null)?.takeIf { it.isNotBlank() },
            project = prefs.getString("project", d.project) ?: "",
            surveyor = prefs.getString("surveyor", d.surveyor) ?: "",
            organization = prefs.getString("organization", d.organization) ?: "",
            jobNumber = prefs.getString("job_number", d.jobNumber) ?: "",
            archiveTreeUri = prefs.getString("archive_uri", "") ?: "",
            jsonCompanion = prefs.getBoolean("json_companion", false),
            customOverlays = custom,
            targetEstimation = prefs.getBoolean("target_estimation", d.targetEstimation),
            liveTargetEstimate = prefs.getBoolean("live_target", d.liveTargetEstimate),
            targetMethod = enumOf("target_method", d.targetMethod),
            cameraHeightM = prefs.getFloat("camera_height_m", d.cameraHeightM.toFloat()).toDouble(),
            arMarkers = prefs.getBoolean("ar_spots", d.arMarkers),
            rangeLimits = prefs.getString("range_limits", null)?.let { RangeLimitsJson.decode(it) } ?: d.rangeLimits,
            nightMode = prefs.getBoolean("night_mode", d.nightMode),
            cameraSettingsDisplay = prefs.getBoolean("camera_settings_display", d.cameraSettingsDisplay),
            showActiveLens = prefs.getBoolean("show_active_lens", d.showActiveLens),
            hudColors = com.fieldsurvey.core.HudPalette.parse(prefs.getString("hud_colors", null)),
            cameraDisplayItems = prefs.getString("camera_display_items", null)?.let { CameraDisplayItem.parse(it) } ?: d.cameraDisplayItems,
            hudTracking = HudTracking.parse(prefs.getString("hud_tracking", null)),
            liveHudItems = LiveHudItem.parse(prefs.getString("live_hud_items", null)),
            viewfinderHidden = com.fieldsurvey.core.ViewfinderPart.parse(prefs.getString("vf_hidden", null)),
            viewfinderClear = prefs.getBoolean("vf_clear", d.viewfinderClear),
            guideSeen = prefs.getBoolean("guide_seen", d.guideSeen),
            quickTags = prefs.getString("quick_tags", null)?.split('|')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: d.quickTags,
            knownTargetElevationM = if (prefs.contains("known_target_elev_m")) prefs.getFloat("known_target_elev_m", 0f).toDouble() else null,
        )
    }

    private fun save(s: AppSettings) {
        prefs.edit().apply {
            putInt("jpeg_quality", s.jpegQuality).putBoolean("fast_shutter", s.fastShutter)
            putString("resolution_by_lens", s.resolutionByLens.entries.joinToString(";") { "${it.key}=${it.value}" })
            putBoolean("keep_screen_on", s.keepScreenOn).putBoolean("show_hud", s.showHud)
            putString("hud_style", s.hudStyle).putBoolean("save_hud_copy", s.saveHudCopy).remove("auto_overlay")
            putString("reticle", s.reticle.name).putBoolean("heading_tape", s.showHeadingTape).putBoolean("horizon", s.showHorizon)
            putBoolean("grid", s.showGrid).putBoolean("wide_elevation_ladder", s.wideElevationLadder).putString("track_preset", s.trackPreset).putString("update_channel", s.updateChannel).putBoolean("layer_sun", s.layerSun).putBoolean("layer_moon", s.layerMoon).putBoolean("layer_planets", s.layerPlanets).putBoolean("layer_skyline", s.layerSkyline).putBoolean("layer_sun_path", s.layerSunPath).putInt("timer_s", s.timerSeconds).putBoolean("volume_shutter", s.volumeKeyShutter)
            putString("flash", s.flash.name)
            putString("north_ref", s.northReference.name).putString("coord_mode", s.coordinateMode.name)
            putString("unit_system", s.unitSystem.name).putString("grade_mode", s.gradeMode.name)
            // Offsets are stored as floats: 0.001 deg resolution is far finer than any sensor here.
            putFloat("cal_heading", s.calibration.headingDeg.toFloat()).putFloat("cal_elevation", s.calibration.elevationDeg.toFloat())
            putFloat("cal_roll", s.calibration.rollDeg.toFloat())
            if (s.calibrationEpochId != null) putString("cal_epoch", s.calibrationEpochId) else remove("cal_epoch")
            putString("project", s.project).putString("archive_uri", s.archiveTreeUri).putBoolean("json_companion", s.jsonCompanion)
            putString("surveyor", s.surveyor).putString("organization", s.organization).putString("job_number", s.jobNumber)
            putString("custom_overlays", OverlayConfigJson.encodeList(s.customOverlays))
            putBoolean("target_estimation", s.targetEstimation).putBoolean("live_target", s.liveTargetEstimate)
            putString("quick_tags", s.quickTags.joinToString("|"))
            putBoolean("ar_spots", s.arMarkers).remove("ar_markers").putString("range_limits", RangeLimitsJson.encode(s.rangeLimits)).putBoolean("night_mode", s.nightMode)
            putString("hud_colors", com.fieldsurvey.core.HudPalette.encode(s.hudColors)).putBoolean("show_active_lens", s.showActiveLens).putBoolean("camera_settings_display", s.cameraSettingsDisplay).putString("camera_display_items", CameraDisplayItem.encode(s.cameraDisplayItems))
            putString("hud_density", s.hudDensity.name).putString("hud_tracking", s.hudTracking.name).putString("live_hud_items", LiveHudItem.encode(s.liveHudItems))
                .putString("vf_hidden", com.fieldsurvey.core.ViewfinderPart.encode(s.viewfinderHidden)).putBoolean("vf_clear", s.viewfinderClear).putBoolean("guide_seen", s.guideSeen)
            putString("target_method", s.targetMethod.name).putFloat("camera_height_m", s.cameraHeightM.toFloat())
            if (s.knownTargetElevationM != null) putFloat("known_target_elev_m", s.knownTargetElevationM.toFloat()) else remove("known_target_elev_m")
        }.apply()
    }

    private fun decodeMap(s: String): Map<String, String> =
        s.split(';').mapNotNull { e -> e.split('=').takeIf { it.size == 2 && it[0].isNotBlank() }?.let { it[0] to it[1] } }.toMap()
}

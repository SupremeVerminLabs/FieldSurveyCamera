package com.fieldsurvey.app.settings

import android.content.Context
import android.content.SharedPreferences
import com.fieldsurvey.core.CalibrationOffsets
import com.fieldsurvey.core.CoordMode
import com.fieldsurvey.core.GradeMode
import com.fieldsurvey.core.InvalidRecordException
import com.fieldsurvey.core.NorthReference
import com.fieldsurvey.core.OverlayConfig
import com.fieldsurvey.core.OverlayConfigJson
import com.fieldsurvey.core.OverlayPresets
import com.fieldsurvey.core.UnitSystem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Everything the user can change that is not part of a capture. Plain SharedPreferences; each value has a safe default. */
data class AppSettings(
    val highResolution: Boolean = true,
    val jpegQuality: Int = 100,
    val keepScreenOn: Boolean = true,
    val showHud: Boolean = true,
    val showCrosshair: Boolean = true,
    val northReference: NorthReference = NorthReference.TRUE,
    val coordinateMode: CoordMode = CoordMode.DECIMAL,
    val unitSystem: UnitSystem = UnitSystem.METRIC,
    val gradeMode: GradeMode = GradeMode.DEGREES,
    /** Calibration applied to NEW captures. Raw values are always stored too, so this can be revised per photo later. */
    val calibration: CalibrationOffsets = CalibrationOffsets.NONE,
    val project: String = "",
    val autoOverlayPreset: String = "Original",     // name of an OverlayConfig to render automatically after capture; "Original" = none
    val archiveTreeUri: String = "",                // SAF tree for the optional archive copy; empty = disabled
    val customOverlays: List<OverlayConfig> = emptyList(),
) {
    val allOverlays: List<OverlayConfig> get() = OverlayPresets.ALL + customOverlays
    fun overlayByName(name: String): OverlayConfig = allOverlays.firstOrNull { it.name == name } ?: OverlayPresets.ORIGINAL
}

class SettingsStore(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<AppSettings> = _state
    val current: AppSettings get() = _state.value

    fun update(transform: (AppSettings) -> AppSettings) {
        val next = transform(_state.value)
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
        return AppSettings(
            highResolution = prefs.getBoolean("high_res", d.highResolution),
            jpegQuality = prefs.getInt("jpeg_quality", d.jpegQuality),
            keepScreenOn = prefs.getBoolean("keep_screen_on", d.keepScreenOn),
            showHud = prefs.getBoolean("show_hud", d.showHud),
            showCrosshair = prefs.getBoolean("show_crosshair", d.showCrosshair),
            northReference = enumOf("north_ref", d.northReference),
            coordinateMode = enumOf("coord_mode", d.coordinateMode),
            unitSystem = enumOf("unit_system", d.unitSystem),
            gradeMode = enumOf("grade_mode", d.gradeMode),
            calibration = CalibrationOffsets(
                prefs.getFloat("cal_heading", 0f).toDouble(), prefs.getFloat("cal_elevation", 0f).toDouble(), prefs.getFloat("cal_roll", 0f).toDouble(),
            ),
            project = prefs.getString("project", d.project) ?: "",
            autoOverlayPreset = prefs.getString("auto_overlay", d.autoOverlayPreset) ?: d.autoOverlayPreset,
            archiveTreeUri = prefs.getString("archive_uri", "") ?: "",
            customOverlays = custom,
        )
    }

    private fun save(s: AppSettings) {
        prefs.edit()
            .putBoolean("high_res", s.highResolution).putInt("jpeg_quality", s.jpegQuality)
            .putBoolean("keep_screen_on", s.keepScreenOn).putBoolean("show_hud", s.showHud).putBoolean("show_crosshair", s.showCrosshair)
            .putString("north_ref", s.northReference.name).putString("coord_mode", s.coordinateMode.name)
            .putString("unit_system", s.unitSystem.name).putString("grade_mode", s.gradeMode.name)
            // Offsets are stored as floats: 0.001 deg resolution is far finer than any sensor here.
            .putFloat("cal_heading", s.calibration.headingDeg.toFloat()).putFloat("cal_elevation", s.calibration.elevationDeg.toFloat())
            .putFloat("cal_roll", s.calibration.rollDeg.toFloat())
            .putString("project", s.project).putString("auto_overlay", s.autoOverlayPreset).putString("archive_uri", s.archiveTreeUri)
            .putString("custom_overlays", OverlayConfigJson.encodeList(s.customOverlays))
            .apply()
    }
}

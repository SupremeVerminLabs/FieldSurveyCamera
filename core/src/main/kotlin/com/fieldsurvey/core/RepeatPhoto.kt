package com.fieldsurvey.core

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.tan

/**
 * Link from a repeat photo to the photo it repeats (`repeat_of` in the sidecar), with how closely it matched at capture.
 * Alignment is VISUAL only: the overlay is matched by eye, the angle deltas come from the phone's orientation sensor and the
 * offset from two GPS fixes. None of it is a surveyed station check; null means the value was not available, never a guess.
 */
data class RepeatSection(
    val referenceCaptureId: String,
    val referenceFilename: String,
    val referenceUtcIso: String?,
    /** "visual" (overlay + sensors + GPS). Reserved for a later surveyed-station mode. */
    val alignmentMethod: String,
    /** This photo minus the reference, wrapped to -180..180; positive = this photo points further clockwise. */
    val bearingDeltaDeg: Double?,
    /** "true" or "magnetic": the north both bearings were compared in (true only when both photos had it). */
    val bearingReference: String?,
    val elevationDeltaDeg: Double?,
    val rollDeltaDeg: Double?,
    /** GPS distance from the reference position to this one, and its direction; rough (consumer GPS). Null if either fix was last-known. */
    val horizontalOffsetM: Double?,
    val offsetBearingDeg: Double?,
    /** Combined 1-sigma horizontal accuracy of the two fixes (sqrt(a² + b²)). */
    val offsetUncertaintyM: Double?,
    /** This photo's 35 mm-equivalent focal length minus the reference's. */
    val equivalentFocalDeltaMm: Double?,
)

object RepeatPhoto {
    const val METHOD_VISUAL = "visual"

    private fun wrap180(d: Double): Double { var x = d % 360.0; if (x > 180) x -= 360; if (x < -180) x += 360; return x }
    private fun diff(a: Double?, b: Double?): Double? = if (a == null || b == null) null else a - b

    /** Compares [current] (the repeat) against [reference] using corrected values; never guesses missing ones. */
    fun compare(reference: CaptureRecord, current: CaptureRecord): RepeatSection {
        val ro = reference.orientation; val co = current.orientation
        val useTrue = ro.trueBearingCorrectedDeg != null && co.trueBearingCorrectedDeg != null
        val rb = if (useTrue) ro.trueBearingCorrectedDeg else ro.magneticBearingCorrectedDeg
        val cb = if (useTrue) co.trueBearingCorrectedDeg else co.magneticBearingCorrectedDeg
        val bearing = diff(cb, rb)?.let { wrap180(it) }
        val rl = reference.location; val cl = current.location
        // A last-known (stale) fix may be far from where that photo was really taken: no offset rather than a confident wrong one.
        val offset = if (!rl.isLastKnown && !cl.isLastKnown && rl.latitude != null && rl.longitude != null && cl.latitude != null && cl.longitude != null)
            Geo.distanceBearing(rl.latitude, rl.longitude, cl.latitude, cl.longitude) else null
        val acc = if (rl.horizontalAccuracyM != null && cl.horizontalAccuracyM != null) hypot(rl.horizontalAccuracyM, cl.horizontalAccuracyM) else null
        return RepeatSection(
            referenceCaptureId = reference.captureId,
            referenceFilename = reference.originalFilename,
            referenceUtcIso = reference.time.utcIso.ifBlank { null },
            alignmentMethod = METHOD_VISUAL,
            bearingDeltaDeg = bearing,
            bearingReference = if (bearing == null) null else if (useTrue) "true" else "magnetic",
            elevationDeltaDeg = diff(co.elevationCorrectedDeg, ro.elevationCorrectedDeg),
            rollDeltaDeg = diff(co.rollCorrectedDeg, ro.rollCorrectedDeg)?.let { wrap180(it) },
            horizontalOffsetM = offset?.first,
            offsetBearingDeg = offset?.second,
            offsetUncertaintyM = if (offset == null) null else acc,
            equivalentFocalDeltaMm = diff(current.camera.equivalentFocalMm, reference.camera.equivalentFocalMm),
        )
    }

    /**
     * Size of the upright reference image drawn centred over the preview, as fractions of the preview frame's width and height
     * (both measured in the WORLD-upright sense, i.e. after undoing any [quarterTurns] rotation).
     * With both fields of view known this is the exact pinhole scale (ratio of half-angle tangents), so the overlay lines up at
     * any zoom or crop. Without the reference's field of view it assumes the same lens and zoom: the image's long sides span the
     * same angle (a 16:9 frame is a crop of the sensor's short side), which is right when the saved zoom was restored.
     *
     * @param previewFov (horizontal, vertical) field of view of the preview frame as seen upright, or null.
     * @param previewAspect upright width / height of the preview frame.
     */
    fun overlaySize(reference: CaptureRecord, previewFov: Pair<Double, Double>?, previewAspect: Double): Pair<Double, Double> {
        val rh = reference.camera.horizontalFovDeg; val rv = reference.camera.verticalFovDeg
        if (previewFov != null && rh != null && rv != null) {
            fun t(deg: Double) = tan(Math.toRadians(deg / 2))
            return t(rh) / t(previewFov.first) to t(rv) / t(previewFov.second)
        }
        val w = reference.image.uprightWidthPx.toDouble(); val h = reference.image.uprightHeightPx.toDouble()
        val refAspect = if (w > 0 && h > 0) w / h else previewAspect
        // preview frame: width = previewAspect, height = 1; reference scaled so its long side equals the preview's long side
        val scale = max(previewAspect, 1.0) / max(refAspect, 1.0)
        return refAspect * scale / previewAspect to scale
    }

    /**
     * Clockwise quarter turns that bring the upright reference into the display: non-zero when the phone is held one way but the
     * screen is drawn another (auto-rotate off). [physical] is the capture rotation, [display] the screen rotation.
     */
    fun quarterTurns(physical: ScreenRotation, display: ScreenRotation): Int = Math.floorMod((physical.degrees - display.degrees) / 90, 4)

    /** Effective zoom (1.0 = main lens 1×) that reproduces the reference's equivalent focal length, or null if unknown. */
    fun targetZoom(reference: CaptureRecord, mainEquivalentMm: Double?): Double? {
        val eq = reference.camera.equivalentFocalMm ?: return null
        val main = mainEquivalentMm?.takeIf { it > 0 } ?: return null
        return eq / main
    }
}

/** Camera values that can be shown as one line on the camera screen (Settings › Camera settings display). */
enum class CameraDisplayItem(val label: String) {
    LENS_ZOOM("Lens and zoom"), EXPOSURE("Exposure"), FOCUS("Focus"), WHITE_BALANCE("White balance");

    companion object {
        fun parse(s: String): Set<CameraDisplayItem> = s.split(',').mapNotNull { n -> values().firstOrNull { it.name == n.trim() } }.toSet()
        fun encode(items: Set<CameraDisplayItem>): String = values().filter { it in items }.joinToString(",") { it.name }
    }
}

object CameraSettingsText {
    private const val NONE = "—"

    fun shutter(seconds: Double?): String = when {
        seconds == null || seconds <= 0 -> NONE
        seconds >= 0.5 -> String.format(java.util.Locale.ROOT, "%.1f s", seconds)
        else -> "1/${Math.round(1.0 / seconds)} s"
    }

    private fun mode(m: String?) = m?.let { " ($it)" } ?: ""

    /** One line in a fixed order; [zoom] (effective, 1.0 = main 1×) is shown only when known. */
    fun line(items: Set<CameraDisplayItem>, c: CameraSection, zoom: Double?): String {
        val parts = ArrayList<String>()
        if (CameraDisplayItem.LENS_ZOOM in items) {
            val lens = c.lensLabel ?: "lens"
            val eq = c.equivalentFocalMm?.let { " ${Math.round(it)} mm" } ?: ""
            val z = zoom?.let { String.format(java.util.Locale.ROOT, " %.1f×", it) } ?: ""
            parts += if (eq.isEmpty() && z.isEmpty()) "$lens $NONE" else "$lens$eq$z"
        }
        if (CameraDisplayItem.EXPOSURE in items) parts += "ISO ${c.iso ?: NONE} ${shutter(c.exposureTimeS)}${mode(c.exposureMode)}"
        if (CameraDisplayItem.FOCUS in items) {
            val d = c.focusDistanceDiopters
            val dist = when { d == null -> if (c.focusMode == null) NONE else "auto".takeIf { c.focusMode == "auto" } ?: ""; d <= 0.0 -> "∞"; else -> String.format(java.util.Locale.ROOT, "%.2f m", 1.0 / d) }
            parts += ("focus $dist".trimEnd() + mode(c.focusMode.takeIf { it != "auto" || d != null }))
        }
        if (CameraDisplayItem.WHITE_BALANCE in items) parts += "WB ${c.whiteBalance ?: NONE}"
        return parts.joinToString(" · ")
    }
}

package com.fieldsurvey.core

import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.hypot

/** One rear camera as the Android layer sees it (a Camera2 camera id). Pure data so zoom planning is unit testable. */
data class LensSpec(
    val cameraId: String,
    val focalLengthMm: Double,
    val sensorWidthMm: Double,
    val sensorHeightMm: Double,
    val minZoomRatio: Double = 1.0,
    val maxZoomRatio: Double = 1.0,
) {
    val equivalentFocalMm: Double get() = LensMath.equivalentFocalMm(focalLengthMm, sensorWidthMm, sensorHeightMm)
}

object LensMath {
    /** Diagonal of a 36x24 mm frame. */
    const val FULL_FRAME_DIAGONAL_MM = 43.266615305567875

    fun equivalentFocalMm(focalMm: Double, sensorWidthMm: Double, sensorHeightMm: Double): Double =
        focalMm * FULL_FRAME_DIAGONAL_MM / hypot(sensorWidthMm, sensorHeightMm)

    /** Angle of view across a sensor dimension, degrees. */
    fun fovDeg(focalMm: Double, sensorDimensionMm: Double): Double = Math.toDegrees(2.0 * atan(sensorDimensionMm / (2.0 * focalMm)))
}

data class ZoomTarget(val lens: LensSpec, val digitalRatio: Double, val effectiveZoom: Double)

/**
 * Zoom across separate camera ids (used when the phone does not expose a logical multi-camera that switches lenses itself).
 * "Effective zoom" 1.0 = the main lens at 1x; each lens starts at its focal-length ratio to the main lens.
 * Switching lenses means re-binding the camera, so the planner adds hysteresis: when zooming out just below a longer lens's
 * base, the longer lens is kept (zoom sticks at its base) instead of flapping between lenses.
 */
class ZoomPlanner(lenses: List<LensSpec>, private val main: LensSpec) {
    private val sorted = lenses.distinctBy { it.cameraId }.sortedBy { it.equivalentFocalMm }

    /** (lens, base effective zoom), shortest first. */
    val stops: List<Pair<LensSpec, Double>> = sorted.map { it to it.equivalentFocalMm / main.equivalentFocalMm }
    val minZoom: Double = stops.first().second
    val maxZoom: Double = stops.last().let { it.second * it.first.maxZoomRatio.coerceAtLeast(1.0) }

    fun baseOf(lens: LensSpec): Double = stops.first { it.first.cameraId == lens.cameraId }.second

    fun plan(requested: Double, current: LensSpec?): ZoomTarget {
        val z = requested.coerceIn(minZoom, maxZoom)
        val candidate = stops.last { it.second <= z + 1e-9 }
        if (current != null && current.cameraId != candidate.first.cameraId) {
            val cur = stops.firstOrNull { it.first.cameraId == current.cameraId }
            if (cur != null && cur.second > candidate.second && z >= cur.second * (1.0 - HYSTERESIS)) {
                return ZoomTarget(cur.first, 1.0, cur.second)
            }
        }
        val (lens, base) = candidate
        val ratio = (z / base).coerceIn(1.0, lens.maxZoomRatio.coerceAtLeast(1.0))
        return ZoomTarget(lens, ratio, base * ratio)
    }

    companion object { const val HYSTERESIS = 0.08 }
}

/** Which kind of lens is taking the picture, from its 35 mm-equivalent focal length relative to the main lens. */
object LensRole {
    fun of(equivMm: Double, mainEquivMm: Double): String {
        val r = equivMm / mainEquivMm
        return when { r < 0.8 -> "wide"; r > 1.6 -> "tele"; else -> "main" }
    }

    /** e.g. "tele 69 mm"; "lens not reported" when the phone does not say which physical lens is active (never guessed). */
    fun label(equivMm: Double?, mainEquivMm: Double?): String =
        if (equivMm == null || mainEquivMm == null || !(mainEquivMm > 0)) "lens not reported"
        else "${of(equivMm, mainEquivMm)} ${Math.round(equivMm)} mm"
}

/** Quick-select zoom buttons for a logical multi-camera whose zoom ratio itself moves between physical lenses. */
object ZoomChips {
    fun forLogical(minZoom: Double, maxZoom: Double, mainEquivMm: Double?, physicalEquivMm: List<Double>): List<Double> {
        val chips = sortedSetOf<Double>()
        if (minZoom < 0.95) chips += minZoom
        chips += 1.0
        if (mainEquivMm != null && mainEquivMm > 0) {
            for (e in physicalEquivMm) {
                val r = e / mainEquivMm
                if (r >= 1.5 && r <= maxZoom + 1e-9) chips += r
            }
        }
        return chips.toList()
    }
}

data class PixelSize(val width: Int, val height: Int) {
    val megapixels: Double get() = width.toLong() * height.toLong() / 1e6
    override fun toString() = "${width}x$height"

    companion object {
        fun parse(s: String?): PixelSize? {
            val m = Regex("""^(\d+)x(\d+)$""").find(s?.trim() ?: return null) ?: return null
            return PixelSize(m.groupValues[1].toInt(), m.groupValues[2].toInt())
        }
    }
}

/** NATIVE = the sensor's normal full-field readout (e.g. 4x4-binned 12.5 MP); NATIVE_MAX = full-pixel readout (e.g. 50 MP). */
enum class SizeKind { NATIVE, NATIVE_MAX, SCALED, CROPPED }

data class SizeOption(val size: PixelSize, val kind: SizeKind, val highResolution: Boolean) {
    val label: String get() {
        val mp = String.format(Locale.ROOT, "%.1f MP", size.megapixels)
        val dims = "${size.width}×${size.height}"
        return when (kind) {
            SizeKind.NATIVE -> "$mp $dims native"
            SizeKind.NATIVE_MAX -> "$mp $dims native, full sensor (slower)"
            SizeKind.SCALED -> "$mp $dims scaled" + if (highResolution) " (slower)" else ""
            SizeKind.CROPPED -> "$mp $dims ${aspect(size)} crop"
        }
    }

    private fun aspect(s: PixelSize): String {
        val r = s.width.toDouble() / s.height
        return listOf(4.0 / 3 to "4:3", 16.0 / 9 to "16:9", 1.0 to "1:1", 3.0 / 2 to "3:2", 2.0 to "2:1", 20.0 / 9 to "20:9")
            .firstOrNull { abs(it.first - r) < 0.02 }?.second ?: String.format(Locale.ROOT, "%.2f:1", r)
    }
}

/**
 * Classifies the JPEG sizes a camera offers. Native modes come first (the user asked for native resolutions to be preferred),
 * then other full-field sizes (scaled by the ISP), then sizes with a different aspect ratio, which are crops of the sensor.
 */
object ResolutionCatalog {
    fun build(activeArray: PixelSize?, maxResolutionArray: PixelSize?, normal: List<PixelSize>, highResolution: List<PixelSize>): List<SizeOption> {
        val ref = activeArray ?: maxResolutionArray ?: (normal + highResolution).maxByOrNull { it.megapixels }
        val seen = LinkedHashMap<PixelSize, SizeOption>()
        fun add(s: PixelSize, hi: Boolean) {
            if (s in seen) return
            val kind = when {
                activeArray != null && same(s, activeArray) -> SizeKind.NATIVE
                maxResolutionArray != null && same(s, maxResolutionArray) -> SizeKind.NATIVE_MAX
                ref != null && sameAspect(s, ref) -> SizeKind.SCALED
                ref == null -> SizeKind.SCALED
                else -> SizeKind.CROPPED
            }
            seen[s] = SizeOption(s, kind, hi)
        }
        normal.forEach { add(it, false) }
        highResolution.forEach { add(it, true) }
        return seen.values.sortedWith(compareBy<SizeOption> { it.kind.ordinal }.thenByDescending { it.size.megapixels })
    }

    /** The saved choice if still offered, else the first native mode, else the largest size. */
    fun choose(options: List<SizeOption>, saved: String?): SizeOption? {
        val want = PixelSize.parse(saved)
        return options.firstOrNull { it.size == want } ?: options.firstOrNull { it.kind == SizeKind.NATIVE } ?: options.firstOrNull()
    }

    private fun same(a: PixelSize, b: PixelSize) = abs(a.width - b.width) <= b.width / 100 && abs(a.height - b.height) <= b.height / 100
    private fun sameAspect(a: PixelSize, b: PixelSize) = abs(a.width.toDouble() / a.height - b.width.toDouble() / b.height) < 0.01
}

package com.fieldsurvey.core

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

/**
 * One rear camera as the Camera2 framework describes it: a top-level camera, or a physical camera inside a logical multi-camera
 * ([parentId] set). Built at runtime from CameraCharacteristics; nothing here is hard-coded per device.
 */
data class CameraDescriptor(
    val id: String, val parentId: String?,
    val focalMm: Double?, val sensorWidthMm: Double?, val sensorHeightMm: Double?,
    /** Largest photo (JPEG/YUV) size this camera can output, in megapixels; null = not reported. */
    val maxPhotoMegapixels: Double?,
    val backwardCompatible: Boolean, val depthOnly: Boolean,
    val logicalMulti: Boolean,
    /** Third-party apps can open it as a camera of its own (CameraX lists it). */
    val openableDirectly: Boolean,
)

enum class LensType { ULTRAWIDE, WIDE, TELEPHOTO, UNKNOWN }

/** DIRECT = open that camera id; PHYSICAL_STREAM = open the logical camera [LensOption.openId] and request streams from [LensOption.physicalId]. */
enum class LensAccess { DIRECT, PHYSICAL_STREAM }

/** A lens the user can pick. [magnification] keeps full precision; [label] is for display only. */
data class LensOption(
    val cameraId: String, val openId: String, val physicalId: String?, val access: LensAccess,
    val magnification: Double, val label: String, val type: LensType, val equivalentFocalMm: Double?,
)

object LensCatalog {
    /** Smallest photo size accepted as a real photographic camera (excludes depth, mono-aux and 2 MP macro modules). */
    const val MIN_PHOTO_MP = 5.0

    /** Magnification relative to the primary lens, from the ratio of their fields of view across the long sensor side. */
    fun magnification(f: Double?, w: Double?, h: Double?, pf: Double?, pw: Double?, ph: Double?): Double? {
        if (f == null || w == null || h == null || pf == null || pw == null || ph == null) return null
        if (f <= 0 || pf <= 0 || w <= 0 || h <= 0 || pw <= 0 || ph <= 0) return null
        return (f / max(w, h)) / (pf / max(pw, ph))
    }

    /** Nearest 0.1×; from 2× up, a value within 0.1 of a half step reads as that step (a 2.93× tele is sold and known as 3×). */
    fun label(m: Double): String {
        val half = Math.round(m * 2) / 2.0
        val shown = if (m >= 2.0 && abs(m - half) <= 0.1) half else Math.round(m * 10) / 10.0
        return String.format(Locale.ROOT, "%.1fx", shown)
    }

    fun type(m: Double): LensType = when { m < 0.85 -> LensType.ULTRAWIDE; m > 1.5 -> LensType.TELEPHOTO; else -> LensType.WIDE }

    private fun usable(c: CameraDescriptor) = c.backwardCompatible && !c.depthOnly && (c.maxPhotoMegapixels ?: 0.0) >= MIN_PHOTO_MP &&
        c.focalMm != null && c.sensorWidthMm != null && c.sensorHeightMm != null

    private fun equiv(c: CameraDescriptor): Double? {
        val w = c.sensorWidthMm ?: return null; val h = c.sensorHeightMm ?: return null; val f = c.focalMm ?: return null
        return LensMath.equivalentFocalMm(f, w, h)
    }

    /**
     * Selectable rear lenses, widest first. The primary (1.0×) is the physical lens behind [primaryId] at its own 1× (for a logical
     * camera: the child whose field of view is closest to the logical camera's), or [primaryId] itself.
     */
    fun build(cameras: List<CameraDescriptor>, primaryId: String): List<LensOption> {
        val byId = cameras.associateBy { it.id }
        val primary = byId[primaryId] ?: return emptyList()
        val children = cameras.filter { it.parentId == primaryId && usable(it) }
        val reference = if (primary.logicalMulti && children.isNotEmpty())
            children.minByOrNull { c -> abs((magnification(c.focalMm, c.sensorWidthMm, c.sensorHeightMm, primary.focalMm, primary.sensorWidthMm, primary.sensorHeightMm) ?: 99.0) - 1.0) }!!
        else primary
        fun mag(c: CameraDescriptor) = if (c.id == reference.id) 1.0
            else magnification(c.focalMm, c.sensorWidthMm, c.sensorHeightMm, reference.focalMm, reference.sensorWidthMm, reference.sensorHeightMm)

        val raw = ArrayList<LensOption>()
        if (primary.logicalMulti && children.isNotEmpty()) {
            for (c in children) mag(c)?.let { m -> raw += LensOption(c.id, primaryId, c.id, LensAccess.PHYSICAL_STREAM, m, label(m), type(m), equiv(c)) }
        } else if (usable(primary) || primary.logicalMulti) {
            raw += LensOption(primary.id, primary.id, null, LensAccess.DIRECT, 1.0, label(1.0), LensType.WIDE, equiv(primary))
        }
        // other cameras third-party apps can open on their own (skip logical cameras: their lenses are reached through their children)
        for (c in cameras) {
            if (c.id == primaryId || c.parentId != null || !c.openableDirectly || c.logicalMulti || !usable(c)) continue
            mag(c)?.let { m -> raw += LensOption(c.id, c.id, null, LensAccess.DIRECT, m, label(m), type(m), equiv(c)) }
        }
        // one entry per lens: the same optics reachable twice (within 4%) keep the direct route, which needs no physical-stream support
        val out = ArrayList<LensOption>()
        for (o in raw.sortedWith(compareBy<LensOption> { it.magnification }.thenBy { if (it.access == LensAccess.DIRECT) 0 else 1 })) {
            val dup = out.indexOfFirst { abs(it.magnification / o.magnification - 1.0) < 0.04 }
            when {
                dup < 0 -> out += o
                out[dup].access == LensAccess.PHYSICAL_STREAM && o.access == LensAccess.DIRECT -> out[dup] = o
            }
        }
        return out.sortedBy { it.magnification }
    }

    /** Lens type for a camera id seen in a capture result, relative to the catalog's primary; UNKNOWN when it is not in the catalog. */
    fun typeOf(options: List<LensOption>, cameraId: String?): LensType =
        options.firstOrNull { it.cameraId == cameraId }?.type ?: LensType.UNKNOWN
}

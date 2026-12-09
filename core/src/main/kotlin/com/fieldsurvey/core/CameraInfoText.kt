package com.fieldsurvey.core

import java.util.Locale

/** Plain-text camera / lens / field-of-view lines for the photo review screen and text exports. */
object CameraInfoText {
    private fun f1(v: Double?) = v?.let { String.format(Locale.ROOT, "%.1f", it) } ?: "unknown"
    private fun lensName(t: String?) = when (t) { "ULTRAWIDE" -> "Ultrawide"; "WIDE" -> "Wide (primary)"; "TELEPHOTO" -> "Telephoto"; else -> "Unknown" }
    fun accuracy(m: FovMethod?) = when (m) {
        FovMethod.CALIBRATED -> "Calibrated (lens intrinsics)"
        FovMethod.CALCULATED -> "Calculated (capture metadata)"
        FovMethod.ESTIMATED -> "Estimated"
        FovMethod.UNKNOWN, null -> "Unknown"
    }

    /** Short lines for the photo review screen. Older records show what they have and say the FOV is estimated. */
    fun summary(r: CaptureRecord): List<String> {
        val o = r.camera.optics
        val k = o?.calculated
        val out = ArrayList<String>()
        out += "Lens: " + (k?.let { lensName(it.lensType) + (it.nativeMagnification?.let { m -> " (${LensCatalog.label(m)})" } ?: "") } ?: (r.camera.lensLabel ?: "unknown"))
        o?.requested?.selectionMode?.let { out += "Lens selection: " + when (it) { "physical_lens_locked" -> "Physical lens locked"; "multi_lens_auto" -> "Multi-lens automatic"; else -> "Single camera" } +
            when (k?.physicalLensConfirmed) { true -> " (confirmed)"; false -> " (phone reported another lens)"; null -> if (o.requested.physicalCameraId != null) " (not confirmed by phone)" else "" } }
        out += "Digital zoom: " + (k?.digitalZoom?.let { f1(it) + "x" } ?: "unknown")
        out += "Effective zoom: " + (k?.effectiveMagnification?.let { f1(it) + "x" } ?: r.camera.zoomRatio?.let { f1(it) + "x (requested)" } ?: "unknown")
        val fov = k?.fov
        out += "Horizontal FOV: " + (fov?.horizontalDeg ?: r.camera.horizontalFovDeg)?.let { f1(it) + "°" }.orEmpty().ifEmpty { "unknown" }
        out += "Vertical FOV: " + (fov?.verticalDeg ?: r.camera.verticalFovDeg)?.let { f1(it) + "°" }.orEmpty().ifEmpty { "unknown" }
        out += "Resolution: ${r.image.uprightWidthPx} × ${r.image.uprightHeightPx}"
        out += "FOV accuracy: " + when {
            fov != null -> accuracy(fov.method)
            r.camera.horizontalFovDeg != null -> "Estimated (older record: from equivalent focal length)"
            else -> "Unknown"
        }
        return out
    }

    /** Everything recorded, labelled by kind (requested / reported / sensor / calculated). */
    fun details(r: CaptureRecord): List<String> {
        val o = r.camera.optics ?: return listOf("This photo was taken before detailed lens metadata was recorded.")
        val q = o.requested; val p = o.reported; val x = o.sensor; val k = o.calculated
        return listOfNotNull(
            "Device: ${o.manufacturer ?: "?"} ${o.model ?: "?"}",
            "Requested: ${q.selectionMode ?: "?"}, physical lens ${q.physicalCameraId ?: "none"}, zoom ${q.zoomRatio?.let { f1(it) } ?: "none"}",
            "Reported: camera ${p.logicalCameraId ?: "?"}, active lens ${p.activePhysicalCameraId ?: "not reported"}, focal ${p.focalLengthMm ?: "?"} mm, zoom ratio ${p.zoomRatio ?: "not reported"}",
            "Reported crop: ${p.cropRegion ?: "not reported"}${p.cropRegionSource?.let { " ($it)" } ?: ""}",
            "Stabilization: OIS ${p.opticalStabilization ?: "?"}, video ${p.videoStabilization ?: "?"}; distortion correction ${p.distortionCorrection ?: "?"}",
            "Sensor (${x.source ?: "?"} camera ${x.cameraId ?: "?"}): ${x.physicalWidthMm ?: "?"} × ${x.physicalHeightMm ?: "?"} mm, pixel array ${x.pixelArray ?: "?"}, active ${x.activeArray ?: "?"}",
            "Intrinsics: ${p.intrinsics ?: x.intrinsics ?: "not reported"}",
            "Distortion: ${p.distortion ?: x.distortion ?: "not reported"}",
            "Calculated: native ${k.nativeMagnification?.let { String.format(Locale.ROOT, "%.3f", it) } ?: "?"}x, digital ${k.digitalZoom?.let { String.format(Locale.ROOT, "%.3f", it) } ?: "?"}x, " +
                "equivalent ${k.equivalentFocalMm?.let { f1(it) } ?: "?"} mm, native field of view ${k.nativeFieldOfView ?: "?"}",
            k.fov?.let { "FOV ${f1(it.horizontalDeg)}° × ${f1(it.verticalDeg)}° (diagonal ${f1(it.diagonalDeg)}°), native ${f1(it.nativeHorizontalDeg)}° × ${f1(it.nativeVerticalDeg)}°" },
            k.fov?.let { "FOV method: ${accuracy(it.method)}; basis: ${it.basis}" },
        ) + o.notes.map { "Note: $it" }
    }
}


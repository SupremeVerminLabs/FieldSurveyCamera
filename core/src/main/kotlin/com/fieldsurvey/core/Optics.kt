package com.fieldsurvey.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlin.math.atan
import kotlin.math.hypot
import kotlin.math.tan

/*
 * Per-photo camera optics, kept in four groups so a reader can always tell what kind of value it is:
 *   requested   - what the app asked the camera for (lens lock, zoom slider)
 *   reported    - what the camera's CaptureResult for THIS still said (matched by sensor timestamp)
 *   sensor      - static CameraCharacteristics of the camera whose geometry is used (physical lens where known)
 *   calculated  - derived here; never measured. Field of view is not survey-grade without independent calibration.
 * Unknown values stay null. Rectangles are [left, top, width, height] in that camera's pixel coordinates.
 */
data class OpticsRequested(
    /** "multi_lens_auto", "physical_lens_locked" or "single_camera". */
    val selectionMode: String?, val physicalCameraId: String?, val zoomRatio: Double?,
)

data class OpticsReported(
    val logicalCameraId: String?, val activePhysicalCameraId: String?, val focalLengthMm: Double?, val zoomRatio: Double?,
    val cropRegion: List<Int>?,
    /** "physical_result" (crop in the physical lens's active array) or "logical_result" (logical camera's, post zoom ratio). */
    val cropRegionSource: String?,
    val intrinsics: List<Double>?, val distortion: List<Double>?,
    val opticalStabilization: String?, val videoStabilization: String?, val distortionCorrection: String?,
)

data class OpticsSensor(
    val cameraId: String?,
    /** "physical" or "logical": whose characteristics these are. */
    val source: String?,
    val physicalWidthMm: Double?, val physicalHeightMm: Double?,
    val pixelArray: List<Int>?, val activeArray: List<Int>?, val preCorrectionArray: List<Int>?,
    /** LENS_INTRINSIC_CALIBRATION [fx, fy, cx, cy, s] in pre-correction pixels. */
    val intrinsics: List<Double>?,
    val distortion: List<Double>?,
    /** LENS_POSE_ROTATION quaternion and LENS_POSE_TRANSLATION (m), relative to [poseReference]. Recorded, not applied. */
    val poseRotation: List<Double>?, val poseTranslation: List<Double>?, val poseReference: String?,
    val availableFocalLengthsMm: List<Double>?,
)

enum class FovMethod { CALIBRATED, CALCULATED, ESTIMATED, UNKNOWN }

/** Angles of the UPRIGHT image. native* = the same lens with no digital zoom (same output aspect). */
data class FovResult(
    val horizontalDeg: Double?, val verticalDeg: Double?, val diagonalDeg: Double?,
    val nativeHorizontalDeg: Double?, val nativeVerticalDeg: Double?,
    val method: FovMethod, val basis: String,
)

data class OpticsCalculated(
    /** LensType name. */
    val lensType: String?,
    /** Lens magnification relative to the primary lens (optical). */
    val nativeMagnification: Double?,
    /** Digital zoom applied on top of that lens. */
    val digitalZoom: Double?,
    /** Total relative to the primary lens at 1x (= native x digital). */
    val effectiveMagnification: Double?,
    val equivalentFocalMm: Double?,
    /** True when no digital zoom or crop beyond the lens's own output-aspect crop was applied. */
    val nativeFieldOfView: Boolean?,
    /** The capture result confirms the requested physical lens took the picture (null when nothing was requested or nothing reported). */
    val physicalLensConfirmed: Boolean?,
    val fov: FovResult?,
)

data class CameraOptics(
    val manufacturer: String?, val model: String?,
    val requested: OpticsRequested, val reported: OpticsReported, val sensor: OpticsSensor, val calculated: OpticsCalculated,
    val notes: List<String> = emptyList(),
)

/** Inputs to the field-of-view calculation, all in the sensor's own (unrotated) axes. */
data class FovInputs(
    val focalMm: Double?, val sensorWidthMm: Double?, val sensorHeightMm: Double?,
    val pixelArray: List<Int>?, val activeArray: List<Int>?, val preCorrectionArray: List<Int>?,
    val intrinsics: List<Double>?,
    val cropRegion: List<Int>?, val reportedZoomRatio: Double?, val requestedZoomRatio: Double?,
    val storedWidthPx: Int, val storedHeightPx: Int, val exifOrientation: Int,
    /** The focal length / sensor geometry belong to the lens that actually took the frame. */
    val geometryMatchesCapture: Boolean,
)

object FovCalc {
    private fun fov(halfTan: Double) = Math.toDegrees(2 * atan(halfTan))

    /**
     * Rectilinear model: FOV = 2 atan(effective sensor extent / 2f), or 2 atan(extent px / 2 fx) with intrinsics.
     * Effective extent = crop region / zoom ratio (Android: with CONTROL_ZOOM_RATIO the crop is in post-zoom coordinates, so dividing
     * once is exact and a legacy crop-only zoom has ratio 1 - never both), then the centred largest region with the output's aspect.
     */
    fun compute(i: FovInputs): FovResult {
        val f = i.focalMm?.takeIf { it > 0 }
        val active = i.activeArray?.takeIf { it.size == 4 && it[2] > 0 && it[3] > 0 }
        val sw = i.sensorWidthMm; val sh = i.sensorHeightMm
        if (f == null || active == null || sw == null || sh == null || sw <= 0 || sh <= 0 || i.storedWidthPx <= 0 || i.storedHeightPx <= 0) {
            return FovResult(null, null, null, null, null, FovMethod.UNKNOWN, "focal length, sensor size or active array not reported")
        }
        val aw = active[2].toDouble(); val ah = active[3].toDouble()
        val crop = i.cropRegion?.takeIf { it.size == 4 && it[2] > 0 && it[3] > 0 }
        val zoom = (if (crop != null) i.reportedZoomRatio else i.reportedZoomRatio ?: i.requestedZoomRatio)?.takeIf { it > 0 } ?: 1.0
        val cw = (crop?.get(2)?.toDouble() ?: aw) / zoom
        val ch = (crop?.get(3)?.toDouble() ?: ah) / zoom

        // output aspect in sensor axes: the stored JPEG's long side lies along the sensor's long side
        val sensorLandscape = aw >= ah
        val (ow, oh) = if ((i.storedWidthPx >= i.storedHeightPx) == sensorLandscape) i.storedWidthPx to i.storedHeightPx else i.storedHeightPx to i.storedWidthPx
        fun fit(w: Double, h: Double): Pair<Double, Double> {
            val a = ow.toDouble() / oh
            return if (a > w / h) w to w / a else h * a to h
        }
        val (ew, eh) = fit(cw, ch)
        val (nw, nh) = fit(aw, ah)

        val pa = i.pixelArray?.takeIf { it.size >= 2 && it[0] > 0 && it[1] > 0 }
        val pitchX = sw / (pa?.get(0)?.toDouble() ?: aw); val pitchY = sh / (pa?.get(1)?.toDouble() ?: ah)
        val fx = i.intrinsics?.getOrNull(0)?.takeIf { it > 0 }; val fy = i.intrinsics?.getOrNull(1)?.takeIf { it > 0 }
        val pre = i.preCorrectionArray?.takeIf { it.size == 4 && it[2] > 0 && it[3] > 0 }
        val sx = pre?.let { it[2] / aw } ?: 1.0; val sy = pre?.let { it[3] / ah } ?: 1.0
        val calibrated = fx != null && fy != null
        fun angles(w: Double, h: Double) = if (calibrated) fov(w * sx / (2 * fx!!)) to fov(h * sy / (2 * fy!!))
            else fov(w * pitchX / (2 * f)) to fov(h * pitchY / (2 * f))
        var (hx, vy) = angles(ew, eh)
        var (nhx, nvy) = angles(nw, nh)
        if (ExifOrientation.swapsDimensions(i.exifOrientation)) { hx = vy.also { vy = hx }; nhx = nvy.also { nvy = nhx } }
        val diag = fov(hypot(tan(Math.toRadians(hx / 2)), tan(Math.toRadians(vy / 2))))
        val method = when {
            crop == null || !i.geometryMatchesCapture -> FovMethod.ESTIMATED
            calibrated -> FovMethod.CALIBRATED
            else -> FovMethod.CALCULATED
        }
        val basis = buildString {
            append(if (calibrated) "lens intrinsics" else "focal length and sensor size")
            append(if (crop != null) "; capture crop region" else "; no crop region reported (zoom ratio only)")
            if (zoom != 1.0) append(String.format(java.util.Locale.ROOT, "; zoom ratio %.3f", zoom))
            if (!i.geometryMatchesCapture) append("; geometry of a different (logical) camera")
            append("; output aspect ${ow}x${oh}")
        }
        return FovResult(hx, vy, diag, nhx, nvy, method, basis)
    }
}

object OpticsJson {
    private fun d(v: Double?): JsonElement = if (v == null || v.isNaN() || v.isInfinite()) JsonNull else JsonPrimitive(v)
    private fun s(v: String?): JsonElement = if (v == null) JsonNull else JsonPrimitive(v)
    private fun b(v: Boolean?): JsonElement = if (v == null) JsonNull else JsonPrimitive(v)
    private fun il(v: List<Int>?): JsonElement = v?.let { JsonArray(it.map { x -> JsonPrimitive(x) }) } ?: JsonNull
    private fun dl(v: List<Double>?): JsonElement = v?.let { JsonArray(it.map { x -> d(x) }) } ?: JsonNull
    private fun o(vararg p: Pair<String, JsonElement>) = JsonObject(linkedMapOf(*p))

    fun encode(c: CameraOptics): JsonObject = o(
        "manufacturer" to s(c.manufacturer), "model" to s(c.model),
        "requested" to o("selection_mode" to s(c.requested.selectionMode), "physical_camera_id" to s(c.requested.physicalCameraId), "zoom_ratio" to d(c.requested.zoomRatio)),
        "reported" to c.reported.let { r -> o("logical_camera_id" to s(r.logicalCameraId), "active_physical_camera_id" to s(r.activePhysicalCameraId),
            "focal_length_mm" to d(r.focalLengthMm), "zoom_ratio" to d(r.zoomRatio), "crop_region" to il(r.cropRegion), "crop_region_source" to s(r.cropRegionSource),
            "intrinsics" to dl(r.intrinsics), "distortion" to dl(r.distortion), "optical_stabilization" to s(r.opticalStabilization),
            "video_stabilization" to s(r.videoStabilization), "distortion_correction" to s(r.distortionCorrection)) },
        "sensor" to c.sensor.let { x -> o("camera_id" to s(x.cameraId), "source" to s(x.source), "physical_width_mm" to d(x.physicalWidthMm),
            "physical_height_mm" to d(x.physicalHeightMm), "pixel_array" to il(x.pixelArray), "active_array" to il(x.activeArray),
            "pre_correction_array" to il(x.preCorrectionArray), "intrinsics" to dl(x.intrinsics), "distortion" to dl(x.distortion),
            "pose_rotation" to dl(x.poseRotation), "pose_translation" to dl(x.poseTranslation), "pose_reference" to s(x.poseReference),
            "available_focal_lengths_mm" to dl(x.availableFocalLengthsMm)) },
        "calculated" to c.calculated.let { k -> o("lens_type" to s(k.lensType), "native_magnification" to d(k.nativeMagnification),
            "digital_zoom" to d(k.digitalZoom), "effective_magnification" to d(k.effectiveMagnification), "equivalent_focal_mm" to d(k.equivalentFocalMm),
            "native_field_of_view" to b(k.nativeFieldOfView), "physical_lens_confirmed" to b(k.physicalLensConfirmed),
            "fov" to (k.fov?.let { f -> o("horizontal_deg" to d(f.horizontalDeg), "vertical_deg" to d(f.verticalDeg), "diagonal_deg" to d(f.diagonalDeg),
                "native_horizontal_deg" to d(f.nativeHorizontalDeg), "native_vertical_deg" to d(f.nativeVerticalDeg), "method" to s(f.method.name), "basis" to s(f.basis)) } ?: JsonNull)) },
        "notes" to JsonArray(c.notes.map { JsonPrimitive(it) }),
    )

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.dbl(k: String) = (this[k] as? JsonPrimitive)?.doubleOrNull
    private fun JsonObject.bool(k: String) = (this[k] as? JsonPrimitive)?.booleanOrNull
    private fun JsonObject.ints(k: String) = (this[k] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.toInt() }
    private fun JsonObject.dbls(k: String) = (this[k] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull }
    private fun JsonObject.sub(k: String) = this[k] as? JsonObject ?: JsonObject(emptyMap())

    /** Never throws; a damaged block decodes to null (the rest of the record is unaffected). */
    fun decode(e: JsonElement?): CameraOptics? = try {
        val j = e as? JsonObject
        if (j == null) null else {
            val q = j.sub("requested"); val r = j.sub("reported"); val x = j.sub("sensor"); val k = j.sub("calculated")
            val fv = k["fov"] as? JsonObject
            CameraOptics(
                j.str("manufacturer"), j.str("model"),
                OpticsRequested(q.str("selection_mode"), q.str("physical_camera_id"), q.dbl("zoom_ratio")),
                OpticsReported(r.str("logical_camera_id"), r.str("active_physical_camera_id"), r.dbl("focal_length_mm"), r.dbl("zoom_ratio"),
                    r.ints("crop_region"), r.str("crop_region_source"), r.dbls("intrinsics"), r.dbls("distortion"), r.str("optical_stabilization"),
                    r.str("video_stabilization"), r.str("distortion_correction")),
                OpticsSensor(x.str("camera_id"), x.str("source"), x.dbl("physical_width_mm"), x.dbl("physical_height_mm"), x.ints("pixel_array"),
                    x.ints("active_array"), x.ints("pre_correction_array"), x.dbls("intrinsics"), x.dbls("distortion"), x.dbls("pose_rotation"),
                    x.dbls("pose_translation"), x.str("pose_reference"), x.dbls("available_focal_lengths_mm")),
                OpticsCalculated(k.str("lens_type"), k.dbl("native_magnification"), k.dbl("digital_zoom"), k.dbl("effective_magnification"),
                    k.dbl("equivalent_focal_mm"), k.bool("native_field_of_view"), k.bool("physical_lens_confirmed"),
                    fv?.let { f -> FovResult(f.dbl("horizontal_deg"), f.dbl("vertical_deg"), f.dbl("diagonal_deg"), f.dbl("native_horizontal_deg"),
                        f.dbl("native_vertical_deg"), FovMethod.values().firstOrNull { it.name == f.str("method") } ?: FovMethod.UNKNOWN, f.str("basis") ?: "") }),
                (j["notes"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList(),
            )
        }
    } catch (ex: Exception) { null }
}

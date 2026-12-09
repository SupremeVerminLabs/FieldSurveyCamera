package com.fieldsurvey.app.camera

import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.os.Build
import com.fieldsurvey.core.CameraDescriptor
import com.fieldsurvey.core.CameraOptics
import com.fieldsurvey.core.FovCalc
import com.fieldsurvey.core.FovInputs
import com.fieldsurvey.core.FovMethod
import com.fieldsurvey.core.LensAccess
import com.fieldsurvey.core.LensCatalog
import com.fieldsurvey.core.LensOption
import com.fieldsurvey.core.LensType
import com.fieldsurvey.core.OpticsCalculated
import com.fieldsurvey.core.OpticsReported
import com.fieldsurvey.core.OpticsRequested
import com.fieldsurvey.core.OpticsSensor
import java.util.Locale
import kotlin.math.abs
import kotlin.math.tan

/** Per-physical-camera values from TotalCaptureResult.getPhysicalCameraTotalResults (reported). */
data class PhysicalResultInfo(val focalLengthMm: Double?, val zoomRatio: Double?, val cropRegion: List<Int>?, val intrinsics: List<Double>?, val distortion: List<Double>?)

/** Static facts about one camera id (logical or physical) read from CameraCharacteristics. */
class SensorFacts(
    val id: String, val parentId: String?, val facingBack: Boolean, val sensor: OpticsSensor,
    val maxPhotoMegapixels: Double?, val backwardCompatible: Boolean, val depthOnly: Boolean, val logicalMulti: Boolean,
    val physicalIds: List<String>, val zoomRange: Pair<Double, Double>?,
) {
    val focalMm: Double? get() = sensor.availableFocalLengthsMm?.firstOrNull()
}

/** What the app asked for when the shutter was pressed. */
data class CaptureRequestInfo(val openCameraId: String?, val selectionMode: String, val requestedPhysicalId: String?, val requestedZoom: Double?)

/**
 * Reads camera characteristics (all rear cameras, including physical lenses hidden inside a logical camera), builds the lens catalog,
 * assembles each photo's [CameraOptics] and writes the capabilities report. Values the phone does not report stay null.
 */
class OpticsProbe(private val cm: CameraManager) {
    private val cache = HashMap<String, SensorFacts?>()

    private fun rect(r: android.graphics.Rect?) = r?.let { listOf(it.left, it.top, it.width(), it.height()) }

    fun facts(id: String, parentId: String? = null): SensorFacts? = cache.getOrPut(id) {
        try {
            val c = cm.getCameraCharacteristics(id)
            val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.toList() ?: emptyList()
            val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val sizes = (map?.getOutputSizes(ImageFormat.JPEG)?.toList() ?: emptyList()) + (map?.getOutputSizes(ImageFormat.YUV_420_888)?.toList() ?: emptyList()) +
                (map?.getHighResolutionOutputSizes(ImageFormat.JPEG)?.toList() ?: emptyList())
            val maxMp = sizes.maxOfOrNull { it.width.toLong() * it.height }?.let { it / 1e6 }
            val phys = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            val pa = c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
            val logical = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA in caps
            val facing = c.get(CameraCharacteristics.LENS_FACING)
            val poseRef = c.get(CameraCharacteristics.LENS_POSE_REFERENCE)?.let {
                // numeric values: UNDEFINED (2) and AUTOMOTIVE (3) constants only exist from API 33/34
                when (it) { 0 -> "PRIMARY_CAMERA"; 1 -> "GYROSCOPE"; 2 -> "UNDEFINED"; 3 -> "AUTOMOTIVE"; else -> "ref $it" } }
            val zr = c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
            SensorFacts(
                id = id, parentId = parentId,
                facingBack = facing == CameraMetadata.LENS_FACING_BACK || (facing == null && parentId != null),
                sensor = OpticsSensor(
                    cameraId = id, source = if (logical) "logical" else "physical",
                    physicalWidthMm = phys?.width?.toDouble(), physicalHeightMm = phys?.height?.toDouble(),
                    pixelArray = pa?.let { listOf(it.width, it.height) },
                    activeArray = rect(c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)),
                    preCorrectionArray = rect(c.get(CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE)),
                    intrinsics = c.get(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION)?.map { it.toDouble() },
                    distortion = c.get(CameraCharacteristics.LENS_DISTORTION)?.map { it.toDouble() },
                    poseRotation = c.get(CameraCharacteristics.LENS_POSE_ROTATION)?.map { it.toDouble() },
                    poseTranslation = c.get(CameraCharacteristics.LENS_POSE_TRANSLATION)?.map { it.toDouble() },
                    poseReference = poseRef,
                    availableFocalLengthsMm = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.map { it.toDouble() },
                ),
                maxPhotoMegapixels = maxMp,
                backwardCompatible = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE in caps,
                depthOnly = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_DEPTH_OUTPUT in caps && CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE !in caps,
                logicalMulti = logical,
                physicalIds = if (logical) c.physicalCameraIds.toList() else emptyList(),
                zoomRange = zr?.let { it.lower.toDouble() to it.upper.toDouble() },
            )
        } catch (e: Exception) { null }
    }

    /** Every rear camera the framework lists plus the physical lenses inside logical cameras. [openable] = ids CameraX can open. */
    fun descriptors(openable: Set<String>): List<CameraDescriptor> {
        val out = LinkedHashMap<String, CameraDescriptor>()
        fun add(f: SensorFacts) {
            if (out.containsKey(f.id)) return
            out[f.id] = CameraDescriptor(f.id, f.parentId, f.focalMm, f.sensor.physicalWidthMm, f.sensor.physicalHeightMm, f.maxPhotoMegapixels,
                f.backwardCompatible, f.depthOnly, f.logicalMulti, f.id in openable)
        }
        val ids = try { cm.cameraIdList.toList() } catch (e: Exception) { emptyList() }
        for (id in (ids + openable).distinct()) {
            val f = facts(id) ?: continue
            if (!f.facingBack) continue
            add(f)
            for (p in f.physicalIds) facts(p, f.id)?.let { pf ->
                // a physical lens is listed under its logical parent even if it is also a top-level id
                out[pf.id + "@" + f.id] = CameraDescriptor(pf.id, f.id, pf.focalMm, pf.sensor.physicalWidthMm, pf.sensor.physicalHeightMm, pf.maxPhotoMegapixels,
                    pf.backwardCompatible, pf.depthOnly, false, false)
            }
        }
        return out.values.toList()
    }

    /**
     * The still's [CameraOptics]. Geometry comes from the physical lens that took it whenever the result says which one did;
     * otherwise from the opened (possibly logical) camera, and the FOV is then only ESTIMATED.
     */
    fun buildOptics(req: CaptureRequestInfo, res: CaptureResultInfo?, storedW: Int, storedH: Int, exif: Int, catalog: List<LensOption>): CameraOptics {
        val notes = ArrayList<String>()
        val open = req.openCameraId?.let { facts(it) }
        val active = res?.physicalCameraId
        val physResults = res?.physical ?: emptyMap()
        val geomId: String? = when {
            req.requestedPhysicalId != null && (req.requestedPhysicalId in physResults || active == req.requestedPhysicalId) -> req.requestedPhysicalId
            active != null && open?.logicalMulti == true -> active
            else -> req.openCameraId
        }
        val geom = geomId?.let { facts(it, if (it != req.openCameraId) req.openCameraId else null) }
        val geomIsPhysicalLens = geom != null && !geom.logicalMulti
        val pr = geomId?.let { physResults[it] }
        val cropFromPhysical = pr?.cropRegion != null
        val crop = if (cropFromPhysical) pr!!.cropRegion else if (geomId == req.openCameraId) res?.cropRegion else null
        val zoom = if (cropFromPhysical) pr!!.zoomRatio else if (geomId == req.openCameraId) res?.zoomRatio else null
        // focal: for a physical lens use what the result reported for it; for a logical camera use its own 1x focal length,
        // because its reported focal length may already include a lens switch that the zoom ratio also describes
        val focal = when {
            pr?.focalLengthMm != null -> pr.focalLengthMm
            geomIsPhysicalLens && geomId == req.openCameraId -> res?.focalLengthMm ?: geom?.focalMm
            else -> geom?.focalMm
        }
        val matches = geomIsPhysicalLens && (geomId == req.openCameraId || cropFromPhysical)
        if (open?.logicalMulti == true && active == null && physResults.isEmpty()) notes += "The phone did not report which physical lens took this photo; logical camera geometry was used"
        if (geomIsPhysicalLens && geomId != req.openCameraId && !cropFromPhysical) notes += "No crop region was reported for the physical lens; its field of view assumes no digital zoom"
        val fov = geom?.let { g ->
            FovCalc.compute(FovInputs(focal, g.sensor.physicalWidthMm, g.sensor.physicalHeightMm, g.sensor.pixelArray, g.sensor.activeArray,
                g.sensor.preCorrectionArray, pr?.intrinsics ?: (if (geomId == req.openCameraId) res?.intrinsics else null) ?: g.sensor.intrinsics,
                crop, zoom, if (geomId == req.openCameraId) req.requestedZoom else null, storedW, storedH, exif, matches))
        }
        val option = catalog.firstOrNull { it.cameraId == geomId }
        val nativeMag = option?.magnification
        val aw = geom?.sensor?.activeArray?.getOrNull(2)?.toDouble()
        val digital: Double? = when {
            geomIsPhysicalLens && crop != null && aw != null -> aw / (crop[2] / (zoom ?: 1.0))
            geomIsPhysicalLens && geomId != req.openCameraId -> null
            geomIsPhysicalLens -> req.requestedZoom?.let { z -> nativeMag?.let { z / it } }
            else -> null
        }
        val effective = when {
            nativeMag != null && digital != null -> nativeMag * digital
            !geomIsPhysicalLens -> res?.zoomRatio ?: req.requestedZoom
            else -> null
        }
        val equiv = fov?.diagonalDeg?.let { d -> 43.2666 / (2 * tan(Math.toRadians(d / 2))) }
        val confirmed = req.requestedPhysicalId?.let { want ->
            when {
                want in physResults || active == want -> true
                active != null -> false
                else -> null
            }
        }
        if (confirmed == false) notes += "Requested lens ${req.requestedPhysicalId} but the camera reported lens $active"
        if (fov?.method == FovMethod.CALIBRATED || fov?.method == FovMethod.CALCULATED) notes += "Field of view is calculated from camera metadata, not independently calibrated; not survey-grade"
        return CameraOptics(
            manufacturer = Build.MANUFACTURER, model = Build.MODEL,
            requested = OpticsRequested(req.selectionMode, req.requestedPhysicalId, req.requestedZoom),
            reported = OpticsReported(req.openCameraId, active, res?.focalLengthMm, res?.zoomRatio, crop,
                if (crop == null) null else if (cropFromPhysical) "physical_result" else "logical_result",
                pr?.intrinsics ?: res?.intrinsics, pr?.distortion ?: res?.distortion, res?.opticalStabilization, res?.videoStabilization, res?.distortionCorrection),
            sensor = geom?.sensor ?: OpticsSensor(req.openCameraId, null, null, null, null, null, null, null, null, null, null, null, null),
            calculated = OpticsCalculated(
                lensType = (option?.type ?: if (geomIsPhysicalLens && nativeMag != null) LensCatalog.type(nativeMag) else LensType.UNKNOWN).name,
                nativeMagnification = nativeMag, digitalZoom = digital, effectiveMagnification = effective, equivalentFocalMm = equiv,
                nativeFieldOfView = digital?.let { abs(it - 1.0) < 0.02 },
                physicalLensConfirmed = confirmed, fov = fov,
            ),
            notes = notes,
        )
    }

    /** Text report of every rear camera and what the app decided about it; for the user to share from Settings › Diagnostics. */
    fun report(openable: Set<String>, catalog: List<LensOption>, primaryId: String?, unsupported: Set<String>): String = buildString {
        appendLine("Camera capabilities report")
        appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE}), Android ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT}")
        appendLine("Primary (CameraX default back camera): ${primaryId ?: "none"}")
        appendLine("Opened directly by CameraX: ${openable.sorted().joinToString().ifEmpty { "none" }}")
        appendLine()
        val all = try { cm.cameraIdList.toList() } catch (e: Exception) { emptyList() }
        val seen = HashSet<String>()
        fun describe(id: String, parent: String?) {
            val f = facts(id, parent) ?: run { appendLine("Camera $id: characteristics unavailable"); return }
            val s = f.sensor
            appendLine("Camera $id${parent?.let { " (physical lens of logical $it)" } ?: ""}: ${if (f.facingBack) "back" else "not back"}" +
                (if (f.logicalMulti) ", LOGICAL multi-camera of ${f.physicalIds}" else ""))
            appendLine("  focal ${s.availableFocalLengthsMm ?: "?"} mm, sensor ${s.physicalWidthMm ?: "?"} x ${s.physicalHeightMm ?: "?"} mm, pixel array ${s.pixelArray ?: "?"}")
            appendLine("  active ${s.activeArray ?: "?"}, pre-correction ${s.preCorrectionArray ?: "?"}, zoom range ${f.zoomRange ?: "not reported"}")
            appendLine("  max photo ${f.maxPhotoMegapixels?.let { String.format(Locale.ROOT, "%.1f MP", it) } ?: "no stream map"}, backward compatible ${f.backwardCompatible}, depth only ${f.depthOnly}")
            appendLine("  intrinsics ${s.intrinsics ?: "not reported"}, distortion ${s.distortion ?: "not reported"}")
            appendLine("  pose rotation ${s.poseRotation ?: "?"}, translation ${s.poseTranslation ?: "?"}, reference ${s.poseReference ?: "?"}")
            for (p in f.physicalIds) if (seen.add("$p@$id")) describe(p, id)
        }
        for (id in (all + openable).distinct()) if (seen.add(id)) describe(id, null)
        appendLine()
        appendLine("Lens buttons offered:")
        if (catalog.isEmpty()) appendLine("  none (multi-lens zoom only)")
        catalog.forEach { o ->
            appendLine("  ${o.label} ${o.type}: camera ${o.cameraId}, ${if (o.access == LensAccess.DIRECT) "opened directly" else "physical stream of logical ${o.openId}"}, " +
                String.format(Locale.ROOT, "magnification %.4f, equiv %.1f mm", o.magnification, o.equivalentFocalMm ?: Double.NaN))
        }
        if (unsupported.isNotEmpty()) appendLine("Physical lenses that failed on this phone and are hidden: ${unsupported.sorted()}")
        appendLine()
        appendLine("Physical lens selection uses CameraX Camera2Interop setPhysicalCameraId. It only works where the manufacturer allows")
        appendLine("third-party apps to stream from that lens; a lens that fails or reports a different active lens is hidden automatically.")
    }
}

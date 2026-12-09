package com.fieldsurvey.app.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.os.SystemClock
import android.util.Size
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionFilter
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.fieldsurvey.app.data.DiagnosticLog
import com.fieldsurvey.core.LensAccess
import com.fieldsurvey.core.LensCatalog
import com.fieldsurvey.core.LensMath
import com.fieldsurvey.core.LensOption
import com.fieldsurvey.core.LensRole
import com.fieldsurvey.core.LensSpec
import com.fieldsurvey.core.PixelSize
import com.fieldsurvey.core.ResolutionCatalog
import com.fieldsurvey.core.SizeOption
import com.fieldsurvey.core.ZoomChips
import com.fieldsurvey.core.ZoomPlanner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

/** Per-capture sensor/lens values taken from the Camera2 capture result whose SENSOR_TIMESTAMP matches the delivered image. */
data class CaptureResultInfo(
    val sensorTimestampNs: Long,
    val exposureTimeNs: Long?, val iso: Int?, val fNumber: Double?, val focalLengthMm: Double?,
    val physicalCameraId: String?, val focusDistanceDiopters: Float?,
    val zoomRatio: Double? = null, val cropRegion: List<Int>? = null,
    val intrinsics: List<Double>? = null, val distortion: List<Double>? = null,
    val opticalStabilization: String? = null, val videoStabilization: String? = null, val distortionCorrection: String? = null,
    /** Per-physical-lens results, keyed by physical camera id (only for streams from physical lenses, or when the HAL adds them). */
    val physical: Map<String, PhysicalResultInfo> = emptyMap(),
)

/** Camera settings in force for one capture (written into the record). */
data class FrameCameraSettings(
    val lensLabel: String, val equivalentFocalMm: Double?, val exposureMode: String, val focusMode: String,
    val focusDistanceDiopters: Double?, val whiteBalance: String, val flashMode: String, val captureMode: String,
)

/** A still frame exactly as delivered by the camera pipeline: JPEG bytes are NOT re-encoded, resized or cropped. */
class CapturedFrame(
    val jpeg: ByteArray,
    val widthPx: Int, val heightPx: Int,
    val rotationDegrees: Int,
    val pressElapsedNs: Long, val pressWallMs: Long, val callbackElapsedNs: Long,
    val cameraTimestampNs: Long?, val cameraTimestampRealtime: Boolean,
    val cameraId: String?, val zoomRatio: Double?,
    val cropRectIsFullFrame: Boolean,
    val requestedResolution: String,
    val sensorOrientationDeg: Int?,
    val settings: FrameCameraSettings,
    /** Sensor long/short side ratio of the camera that took the frame (for crop-aware field of view). */
    val sensorAspect: Double?,
    /** Lens selection and zoom the app requested when the shutter was pressed. */
    val request: CaptureRequestInfo? = null,
)

/** One rear camera CameraX can open, with the facts the UI and records need. */
class CameraLens(
    val id: String,
    val spec: LensSpec,
    val logicalMulti: Boolean,
    val physicalIds: List<String>,
    val physicalEquivMm: List<Double>,
    /** 35 mm-equivalent focal length per physical camera id (logical multi-cameras only). */
    val physicalEquivById: Map<String, Double> = emptyMap(),
    val sizes: List<SizeOption>,
    val manualSensor: Boolean,
    val isoRange: IntRange?,
    val exposureRangeNs: LongRange?,
    /** LENS_INFO_MINIMUM_FOCUS_DISTANCE in diopters; 0 = fixed focus. */
    val minFocusDiopters: Float,
    val awbModes: List<Int>,
    val hasFlash: Boolean,
    val timestampSource: Int?,
    val sensorOrientation: Int?,
    val info: CameraInfo,
) {
    var label: String = "camera $id"
}

/** LOGICAL / SWITCHED = multi-lens automatic; MANUAL_LENS = a separately openable camera locked; PHYSICAL_LOCK = one physical lens of a logical camera locked. */
enum class ZoomMode { LOGICAL, SWITCHED, MANUAL_LENS, PHYSICAL_LOCK }

data class ZoomChip(val label: String, val zoom: Double)

/** Manual ("pro") controls. null = automatic. */
data class ProSettings(
    val iso: Int? = null,
    val exposureNs: Long? = null,
    /** Diopters (1/m); 0 = infinity. */
    val focusDiopters: Float? = null,
    val awbMode: Int = CameraMetadata.CONTROL_AWB_MODE_AUTO,
) {
    val manualExposure: Boolean get() = iso != null || exposureNs != null
    val isAuto: Boolean get() = !manualExposure && focusDiopters == null && awbMode == CameraMetadata.CONTROL_AWB_MODE_AUTO
}

data class EngineState(
    val bound: Boolean = false,
    val mode: ZoomMode = ZoomMode.LOGICAL,
    val lensId: String? = null,
    val lensLabel: String = "",
    val zoom: Double = 1.0,
    val minZoom: Double = 1.0,
    val maxZoom: Double = 1.0,
    val chips: List<ZoomChip> = emptyList(),
    val focusLocked: Boolean = false,
    val resolution: SizeOption? = null,
    val error: String? = null,
    /** Lens buttons for this phone, widest first (empty until the cameras are known). */
    val lensOptions: List<LensOption> = emptyList(),
    /** cameraId of the locked lens button, or null for Multi-Lens. */
    val selectedLens: String? = null,
    /** A lens change is in progress: the shutter is held until the new camera delivers frames (so photos never get the wrong lens metadata). */
    val transitioning: Boolean = false,
    /** For a locked physical lens: true = the camera reports that lens, false = it reports another, null = it does not say. */
    val lensConfirmed: Boolean? = null,
    /** One-off message for the user (e.g. a lens this phone does not allow). */
    val notice: String? = null,
)

class CameraEngine(private val context: Context) {
    private val mainExecutor = ContextCompat.getMainExecutor(context)
    private val captureExecutor = Executors.newSingleThreadExecutor()
    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager

    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: androidx.camera.video.VideoCapture<androidx.camera.video.Recorder>? = null
    private var recording: androidx.camera.video.Recording? = null
    /** Video mode binds Preview + VideoCapture instead of ImageCapture. */
    var videoMode: Boolean = false; private set
    private var preview: Preview? = null
    private var previewView: PreviewView? = null
    private var owner: LifecycleOwner? = null
    private var observedView: PreviewView? = null
    private var previewRotation = 0
    private var captureRotation = 0

    private val results = ArrayDeque<CaptureResultInfo>()
    @Volatile private var resultMisses = 0

    private val _lenses = MutableStateFlow<List<CameraLens>>(emptyList())
    val lenses: StateFlow<List<CameraLens>> = _lenses
    private val _state = MutableStateFlow(EngineState())
    val state: StateFlow<EngineState> = _state
    /** Last preview frame shown while a lens switch rebinds the camera (null otherwise). */
    private val _freezeFrame = MutableStateFlow<Bitmap?>(null)
    val freezeFrame: StateFlow<Bitmap?> = _freezeFrame
    private val _pro = MutableStateFlow(ProSettings())
    val pro: StateFlow<ProSettings> = _pro
    @Volatile var lastResult: CaptureResultInfo? = null; private set

    // Bind parameters (set by the screen)
    private var jpegQuality = 100
    private var fastShutter = true
    private var resolutionByLens: Map<String, String> = emptyMap()
    private var flashMode = ImageCapture.FLASH_MODE_OFF
    private var manualLensId: String? = null
    private var planner: ZoomPlanner? = null
    private var mainLens: CameraLens? = null
    private var currentLens: CameraLens? = null
    private var pendingDigital: Double = 1.0
    val probe = OpticsProbe(cameraManager)
    /** Physical lens of a logical camera locked by its button (PHYSICAL_LOCK); null otherwise. */
    private var physicalLock: LensOption? = null
    private val capsPrefs = context.getSharedPreferences("camera_caps", Context.MODE_PRIVATE)
    /** Physical lens ids this phone refused or ignored; hidden from the lens buttons. Kept per device model. */
    private val unsupportedPhysical: MutableSet<String> = (capsPrefs.getStringSet("unsupported_physical_" + android.os.Build.MODEL, emptySet()) ?: emptySet()).toMutableSet()
    @Volatile private var resultsSinceBind = 0
    /** True from a (re)bind until the new camera is confirmed streaming; results are only inspected while it is open. */
    @Volatile private var transitionOpen = false
    @Volatile private var bindGeneration = 0
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    @Volatile var cameraId: String? = null; private set
    @Volatile var timestampSourceRealtime: Boolean = false; private set
    @Volatile var timestampSourceLabel: String = "unknown"; private set
    @Volatile var sensorOrientationDeg: Int? = null; private set

    val isBound: Boolean get() = camera != null

    // ---------------------------------------------------------------------------------------------------------------
    data class BindConfig(val jpegQuality: Int, val fastShutter: Boolean, val resolutionByLens: Map<String, String>, val flashMode: Int)

    fun start(owner: LifecycleOwner, view: PreviewView, previewRotation: Int, captureRotation: Int, config: BindConfig, onError: (String) -> Unit) {
        this.owner = owner; this.previewView = view; this.previewRotation = previewRotation; this.captureRotation = captureRotation
        jpegQuality = config.jpegQuality; fastShutter = config.fastShutter; resolutionByLens = config.resolutionByLens; flashMode = config.flashMode
        view.scaleType = PreviewView.ScaleType.FIT_CENTER          // never crop the on-screen view of the frame
        if (observedView !== view) {
            observedView = view
            view.previewStreamState.observe(owner) { s -> if (s == PreviewView.StreamState.STREAMING) _freezeFrame.value = null }
        }
        if (provider != null) { bindCurrent(onError); return }
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                provider = future.get()
                discover()
                bindCurrent(onError)
            } catch (e: Exception) {
                DiagnosticLog.add("Camera start failed: ${e.message}")
                _state.value = _state.value.copy(error = e.message ?: e.javaClass.simpleName)
                onError(e.message ?: e.javaClass.simpleName)
            }
        }, mainExecutor)
    }

    fun unbind() {
        provider?.unbindAll()
        camera = null; imageCapture = null; preview = null
        _state.value = _state.value.copy(bound = false)
    }

    private fun discover() {
        val p = provider ?: return
        val infos = p.availableCameraInfos.filter { it.lensFacing == CameraSelector.LENS_FACING_BACK }
        val list = infos.mapNotNull { info -> try { describe(info) } catch (e: Exception) { DiagnosticLog.add("Lens describe failed: ${e.message}"); null } }
        // CameraX's own default back camera is the "main" lens.
        val defaultInfo = try { CameraSelector.DEFAULT_BACK_CAMERA.filter(infos).firstOrNull() } catch (e: Exception) { null }
        val main = list.firstOrNull { it.info == defaultInfo } ?: list.firstOrNull()
        mainLens = main
        if (main != null) {
            for (l in list) {
                val r = l.spec.equivalentFocalMm / main.spec.equivalentFocalMm
                l.label = when {
                    l.id == main.id && main.spec.minZoomRatio < 0.95 -> "main (multi-lens)"
                    l.id == main.id -> "main"
                    r < 0.85 -> "ultra-wide"
                    r > 1.5 -> "telephoto"
                    else -> "camera ${l.id}"
                }
            }
            // Separate lenses usable for switched zoom: distinct focal lengths, real photo cameras (>= 2 MP).
            val distinct = list.filter { it.sizes.any { s -> s.size.megapixels >= 2.0 } }
                .distinctBy { Math.round(it.spec.equivalentFocalMm / 2.0) }
            planner = if (main.spec.minZoomRatio < 0.95 || distinct.size < 2) null
                else ZoomPlanner(distinct.map { it.spec }, main.spec)
        }
        _lenses.value = list
        rebuildCatalog()
        DiagnosticLog.add("Cameras: " + list.joinToString { "${it.id}:${it.label} ${String.format(Locale.ROOT, "%.0f", it.spec.equivalentFocalMm)}mm zoom ${it.spec.minZoomRatio}-${it.spec.maxZoomRatio}" +
            (if (it.logicalMulti) " logical${it.physicalIds}" else "") })
    }

    private fun rebuildCatalog() {
        val main = mainLens ?: return
        val options = try {
            LensCatalog.build(probe.descriptors(_lenses.value.map { it.id }.toSet()), main.id)
                .filterNot { it.access == LensAccess.PHYSICAL_STREAM && it.cameraId in unsupportedPhysical }
        } catch (e: Exception) { DiagnosticLog.add("Lens catalog failed: ${e.message}"); emptyList() }
        _state.value = _state.value.copy(lensOptions = options)
        DiagnosticLog.add("Lens buttons: " + options.joinToString { "${it.label}=${it.cameraId}(${it.access})" }.ifEmpty { "none" })
    }

    /** Full capabilities report (Settings › Diagnostics). */
    fun capabilitiesReport(): String = probe.report(_lenses.value.map { it.id }.toSet(), _state.value.lensOptions, mainLens?.id, unsupportedPhysical)

    @OptIn(ExperimentalCamera2Interop::class)
    private fun describe(info: CameraInfo): CameraLens {
        val c2 = Camera2CameraInfo.from(info)
        val id = c2.cameraId
        val focal = c2.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()?.toDouble() ?: 4.0
        val phys = c2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val zoomRange = c2.getCameraCharacteristic(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
        val maxDigital = c2.getCameraCharacteristic(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM)?.toDouble() ?: 1.0
        val caps = c2.getCameraCharacteristic(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.toList() ?: emptyList()
        val logical = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA in caps
        val physicalIds = if (logical) try { cameraManager.getCameraCharacteristics(id).physicalCameraIds.toList() } catch (e: Exception) { emptyList() } else emptyList()
        val physicalEquivById = physicalIds.mapNotNull { pid ->
            try {
                val pc = cameraManager.getCameraCharacteristics(pid)
                val f = pc.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()?.toDouble()
                val s = pc.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
                if (f != null && s != null) pid to LensMath.equivalentFocalMm(f, s.width.toDouble(), s.height.toDouble()) else null
            } catch (e: Exception) { null }
        }.toMap()
        val physicalEquiv = physicalEquivById.values.toList()
        val map = c2.getCameraCharacteristic(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val normal = map?.getOutputSizes(ImageFormat.JPEG)?.map { PixelSize(it.width, it.height) } ?: emptyList()
        val high = map?.getHighResolutionOutputSizes(ImageFormat.JPEG)?.map { PixelSize(it.width, it.height) } ?: emptyList()
        val active = c2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)?.let { PixelSize(it.width(), it.height()) }
        val activeMax = c2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE_MAXIMUM_RESOLUTION)?.let { PixelSize(it.width(), it.height()) }
        val iso = c2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        val exp = c2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        return CameraLens(
            id = id,
            spec = LensSpec(id, focal, phys?.width?.toDouble() ?: 6.4, phys?.height?.toDouble() ?: 4.8,
                minZoomRatio = zoomRange?.lower?.toDouble() ?: 1.0, maxZoomRatio = zoomRange?.upper?.toDouble() ?: maxDigital),
            logicalMulti = logical, physicalIds = physicalIds, physicalEquivMm = physicalEquiv, physicalEquivById = physicalEquivById,
            sizes = ResolutionCatalog.build(active, activeMax, normal, high),
            manualSensor = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in caps,
            isoRange = iso?.let { it.lower..it.upper }, exposureRangeNs = exp?.let { it.lower..it.upper },
            minFocusDiopters = c2.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f,
            awbModes = c2.getCameraCharacteristic(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)?.toList() ?: listOf(CameraMetadata.CONTROL_AWB_MODE_AUTO),
            hasFlash = c2.getCameraCharacteristic(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true,
            timestampSource = c2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE),
            sensorOrientation = c2.getCameraCharacteristic(CameraCharacteristics.SENSOR_ORIENTATION),
            info = info,
        )
    }

    private fun modeNow(): ZoomMode = when {
        physicalLock != null -> ZoomMode.PHYSICAL_LOCK
        manualLensId != null -> ZoomMode.MANUAL_LENS
        planner != null -> ZoomMode.SWITCHED
        else -> ZoomMode.LOGICAL
    }

    private fun bindCurrent(onError: (String) -> Unit = {}) {
        if (recording != null) { DiagnosticLog.add("Rebind skipped: a video is recording"); return }
        val lens = when (modeNow()) {
            ZoomMode.MANUAL_LENS -> _lenses.value.firstOrNull { it.id == manualLensId } ?: mainLens
            ZoomMode.PHYSICAL_LOCK -> _lenses.value.firstOrNull { it.id == physicalLock?.openId } ?: mainLens
            ZoomMode.SWITCHED -> currentLens ?: mainLens
            ZoomMode.LOGICAL -> mainLens
        }
        if (lens == null) { onError("No rear camera found"); _state.value = _state.value.copy(error = "No rear camera found"); return }
        bindLens(lens, onError)
    }

    private fun is16x9(s: SizeOption?) = s != null && abs(s.size.width.toDouble() / s.size.height - 16.0 / 9) < 0.02

    @OptIn(ExperimentalCamera2Interop::class)
    private fun bindLens(lens: CameraLens, onError: (String) -> Unit = {}) {
        val p = provider ?: return
        val o = owner ?: return
        val view = previewView ?: return
        try {
            val chosen = ResolutionCatalog.choose(lens.sizes, resolutionByLens[lens.id])
            val selectorBuilder = ResolutionSelector.Builder()
            if (chosen != null) {
                val want = Size(chosen.size.width, chosen.size.height)
                val ratio = if (is16x9(chosen)) AspectRatio.RATIO_16_9 else AspectRatio.RATIO_4_3
                selectorBuilder
                    .setAspectRatioStrategy(AspectRatioStrategy(ratio, AspectRatioStrategy.FALLBACK_RULE_AUTO))
                    .setResolutionStrategy(ResolutionStrategy(want, ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
                    .setResolutionFilter(ResolutionFilter { supported, _ -> supported.sortedBy { if (it == want) 0 else 1 } })
                if (chosen.highResolution) selectorBuilder.setAllowedResolutionMode(ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE)
            } else {
                selectorBuilder.setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
            }
            val captureBuilder = ImageCapture.Builder()
                .setCaptureMode(if (fastShutter) ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY else ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .setResolutionSelector(selectorBuilder.build())
                .setJpegQuality(jpegQuality.coerceIn(50, 100))
                .setTargetRotation(captureRotation)
                .setFlashMode(flashMode)
            Camera2Interop.Extender(captureBuilder).setSessionCaptureCallback(resultCallback)
            // Physical lens lock: every bound use case streams from the same physical lens (CameraX requires one id for all)
            val lockId = physicalLock?.physicalId
            if (lockId != null) Camera2Interop.Extender(captureBuilder).setPhysicalCameraId(lockId)
            val capture = captureBuilder.build()

            val prevBuilder = Preview.Builder()
                .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(
                    if (is16x9(chosen)) AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY else AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY).build())
                .setTargetRotation(previewRotation)
            if (lockId != null) Camera2Interop.Extender(prevBuilder).setPhysicalCameraId(lockId)
            val prev = prevBuilder.build()
            prev.setSurfaceProvider(view.surfaceProvider)

            p.unbindAll()
            val cam = if (videoMode) {
                val recorder = androidx.camera.video.Recorder.Builder()
                    .setQualitySelector(androidx.camera.video.QualitySelector.from(androidx.camera.video.Quality.FHD,
                        androidx.camera.video.FallbackStrategy.lowerQualityOrHigherThan(androidx.camera.video.Quality.SD)))
                    .build()
                val vcb = androidx.camera.video.VideoCapture.Builder(recorder).setTargetRotation(captureRotation)
                if (lockId != null) Camera2Interop.Extender(vcb).setPhysicalCameraId(lockId)
                val vc = vcb.build()
                videoCapture = vc; imageCapture = null
                p.bindToLifecycle(o, lens.info.cameraSelector, prev, vc)
            } else {
                videoCapture = null
                p.bindToLifecycle(o, lens.info.cameraSelector, prev, capture).also { imageCapture = capture }
            }
            camera = cam; preview = prev; currentLens = lens
            cameraId = lens.id
            sensorOrientationDeg = lens.sensorOrientation
            timestampSourceRealtime = lens.timestampSource == CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
            timestampSourceLabel = when (lens.timestampSource) {
                CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME -> "REALTIME"
                CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_UNKNOWN -> "UNKNOWN"
                null -> "not reported"
                else -> "other(${lens.timestampSource})"
            }
            applyPro()
            // a locked physical lens stays at its native field of view: no logical zoom ratio is sent
            if (lockId == null) cam.cameraControl.setZoomRatio(pendingDigital.coerceIn(lens.spec.minZoomRatio, lens.spec.maxZoomRatio.coerceAtLeast(1.0)).toFloat())
            beginTransition()
            publishState(lens, chosen)
            DiagnosticLog.add("Camera bound: id=${lens.id} (${lens.label}), size=${chosen?.label ?: "auto"}, timestampSource=$timestampSourceLabel, mode=${modeNow()}")
        } catch (e: Exception) {
            DiagnosticLog.add("Camera bind failed: ${e.message}")
            physicalLock?.let { bad ->
                // this phone will not stream from that physical lens: hide it and go back to multi-lens zoom
                markUnsupported(bad, "bind failed: ${e.message}")
                physicalLock = null; pendingDigital = 1.0
                bindCurrent(onError)
                return
            }
            _freezeFrame.value = null
            _state.value = _state.value.copy(bound = false, error = e.message ?: e.javaClass.simpleName)
            onError(e.message ?: e.javaClass.simpleName)
        }
    }

    private fun publishState(lens: CameraLens, size: SizeOption?) {
        val main = mainLens ?: lens
        val mode = modeNow()
        val minZ: Double; val maxZ: Double; val chips: List<ZoomChip>
        when (mode) {
            ZoomMode.SWITCHED -> {
                val pl = planner!!
                minZ = pl.minZoom; maxZ = pl.maxZoom
                chips = pl.stops.map { (_, base) -> ZoomChip(chipLabel(base), base) }
            }
            ZoomMode.LOGICAL -> {
                minZ = lens.spec.minZoomRatio; maxZ = lens.spec.maxZoomRatio.coerceAtLeast(1.0)
                // The logical camera at 1x is its main physical lens: the physical lens closest to the logical camera's own focal length.
                val mainEquiv = lens.physicalEquivMm.minByOrNull { abs(it - lens.spec.equivalentFocalMm) }
                chips = ZoomChips.forLogical(minZ, maxZ, mainEquiv, lens.physicalEquivMm).map { ZoomChip(chipLabel(it), it) }
            }
            ZoomMode.MANUAL_LENS -> {
                val base = lens.spec.equivalentFocalMm / main.spec.equivalentFocalMm
                minZ = base * lens.spec.minZoomRatio; maxZ = base * lens.spec.maxZoomRatio.coerceAtLeast(1.0)
                chips = listOf(ZoomChip(chipLabel(base), base))
            }
            ZoomMode.PHYSICAL_LOCK -> {
                // native field of view only: digital zoom on a physical stream is not reliable across phones, so the slider is off
                val base = physicalLock?.magnification ?: 1.0
                minZ = base; maxZ = base; chips = emptyList()
            }
        }
        val selected = physicalLock?.cameraId ?: manualLensId?.let { id -> _state.value.lensOptions.firstOrNull { it.cameraId == id && it.access == LensAccess.DIRECT }?.cameraId }
        _state.value = _state.value.copy(bound = true, mode = mode, lensId = lens.id, lensLabel = physicalLock?.let { "${it.label} ${it.type.name.lowercase()} (locked)" } ?: lens.label,
            minZoom = minZ, maxZoom = maxZ, chips = chips, resolution = size, error = null, focusLocked = false, zoom = effectiveZoom(lens, pendingDigital),
            selectedLens = selected, lensConfirmed = null)
    }

    /**
     * Chip label shown to the user. Lens bases are real focal-length ratios (a "3x" telephoto is often 2.93x), so the label snaps to the
     * nearest half step when within 0.15 of it (2.93 reads "3×"). Display only: the zoom actually applied and recorded stays the true ratio.
     */
    private fun chipLabel(z: Double): String {
        if (z < 0.95) return String.format(Locale.ROOT, "%.1f", z)
        val n = Math.round(z * 2) / 2.0
        val shown = if (abs(z - n) <= 0.15) n else z
        return if (abs(shown - Math.round(shown)) < 0.05) "${Math.round(shown)}×" else String.format(Locale.ROOT, "%.1f×", shown)
    }

    /**
     * Which physical lens is producing the preview right now, e.g. "tele 69 mm". Separate cameras: the bound one. Logical multi-camera:
     * the id the camera reports in its latest frame result; many phones do not report it, and then this says so instead of guessing.
     */
    fun activeLensLabel(): String? {
        val lens = currentLens ?: return null
        return when (modeNow()) {
            // a single plain camera (no hidden lenses) is always its own lens: nothing needs to be reported
            ZoomMode.LOGICAL -> if (lens.physicalIds.isEmpty()) LensRole.label(lens.spec.equivalentFocalMm, (mainLens ?: lens).spec.equivalentFocalMm) else {
                val mainEquiv = lens.physicalEquivMm.minByOrNull { abs(it - lens.spec.equivalentFocalMm) }
                LensRole.label(lastResult?.physicalCameraId?.let { lens.physicalEquivById[it] }, mainEquiv)
            }
            ZoomMode.PHYSICAL_LOCK -> physicalLock?.let { o ->
                val tag = when (_state.value.lensConfirmed) { true -> "locked, confirmed"; false -> "NOT the requested lens"; null -> "locked, not confirmed by phone" }
                "${o.type.name.lowercase()} ${o.label} ($tag)"
            }
            else -> LensRole.label(lens.spec.equivalentFocalMm, (mainLens ?: lens).spec.equivalentFocalMm)
        }
    }

    private fun effectiveZoom(lens: CameraLens, digital: Double): Double = when (modeNow()) {
        ZoomMode.LOGICAL -> digital
        ZoomMode.PHYSICAL_LOCK -> physicalLock?.magnification ?: 1.0
        else -> (lens.spec.equivalentFocalMm / (mainLens ?: lens).spec.equivalentFocalMm) * digital
    }

    // ---- zoom / lens ----------------------------------------------------------------------------------------------
    /** Sets the effective zoom (1.0 = main lens 1x). Hands over between lenses automatically unless a lens is locked. */
    fun setZoom(requested: Double) {
        val cam = camera ?: return
        val lens = currentLens ?: return
        val st = _state.value
        val z = requested.coerceIn(st.minZoom, st.maxZoom)
        when (modeNow()) {
            ZoomMode.PHYSICAL_LOCK -> return          // native field of view only
            ZoomMode.LOGICAL -> { cam.cameraControl.setZoomRatio(z.toFloat()); pendingDigital = z; _state.value = st.copy(zoom = z) }
            ZoomMode.MANUAL_LENS -> {
                val base = effectiveZoom(lens, 1.0)
                val d = (z / base).coerceIn(lens.spec.minZoomRatio, lens.spec.maxZoomRatio.coerceAtLeast(1.0))
                cam.cameraControl.setZoomRatio(d.toFloat()); pendingDigital = d; _state.value = st.copy(zoom = base * d)
            }
            ZoomMode.SWITCHED -> {
                if (recording != null) {
                    // a lens switch would unbind the video: stay on this lens, digital zoom within its own range
                    val base = effectiveZoom(lens, 1.0)
                    val d = (z / base).coerceIn(lens.spec.minZoomRatio.coerceAtLeast(1.0), lens.spec.maxZoomRatio.coerceAtLeast(1.0))
                    cam.cameraControl.setZoomRatio(d.toFloat()); pendingDigital = d; _state.value = st.copy(zoom = base * d)
                    return
                }
                val t = planner!!.plan(z, lens.spec)
                pendingDigital = t.digitalRatio
                if (t.lens.cameraId != lens.id) {
                    val next = _lenses.value.firstOrNull { it.id == t.lens.cameraId } ?: return
                    switchTo(next)
                } else {
                    cam.cameraControl.setZoomRatio(t.digitalRatio.toFloat()); _state.value = st.copy(zoom = t.effectiveZoom)
                }
            }
        }
    }

    private fun switchTo(lens: CameraLens) {
        _freezeFrame.value = try { previewView?.bitmap } catch (e: Exception) { null }
        bindLens(lens)
    }

    /** null = automatic lens handover; an id = use only that camera (manual lens choice). */
    fun lockLens(id: String?) {
        if (recording != null) return
        physicalLock = null
        manualLensId = id
        pendingDigital = 1.0
        currentLens = null
        _freezeFrame.value = try { previewView?.bitmap } catch (e: Exception) { null }
        bindCurrent()
    }
    val lockedLensId: String? get() = manualLensId

    /**
     * Lens buttons. null = Multi-Lens (automatic handover). A lens = lock that physical camera at its native field of view
     * (opened directly when the phone exposes it, else as a physical stream of the logical camera). Pressing the selected lens
     * again resets its digital zoom.
     */
    fun selectLens(option: LensOption?) {
        if (recording != null) return
        val st = _state.value
        if (option == null) {
            if (physicalLock == null && manualLensId == null) return
            physicalLock = null; manualLensId = null; pendingDigital = 1.0; currentLens = null
            _freezeFrame.value = try { previewView?.bitmap } catch (e: Exception) { null }
            bindCurrent(); return
        }
        if (st.selectedLens == option.cameraId) {
            if (option.access == LensAccess.DIRECT) setZoom(option.magnification)   // back to native, no digital zoom
            return
        }
        if (option.access == LensAccess.DIRECT) { lockLens(option.cameraId); return }
        manualLensId = null; physicalLock = option; pendingDigital = 1.0; currentLens = null
        _freezeFrame.value = try { previewView?.bitmap } catch (e: Exception) { null }
        bindCurrent()
    }

    fun clearNotice() { _state.value = _state.value.copy(notice = null) }

    /** Diagnostics: show lenses hidden after a failure again (for example after a system update). */
    fun resetHiddenLenses() {
        unsupportedPhysical.clear()
        capsPrefs.edit().remove("unsupported_physical_" + android.os.Build.MODEL).apply()
        rebuildCatalog()
    }
    val hiddenLensCount: Int get() = unsupportedPhysical.size

    private fun markUnsupported(o: LensOption, why: String) {
        DiagnosticLog.add("Physical lens ${o.cameraId} (${o.label}) not usable on this phone: $why")
        unsupportedPhysical += o.cameraId
        capsPrefs.edit().putStringSet("unsupported_physical_" + android.os.Build.MODEL, unsupportedPhysical.toSet()).apply()
        _state.value = _state.value.copy(notice = "This phone does not let apps lock the ${o.label} lens; using Multi-Lens zoom", selectedLens = null)
        rebuildCatalog()
    }

    /** Hold the shutter until the newly bound camera has delivered frames (or 2.5 s pass, for phones that never send results). */
    private fun beginTransition() {
        val gen = ++bindGeneration
        resultsSinceBind = 0
        transitionOpen = true
        _state.value = _state.value.copy(transitioning = true)
        mainHandler.postDelayed({
            if (gen != bindGeneration || !transitionOpen) return@postDelayed
            transitionOpen = false
            val lock = physicalLock
            if (lock != null && resultsSinceBind == 0) {
                // no frames at all from the physical stream: the phone does not support it
                markUnsupported(lock, "no frames within 2.5 s")
                physicalLock = null; pendingDigital = 1.0; currentLens = null
                bindCurrent(); return@postDelayed
            }
            DiagnosticLog.add("Lens change: camera results did not confirm the lens within 2.5 s; shutter released")
            _state.value = _state.value.copy(transitioning = false)
        }, 2500)
    }

    /** Called for each preview/still result on the camera thread while a lens change is open. */
    private fun onResultForTransition(info: CaptureResultInfo) {
        if (!transitionOpen) return
        val n = ++resultsSinceBind
        val lock = physicalLock
        val gen = bindGeneration
        if (lock == null) {
            if (n >= 3) { transitionOpen = false; mainHandler.post { if (gen == bindGeneration) _state.value = _state.value.copy(transitioning = false) } }
            return
        }
        val want = lock.physicalId
        // a physical-stream result for the requested lens confirms it; the logical "active physical id" alone may describe the
        // logical stream's own choice, so a different id is reported as "not confirmed" (and recorded), never silently trusted
        val confirmed = when {
            want != null && (want in info.physical || info.physicalCameraId == want) -> true
            info.physicalCameraId != null -> false
            else -> null
        }
        if (confirmed == true || n >= 10) {
            transitionOpen = false
            mainHandler.post {
                if (gen != bindGeneration || physicalLock?.cameraId != lock.cameraId) return@post
                if (confirmed == false) DiagnosticLog.add("Physical lens ${lock.cameraId} locked but the camera reports lens ${info.physicalCameraId}")
                _state.value = _state.value.copy(transitioning = false, lensConfirmed = confirmed)
            }
        }
    }

    /** What the app requested for the photo about to be taken. */
    private fun requestInfo(): CaptureRequestInfo = CaptureRequestInfo(
        openCameraId = cameraId,
        selectionMode = when (modeNow()) {
            ZoomMode.PHYSICAL_LOCK, ZoomMode.MANUAL_LENS -> "physical_lens_locked"
            else -> if (_state.value.lensOptions.size <= 1) "single_camera" else "multi_lens_auto"
        },
        requestedPhysicalId = physicalLock?.physicalId,
        requestedZoom = when (modeNow()) {
            ZoomMode.PHYSICAL_LOCK -> null
            ZoomMode.LOGICAL -> camera?.cameraInfo?.zoomState?.value?.zoomRatio?.toDouble()
            else -> _state.value.zoom
        },
    )

    /** 35 mm-equivalent focal length of the main lens at 1× (the reference for effective zoom), once the cameras are known. */
    val mainEquivalentFocalMm: Double? get() = mainLens?.spec?.equivalentFocalMm

    /**
     * Repeat Photo: brings back a saved view. If a lens is locked and [cameraId] is another known camera, that camera is locked
     * instead (so the saved lens is used); with automatic handover the zoom alone picks the lens. Returns the zoom now in
     * force, or null when the camera is not bound or a video is recording.
     */
    fun restoreView(cameraId: String?, zoom: Double): Double? {
        if (camera == null || recording != null) return null
        if (manualLensId != null && cameraId != null && cameraId != manualLensId && _lenses.value.any { it.id == cameraId }) lockLens(cameraId)
        setZoom(zoom)
        return _state.value.zoom
    }

    fun applyConfig(config: BindConfig) {
        if (recording != null) return
        val needsRebind = config.jpegQuality != jpegQuality || config.fastShutter != fastShutter || config.resolutionByLens != resolutionByLens
        jpegQuality = config.jpegQuality; fastShutter = config.fastShutter; resolutionByLens = config.resolutionByLens
        if (config.flashMode != flashMode) { flashMode = config.flashMode; imageCapture?.flashMode = flashMode }
        if (needsRebind && camera != null) bindCurrent()
    }

    fun setPreviewRotation(surfaceRotation: Int) { previewRotation = surfaceRotation; preview?.targetRotation = surfaceRotation }
    fun setCaptureRotation(surfaceRotation: Int) { captureRotation = surfaceRotation; imageCapture?.targetRotation = surfaceRotation; videoCapture?.targetRotation = surfaceRotation }

    fun setVideoMode(on: Boolean) { if (on == videoMode || recording != null) return; videoMode = on; if (camera != null) bindCurrent() }

    val isRecording: Boolean get() = recording != null

    /** Starts recording to [file]; [onDone] gets null on success or an error message. */
    @SuppressLint("MissingPermission")
    /** Media time of the recording: recorded duration at the last recorder event and when that event arrived (elapsedRealtimeNanos). */
    @Volatile var videoClock: Pair<Long, Long>? = null; private set

    fun startVideo(file: java.io.File, withAudio: Boolean, onDone: (String?) -> Unit): String? {
        val vc = videoCapture ?: return "Video mode is not active"
        if (recording != null) return "Already recording"
        return try {
            var pending = vc.output.prepareRecording(context, androidx.camera.video.FileOutputOptions.Builder(file).build())
            if (withAudio) pending = pending.withAudioEnabled()
            videoClock = null
            recording = pending.start(mainExecutor) { e ->
                if (e is androidx.camera.video.VideoRecordEvent.Start || e is androidx.camera.video.VideoRecordEvent.Status) {
                    videoClock = e.recordingStats.recordedDurationNanos to SystemClock.elapsedRealtimeNanos()
                }
                if (e is androidx.camera.video.VideoRecordEvent.Finalize) {
                    recording = null
                    onDone(if (e.hasError() && e.error != androidx.camera.video.VideoRecordEvent.Finalize.ERROR_NONE) "Video error ${e.error}: ${e.cause?.message ?: ""}" else null)
                }
            }
            null
        } catch (e: Exception) { recording = null; "Could not start video: ${e.message}" }
    }

    fun stopVideo() { recording?.stop() }

    // ---- controls -------------------------------------------------------------------------------------------------
    fun setTorch(on: Boolean) { camera?.cameraControl?.enableTorch(on) }
    val hasFlash: Boolean get() = currentLens?.hasFlash == true
    val current: CameraLens? get() = currentLens

    fun exposureRange(): IntRange? {
        val st = camera?.cameraInfo?.exposureState ?: return null
        return if (st.isExposureCompensationSupported) st.exposureCompensationRange.lower..st.exposureCompensationRange.upper else null
    }
    fun exposureIndex(): Int = camera?.cameraInfo?.exposureState?.exposureCompensationIndex ?: 0
    fun setExposureIndex(i: Int) { camera?.cameraControl?.setExposureCompensationIndex(i) }
    fun exposureStep(): Double? = camera?.cameraInfo?.exposureState?.exposureCompensationStep?.toDouble()

    /** Tap: focus + meter at a point, auto-cancels. Long-press ([lock]): AF/AE lock until the next tap. */
    fun focusAt(view: PreviewView, x: Float, y: Float, lock: Boolean) {
        val point = view.meteringPointFactory.createPoint(x, y)
        val flags = if (_pro.value.focusDiopters != null) FocusMeteringAction.FLAG_AE else FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
        val b = FocusMeteringAction.Builder(point, flags)
        if (lock) b.disableAutoCancel()
        camera?.cameraControl?.startFocusAndMetering(b.build())
        _state.value = _state.value.copy(focusLocked = lock)
    }

    fun setPro(p: ProSettings) { _pro.value = p; applyPro() }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun applyPro() {
        val cam = camera ?: return
        val p = _pro.value
        val lens = currentLens
        val b = CaptureRequestOptions.Builder()
        if (p.manualExposure && lens?.manualSensor == true) {
            val last = lastResult
            val iso = (p.iso ?: last?.iso ?: 100).let { v -> lens.isoRange?.let { v.coerceIn(it) } ?: v }
            val exp = (p.exposureNs ?: last?.exposureTimeNs ?: 10_000_000L).let { v -> lens.exposureRangeNs?.let { v.coerceIn(it) } ?: v }
            b.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            b.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, iso)
            b.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, exp)
        }
        if (p.focusDiopters != null && lens != null && lens.minFocusDiopters > 0f) {
            b.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            b.setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, p.focusDiopters.coerceIn(0f, lens.minFocusDiopters))
        }
        if (p.awbMode != CameraMetadata.CONTROL_AWB_MODE_AUTO) b.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, p.awbMode)
        Camera2CameraControl.from(cam.cameraControl).setCaptureRequestOptions(b.build())
    }

    fun frameSettings(): FrameCameraSettings {
        val p = _pro.value
        val lens = currentLens
        val manualExp = p.manualExposure && lens?.manualSensor == true
        val manualFocus = p.focusDiopters != null && (lens?.minFocusDiopters ?: 0f) > 0f
        val digital = camera?.cameraInfo?.zoomState?.value?.zoomRatio?.toDouble() ?: 1.0
        val equiv = lens?.let { l -> l.spec.equivalentFocalMm * digital }
        return FrameCameraSettings(
            lensLabel = lens?.label ?: "unknown",
            equivalentFocalMm = equiv,
            exposureMode = if (manualExp) "manual" else "auto",
            focusMode = when { manualFocus -> "manual"; _state.value.focusLocked -> "locked"; else -> "auto" },
            focusDistanceDiopters = if (manualFocus) p.focusDiopters?.toDouble() else null,
            whiteBalance = awbName(p.awbMode),
            flashMode = when (flashMode) { ImageCapture.FLASH_MODE_ON -> "on"; ImageCapture.FLASH_MODE_AUTO -> "auto"; else -> "off" },
            captureMode = if (fastShutter) "minimize_latency" else "maximize_quality",
        )
    }

    /** Approximate field of view (degrees) of the full frame across its LONG and SHORT side at the current zoom (for HUD graphics). */
    fun fieldOfView(): Pair<Double, Double>? {
        val lens = currentLens ?: return null
        val digital = camera?.cameraInfo?.zoomState?.value?.zoomRatio?.toDouble() ?: 1.0
        val f = lens.spec.focalLengthMm * digital
        val long = maxOf(lens.spec.sensorWidthMm, lens.spec.sensorHeightMm)
        val short = minOf(lens.spec.sensorWidthMm, lens.spec.sensorHeightMm)
        // a 16:9 (or other) capture size is a crop of the sensor: the long side keeps its field, the short side loses some
        val res = _state.value.resolution?.size
        val imgAspect = res?.let { maxOf(it.width, it.height).toDouble() / minOf(it.width, it.height) } ?: (long / short)
        val cropShort = if (imgAspect > long / short) long / imgAspect else short
        val cropLong = if (imgAspect < long / short) short * imgAspect else long
        return LensMath.fovDeg(f, cropLong) to LensMath.fovDeg(f, cropShort)
    }

    // ---- capture --------------------------------------------------------------------------------------------------
    /**
     * Takes one still. The JPEG buffer is copied byte-for-byte from the ImageProxy. Press time is taken immediately
     * before the request so the capture pipeline can fall back to it when camera timestamps are unusable.
     */
    @SuppressLint("UnsafeOptInUsageError")
    fun takePicture(onFrame: (CapturedFrame) -> Unit, onFailure: (String) -> Unit) {
        val capture = imageCapture ?: return onFailure(if (videoMode) "Switch off video mode to take photos" else "Camera is not ready")
        if (_state.value.transitioning) return onFailure("Camera is switching lenses; try again in a moment")
        val request = requestInfo()
        val pressNs = SystemClock.elapsedRealtimeNanos()
        val pressWallMs = System.currentTimeMillis()
        val zoomAtPress = camera?.cameraInfo?.zoomState?.value?.zoomRatio?.toDouble()
        val settings = frameSettings()
        val sizeLabel = _state.value.resolution?.size?.toString() ?: "auto"
        capture.takePicture(captureExecutor, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val callbackNs = SystemClock.elapsedRealtimeNanos()
                var frame: CapturedFrame? = null
                try {
                    if (image.format != ImageFormat.JPEG) {
                        onFailure("Unexpected image format ${image.format}; expected JPEG")
                        return
                    }
                    val buf = image.planes[0].buffer
                    val bytes = ByteArray(buf.remaining()).also { buf.get(it) }
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    val w = if (bounds.outWidth > 0) bounds.outWidth else image.width
                    val h = if (bounds.outHeight > 0) bounds.outHeight else image.height
                    val crop = image.cropRect
                    val fullFrame = crop.left == 0 && crop.top == 0 && crop.width() == image.width && crop.height() == image.height
                    frame = CapturedFrame(
                        jpeg = bytes, widthPx = w, heightPx = h,
                        rotationDegrees = image.imageInfo.rotationDegrees,
                        pressElapsedNs = pressNs, pressWallMs = pressWallMs, callbackElapsedNs = callbackNs,
                        cameraTimestampNs = image.imageInfo.timestamp.takeIf { it > 0L },
                        cameraTimestampRealtime = timestampSourceRealtime,
                        cameraId = cameraId, zoomRatio = zoomAtPress,
                        cropRectIsFullFrame = fullFrame,
                        requestedResolution = sizeLabel,
                        sensorOrientationDeg = sensorOrientationDeg,
                        settings = settings,
                        sensorAspect = currentLens?.spec?.let { maxOf(it.sensorWidthMm, it.sensorHeightMm) / minOf(it.sensorWidthMm, it.sensorHeightMm) },
                        request = request,
                    )
                } catch (e: Exception) {
                    onFailure("Capture processing failed: ${e.message}")
                } finally {
                    image.close()      // release the camera buffer before the slow metadata/disk work below
                }
                frame?.let(onFrame)
            }

            override fun onError(exception: ImageCaptureException) {
                onFailure("Capture failed (code ${exception.imageCaptureError}): ${exception.message}")
            }
        })
    }

    // ---- per-capture camera results -------------------------------------------------------------------------------
    private val resultCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            val ts = result.get(CaptureResult.SENSOR_TIMESTAMP) ?: return
            val info = CaptureResultInfo(
                sensorTimestampNs = ts,
                exposureTimeNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME),
                iso = result.get(CaptureResult.SENSOR_SENSITIVITY),
                fNumber = result.get(CaptureResult.LENS_APERTURE)?.toDouble(),
                focalLengthMm = result.get(CaptureResult.LENS_FOCAL_LENGTH)?.toDouble(),
                physicalCameraId = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID),
                focusDistanceDiopters = result.get(CaptureResult.LENS_FOCUS_DISTANCE),
                zoomRatio = result.get(CaptureResult.CONTROL_ZOOM_RATIO)?.toDouble(),
                cropRegion = result.get(CaptureResult.SCALER_CROP_REGION)?.let { listOf(it.left, it.top, it.width(), it.height()) },
                intrinsics = result.get(CaptureResult.LENS_INTRINSIC_CALIBRATION)?.map { it.toDouble() },
                distortion = result.get(CaptureResult.LENS_DISTORTION)?.map { it.toDouble() },
                opticalStabilization = result.get(CaptureResult.LENS_OPTICAL_STABILIZATION_MODE)?.let { if (it == CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON) "ON" else "OFF" },
                videoStabilization = result.get(CaptureResult.CONTROL_VIDEO_STABILIZATION_MODE)?.let { when (it) { 0 -> "OFF"; 1 -> "ON"; 2 -> "PREVIEW_STABILIZATION"; else -> "mode $it" } },
                distortionCorrection = result.get(CaptureResult.DISTORTION_CORRECTION_MODE)?.let { when (it) { 0 -> "OFF"; 1 -> "FAST"; 2 -> "HIGH_QUALITY"; else -> "mode $it" } },
                physical = try {
                    result.physicalCameraTotalResults.mapValues { (_, p) ->
                        PhysicalResultInfo(p.get(CaptureResult.LENS_FOCAL_LENGTH)?.toDouble(), p.get(CaptureResult.CONTROL_ZOOM_RATIO)?.toDouble(),
                            p.get(CaptureResult.SCALER_CROP_REGION)?.let { listOf(it.left, it.top, it.width(), it.height()) },
                            p.get(CaptureResult.LENS_INTRINSIC_CALIBRATION)?.map { it.toDouble() }, p.get(CaptureResult.LENS_DISTORTION)?.map { it.toDouble() })
                    }
                } catch (e: Exception) { emptyMap() },
            )
            lastResult = info
            onResultForTransition(info)
            synchronized(results) {
                results.addLast(info)
                while (results.size > 240) results.removeFirst()
            }
        }
    }

    /**
     * The Camera2 result that belongs to the image with this exact sensor timestamp, or null. Waits up to 250 ms, but after
     * two captures in a row without a match it only checks what has already arrived, so a device whose still results never
     * reach the session callback does not slow every shot down.
     */
    fun awaitResult(sensorTimestampNs: Long): CaptureResultInfo? {
        val timeoutMs = if (resultMisses >= 2) 0L else 250L
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (true) {
            synchronized(results) { results.lastOrNull { it.sensorTimestampNs == sensorTimestampNs } }?.let { resultMisses = 0; return it }
            if (SystemClock.elapsedRealtime() >= deadline) { resultMisses++; return null }
            Thread.sleep(5)
        }
    }

    /** Multi-line description of every rear camera (diagnostics). */
    fun describeLenses(): String = buildString {
        val main = mainLens
        appendLine("Zoom mode: ${modeNow()}  (LOGICAL = the phone switches lenses itself; SWITCHED = this app rebinds lenses)")
        for (l in _lenses.value) {
            append("id ${l.id} ${l.label}: f=${String.format(Locale.ROOT, "%.2f", l.spec.focalLengthMm)} mm, ${String.format(Locale.ROOT, "%.1f", l.spec.equivalentFocalMm)} mm equiv")
            main?.let { append(" (${String.format(Locale.ROOT, "%.2f", l.spec.equivalentFocalMm / it.spec.equivalentFocalMm)}× main)") }
            appendLine(", zoom ${l.spec.minZoomRatio}–${l.spec.maxZoomRatio}${if (l.logicalMulti) ", logical multi-camera of ${l.physicalIds}" else ""}")
            if (l.physicalEquivMm.isNotEmpty()) appendLine("   physical lenses: " + l.physicalEquivMm.joinToString { String.format(Locale.ROOT, "%.0f mm", it) })
            appendLine("   manualSensor=${l.manualSensor} ISO=${l.isoRange} exposure=${l.exposureRangeNs?.let { "${it.first / 1000} µs–${it.last / 1_000_000} ms" }} minFocus=${l.minFocusDiopters} D flash=${l.hasFlash}")
            appendLine("   JPEG sizes: " + l.sizes.take(8).joinToString("; ") { it.label } + if (l.sizes.size > 8) "; … (${l.sizes.size} total)" else "")
        }
    }

    fun shutdown() {
        unbind(); captureExecutor.shutdown()
    }

    companion object {
        fun awbName(mode: Int): String = when (mode) {
            CameraMetadata.CONTROL_AWB_MODE_AUTO -> "auto"
            CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT -> "daylight"
            CameraMetadata.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT -> "cloudy"
            CameraMetadata.CONTROL_AWB_MODE_SHADE -> "shade"
            CameraMetadata.CONTROL_AWB_MODE_INCANDESCENT -> "incandescent"
            CameraMetadata.CONTROL_AWB_MODE_FLUORESCENT -> "fluorescent"
            CameraMetadata.CONTROL_AWB_MODE_WARM_FLUORESCENT -> "warm fluorescent"
            CameraMetadata.CONTROL_AWB_MODE_TWILIGHT -> "twilight"
            CameraMetadata.CONTROL_AWB_MODE_OFF -> "off"
            else -> "mode $mode"
        }
    }
}

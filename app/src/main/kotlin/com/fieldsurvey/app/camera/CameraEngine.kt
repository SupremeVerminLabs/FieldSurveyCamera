package com.fieldsurvey.app.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.PointF
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.os.SystemClock
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.fieldsurvey.app.data.DiagnosticLog
import java.util.ArrayDeque
import java.util.concurrent.Executors

/** Per-capture sensor/lens values taken from the Camera2 capture result whose SENSOR_TIMESTAMP matches the delivered image. */
data class CaptureResultInfo(
    val sensorTimestampNs: Long,
    val exposureTimeNs: Long?, val iso: Int?, val fNumber: Double?, val focalLengthMm: Double?,
    val physicalCameraId: String?,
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
)

class CameraEngine(private val context: Context) {
    private val mainExecutor = ContextCompat.getMainExecutor(context)
    private val captureExecutor = Executors.newSingleThreadExecutor()

    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var preview: Preview? = null
    private var previewView: PreviewView? = null

    private val results = ArrayDeque<CaptureResultInfo>()

    @Volatile var cameraId: String? = null; private set
    @Volatile var timestampSourceRealtime: Boolean = false; private set
    @Volatile var timestampSourceLabel: String = "unknown"; private set
    @Volatile var sensorOrientationDeg: Int? = null; private set
    @Volatile var boundResolutionNote: String = "not bound"; private set
    @Volatile var highResRequested: Boolean = true; private set

    val isBound: Boolean get() = camera != null

    // ---------------------------------------------------------------------------------------------------------------
    @OptIn(ExperimentalCamera2Interop::class)
    fun bind(owner: LifecycleOwner, view: PreviewView, previewRotation: Int, captureRotation: Int, highRes: Boolean, jpegQuality: Int, onBound: () -> Unit, onError: (String) -> Unit) {
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                val p = future.get()
                provider = p
                previewView = view
                highResRequested = highRes

                val resolution = ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                    .apply {
                        // Also disables zero-shutter-lag, which keeps the frame timestamp tied to the shutter press.
                        if (highRes) setAllowedResolutionMode(ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE)
                    }
                    .build()

                val captureBuilder = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .setResolutionSelector(resolution)
                    .setJpegQuality(jpegQuality.coerceIn(80, 100))
                    .setTargetRotation(captureRotation)
                Camera2Interop.Extender(captureBuilder).setSessionCaptureCallback(resultCallback)
                val capture = captureBuilder.build()

                val prev = Preview.Builder()
                    .setResolutionSelector(
                        ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY).build()
                    )
                    .setTargetRotation(previewRotation)
                    .build()
                prev.setSurfaceProvider(view.surfaceProvider)
                view.scaleType = PreviewView.ScaleType.FIT_CENTER          // never crop the on-screen view of the frame

                p.unbindAll()
                // DEFAULT_BACK_CAMERA = the main rear camera. Ultra-wide / telephoto selection is intentionally not offered (see docs).
                val cam = p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, prev, capture)
                camera = cam; imageCapture = capture; preview = prev
                readCameraFacts(cam)
                DiagnosticLog.add("Camera bound: id=$cameraId, timestampSource=$timestampSourceLabel, highRes=$highRes")
                onBound()
            } catch (e: Exception) {
                DiagnosticLog.add("Camera bind failed: ${e.message}")
                onError(e.message ?: e.javaClass.simpleName)
            }
        }, mainExecutor)
    }

    fun unbind() {
        provider?.unbindAll()
        camera = null; imageCapture = null; preview = null
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun readCameraFacts(cam: Camera) {
        val c2 = Camera2CameraInfo.from(cam.cameraInfo)
        cameraId = c2.cameraId
        sensorOrientationDeg = c2.getCameraCharacteristic(CameraCharacteristics.SENSOR_ORIENTATION)
        val src = c2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE)
        timestampSourceRealtime = src == CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
        timestampSourceLabel = when (src) {
            CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME -> "REALTIME"
            CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_UNKNOWN -> "UNKNOWN"
            null -> "not reported"
            else -> "other($src)"
        }
    }

    /** Preview follows the DISPLAY rotation (so the on-screen image is upright). */
    fun setPreviewRotation(surfaceRotation: Int) { preview?.targetRotation = surfaceRotation }

    /** Stills follow how the phone is physically HELD; set immediately before each capture by the pipeline. */
    fun setCaptureRotation(surfaceRotation: Int) { imageCapture?.targetRotation = surfaceRotation }

    // ---- controls -------------------------------------------------------------------------------------------------
    fun zoomRatio(): Double? = camera?.cameraInfo?.zoomState?.value?.zoomRatio?.toDouble()
    fun minZoom(): Float = camera?.cameraInfo?.zoomState?.value?.minZoomRatio ?: 1f
    fun maxZoom(): Float = camera?.cameraInfo?.zoomState?.value?.maxZoomRatio ?: 1f
    fun setZoom(ratio: Float) { camera?.cameraControl?.setZoomRatio(ratio.coerceIn(minZoom(), maxZoom())) }
    fun setTorch(on: Boolean) { camera?.cameraControl?.enableTorch(on) }
    val hasFlash: Boolean get() = camera?.cameraInfo?.hasFlashUnit() == true

    /** Returns the supported exposure-compensation index range, e.g. -12..12, or null if not adjustable. */
    fun exposureRange(): IntRange? {
        val st = camera?.cameraInfo?.exposureState ?: return null
        return if (st.isExposureCompensationSupported) st.exposureCompensationRange.lower..st.exposureCompensationRange.upper else null
    }
    fun exposureIndex(): Int = camera?.cameraInfo?.exposureState?.exposureCompensationIndex ?: 0
    fun setExposureIndex(i: Int) { camera?.cameraControl?.setExposureCompensationIndex(i) }
    fun exposureStep(): Double? = camera?.cameraInfo?.exposureState?.exposureCompensationStep?.toDouble()

    fun focusAt(view: PreviewView, x: Float, y: Float) {
        val point = view.meteringPointFactory.createPoint(x, y)
        camera?.cameraControl?.startFocusAndMetering(FocusMeteringAction.Builder(point).build())
    }

    // ---- capture --------------------------------------------------------------------------------------------------
    /**
     * Takes one still. The JPEG buffer is copied byte-for-byte from the ImageProxy. Press time is taken immediately
     * before the request so the capture pipeline can fall back to it when camera timestamps are unusable.
     */
    @SuppressLint("UnsafeOptInUsageError")
    fun takePicture(onFrame: (CapturedFrame) -> Unit, onFailure: (String) -> Unit) {
        val capture = imageCapture ?: return onFailure("Camera is not ready")
        val pressNs = SystemClock.elapsedRealtimeNanos()
        val pressWallMs = System.currentTimeMillis()
        val zoomAtPress = zoomRatio()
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
                        requestedResolution = if (highResRequested) "max" else "default",
                        sensorOrientationDeg = sensorOrientationDeg,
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
            )
            synchronized(results) {
                results.addLast(info)
                while (results.size > 240) results.removeFirst()
            }
        }
    }

    /** Waits (briefly) for the Camera2 result that belongs to the image with this exact sensor timestamp. Null if none arrives. */
    fun awaitResult(sensorTimestampNs: Long, timeoutMs: Long = 400): CaptureResultInfo? {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (true) {
            synchronized(results) { results.lastOrNull { it.sensorTimestampNs == sensorTimestampNs } }?.let { return it }
            if (SystemClock.elapsedRealtime() >= deadline) return null
            Thread.sleep(10)
        }
    }

    fun shutdown() {
        unbind(); captureExecutor.shutdown()
    }
}

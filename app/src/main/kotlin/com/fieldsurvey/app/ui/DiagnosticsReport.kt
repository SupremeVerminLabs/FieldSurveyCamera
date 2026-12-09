package com.fieldsurvey.app.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.fieldsurvey.app.AppContainer
import com.fieldsurvey.app.BuildConfig
import com.fieldsurvey.app.data.DiagnosticLog
import com.fieldsurvey.core.CompassAccuracy
import com.fieldsurvey.core.TimestampCompat
import java.util.Locale

/** Plain-text device/sensor/storage report. Everything is read live from the system; nothing here is assumed. */
object DiagnosticsReport {
    fun build(c: AppContainer, ctx: Context): String = buildString {
        appendLine("== App ==")
        appendLine("${BuildConfig.APP_NAME} ${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE}) ${if (BuildConfig.DEBUG) "debug" else "release"}")
        appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
        appendLine("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), build ${Build.DISPLAY}")
        appendLine("Permissions: camera=${granted(ctx, Manifest.permission.CAMERA)} fineLocation=${granted(ctx, Manifest.permission.ACCESS_FINE_LOCATION)}")
        appendLine()

        appendLine("== Orientation sensor ==")
        val o = c.orientation
        appendLine("TYPE_ROTATION_VECTOR available: ${o.isAvailable}  name=${o.sensorName ?: "—"}  vendor=${o.sensorVendor ?: "—"}  minDelay=${o.minDelayUs ?: "—"} µs")
        appendLine("Observed rate: ${o.observedRateHz()?.let { String.format(Locale.ROOT, "%.1f Hz", it) } ?: "—"}   history samples: ${o.historySize()}   newest age: ${o.newestAgeMs()?.let { "$it ms" } ?: "—"}")
        val s = o.latest()
        appendLine("Accuracy: ${s?.let { "${CompassAccuracy.fromAndroid(it.accuracy).label} (${it.accuracy})" } ?: "—"}")
        appendLine("Sensor timestamp vs elapsedRealtime offset: ${s?.let { "${(SystemClock.elapsedRealtimeNanos() - it.timestampNs) / 1_000_000L} ms (small positive expected; large or negative suggests a different timebase)" } ?: "—"}")
        appendLine()

        appendLine("== Location ==")
        val loc = c.location
        appendLine("GPS provider enabled: ${loc.providerEnabled}   updates started: ${loc.started}")
        val fix = loc.latest
        if (fix == null) appendLine("No fix yet")
        else {
            val ageMs = (SystemClock.elapsedRealtimeNanos() - fix.fixElapsedRealtimeNs) / 1_000_000L
            appendLine("Last fix: ${String.format(Locale.ROOT, "%.6f, %.6f", fix.latitude, fix.longitude)}  ellipsoidAlt=${fix.altitudeM ?: "—"}  mslAlt=${fix.altitudeMslM ?: "—"}  ±${fix.horizontalAccuracyM ?: "—"} m  provider=${fix.provider}  age=$ageMs ms")
        }
        loc.mslNote?.let { appendLine("MSL altitude: $it") }
        appendLine("Capture rotation (from how the phone is held): ${c.rotationProvider()}")
        appendLine()

        appendLine("== Camera ==")
        val e = c.engine
        val es = e.state.value
        appendLine("Bound: ${e.isBound}  id=${e.cameraId ?: "—"} (${es.lensLabel})  sensorOrientation=${e.sensorOrientationDeg ?: "—"}  timestampSource=${e.timestampSourceLabel}")
        appendLine("Resolution: ${es.resolution?.label ?: "auto"}   zoom ${String.format(Locale.ROOT, "%.2f", es.zoom)}× (range ${String.format(Locale.ROOT, "%.2f", es.minZoom)}–${String.format(Locale.ROOT, "%.2f", es.maxZoom)})")
        e.lastResult?.let { r -> appendLine("Live: ISO ${r.iso ?: "—"}  shutter ${shutterLabel(r.exposureTimeNs)}  focus ${focusLabel(r.focusDistanceDiopters)}  physical camera ${r.physicalCameraId ?: "—"}  zoom ratio ${r.zoomRatio ?: "—"}  crop ${r.cropRegion ?: "—"}  physical results ${r.physical.keys.ifEmpty { setOf("—") }}") }
        appendLine("Lens buttons: ${es.lensOptions.joinToString { it.label + "=" + it.cameraId + "/" + it.access }.ifEmpty { "none" }}  selected ${es.selectedLens ?: "Multi-Lens"}  confirmed ${es.lensConfirmed ?: "—"}  switching ${es.transitioning}")
        appendLine(e.describeLenses())
        appendLine(TimestampCompat.assess(e.timestampSourceRealtime, null, SystemClock.elapsedRealtimeNanos()).message)
        appendLine(cameraCharacteristics(ctx))
        appendLine()

        appendLine("== Storage ==")
        val snap = c.repository.state.value
        appendLine("Folder: ${c.storage.dir.path}")
        appendLine("Free: ${c.storage.freeBytes() / (1024 * 1024)} MiB   records: ${snap.records.size}")
        snap.scan?.let {
            appendLine("Complete pairs: ${it.complete.size}   images without record: ${it.imagesWithoutSidecar.size}   records without image: ${it.sidecarsWithoutImage.size}")
            appendLine("Overlays without original: ${it.overlaysWithoutOriginal.size}   partial (.part) files: ${it.partialFiles.size}")
            it.imagesWithoutSidecar.take(10).forEach { b -> appendLine("  no record: $b") }
            it.partialFiles.take(10).forEach { b -> appendLine("  partial: $b") }
        }
        snap.unreadable.take(10).forEach { appendLine("  unreadable record ${it.base}: ${it.reason}") }
        appendLine()

        appendLine("== Recent events (newest first) ==")
        DiagnosticLog.snapshot().take(60).forEach { appendLine(it) }
    }

    private fun granted(ctx: Context, p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED

    private fun cameraCharacteristics(ctx: Context): String = try {
        val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        buildString {
            for (id in cm.cameraIdList) {
                val ch = cm.getCameraCharacteristics(id)
                val facing = when (ch.get(CameraCharacteristics.LENS_FACING)) { CameraCharacteristics.LENS_FACING_BACK -> "BACK"; CameraCharacteristics.LENS_FACING_FRONT -> "FRONT"; else -> "EXTERNAL" }
                if (facing != "BACK") continue
                appendLine("Camera $id ($facing) physical=${ch.physicalCameraIds}")
                appendLine("  sensorOrientation=${ch.get(CameraCharacteristics.SENSOR_ORIENTATION)}  pixelArray=${ch.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)}")
                appendLine("  focalLengths=${ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.joinToString()}  timestampSource=${ch.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE)} (1=REALTIME)")
                val jpeg = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(ImageFormat.JPEG)
                appendLine("  JPEG sizes (default mode, largest 3): ${jpeg?.sortedByDescending { it.width.toLong() * it.height }?.take(3)?.joinToString { "${it.width}x${it.height}" } ?: "—"}")
                val max = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)?.getOutputSizes(ImageFormat.JPEG)
                appendLine("  JPEG sizes (maximum-resolution mode, largest 3): ${max?.sortedByDescending { it.width.toLong() * it.height }?.take(3)?.joinToString { "${it.width}x${it.height}" } ?: "none"}")
            }
        }
    } catch (e: Exception) { "Camera characteristics unavailable: ${e.message}" }
}

package com.fieldsurvey.app.capture

import com.fieldsurvey.app.BuildConfig
import com.fieldsurvey.app.camera.CameraEngine
import com.fieldsurvey.app.camera.CapturedFrame
import com.fieldsurvey.app.data.CaptureRepository
import com.fieldsurvey.app.data.CaptureStorage
import com.fieldsurvey.app.data.DiagnosticLog
import com.fieldsurvey.app.export.ArchiveFile
import com.fieldsurvey.app.export.ArchiveMirror
import com.fieldsurvey.app.overlay.OverlayOutcome
import com.fieldsurvey.app.overlay.OverlayService
import com.fieldsurvey.app.sensors.LocationSource
import com.fieldsurvey.app.sensors.OrientationSensor
import com.fieldsurvey.app.settings.SettingsStore
import com.fieldsurvey.core.AppInfo
import com.fieldsurvey.core.AssemblyInput
import com.fieldsurvey.core.CameraSection
import com.fieldsurvey.core.CaptureJson
import com.fieldsurvey.core.CaptureNaming
import com.fieldsurvey.core.CaptureRecord
import com.fieldsurvey.core.CaptureRecordFactory
import com.fieldsurvey.core.CaptureTimingPolicy
import com.fieldsurvey.core.ImageSection
import com.fieldsurvey.core.LocationPolicy
import com.fieldsurvey.core.ScreenRotation
import com.fieldsurvey.core.TimestampCompat
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.ZoneId

sealed interface CaptureOutcome {
    /** [warnings] lists non-fatal problems (EXIF write failed, overlay failed, archive copy failed). The photo itself is saved. */
    data class Saved(val record: CaptureRecord, val warnings: List<String>) : CaptureOutcome
    data class Failed(val message: String) : CaptureOutcome
}

/**
 * Orchestrates one capture: camera frame -> timing decision -> orientation sample -> location assessment -> record ->
 * EXIF -> sidecar -> optional overlay/archive. Ordering rule: the camera's JPEG bytes reach disk FIRST and are never
 * discarded because a later (metadata) step failed.
 */
class CapturePipeline(
    private val engine: CameraEngine,
    private val orientation: OrientationSensor,
    private val location: LocationSource,
    private val storage: CaptureStorage,
    private val repository: CaptureRepository,
    private val settings: SettingsStore,
    private val overlays: OverlayService,
    private val archive: ArchiveMirror,
    private val displayRotation: () -> ScreenRotation,
) {
    private val appInfo = AppInfo(BuildConfig.APP_NAME, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)

    /** Title/notes typed on the camera screen before pressing the shutter. Read at press time. */
    @Volatile var pendingTitle: String? = null
    @Volatile var pendingNotes: String? = null
    /** Quick field tags applied to the next photos (sticky until changed). */
    @Volatile var pendingTags: List<String> = emptyList()
    /** Set by the orbit guide for the next shot only: (group id, angle around the target). */
    @Volatile var pendingGroup: Pair<String, Double>? = null
    /** Repeat Photo: the photo being repeated (set from Gallery detail, cleared on exit). Each capture made while set links to it. */
    val repeatReference = kotlinx.coroutines.flow.MutableStateFlow<CaptureRecord?>(null)

    private val extrasExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()

    /** Highest photo number handed out per project in this session, so two quick shots never get the same number
     *  even before the first one reaches the repository. */
    private val lastNumber = HashMap<String, Int>()

    private fun nextPhotoNumber(project: String?): Int? = synchronized(lastNumber) {
        // The repository is filled from disk at start-up; until then the highest existing number is unknown, so load it first.
        if (repository.state.value.scan == null) {
            try { kotlinx.coroutines.runBlocking { repository.refresh() } } catch (e: Exception) {
                DiagnosticLog.add("Photo number skipped: photos could not be listed (${e.message})"); return null
            }
        }
        val key = com.fieldsurvey.core.PhotoNumbers.projectKey(project)
        val n = maxOf(com.fieldsurvey.core.PhotoNumbers.next(repository.state.value.records, project), (lastNumber[key] ?: 0) + 1)
        lastNumber[key] = n
        n
    }

    /**
     * [onDone] fires as soon as the original JPEG and its JSON record are safely on disk (the shutter can be released then).
     * Optional derived work (HUD copy, archive copy) runs afterwards in the background; its warnings arrive via [onExtras].
     */
    fun capture(onDone: (CaptureOutcome) -> Unit, onExtras: (List<String>) -> Unit = {}) {
        // One rotation value is used for BOTH the image orientation and the record's roll reference, so they cannot disagree.
        val rotationAtPress = displayRotation()
        engine.setCaptureRotation(rotationAtPress.surfaceRotation)
        val title = pendingTitle; val notes = pendingNotes; val tags = pendingTags
        val group = pendingGroup; pendingGroup = null
        val reference = repeatReference.value
        engine.takePicture(
            onFrame = { frame ->
                val outcome = try { process(frame, rotationAtPress, title, notes, tags, group, reference) } catch (e: Throwable) {
                    DiagnosticLog.add("Capture pipeline crashed: ${e.javaClass.simpleName}: ${e.message}")
                    CaptureOutcome.Failed("Unexpected error after capture: ${e.message}")
                }
                onDone(outcome)
                if (outcome is CaptureOutcome.Saved) extrasExecutor.execute {
                    val w = try { extras(outcome.record) } catch (e: Throwable) { listOf("Background step failed: ${e.message}") }
                    if (w.isNotEmpty()) onExtras(w)
                }
            },
            onFailure = { msg -> DiagnosticLog.add("Capture error: $msg"); onDone(CaptureOutcome.Failed(msg)) },
        )
    }

    private fun process(frame: CapturedFrame, rotation: ScreenRotation, title: String?, notes: String?, tags: List<String>, group: Pair<String, Double>?,
                        reference: CaptureRecord?): CaptureOutcome {
        val cfg = settings.current
        if (storage.freeBytes() < frame.jpeg.size * 3L) return CaptureOutcome.Failed("Not enough free storage to save the photo safely")

        // ---- Image bytes to disk first, before anything else can fail (the irreplaceable part) -------------------------
        val instant = Instant.ofEpochMilli(frame.pressWallMs)
        val zone = ZoneId.systemDefault()
        val base = storage.reserveBase(java.time.LocalDateTime.ofInstant(instant, zone))
        val names = CaptureNaming.files(base)
        try { storage.writeJpegPart(base, frame.jpeg) } catch (e: java.io.IOException) {
            storage.discardPartial(base); return CaptureOutcome.Failed("Could not write the photo: ${e.message}")
        }
        val part = storage.jpegPart(base)

        // Everything after this point only adds measurements. If any of it fails, the photo is still published with a minimal
        // record (never left as a hidden .part file).
        return try {
            measureAndSave(frame, rotation, title, notes, tags, group, reference, cfg, instant, zone, base, names, part)
        } catch (e: Throwable) {
            rescue(frame, cfg, instant, zone, base, names, part, e)
        }
    }

    private fun measureAndSave(frame: CapturedFrame, rotation: ScreenRotation, title: String?, notes: String?, tags: List<String>, group: Pair<String, Double>?,
                               reference: CaptureRecord?, cfg: com.fieldsurvey.app.settings.AppSettings, instant: Instant, zone: ZoneId, base: String,
                               names: com.fieldsurvey.core.CaptureFileNames, part: java.io.File): CaptureOutcome {
        val warnings = ArrayList<String>()

        // ---- 1. Camera result for THIS frame (exposure etc.), matched by sensor timestamp; null if it never arrives ------
        val t0 = android.os.SystemClock.elapsedRealtimeNanos()
        val camResult = frame.cameraTimestampNs?.let { engine.awaitResult(it) }
        val tMeta = android.os.SystemClock.elapsedRealtimeNanos()

        // ---- 2. Which instant do we sample the orientation at? Recorded with its reason, never claimed as exact -------
        val timing = CaptureTimingPolicy.decide(
            pressNs = frame.pressElapsedNs, callbackNs = frame.callbackElapsedNs,
            cameraTimestampNs = frame.cameraTimestampNs, exposureTimeNs = camResult?.exposureTimeNs,
            cameraTimestampRealtime = frame.cameraTimestampRealtime,
        )
        val selection = orientation.select(timing.targetNs)
        if (selection == null) warnings += "No orientation samples were available; bearing/elevation/roll are recorded as unavailable"
        val compat = TimestampCompat.assess(frame.cameraTimestampRealtime, frame.cameraTimestampNs, frame.callbackElapsedNs)
        DiagnosticLog.add("Capture timing: ${timing.method} (${timing.note}); camera ts compat=${compat.message}; sample offset=" +
            (selection?.let { "%.1f ms".format(it.nearestOffsetNs / 1e6) } ?: "n/a"))

        // ---- 3. Location, aged against the shutter press ---------------------------------------------------------------
        val fix = location.latest
        val assessment = LocationPolicy.assess(fix, frame.pressElapsedNs)
        val declination = LocationSource.declinationDeg(assessment.fix, frame.pressWallMs)
        val magReading = orientation.magneticReading()
        val magnetic = com.fieldsurvey.core.MagneticAssessment.assess(
            fieldUt = magReading?.first,
            readingAgeMs = magReading?.let { Math.abs(timing.targetNs - it.second) / 1_000_000L },
            expectedUt = LocationSource.expectedFieldUt(assessment.fix, frame.pressWallMs),
            expectedSource = LocationSource.DECLINATION_SOURCE,
        )

        // ---- 6. EXIF orientation: keep what the pipeline wrote; add it only if missing --------------------------------
        val derived = ExifWriter.orientationFor(frame.rotationDegrees)
        val existing = try { ExifWriter.readExisting(part.path).orientation } catch (e: Exception) { null }
        if (existing != null && existing != derived) {
            DiagnosticLog.add("EXIF orientation in JPEG ($existing) differs from ImageInfo rotation (${frame.rotationDegrees}° => $derived); keeping the JPEG's own tag")
        }
        val finalOrientation = existing ?: derived
        if (!frame.cropRectIsFullFrame) warnings += "Camera reported a crop rectangle; pixels were still saved exactly as delivered"

        // ---- 7. Assemble the record --------------------------------------------------------------------------------------
        val camera = CameraSection(
            cameraId = frame.cameraId, lensFacing = "BACK", physicalCameraId = camResult?.physicalCameraId,
            focalLengthMm = camResult?.focalLengthMm, zoomRatio = frame.zoomRatio, sensorOrientationDeg = frame.sensorOrientationDeg,
            exposureTimeS = camResult?.exposureTimeNs?.let { it / 1e9 }, iso = camResult?.iso, fNumber = camResult?.fNumber,
            lensLabel = frame.settings.lensLabel, equivalentFocalMm = frame.settings.equivalentFocalMm,
            exposureMode = frame.settings.exposureMode, focusMode = frame.settings.focusMode,
            focusDistanceDiopters = frame.settings.focusDistanceDiopters, whiteBalance = frame.settings.whiteBalance,
            flashMode = frame.settings.flashMode, captureMode = frame.settings.captureMode,
        )
        var record = CaptureRecordFactory.assemble(
            AssemblyInput(
                captureId = CaptureNaming.newCaptureId(), app = appInfo, originalFilename = names.original,
                instant = instant, zone = zone,
                selection = selection, timing = timing,
                pressElapsedNs = frame.pressElapsedNs, cameraTimestampNs = frame.cameraTimestampNs, exposureTimeNs = camResult?.exposureTimeNs,
                cameraTimestampSource = engine.timestampSourceLabel, timestampCompatible = compat.compatible,
                displayRotation = rotation,
                location = assessment, declinationDeg = declination,
                declinationSource = declination?.let { LocationSource.DECLINATION_SOURCE },
                calibration = cfg.calibration, camera = camera,
                image = ImageSection(frame.widthPx, frame.heightPx, finalOrientation, null, frame.requestedResolution),
                title = title?.takeIf { it.isNotBlank() }, notes = notes?.takeIf { it.isNotBlank() },
                project = cfg.project.takeIf { it.isNotBlank() },
                magnetic = magnetic,
                device = com.fieldsurvey.core.DeviceInfo(android.os.Build.MANUFACTURER, android.os.Build.MODEL, android.os.Build.VERSION.SDK_INT),
                calibrationEpochId = cfg.calibrationEpochId,
            )
        )

        // Equivalent focal length: the engine's lens model × digital zoom. Under a logical multi-camera the HAL may have switched the
        // physical lens; CameraX's zoom ratio is defined relative to the logical camera's 1x, so the product is still the effective
        // focal length. The per-capture LENS_FOCAL_LENGTH is recorded separately (camera.focalLengthMm) for cross-checking.
        frame.settings.equivalentFocalMm?.let { eq ->
            val (h, v) = com.fieldsurvey.core.ViewGeometry.fovForImage(eq, record.image.uprightWidthPx, record.image.uprightHeightPx, frame.sensorAspect)
            record = record.copy(camera = record.camera.copy(horizontalFovDeg = h, verticalFovDeg = v))
        }
        // Full lens / zoom / FOV metadata from THIS still's capture result. When it yields a field of view, it replaces the
        // estimate above (same fields, so measuring, AR overlays and exports use the better value).
        frame.request?.let { req ->
            try {
                val optics = engine.probe.buildOptics(req, camResult, frame.widthPx, frame.heightPx, finalOrientation, engine.state.value.lensOptions)
                val f = optics.calculated.fov
                record = record.copy(camera = record.camera.copy(optics = optics,
                    horizontalFovDeg = f?.horizontalDeg?.takeIf { f.method != com.fieldsurvey.core.FovMethod.UNKNOWN } ?: record.camera.horizontalFovDeg,
                    verticalFovDeg = f?.verticalDeg?.takeIf { f.method != com.fieldsurvey.core.FovMethod.UNKNOWN } ?: record.camera.verticalFovDeg))
            } catch (e: Exception) {
                DiagnosticLog.add("Lens metadata failed for $base: ${e.message}")
                warnings += "Lens/field-of-view metadata could not be assembled (${e.message})"
            }
        }

        // ---- 8. EXIF (best effort; failure does not lose the photo) ---------------------------------------------------
        try {
            val after = ExifWriter.write(part.path, record, "${appInfo.name} ${appInfo.version}", if (existing == null) finalOrientation else null)
            if (after != finalOrientation) warnings += "EXIF orientation after save ($after) differs from recorded ($finalOrientation)"
        } catch (e: Exception) {
            warnings += "EXIF metadata could not be written (${e.message}); the JSON record is complete"
            DiagnosticLog.add("EXIF write failed for $base: ${e.message}")
        }
        record = record.copy(image = record.image.copy(sizeBytes = part.length()), user = record.user.copy(tags = tags, group = group?.first, groupAngleDeg = group?.second,
            photoNumber = nextPhotoNumber(record.user.project),
            surveyor = cfg.surveyor.trim().takeIf { it.isNotEmpty() }, organization = cfg.organization.trim().takeIf { it.isNotEmpty() },
            jobNumber = cfg.jobNumber.trim().takeIf { it.isNotEmpty() }))
        // Repeat Photo: link to the reference and record how closely the sensors say it matched (visual alignment only)
        if (reference != null) record = record.copy(repeat = com.fieldsurvey.core.RepeatPhoto.compare(reference, record))

        // ---- 9. Sidecar + publish -----------------------------------------------------------------------------------------
        try {
            storage.finalizeCapture(base, CaptureJson.encode(record))
        } catch (e: Exception) {
            // Keep the photo even if the sidecar failed: publish the JPEG alone so it can be recovered/inspected later.
            DiagnosticLog.add("Sidecar write failed for $base: ${e.message}")
            try { Files.move(part.toPath(), storage.original(base).toPath(), StandardCopyOption.ATOMIC_MOVE) } catch (e2: Exception) { /* part file remains for recovery */ }
            storage.release(base)
            return CaptureOutcome.Failed("Photo saved but its measurement record could not be written: ${e.message}")
        }
        repository.add(record)
        val tDone = android.os.SystemClock.elapsedRealtimeNanos()
        DiagnosticLog.add("Saved $base (${frame.widthPx}x${frame.heightPx}, ${record.image.sizeBytes} bytes, location=${record.validity.location}, bearing=${record.validity.bearing}); " +
            "timing: press->frame ${(frame.callbackElapsedNs - frame.pressElapsedNs) / 1_000_000} ms, metadata wait ${(tMeta - t0) / 1_000_000} ms, " +
            "save ${(tDone - tMeta) / 1_000_000} ms, camera result ${if (camResult != null) "matched" else "not matched"}")
        return CaptureOutcome.Saved(record, warnings)
    }

    /**
     * The picture is on storage but building its record failed. Publish it with a minimal record that says what is missing
     * (tagged "recovered"); if even that fails, publish the JPEG alone so the gallery's Recover can pick it up later.
     */
    private fun rescue(frame: CapturedFrame, cfg: com.fieldsurvey.app.settings.AppSettings, instant: Instant, zone: ZoneId, base: String,
                       names: com.fieldsurvey.core.CaptureFileNames, part: java.io.File, error: Throwable): CaptureOutcome {
        val reason = "${error.javaClass.simpleName}: ${error.message}"
        DiagnosticLog.add("Capture record failed for $base after the image was saved ($reason); saving a minimal record")
        if (!part.exists()) {
            storage.release(base)
            return CaptureOutcome.Failed("Photo saved, but a later step failed: $reason")
        }
        return try {
            val loc = runCatching { LocationPolicy.assess(location.latest, frame.pressElapsedNs) }.getOrElse { LocationPolicy.assess(null, 0L) }
            val orientationTag = runCatching { ExifWriter.readExisting(part.path).orientation }.getOrNull()
                ?: runCatching { ExifWriter.orientationFor(frame.rotationDegrees) }.getOrDefault(1)
            val record = com.fieldsurvey.core.PhotoRescue.record(
                appInfo, names.original, instant, zone, frame.widthPx, frame.heightPx, orientationTag, part.length(), reason, loc,
                cfg.project.takeIf { it.isNotBlank() },
                com.fieldsurvey.core.DeviceInfo(android.os.Build.MANUFACTURER, android.os.Build.MODEL, android.os.Build.VERSION.SDK_INT),
            )
            storage.finalizeCapture(base, CaptureJson.encode(record))
            repository.add(record)
            CaptureOutcome.Saved(record, listOf("Photo saved, but its measurements could not be recorded ($reason). Direction and tilt are missing for this one; it is tagged \"recovered\"."))
        } catch (e2: Throwable) {
            DiagnosticLog.add("Minimal record also failed for $base: ${e2.message}")
            try { Files.move(part.toPath(), storage.original(base).toPath(), StandardCopyOption.ATOMIC_MOVE) } catch (e3: Exception) { /* part file stays for Recover */ }
            storage.release(base)
            CaptureOutcome.Failed("Photo saved without its record ($reason). Gallery › Recover adds a basic one.")
        }
    }

    /** Derived copies, after the shutter is released. Never touch the original or its record. */
    private fun extras(record: CaptureRecord): List<String> {
        val cfg = settings.current
        val warnings = ArrayList<String>()
        val base = repository.baseOf(record)
        if (cfg.saveHudCopy && !cfg.hudConfig.isOriginal) {
            val r = overlays.render(base, record, cfg.hudConfig)
            if (r is OverlayOutcome.Failed) warnings += "HUD copy failed: ${r.message}"
        }
        if (cfg.archiveTreeUri.isNotBlank()) {
            fun plain(f: java.io.File) = ArchiveFile(f.name) { out -> f.inputStream().use { it.copyTo(out) } }
            val files = listOfNotNull(
                ArchiveFile(storage.original(base).name) { storage.writePortableJpeg(base, it) },
                storage.sidecar(base).takeIf { cfg.jsonCompanion }?.let { plain(it) },
                storage.overlay(base).takeIf { it.exists() }?.let { plain(it) },
            )
            archive.copy(cfg.archiveTreeUri, files)?.let { warnings += "Archive copy failed: $it" }
        }
        return warnings
    }
}

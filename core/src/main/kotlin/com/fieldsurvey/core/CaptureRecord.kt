package com.fieldsurvey.core

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * The portable, versioned measurement record stored as `<base>.json` next to every photograph (schema in docs/SCHEMA.md).
 * Raw measurements are immutable; "corrected" values are derived from raw + calibration offsets and can be recomputed.
 * Null always means "not available" — never a guess.
 */
data class CaptureRecord(
    val schemaVersion: Int,
    val captureId: String,
    val app: AppInfo,
    val originalFilename: String,
    val time: TimeSection,
    val location: LocationSection,
    val orientation: OrientationSection,
    val calibration: CalibrationSection,
    val timing: TimingSection,
    val camera: CameraSection,
    val image: ImageSection,
    val validity: ValiditySection,
    val user: UserSection,
    /** Optional crosshair target ESTIMATE, computed after capture from the measured values; never a measurement itself. */
    val target: TargetEstimate? = null,
    /** Estimated positions of points tapped on the photo (labelled); estimates, never measurements. */
    val points: List<TargetEstimate> = emptyList(),
    /** Set when this photo was taken with Repeat Photo: which photo it repeats and how closely it matched (visual only). */
    val repeat: RepeatSection? = null,
    /** Which phone made this photo; null on photos made before it was recorded (never assumed). See [DeviceInfo]. */
    val device: DeviceInfo? = null,
    /** Photographic height estimates made from this photo (base and top tapped); estimates, never measurements. See [PhotoHeight]. */
    val heights: List<HeightEstimate> = emptyList(),
    /** Heights of a top seen from two spots (this photo and one other); estimates, never measurements. See [TwoSpotHeight]. */
    val twoSpotHeights: List<TwoSpotEstimate> = emptyList(),
) {
    companion object { const val SCHEMA_VERSION = 1 }

    /** Non-destructive: only corrected values and the applied offsets change. */
    fun recalibrated(offsets: CalibrationOffsets): CaptureRecord = copy(
        orientation = orientation.withCorrections(offsets),
        calibration = calibration.copy(offsets = offsets, modifiedAfterCapture = offsets != calibration.offsetsAtCapture),
        // a target estimate was computed from the previous corrected angles; it would silently be wrong now
        target = if (offsets == calibration.offsets) target else null,
        points = if (offsets == calibration.offsets) points else emptyList(),
        // a height was computed from the previous corrected elevation and roll; it is dropped like tapped points
        heights = if (offsets == calibration.offsets) heights else emptyList(),
        twoSpotHeights = if (offsets == calibration.offsets) twoSpotHeights else emptyList(),
        // the link stays; the angle deltas were computed from the previous corrected angles, so they are dropped like the target
        repeat = if (offsets == calibration.offsets) repeat
            else repeat?.copy(bearingDeltaDeg = null, bearingReference = null, elevationDeltaDeg = null, rollDeltaDeg = null),
    )

    fun withUser(user: UserSection) = copy(user = user)

    /** Edits only the text fields; tags, voice note and orbit group are kept. */
    fun withText(title: String?, notes: String?, project: String?) = copy(user = user.copy(title = title, notes = notes, project = project))
}

data class AppInfo(val name: String, val version: String, val build: Int)

data class TimeSection(val localIso: String, val utcIso: String, val timezoneId: String, val utcOffset: String, val epochMs: Long)

data class LocationSection(
    /** "current" | "last_known" | "none" */
    val status: String,
    val latitude: Double?, val longitude: Double?,
    /** GPS altitude as reported by Android getAltitude(): height above the WGS84 ellipsoid. NOT the camera elevation angle. */
    val altitudeM: Double?,
    val horizontalAccuracyM: Double?, val verticalAccuracyM: Double?,
    val provider: String?,
    val fixUtcIso: String?, val fixAgeMs: Long?,
    val isLastKnown: Boolean,
    /** Height above mean sea level (geoid), when Android provided or converted it; null otherwise. */
    val altitudeMslM: Double? = null,
    val altitudeMslAccuracyM: Double? = null,
    /** Source facts recorded with the fix; null on photos made before they existed (never assumed). See [LocationSourceInfo]. */
    val isMock: Boolean? = null,
    val satellitesUsed: Int? = null,
    val satellitesInView: Int? = null,
)

data class OrientationSection(
    val magneticBearingRawDeg: Double?, val trueBearingRawDeg: Double?,
    val magneticBearingCorrectedDeg: Double?, val trueBearingCorrectedDeg: Double?,
    /** "MEASURED" | "ESTIMATED" | "UNAVAILABLE" (ESTIMATED = camera near vertical, bearing derived from device top edge). */
    val bearingStatus: String,
    val declinationDeg: Double?, val declinationSource: String?,
    /** Angle of the optical axis above (+) / below (-) the horizon. Distinct from GPS altitude. */
    val elevationRawDeg: Double?, val elevationCorrectedDeg: Double?,
    /** Roll about the optical axis, clockwise as seen by the photographer positive, relative to the upright image. */
    val rollRawDeg: Double?, val rollCorrectedDeg: Double?,
    val displayRotationDeg: Int?,
    /** Device->world unit quaternion [w,x,y,z] at the capture instant; world = East, North, Up (magnetic). */
    val quaternionWxyz: List<Double>?,
    val rotationMatrixRowMajor: List<Double>?,
    val sensorType: String?, val sensorAccuracy: Int?, val sensorAccuracyLabel: String?,
    val timingUncertaintyMs: Double?,
    /** MEASURED field strength and the model's expected value at capture (see [MagneticEnvironment]); null on records made before it existed. */
    val magnetic: MagneticEnvironment? = null,
) {
    fun withCorrections(c: CalibrationOffsets) = copy(
        magneticBearingCorrectedDeg = c.correctHeading(magneticBearingRawDeg),
        trueBearingCorrectedDeg = c.correctHeading(trueBearingRawDeg),
        elevationCorrectedDeg = c.correctElevation(elevationRawDeg),
        rollCorrectedDeg = c.correctRoll(rollRawDeg),
    )
}

data class CalibrationSection(
    val offsets: CalibrationOffsets, val offsetsAtCapture: CalibrationOffsets, val modifiedAfterCapture: Boolean,
    /** Calibration epoch in force at capture (see [CalibrationEpoch]); null on photos from before it was recorded. */
    val epochIdAtCapture: String? = null,
) {
    /** The epoch of the offsets now applied: the capture epoch while the offsets are the ones used at capture, otherwise unknown (a manual per-photo change). */
    val epochId: String? get() = if (offsets == offsetsAtCapture) epochIdAtCapture else null
}

data class TimingSection(
    val syncMethod: String, val syncNote: String,
    val pressElapsedNs: Long?, val cameraTimestampNs: Long?, val exposureTimeNs: Long?, val targetNs: Long?,
    val cameraTimestampSource: String?, val timestampCompatible: Boolean?,
    val selectionEdge: String?, val interpolated: Boolean?, val nearestSampleOffsetMs: Double?,
)

data class CameraSection(
    val cameraId: String?, val lensFacing: String?, val physicalCameraId: String?,
    val focalLengthMm: Double?, val zoomRatio: Double?, val sensorOrientationDeg: Int?,
    val exposureTimeS: Double?, val iso: Int?, val fNumber: Double?,
    /** "ultra-wide" / "main" / "telephoto" / "logical" as chosen in the app; null in older records. */
    val lensLabel: String? = null,
    val equivalentFocalMm: Double? = null,
    /** "auto" or "manual" (ISO/shutter set by the user). */
    val exposureMode: String? = null,
    /** "auto", "locked" or "manual". */
    val focusMode: String? = null,
    /** Requested focus distance in diopters (0 = infinity) when focus is manual. */
    val focusDistanceDiopters: Double? = null,
    val whiteBalance: String? = null,
    val flashMode: String? = null,
    /** CameraX capture mode used: "minimize_latency" or "maximize_quality". */
    val captureMode: String? = null,
    /** Angle of view across the UPRIGHT image's width / height at the zoom used (from the equivalent focal length). */
    val horizontalFovDeg: Double? = null,
    val verticalFovDeg: Double? = null,
    /** Full lens / zoom / field-of-view metadata (requested, reported, sensor, calculated). Null in records from older builds. */
    val optics: CameraOptics? = null,
)

data class ImageSection(
    val widthPx: Int, val heightPx: Int, val exifOrientation: Int, val sizeBytes: Long?, val requestedResolution: String?,
) {
    val uprightWidthPx: Int get() = ExifOrientation.uprightSize(widthPx, heightPx, exifOrientation).first
    val uprightHeightPx: Int get() = ExifOrientation.uprightSize(widthPx, heightPx, exifOrientation).second
}

data class ValiditySection(val location: String, val bearing: String, val elevation: String, val roll: String, val trueBearing: String)

data class UserSection(
    val title: String?, val notes: String?, val project: String?,
    /** Quick field tags chosen while capturing. */
    val tags: List<String> = emptyList(),
    /** File name of a voice note recorded for this photo (stored next to it), or null. */
    val voiceNoteFile: String? = null,
    /** Guided multi-photo set this photo belongs to (same id for all photos of one orbit), and its angle around the target. */
    val group: String? = null,
    val groupAngleDeg: Double? = null,
    /** This photo's own HUD line order (display only; changes no measurement). Null = use the HUD style's order. */
    val hudOrder: List<HudField>? = null,
    /** This photo's own set of HUD elements (display only). Null = use the HUD style's switches. */
    val hudElements: Set<HudElement>? = null,
    /** The feature (site, structure, adit...) this photo documents, and its name when assigned, so a photo stays self-describing if features.json is lost. */
    val featureId: String? = null,
    val featureName: String? = null,
    /** Photo number within its project (shown as P-001), given at capture so it never shifts when other photos are deleted. Null on older photos until numbered. */
    val photoNumber: Int? = null,
    /** Who took the photo and for which job, from Settings > Survey info at capture time (editable later). Used on survey PDFs. */
    val surveyor: String? = null,
    val organization: String? = null,
    val jobNumber: String? = null,
)

/** Everything needed to build a record at capture time; produced by the Android layer, assembled by pure code. */
data class AssemblyInput(
    val captureId: String,
    val app: AppInfo,
    val originalFilename: String,
    val instant: Instant,
    val zone: ZoneId,
    val selection: SampleSelection?,
    val timing: CaptureTiming,
    val pressElapsedNs: Long?,
    val cameraTimestampNs: Long?,
    val exposureTimeNs: Long?,
    val cameraTimestampSource: String?,
    val timestampCompatible: Boolean?,
    val displayRotation: ScreenRotation,
    val location: LocationAssessment,
    val declinationDeg: Double?,
    val declinationSource: String?,
    val calibration: CalibrationOffsets,
    val camera: CameraSection,
    val image: ImageSection,
    val title: String?,
    val notes: String?,
    val project: String?,
    val sensorType: String = "TYPE_ROTATION_VECTOR",
    val magnetic: MagneticEnvironment? = null,
    val device: DeviceInfo? = null,
    val calibrationEpochId: String? = null,
)

object CaptureRecordFactory {
    /** Orientation older than this relative to the capture instant is flagged STALE (still reported, never hidden). */
    const val ORIENTATION_STALE_MS = 1000L
    private val ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX")

    fun iso(instant: Instant, zone: ZoneId): String = ZonedDateTime.ofInstant(instant, zone).format(ISO)

    fun assemble(i: AssemblyInput): CaptureRecord {
        val offset = i.zone.rules.getOffset(i.instant)
        val time = TimeSection(iso(i.instant, i.zone), iso(i.instant, java.time.ZoneOffset.UTC), i.zone.id, ExifFormat.offset(offset), i.instant.toEpochMilli())

        val fix = i.location.fix
        val location = LocationSection(
            status = i.location.status.name.lowercase(),
            latitude = fix?.latitude, longitude = fix?.longitude, altitudeM = fix?.altitudeM,
            horizontalAccuracyM = fix?.horizontalAccuracyM, verticalAccuracyM = fix?.verticalAccuracyM,
            provider = fix?.provider,
            fixUtcIso = fix?.let { iso(Instant.ofEpochMilli(it.fixUtcMs), java.time.ZoneOffset.UTC) },
            fixAgeMs = i.location.ageMs,
            isLastKnown = i.location.isLastKnown,
            altitudeMslM = fix?.altitudeMslM, altitudeMslAccuracyM = fix?.altitudeMslAccuracyM,
            isMock = fix?.isMock, satellitesUsed = fix?.satellitesUsed, satellitesInView = fix?.satellitesInView,
        )

        val sel = i.selection
        var bearingValidity = DataStatus.UNAVAILABLE.name
        var elevationValidity = DataStatus.UNAVAILABLE.name
        var rollValidity = DataStatus.UNAVAILABLE.name
        var trueValidity = DataStatus.UNAVAILABLE.name

        val orientation: OrientationSection
        if (sel == null) {
            orientation = OrientationSection(null, null, null, null, BearingStatus.UNAVAILABLE.name, i.declinationDeg, i.declinationSource,
                null, null, null, null, null, null, null, i.sensorType, null, null, null, i.magnetic)
        } else {
            val q = sel.quaternion.normalized()
            val m = q.toRotationMatrix()
            val pose = CameraPose.compute(m, i.displayRotation)
            val stale = sel.nearestOffsetNs > ORIENTATION_STALE_MS * 1_000_000L
            val mag = pose.bearingDeg
            val trueB = Declination.trueBearing(mag, i.declinationDeg)
            bearingValidity = if (mag == null) DataStatus.UNAVAILABLE.name else if (stale) DataStatus.STALE.name else pose.bearingStatus.name
            elevationValidity = if (stale) DataStatus.STALE.name else DataStatus.MEASURED.name
            rollValidity = if (pose.rollDeg == null) DataStatus.UNAVAILABLE.name else if (stale) DataStatus.STALE.name else DataStatus.MEASURED.name
            trueValidity = if (trueB == null) DataStatus.UNAVAILABLE.name else bearingValidity
            orientation = OrientationSection(
                magneticBearingRawDeg = mag, trueBearingRawDeg = trueB,
                magneticBearingCorrectedDeg = null, trueBearingCorrectedDeg = null,
                bearingStatus = pose.bearingStatus.name,
                declinationDeg = i.declinationDeg, declinationSource = i.declinationSource,
                elevationRawDeg = pose.elevationDeg, elevationCorrectedDeg = null,
                rollRawDeg = pose.rollDeg, rollCorrectedDeg = null,
                displayRotationDeg = i.displayRotation.degrees,
                quaternionWxyz = listOf(q.w, q.x, q.y, q.z),
                rotationMatrixRowMajor = m.toList(),
                sensorType = i.sensorType, sensorAccuracy = sel.accuracy, sensorAccuracyLabel = CompassAccuracy.fromAndroid(sel.accuracy).label,
                timingUncertaintyMs = sel.timingUncertaintyMs,
                magnetic = i.magnetic,
            )
        }

        val timing = TimingSection(
            syncMethod = i.timing.method.name, syncNote = i.timing.note,
            pressElapsedNs = i.pressElapsedNs, cameraTimestampNs = i.cameraTimestampNs, exposureTimeNs = i.exposureTimeNs, targetNs = i.timing.targetNs,
            cameraTimestampSource = i.cameraTimestampSource, timestampCompatible = i.timestampCompatible,
            selectionEdge = sel?.edge?.name, interpolated = sel?.interpolated,
            nearestSampleOffsetMs = sel?.let { it.nearestOffsetNs / 1e6 },
        )

        return CaptureRecord(
            schemaVersion = CaptureRecord.SCHEMA_VERSION,
            captureId = i.captureId, app = i.app, originalFilename = i.originalFilename,
            time = time, location = location,
            orientation = orientation.withCorrections(i.calibration),
            calibration = CalibrationSection(i.calibration, i.calibration, false, i.calibrationEpochId),
            timing = timing, camera = i.camera, image = i.image,
            validity = ValiditySection(location = i.location.dataStatus.name, bearing = bearingValidity, elevation = elevationValidity, roll = rollValidity, trueBearing = trueValidity),
            user = UserSection(i.title, i.notes, i.project),
            device = i.device,
        )
    }
}

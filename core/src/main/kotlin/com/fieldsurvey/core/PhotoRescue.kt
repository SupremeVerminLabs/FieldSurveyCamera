package com.fieldsurvey.core

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * A minimal record for a photo whose full measurement record could not be built: the picture was safely on storage, but a step
 * after it failed (lens data, EXIF, numbering), or the app was killed before the record was written. It keeps only what is
 * certain (file, time, pixel size, and the location when one was known) and says plainly that direction, tilt and roll are
 * unavailable. Tagged [TAG], so recovered photos are easy to find.
 */
object PhotoRescue {
    const val TAG = "recovered"
    private val BASE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")

    fun record(
        app: AppInfo, originalFilename: String, instant: Instant, zone: ZoneId,
        widthPx: Int, heightPx: Int, exifOrientation: Int, sizeBytes: Long?, reason: String,
        location: LocationAssessment = LocationPolicy.assess(null, 0L),
        project: String? = null, device: DeviceInfo? = null,
    ): CaptureRecord {
        val r = CaptureRecordFactory.assemble(AssemblyInput(
            captureId = CaptureNaming.newCaptureId(), app = app, originalFilename = originalFilename, instant = instant, zone = zone,
            selection = null, timing = CaptureTiming(0L, SyncMethod.PRESS_TIME_FALLBACK, "Recovered photo: capture timing unknown"),
            pressElapsedNs = null, cameraTimestampNs = null, exposureTimeNs = null, cameraTimestampSource = null, timestampCompatible = null,
            displayRotation = ScreenRotation.ROT_0, location = location, declinationDeg = null, declinationSource = null,
            calibration = CalibrationOffsets(), camera = CameraSection(null, "BACK", null, null, null, null, null, null, null),
            image = ImageSection(widthPx, heightPx, exifOrientation, sizeBytes, null),
            title = null, notes = note(reason), project = project, device = device,
        ))
        return r.copy(user = r.user.copy(tags = listOf(TAG)))
    }

    fun note(reason: String) =
        "Recovered photo: its measurement record could not be built ($reason). Direction, tilt and roll are not available" +
            " for this photo; the picture itself is complete."

    /** The time in a capture base name (`YYYYMMDD_HHMMSS[_NN]`, local time), or null if the name is not one of ours. */
    fun timeOf(base: String, zone: ZoneId): Instant? = runCatching {
        LocalDateTime.parse(base.take(15), BASE_TIME).atZone(zone).toInstant()
    }.getOrNull()

    /**
     * Which leftover `<base>.jpg.part` files can be recovered: a capture base, not held by a save in progress, and older than
     * [minAgeMs] (a save takes well under a second, so an older part file was left by a crash or a failed step).
     */
    fun recoverableParts(fileNames: Collection<String>, inUse: Set<String>, ageMs: (String) -> Long, minAgeMs: Long = 60_000L): List<String> =
        fileNames.filter { it.endsWith(".jpg.part", ignoreCase = true) }
            .mapNotNull { name -> CaptureNaming.baseOf(name.dropLast(5))?.takeIf { it !in inUse && ageMs(name) >= minAgeMs } }
            .sorted()
}

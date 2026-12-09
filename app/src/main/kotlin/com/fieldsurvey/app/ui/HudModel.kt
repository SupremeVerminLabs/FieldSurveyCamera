package com.fieldsurvey.app.ui

import android.os.SystemClock
import com.fieldsurvey.app.AppContainer
import com.fieldsurvey.app.sensors.LocationSource
import com.fieldsurvey.core.Angles
import com.fieldsurvey.core.BearingStatus
import com.fieldsurvey.core.CameraPose
import com.fieldsurvey.core.CaptureRecordFactory
import com.fieldsurvey.core.CompassAccuracy
import com.fieldsurvey.core.Declination
import com.fieldsurvey.core.LocationAssessment
import com.fieldsurvey.core.LocationPolicy
import com.fieldsurvey.core.AppInfo
import com.fieldsurvey.core.AssemblyInput
import com.fieldsurvey.core.CameraSection
import com.fieldsurvey.core.CaptureRecord
import com.fieldsurvey.core.CaptureTiming
import com.fieldsurvey.core.ImageSection
import com.fieldsurvey.core.SampleSelection
import com.fieldsurvey.core.ScreenRotation
import com.fieldsurvey.core.SelectionEdge
import com.fieldsurvey.core.SyncMethod

/** What the live HUD shows. Uses the SAME pure code as the capture record, so HUD and saved values cannot drift apart. */
data class HudState(
    val magneticBearing: Double?, val trueBearing: Double?, val bearingStatus: BearingStatus,
    val elevation: Double?, val roll: Double?,
    val accuracy: CompassAccuracy?, val orientationAgeMs: Long?, val orientationStale: Boolean,
    val location: LocationAssessment, val declination: Double?,
    val calibrated: Boolean,
) {
    companion object {
        val EMPTY = HudState(null, null, BearingStatus.UNAVAILABLE, null, null, null, null, false, LocationPolicy.assess(null, 0L), null, false)
    }
}

object HudModel {
    /**
     * A record assembled from the live sensors with exactly the code a capture uses, so the live HUD text (via OverlayLayout)
     * is the same text a saved HUD copy would carry. Image/camera fields are placeholders: only orientation/location/time are shown.
     */
    fun liveRecord(c: AppContainer, rotation: ScreenRotation, sampleOverride: com.fieldsurvey.core.OrientationSample? = null): CaptureRecord? {
        val now = SystemClock.elapsedRealtimeNanos()
        val sample = sampleOverride ?: c.orientation.latest()
        val loc = LocationPolicy.assess(c.location.latest, now)
        val decl = LocationSource.declinationDeg(loc.fix, System.currentTimeMillis())
        val cfg = c.settings.current
        val sel = sample?.let { SampleSelection(it.quaternion, it.accuracy, now, false, maxOf(0L, now - it.timestampNs), null, SelectionEdge.WITHIN) }
        return try {
            CaptureRecordFactory.assemble(AssemblyInput(
                captureId = "live", app = AppInfo("live", "", 0), originalFilename = "live.jpg",
                instant = java.time.Instant.now(), zone = java.time.ZoneId.systemDefault(),
                selection = sel, timing = CaptureTiming(now, SyncMethod.PRESS_TIME_FALLBACK, "live"),
                pressElapsedNs = now, cameraTimestampNs = null, exposureTimeNs = null, cameraTimestampSource = null, timestampCompatible = null,
                displayRotation = rotation, location = loc, declinationDeg = decl, declinationSource = null,
                calibration = cfg.calibration,
                camera = CameraSection(null, null, null, null, null, null, null, null, null),
                image = ImageSection(4000, 3000, 1, null, null),
                title = c.pipeline.pendingTitle, notes = c.pipeline.pendingNotes, project = cfg.project.takeIf { it.isNotBlank() },
            ))
        } catch (e: Exception) { null }
    }

    fun compute(c: AppContainer, rotation: ScreenRotation): HudState {
        val now = SystemClock.elapsedRealtimeNanos()
        val sample = c.orientation.latest()
        val loc = LocationPolicy.assess(c.location.latest, now)
        val decl = LocationSource.declinationDeg(loc.fix, System.currentTimeMillis())
        val k = c.settings.current.calibration
        if (sample == null) return HudState.EMPTY.copy(location = loc, declination = decl, calibrated = !k.isIdentity)
        val pose = CameraPose.compute(sample.quaternion.normalized().toRotationMatrix(), rotation)
        val ageMs = (now - sample.timestampNs) / 1_000_000L
        val mag = k.correctHeading(pose.bearingDeg)
        val tru = Declination.trueBearing(mag, decl)
        return HudState(
            magneticBearing = mag, trueBearing = tru, bearingStatus = pose.bearingStatus,
            elevation = k.correctElevation(pose.elevationDeg), roll = k.correctRoll(pose.rollDeg),
            accuracy = CompassAccuracy.fromAndroid(sample.accuracy), orientationAgeMs = ageMs,
            orientationStale = ageMs > CaptureRecordFactory.ORIENTATION_STALE_MS,
            location = loc, declination = decl, calibrated = !k.isIdentity,
        )
    }

    fun cardinal(b: Double?): String = Angles.cardinal8OrNull(b) ?: ""
}

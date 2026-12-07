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
import com.fieldsurvey.core.ScreenRotation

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

package com.fieldsurvey.app.ui

import android.os.SystemClock
import com.fieldsurvey.app.AppContainer
import com.fieldsurvey.app.sensors.LocationSource
import com.fieldsurvey.core.Angles
import com.fieldsurvey.core.BearingStatus
import com.fieldsurvey.core.CameraPose
import com.fieldsurvey.core.DeviceInfo
import com.fieldsurvey.core.LandmarkChecks
import com.fieldsurvey.core.MagneticAssessment
import com.fieldsurvey.core.LandmarkCalibration
import com.fieldsurvey.core.LandmarkProposal
import com.fieldsurvey.core.LandmarkResult
import com.fieldsurvey.core.LocationPolicy
import com.fieldsurvey.core.MarkerMath
import com.fieldsurvey.core.ScreenRotation
import kotlinx.coroutines.delay

sealed interface CalibrateOutcome {
    /** [checkId] is this check's entry in the landmark check log (logged when proposed, marked applied only if the person applies it). */
    data class Proposal(val markerName: String, val proposal: LandmarkProposal, val checkId: String) : CalibrateOutcome
    data class Failed(val reason: String) : CalibrateOutcome
}

/**
 * Samples the RAW true bearing (magnetic from the rotation vector + declination, no calibration offset) of the crosshair for ~1.5 s
 * while the person holds it on the active marker, and asks core for a heading offset. Nothing is applied here.
 * A last-known (stale) GPS position is refused: a position that may be hundreds of metres off would bake that error into the offset.
 */
suspend fun sampleLandmark(c: AppContainer, rotation: ScreenRotation): CalibrateOutcome {
    val id = c.markers.active.value ?: return CalibrateOutcome.Failed("Pick a marker and tap Guide first, then centre it in the crosshair")
    val m = c.markers.markers.value.firstOrNull { it.id == id } ?: return CalibrateOutcome.Failed("The active marker no longer exists")
    val a = LocationPolicy.assess(c.location.latest, SystemClock.elapsedRealtimeNanos())
    val fix = a.fix
    if (fix == null || a.isLastKnown) return CalibrateOutcome.Failed("Needs a current GPS fix (the position shown is missing or old)")
    val decl = LocationSource.declinationDeg(fix, System.currentTimeMillis()) ?: return CalibrateOutcome.Failed("No declination without a position")
    val samples = ArrayList<Double>()
    val seen = HashSet<Long>()          // one entry per real sensor event: a stalled sensor must not count as 15 steady readings
    var lowAccuracy = false
    repeat(15) {
        c.orientation.latest()?.let { s ->
            if (seen.add(s.timestampNs)) {
                val pose = CameraPose.compute(s.quaternion.normalized().toRotationMatrix(), rotation)
                val b = pose.bearingDeg
                if (pose.bearingStatus == BearingStatus.MEASURED && b != null) {
                    samples += Angles.normalize360(b + decl)
                    if (s.accuracy <= android.hardware.SensorManager.SENSOR_STATUS_ACCURACY_LOW) lowAccuracy = true
                }
            }
        }
        delay(100)
    }
    if (samples.size < LandmarkCalibration.MIN_SAMPLES) return CalibrateOutcome.Failed("The compass bearing was not usable (sensor not updating, or pointing too far up or down): hold the phone closer to level and try again")
    val la = MarkerMath.lookAngle(fix.latitude, fix.longitude, fix.altitudeMslM, m.latitude, m.longitude, m.altitudeMslM)
    return when (val r = LandmarkCalibration.propose(samples, la.bearingDeg, la.distanceM, fix.horizontalAccuracyM, lowSensorAccuracy = lowAccuracy)) {
        is LandmarkResult.Ok -> {
            // keep every check, applied or not: the scatter between places is what will turn the default compass sigmas into measured ones
            val reading = c.orientation.magneticReading()
            val magnetic = MagneticAssessment.assess(
                fieldUt = reading?.first, readingAgeMs = reading?.let { (SystemClock.elapsedRealtimeNanos() - it.second) / 1_000_000L },
                expectedUt = LocationSource.expectedFieldUt(fix, System.currentTimeMillis()), expectedSource = LocationSource.DECLINATION_SOURCE)
            val check = LandmarkChecks.fromProposal(r.proposal, LandmarkChecks.newId(), java.time.Instant.now().toString(), fix.latitude, fix.longitude, m.name, magnetic,
                DeviceInfo(android.os.Build.MANUFACTURER, android.os.Build.MODEL, android.os.Build.VERSION.SDK_INT))
            c.landmarkChecks.add(check)
            CalibrateOutcome.Proposal(m.name, r.proposal, check.id)
        }
        is LandmarkResult.Rejected -> CalibrateOutcome.Failed(r.reason)
    }
}

fun describeProposal(p: LandmarkProposal, logSummary: String? = null): String = buildString {
    val l = java.util.Locale.ROOT
    appendLine("Compass reads ${String.format(l, "%.1f", p.measuredTrueBearingDeg)}° (true), the marker is at ${String.format(l, "%.1f", p.expectedBearingDeg)}°, ${Math.round(p.distanceM)} m away.")
    appendLine("Proposed heading offset: ${String.format(l, "%+.1f", p.headingOffsetDeg)}°" + (p.uncertaintyDeg?.let { " (your GPS error alone: ±${String.format(l, "%.1f", it)}°; the marker's own position error is not included)" } ?: ""))
    p.warnings.forEach { appendLine("⚠ $it") }
    appendLine("This assumes the crosshair was on the REAL landmark, not on its pin.")
    logSummary?.let { appendLine("Checks from this phone so far: $it") }
    append("Only the heading is corrected. It replaces the current heading offset and applies to NEW captures.")
}

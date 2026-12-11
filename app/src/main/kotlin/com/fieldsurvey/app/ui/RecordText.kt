package com.fieldsurvey.app.ui

import com.fieldsurvey.core.CaptureRecord
import com.fieldsurvey.core.Units
import java.util.Locale

/** Human-readable dump of a record for the detail screen and "copy metadata". Shows raw AND corrected values and every status. */
object RecordText {
    private fun d(v: Double?, fmt: String = "%.2f") = if (v == null) Units.NONE else String.format(Locale.ROOT, fmt, v)

    fun describe(r: CaptureRecord): String {
        val o = r.orientation; val l = r.location; val t = r.timing; val c = r.camera; val i = r.image; val v = r.validity
        return buildString {
            appendLine("FILE      ${r.originalFilename}")
            appendLine("ID        ${r.captureId}")
            appendLine("PHOTO NO  ${com.fieldsurvey.core.PhotoNumbers.label(r) ?: Units.NONE}   job ${r.user.jobNumber ?: Units.NONE}   surveyor ${r.user.surveyor ?: Units.NONE}" +
                (r.user.organization?.let { " ($it)" } ?: ""))
            appendLine("TIME      ${r.time.localIso}")
            appendLine("UTC       ${r.time.utcIso}   (${r.time.timezoneId})")
            appendLine()
            appendLine("LOCATION  ${l.status.uppercase()}  [${v.location}]")
            appendLine("  lat/lon   ${d(l.latitude, "%.7f")}, ${d(l.longitude, "%.7f")}")
            appendLine("  altitude  ${d(l.altitudeMslM, "%.1f")} m MSL (±${d(l.altitudeMslAccuracyM, "%.1f")})   ${d(l.altitudeM, "%.1f")} m ellipsoid (GPS raw)   vert ±${d(l.verticalAccuracyM, "%.1f")} m")
            appendLine("  horiz ±   ${d(l.horizontalAccuracyM, "%.1f")} m   provider ${l.provider ?: Units.NONE}")
            appendLine("  fix       ${l.fixUtcIso ?: Units.NONE}   age ${l.fixAgeMs?.let { "$it ms" } ?: Units.NONE}")
            appendLine("  source    " + com.fieldsurvey.core.LocationSourceInfo.describe(l))
            appendLine()
            appendLine("BEARING   [${v.bearing}] status ${o.bearingStatus}   true-north validity [${v.trueBearing}]")
            appendLine("  magnetic  raw ${d(o.magneticBearingRawDeg)}°   corrected ${d(o.magneticBearingCorrectedDeg)}°")
            appendLine("  true      raw ${d(o.trueBearingRawDeg)}°   corrected ${d(o.trueBearingCorrectedDeg)}°")
            appendLine("  declination ${d(o.declinationDeg)}°  (${o.declinationSource ?: "none"})")
            appendLine("ELEVATION [${v.elevation}]  raw ${d(o.elevationRawDeg)}°   corrected ${d(o.elevationCorrectedDeg)}°")
            appendLine("ROLL      [${v.roll}]  raw ${d(o.rollRawDeg)}°   corrected ${d(o.rollCorrectedDeg)}°")
            appendLine("SENSOR    ${o.sensorType ?: Units.NONE}  accuracy ${o.sensorAccuracyLabel ?: Units.NONE} (${o.sensorAccuracy ?: Units.NONE})   display rotation ${o.displayRotationDeg ?: Units.NONE}°")
            appendLine("MAGNETIC  " + (o.magnetic?.let { com.fieldsurvey.core.MagneticAssessment.summary(it) } ?: "not recorded (photo taken before this was added)"))
            appendLine()
            val k = r.calibration
            appendLine("CALIBRATION now  heading ${d(k.offsets.headingDeg)}  elevation ${d(k.offsets.elevationDeg)}  roll ${d(k.offsets.rollDeg)}")
            appendLine("            at capture  heading ${d(k.offsetsAtCapture.headingDeg)}  elevation ${d(k.offsetsAtCapture.elevationDeg)}  roll ${d(k.offsetsAtCapture.rollDeg)}")
            if (k.modifiedAfterCapture) appendLine("            ** modified after capture (raw sensor values unchanged) **")
            appendLine("            epoch ${k.epochIdAtCapture ?: "not recorded"} at capture; photos sharing a phone and epoch share the same offsets")
            appendLine("PHONE     ${r.device?.let { it.label + (it.androidSdk?.let { sdk -> " (Android API $sdk)" } ?: "") } ?: "not recorded (photo taken before this was added)"}")
            appendLine()
            appendLine("TIMING    ${t.syncMethod}")
            appendLine("  ${t.syncNote}")
            appendLine("  camera ts source ${t.cameraTimestampSource ?: Units.NONE}, compatible ${t.timestampCompatible ?: Units.NONE}")
            appendLine("  sample edge ${t.selectionEdge ?: Units.NONE}, interpolated ${t.interpolated ?: Units.NONE}, nearest sample ${d(t.nearestSampleOffsetMs, "%.1f")} ms, uncertainty ±${d(o.timingUncertaintyMs, "%.1f")} ms")
            appendLine("  exposure ${d(c.exposureTimeS?.times(1000), "%.2f")} ms")
            appendLine()
            appendLine("CAMERA    ${c.lensLabel ?: "lens " + (c.cameraId ?: Units.NONE)} (id ${c.cameraId ?: Units.NONE}, physical ${c.physicalCameraId ?: Units.NONE})  focal ${d(c.focalLengthMm, "%.2f")} mm (${d(c.equivalentFocalMm, "%.0f")} mm equiv)  zoom ${d(c.zoomRatio)}×  f/${d(c.fNumber, "%.1f")}  ISO ${c.iso ?: Units.NONE}")
            appendLine("  exposure ${c.exposureMode ?: Units.NONE}  focus ${c.focusMode ?: Units.NONE}${c.focusDistanceDiopters?.let { " at " + (if (it <= 0.0) "infinity" else String.format(Locale.ROOT, "%.2f m", 1.0 / it)) } ?: ""}  WB ${c.whiteBalance ?: Units.NONE}  flash ${c.flashMode ?: Units.NONE}  mode ${c.captureMode ?: Units.NONE}")
            appendLine("IMAGE     ${i.widthPx}×${i.heightPx} stored, EXIF orientation ${i.exifOrientation}, ${i.uprightWidthPx}×${i.uprightHeightPx} upright, ${i.sizeBytes?.let { "${it / 1024} KiB" } ?: Units.NONE}, resolution mode ${i.requestedResolution ?: Units.NONE}")
            if (r.user.tags.isNotEmpty() || r.user.voiceNoteFile != null) appendLine("FIELD     tags ${r.user.tags.joinToString(", ").ifEmpty { Units.NONE }}   voice ${r.user.voiceNoteFile ?: Units.NONE}")
            if (r.camera.horizontalFovDeg != null) appendLine("VIEW      field of view ${d(r.camera.horizontalFovDeg, "%.1f")}° × ${d(r.camera.verticalFovDeg, "%.1f")}° (upright width × height)")
            r.repeat?.let { x ->
                appendLine("REPEAT    of ${x.referenceFilename} (id ${x.referenceCaptureId}), ${x.alignmentMethod} alignment only")
                appendLine("  at capture Δbearing ${d(x.bearingDeltaDeg, "%+.2f")}° (${x.bearingReference ?: Units.NONE})  Δelev ${d(x.elevationDeltaDeg, "%+.2f")}°  Δroll ${d(x.rollDeltaDeg, "%+.2f")}°")
                appendLine("  GPS offset ${d(x.horizontalOffsetM, "%.1f")} m toward ${d(x.offsetBearingDeg, "%.0f")}° (±${d(x.offsetUncertaintyM, "%.1f")} m)   Δfocal ${d(x.equivalentFocalDeltaMm, "%+.1f")} mm equiv")
            }
            r.target?.let { t ->
                appendLine("TARGET    ESTIMATED (${t.method.name.lowercase().replace('_', ' ')}), not measured")
                appendLine("  lat/lon   ${d(t.latitude, "%.6f")}, ${d(t.longitude, "%.6f")}   ±${d(t.uncertaintyM, "%.0f")} m   range ${d(t.horizontalRangeM, "%.0f")} m   alt ${d(t.altitudeMslM, "%.0f")} m MSL")
                appendLine("  ${t.note}${t.computedUtcIso?.let { "   computed $it" } ?: ""}")
            }
            appendLine("APP       ${r.app.name} ${r.app.version} (build ${r.app.build})   schema v${r.schemaVersion}")
            appendLine()
            appendLine("PROJECT ${r.user.project ?: Units.NONE}   TITLE ${r.user.title ?: Units.NONE}")
            appendLine("NOTES   ${r.user.notes ?: Units.NONE}")
        }
    }
}

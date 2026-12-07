package com.fieldsurvey.app

import com.fieldsurvey.core.AppInfo
import com.fieldsurvey.core.AssemblyInput
import com.fieldsurvey.core.CalibrationOffsets
import com.fieldsurvey.core.CameraSection
import com.fieldsurvey.core.CaptureRecord
import com.fieldsurvey.core.CaptureRecordFactory
import com.fieldsurvey.core.CaptureTiming
import com.fieldsurvey.core.ImageSection
import com.fieldsurvey.core.LocationFix
import com.fieldsurvey.core.LocationPolicy
import com.fieldsurvey.core.Quaternion
import com.fieldsurvey.core.SampleSelection
import com.fieldsurvey.core.ScreenRotation
import com.fieldsurvey.core.SelectionEdge
import com.fieldsurvey.core.SyncMethod
import java.time.Instant
import java.time.ZoneId

object TestData {
    const val LAT = 38.9
    const val LON = -120.8
    val INSTANT: Instant = Instant.parse("2026-12-06T18:30:15.250Z")
    val ZONE: ZoneId = ZoneId.of("America/Los_Angeles")

    /** Camera level and pointing magnetic north in natural portrait: +90° about world X (device Y -> up, device -Z -> north). */
    val LEVEL_NORTH = Quaternion(Math.sqrt(0.5), Math.sqrt(0.5), 0.0, 0.0)

    /** Device flat on a table, camera pointing at the ground: bearing is only ESTIMATED. */
    val FLAT = Quaternion(1.0, 0.0, 0.0, 0.0)

    fun record(
        q: Quaternion = LEVEL_NORTH, withFix: Boolean = true, fixAgeNs: Long = 1_000_000_000L,
        width: Int = 4000, height: Int = 3000, exif: Int = 1, declination: Double? = 10.0, title: String? = "Test", mslAltitude: Double? = 1205.25,
    ): CaptureRecord {
        val capNs = 100_000_000_000L
        val fix = if (withFix) LocationFix(LAT, LON, 1234.5, 4.0, 6.0, "gps", capNs - fixAgeNs, INSTANT.toEpochMilli() - fixAgeNs / 1_000_000L,
            altitudeMslM = mslAltitude) else null
        return CaptureRecordFactory.assemble(
            AssemblyInput(
                captureId = "00000000-0000-0000-0000-000000000001", app = AppInfo("Field Survey Camera", "test", 1),
                originalFilename = "20261206_103015.jpg", instant = INSTANT, zone = ZONE,
                selection = SampleSelection(q, 3, capNs, false, 0L, null, SelectionEdge.WITHIN),
                timing = CaptureTiming(capNs, SyncMethod.PRESS_TIME_FALLBACK, "test"),
                pressElapsedNs = capNs, cameraTimestampNs = null, exposureTimeNs = null, cameraTimestampSource = "REALTIME", timestampCompatible = true,
                displayRotation = ScreenRotation.ROT_0,
                location = LocationPolicy.assess(fix, capNs), declinationDeg = declination, declinationSource = "test",
                calibration = CalibrationOffsets.NONE,
                camera = CameraSection("0", "BACK", null, 5.4, 1.0, 90, 0.01, 50, 1.8),
                image = ImageSection(width, height, exif, null, "max"),
                title = title, notes = null, project = null,
            )
        )
    }
}

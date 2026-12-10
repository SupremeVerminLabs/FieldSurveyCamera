package com.fieldsurvey.core

import java.time.Instant
import java.time.ZoneId

object TestRecords {
    private const val MS = 1_000_000L
    val fix = LocationFix(38.9, -120.8, 800.0, 6.0, 9.0, "gps", 9_000 * MS, 1_700_000_000_000L)

    fun make(
        base: String = "20261206_192530",
        heading: Double? = 90.0, elev: Double = 30.0, roll: Double = 0.0,
        location: LocationFix? = fix, declination: Double? = 13.0,
        title: String? = "Adit portal", notes: String? = "Timber, \"collapsed\"", project: String? = "Bottle Hill",
        instant: Instant = Instant.parse("2026-12-07T03:25:30.250Z"),
        calibration: CalibrationOffsets = CalibrationOffsets.NONE,
        captureId: String = "id-$base",
        magnetic: MagneticEnvironment? = null,
        device: DeviceInfo? = null, epochId: String? = null,
        fov: Pair<Double, Double>? = null,
    ): CaptureRecord {
        val sel = heading?.let {
            SampleSelection(TestPoses.quaternionOf(TestPoses.portraitMatrix(it, elev, roll)), 3, 10_000 * MS, false, 0, null, SelectionEdge.WITHIN)
        }
        return CaptureRecordFactory.assemble(AssemblyInput(
            captureId = captureId, app = AppInfo("FieldSurveyCamera", "0.1.0", 1), originalFilename = "$base.jpg",
            instant = instant, zone = ZoneId.of("America/Los_Angeles"), selection = sel,
            timing = CaptureTiming(10_110 * MS, SyncMethod.SENSOR_TIMESTAMP_MID_EXPOSURE, "n"), pressElapsedNs = 10_000 * MS,
            cameraTimestampNs = 10_100 * MS, exposureTimeNs = 20 * MS, cameraTimestampSource = "REALTIME", timestampCompatible = true,
            displayRotation = ScreenRotation.ROT_0, location = LocationPolicy.assess(location, 10_000 * MS),
            declinationDeg = declination, declinationSource = "GeomagneticField", calibration = calibration,
            camera = CameraSection("0", "back", null, 5.4, 1.0, 90, 0.02, 50, 1.8, horizontalFovDeg = fov?.first, verticalFovDeg = fov?.second), image = ImageSection(4000, 3000, 6, 3_900_000L, "4000x3000"),
            title = title, notes = notes, project = project, magnetic = magnetic, device = device, calibrationEpochId = epochId))
    }
}

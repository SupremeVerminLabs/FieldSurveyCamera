package com.fieldsurvey.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class CaptureRecordTest {
    private val ms = 1_000_000L
    private val instant = Instant.parse("2026-12-07T03:25:30.250Z")
    private val zone = ZoneId.of("America/Los_Angeles")

    private fun selectionFor(heading: Double, elev: Double, roll: Double = 0.0, accuracy: Int = 3, offsetMs: Long = 0, edge: SelectionEdge = SelectionEdge.WITHIN, interpolated: Boolean = false) =
        SampleSelection(TestPoses.quaternionOf(TestPoses.portraitMatrix(heading, elev, roll)), accuracy, 10_000 * ms, interpolated, offsetMs * ms, if (interpolated) 20 * ms else null, edge)

    private val timing = CaptureTiming(10_110 * ms, SyncMethod.SENSOR_TIMESTAMP_MID_EXPOSURE, "Sensor timestamp + half exposure")
    private val fix = LocationFix(38.9, -120.8, 800.0, 6.0, 9.0, "gps", 9_000 * ms, 1_700_000_000_000L)

    private fun input(
        selection: SampleSelection? = selectionFor(90.0, 30.0),
        location: LocationAssessment = LocationPolicy.assess(fix, 10_000 * ms),
        declination: Double? = 13.0,
        calibration: CalibrationOffsets = CalibrationOffsets.NONE,
        rotation: ScreenRotation = ScreenRotation.ROT_0,
    ) = AssemblyInput(
        captureId = "11111111-2222-3333-4444-555555555555",
        app = AppInfo("FieldSurveyCamera", "0.1.0", 1),
        originalFilename = "20261206_192530.jpg",
        instant = instant, zone = zone,
        selection = selection, timing = timing, pressElapsedNs = 10_000 * ms, cameraTimestampNs = 10_100 * ms, exposureTimeNs = 20 * ms,
        cameraTimestampSource = "REALTIME", timestampCompatible = true,
        displayRotation = rotation, location = location, declinationDeg = declination, declinationSource = "android.hardware.GeomagneticField",
        calibration = calibration,
        camera = CameraSection("0", "back", null, 5.4, 1.0, 90, 0.02, 50, 1.8),
        image = ImageSection(4000, 3000, 6, 3_900_000L, "4000x3000"),
        title = "Adit portal", notes = "Timber, \"collapsed\"", project = "Bottle Hill",
    )

    @Test fun basicValuesAndTimestamps() {
        val r = CaptureRecordFactory.assemble(input())
        assertEquals(CaptureRecord.SCHEMA_VERSION, r.schemaVersion)
        assertEquals("2026-12-06T19:25:30.250-08:00", r.time.localIso)
        assertEquals("2026-12-07T03:25:30.250Z", r.time.utcIso)
        assertEquals("America/Los_Angeles", r.time.timezoneId); assertEquals("-08:00", r.time.utcOffset)
        assertEquals(instant.toEpochMilli(), r.time.epochMs)
        assertEquals(90.0, r.orientation.magneticBearingRawDeg!!, 1e-6)
        assertEquals(30.0, r.orientation.elevationRawDeg!!, 1e-6)
        assertEquals(0.0, r.orientation.rollRawDeg!!, 1e-6)
        assertEquals(103.0, r.orientation.trueBearingRawDeg!!, 1e-6)
        assertEquals(13.0, r.orientation.declinationDeg!!, 0.0)
        assertEquals(BearingStatus.MEASURED.name, r.validity.bearing)
        assertEquals(DataStatus.MEASURED.name, r.validity.location)
        assertEquals("Adit portal", r.user.title)
        assertEquals(4000, r.image.widthPx); assertEquals(3000, r.image.uprightWidthPx); assertEquals(4000, r.image.uprightHeightPx)  // exif 6 swaps
    }

    @Test fun elevationIsNeverTheGpsAltitude() {
        val r = CaptureRecordFactory.assemble(input())
        assertEquals(800.0, r.location.altitudeM!!, 0.0)
        assertEquals(30.0, r.orientation.elevationRawDeg!!, 1e-6)
    }

    @Test fun recordedQuaternionReproducesRecordedAngles() {
        val r = CaptureRecordFactory.assemble(input(selectionFor(213.0, -17.0, 4.0)))
        val m = r.orientation.rotationMatrixRowMajor!!.toDoubleArray()
        val p = CameraPose.compute(m, ScreenRotation.fromSurfaceRotation(r.orientation.displayRotationDeg!! / 90))
        assertEquals(r.orientation.magneticBearingRawDeg!!, p.bearingDeg!!, 1e-9)
        assertEquals(r.orientation.elevationRawDeg!!, p.elevationDeg, 1e-9)
        assertEquals(r.orientation.rollRawDeg!!, p.rollDeg!!, 1e-9)
        assertEquals(213.0, p.bearingDeg!!, 1e-6)
    }

    @Test fun calibrationAffectsCorrectedOnly() {
        val r = CaptureRecordFactory.assemble(input(calibration = CalibrationOffsets(5.0, -2.0, 1.0)))
        assertEquals(90.0, r.orientation.magneticBearingRawDeg!!, 1e-6)
        assertEquals(95.0, r.orientation.magneticBearingCorrectedDeg!!, 1e-6)
        assertEquals(108.0, r.orientation.trueBearingCorrectedDeg!!, 1e-6)
        assertEquals(28.0, r.orientation.elevationCorrectedDeg!!, 1e-6)
        assertEquals(1.0, r.orientation.rollCorrectedDeg!!, 1e-6)
        assertEquals(CalibrationOffsets(5.0, -2.0, 1.0), r.calibration.offsets)
        assertFalse(r.calibration.modifiedAfterCapture)
    }

    @Test fun missingLocationAndOrientationAreExplicitNullsNotFabricated() {
        val r = CaptureRecordFactory.assemble(input(selection = null, location = LocationPolicy.assess(null, 1L), declination = null))
        assertNull(r.location.latitude); assertNull(r.orientation.magneticBearingRawDeg); assertNull(r.orientation.quaternionWxyz)
        assertNull(r.orientation.trueBearingRawDeg); assertNull(r.orientation.elevationRawDeg)
        assertEquals(DataStatus.UNAVAILABLE.name, r.validity.location); assertEquals(DataStatus.UNAVAILABLE.name, r.validity.bearing)
        val json = CaptureJson.toJson(r)
        val loc = json["location"]!!.jsonObject
        assertTrue(loc.containsKey("latitude")); assertEquals(JsonNull, loc["latitude"])
        assertEquals(JsonNull, json["orientation"]!!.jsonObject["magnetic_bearing_raw_deg"])
        assertEquals("none", loc["status"]!!.jsonPrimitive.content)
    }

    @Test fun trueBearingNullWhenDeclinationUnknown() {
        val r = CaptureRecordFactory.assemble(input(declination = null))
        assertNotNull(r.orientation.magneticBearingRawDeg); assertNull(r.orientation.trueBearingRawDeg); assertNull(r.orientation.trueBearingCorrectedDeg)
        assertEquals(DataStatus.UNAVAILABLE.name, r.validity.trueBearing)
    }

    @Test fun lastKnownLocationIsLabelledWithAge() {
        val r = CaptureRecordFactory.assemble(input(location = LocationPolicy.assess(fix, 120_000 * ms)))
        assertEquals("last_known", r.location.status); assertTrue(r.location.isLastKnown)
        assertEquals(111_000L, r.location.fixAgeMs); assertEquals(DataStatus.STALE.name, r.validity.location)
        assertEquals(38.9, r.location.latitude!!, 0.0)   // value kept, but flagged
    }

    @Test fun staleOrientationFlaggedButStillReported() {
        val r = CaptureRecordFactory.assemble(input(selection = selectionFor(90.0, 0.0, offsetMs = 1500, edge = SelectionEdge.AFTER_NEWEST)))
        assertEquals(DataStatus.STALE.name, r.validity.bearing); assertEquals(DataStatus.STALE.name, r.validity.elevation)
        assertNotNull(r.orientation.magneticBearingRawDeg)
        assertEquals(1500.0, r.orientation.timingUncertaintyMs!!, 1e-9)
    }

    @Test fun nearVerticalIsEstimatedAndRollIsNull() {
        val r = CaptureRecordFactory.assemble(input(selection = selectionFor(120.0, 88.0)))
        assertEquals(BearingStatus.ESTIMATED.name, r.validity.bearing)
        assertNull(r.orientation.rollRawDeg); assertEquals(DataStatus.UNAVAILABLE.name, r.validity.roll)
        assertEquals(88.0, r.orientation.elevationRawDeg!!, 1e-4)
    }

    @Test fun timingIsRecorded() {
        val r = CaptureRecordFactory.assemble(input(selection = selectionFor(10.0, 0.0, interpolated = true, offsetMs = 8)))
        assertEquals(SyncMethod.SENSOR_TIMESTAMP_MID_EXPOSURE.name, r.timing.syncMethod)
        assertEquals(10_100 * ms, r.timing.cameraTimestampNs); assertEquals(20 * ms, r.timing.exposureTimeNs)
        assertEquals("REALTIME", r.timing.cameraTimestampSource); assertTrue(r.timing.interpolated!!)
        assertEquals(10.0, r.orientation.timingUncertaintyMs!!, 1e-9)    // half of the 20 ms bracket
    }

    // ---------------- JSON ----------------
    @Test fun jsonRoundTripIsLossless() {
        val r = CaptureRecordFactory.assemble(input(calibration = CalibrationOffsets(1.5, 0.5, -0.5)))
        val text = CaptureJson.encode(r)
        val back = CaptureJson.decode(text)
        assertEquals(r, back)
        assertTrue(text.contains("\"schema_version\": 1"))
    }

    @Test fun jsonRoundTripWithNulls() {
        val r = CaptureRecordFactory.assemble(input(selection = null, location = LocationPolicy.assess(null, 1L), declination = null))
        assertEquals(r, CaptureJson.decode(CaptureJson.encode(r)))
    }

    @Test fun specialCharactersInTextSurvive() {
        val r = CaptureRecordFactory.assemble(input()).copy(user = UserSection("Tëst \"q\" <&>\n", "line1\nline2\t\\", "Ünï"))
        assertEquals(r, CaptureJson.decode(CaptureJson.encode(r)))
    }

    @Test fun unknownFieldsAreIgnoredButNewerSchemaRejected() {
        val r = CaptureRecordFactory.assemble(input())
        val obj = CaptureJson.toJson(r)
        val withExtra = JsonObject(obj + ("future_field" to JsonPrimitive("x")))
        assertEquals(r, CaptureJson.fromJson(withExtra))
        val newer = JsonObject(obj + ("schema_version" to JsonPrimitive(CaptureRecord.SCHEMA_VERSION + 1)))
        var threw = false
        try { CaptureJson.fromJson(newer) } catch (e: UnsupportedSchemaException) { threw = true }
        assertTrue(threw)
    }

    @Test fun malformedJsonGivesClearError() {
        var threw = false
        try { CaptureJson.decode("{ not json") } catch (e: InvalidRecordException) { threw = true }
        assertTrue(threw)
        threw = false
        try { CaptureJson.decode("{\"schema_version\":1}") } catch (e: InvalidRecordException) { threw = true }
        assertTrue("missing capture_id must be rejected", threw)
    }

    @Test fun nonFiniteNumbersNeverReachJson() {
        val r = CaptureRecordFactory.assemble(input()).let { it.copy(location = it.location.copy(altitudeM = Double.NaN)) }
        val text = CaptureJson.encode(r)
        assertFalse(text.contains("NaN")); Json.parseToJsonElement(text)
        assertNull(CaptureJson.decode(text).location.altitudeM)
    }

    // ---------------- recalibration ----------------
    @Test fun recalibrationRecomputesCorrectedKeepsRawAndFlagsModification() {
        val r = CaptureRecordFactory.assemble(input())
        val r2 = r.recalibrated(CalibrationOffsets(-4.0, 3.0, 2.0))
        assertEquals(r.orientation.magneticBearingRawDeg, r2.orientation.magneticBearingRawDeg)
        assertEquals(r.orientation.quaternionWxyz, r2.orientation.quaternionWxyz)
        assertEquals(86.0, r2.orientation.magneticBearingCorrectedDeg!!, 1e-6)
        assertEquals(99.0, r2.orientation.trueBearingCorrectedDeg!!, 1e-6)
        assertEquals(33.0, r2.orientation.elevationCorrectedDeg!!, 1e-6)
        assertTrue(r2.calibration.modifiedAfterCapture)
        // reverting gives the original corrected values back
        val r3 = r2.recalibrated(CalibrationOffsets.NONE)
        assertEquals(r.orientation.magneticBearingCorrectedDeg, r3.orientation.magneticBearingCorrectedDeg)
        assertFalse("offsets back to capture-time values means not modified", r3.calibration.modifiedAfterCapture)
        assertTrue(r2.calibration.modifiedAfterCapture)
    }

    @Test fun recalibrationOfUnavailableMeasurementsStaysNull() {
        val r = CaptureRecordFactory.assemble(input(selection = null)).recalibrated(CalibrationOffsets(5.0, 5.0, 5.0))
        assertNull(r.orientation.magneticBearingCorrectedDeg); assertNull(r.orientation.elevationCorrectedDeg)
    }

    @Test fun quaternionFromMatrixRoundTrips() {
        for ((h, e, ro) in listOf(Triple(0.0, 0.0, 0.0), Triple(200.0, 45.0, 10.0), Triple(10.0, -60.0, -30.0), Triple(300.0, 89.0, 0.0), Triple(90.0, 0.0, 180.0))) {
            val m = TestPoses.portraitMatrix(h, e, ro)
            val q = Quaternion.fromRotationMatrix(m)
            val m2 = q.toRotationMatrix()
            for (i in 0..8) assertEquals("h=$h e=$e r=$ro [$i]", m[i], m2[i], 1e-9)
        }
    }
}

package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class TestModeTest {
    private fun near(e: Double, a: Double?, tol: Double) { assertNotNull(a); assertTrue("expected $e got $a", abs(e - a!!) <= tol) }

    // ---- plan + session -----------------------------------------------------------------------------------------------
    @Test fun planIdsAreUniqueAndEveryStepIsComplete() {
        val ids = TestPlan.steps.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(TestPlan.steps.all { it.title.isNotBlank() && it.how.isNotBlank() && it.expected.isNotBlank() && it.group.isNotBlank() })
        assertTrue(TestPlan.groups().containsAll(listOf("Measurement", "Camera", "Field workflow", "Repeat Photo", "Export")))
        assertEquals(TestPlan.steps.size, TestPlan.groups().sumOf { TestPlan.stepsIn(it).size })
    }

    @Test fun sessionCountsAndOverwritesAStep() {
        var s = TestSession("2026-12-07T00:00:00Z")
        assertEquals(TestPlan.steps.size, s.count(TestVerdict.PENDING))
        s = s.with(StepOutcome("level", TestVerdict.FAIL, "0.8 off")).with(StepOutcome("horizon", TestVerdict.PASS))
        s = s.with(StepOutcome("level", TestVerdict.PASS, "after re-check"))
        assertEquals(TestVerdict.PASS, s.verdict("level")); assertEquals(2, s.count(TestVerdict.PASS)); assertEquals(0, s.count(TestVerdict.FAIL))
        assertEquals(2, s.done()); assertEquals(TestVerdict.PENDING, s.verdict("zip")); assertEquals(TestVerdict.PENDING, s.verdict("not-a-step"))
    }

    @Test fun sessionJsonRoundTripsAndRejectsGarbage() {
        val s = TestSession("2026-12-07T19:00:00Z").with(StepOutcome("bearing_portrait", TestVerdict.FAIL, "church, \"north\" side", 4.5, "2026-12-07T19:05:00Z"))
            .with(StepOutcome("zip", TestVerdict.SKIP))
        assertEquals(s, TestSessionJson.decode(TestSessionJson.encode(s)))
        assertNull(TestSessionJson.decode("not json")); assertNull(TestSessionJson.decode("[]")); assertNull(TestSessionJson.decode("{}"))
        val odd = """{"started_utc_iso":"x","outcomes":[{"id":"a","verdict":"maybe"},{"id":"b","verdict":"pass","number":"NaN"}]}"""
        val d = TestSessionJson.decode(odd)!!
        assertNull(d.outcomes["a"])                      // unknown verdict dropped, not guessed
        assertEquals(TestVerdict.PASS, d.verdict("b"))
    }

    // ---- report -------------------------------------------------------------------------------------------------------
    private val diag = """== App ==
FieldSurveyCamera 0.2.30
== Camera ==
Bound: true  id=0
Camera 2 (BACK) physical=[]
== Storage ==
Free: 1 MiB
== Recent events (newest first) ==
Saved a; timing: press->frame 120 ms, metadata wait 3 ms, save 80 ms, camera result matched
Capture timing: SENSOR (x)
Saved b; timing: press->frame 90 ms, metadata wait 2 ms, save 70 ms, camera result matched"""

    @Test fun reportExtractsTimingLinesAndSections() {
        assertEquals(3, TestReport.timingLines(diag).size)            // both 'Saved …; timing:' lines and the 'Capture timing:' line
        assertTrue(TestReport.timingLines(diag).all { it.contains("timing:") })
        assertEquals("Bound: true  id=0\nCamera 2 (BACK) physical=[]", TestReport.section(diag, "Camera"))
        assertEquals("", TestReport.section(diag, "Nope"))
        assertEquals("Free: 1 MiB", TestReport.section(diag, "Storage"))
    }

    @Test fun reportTextAndJsonSayWhatWasAndWasNotDone() {
        val s = TestSession("2026-12-07T19:00:00Z").with(StepOutcome("level", TestVerdict.PASS)).with(StepOutcome("altitude", TestVerdict.FAIL, "topo says lower", 12.0))
        val dev = mapOf("Device" to "Galaxy S22+", "Android" to "16")
        val t = TestReport.text(s, dev)
        assertTrue(t.contains("Device: Galaxy S22+")); assertTrue(t.contains("[PASS] Level elevation and roll"))
        assertTrue(t.contains("[FAIL] Sea-level altitude") && t.contains("error (m, app minus map): 12.0") && t.contains("topo says lower"))
        assertTrue(t.contains("[NOT DONE] ZIP bundle"))
        assertTrue(t.contains("PASS 1   FAIL 1   SKIP 0   NOT DONE ${TestPlan.steps.size - 2}"))
        val j = kotlinx.serialization.json.Json.parseToJsonElement(TestReport.json(s, dev)) as kotlinx.serialization.json.JsonObject
        assertEquals(TestPlan.steps.size, (j["steps"] as kotlinx.serialization.json.JsonArray).size)
        assertTrue(TestReport.json(s, dev).contains("\"pending\": ${TestPlan.steps.size - 2}"))
    }

    // ---- sensor log + replay ---------------------------------------------------------------------------------------------
    @Test fun sensorLogRoundTripsAndReplaysThroughThePoseCode() {
        val lines = ArrayList<String>(); lines += SensorLogFormat.HEADER
        val headings = listOf(10.0, 90.0, 200.0, 359.0)
        headings.forEachIndexed { i, h ->
            val q = TestPoses.quaternionOf(TestPoses.portraitMatrix(h, 12.0, 3.0))
            lines += SensorLogFormat.orientation(OrientationSample(1_000_000_000L + i * 10_000_000L, q, 3))
        }
        lines += SensorLogFormat.location(LocationFix(38.9, -120.8, 800.0, 6.0, 9.0, "gps", 1_000_000_000L, 1L, 830.5, 6.5))
        lines += SensorLogFormat.event(1_020_000_000L, "step bearing_portrait, church")
        val log = SensorLogParser.parse(lines.joinToString("\n"))
        assertEquals(4, log.orientation.size); assertEquals(1, log.fixes.size); assertEquals(1, log.events.size); assertEquals(0, log.skippedLines)
        assertEquals("step bearing_portrait; church", log.events[0].text)
        assertEquals(830.5, log.fixes[0].altMslM!!, 0.0); assertEquals(38.9, log.fixes[0].latitude, 0.0)
        // exact times replay to the exact poses that were recorded
        headings.forEachIndexed { i, h ->
            val pose = log.poseAt(1_000_000_000L + i * 10_000_000L, ScreenRotation.ROT_0)!!
            near(h, pose.bearingDeg, 1e-6); near(12.0, pose.elevationDeg, 1e-6); near(3.0, pose.rollDeg, 1e-6)
        }
        near(0.03, log.durationS, 1e-9)
    }

    @Test fun sensorLogSkipsMalformedLinesAndCountsThem() {
        val text = """# c
ori,1,1,0,0,0,3
ori,2,NaN,0,0,0,3
ori,abc,1,0,0,0,3
ori,3,1,0,0
loc,1,95.0,0,,,
loc,1,10.0,20.0,,,
junk,1
evt,5"""
        val log = SensorLogParser.parse(text)
        assertEquals(1, log.orientation.size); assertEquals(1, log.fixes.size); assertEquals(0, log.events.size)
        assertNull(log.fixes[0].altMslM); assertNull(log.fixes[0].accuracyM)
        assertEquals(6, log.skippedLines)
    }

    @Test fun sensorLogParserHonoursItsLineBound() {
        val text = (1..100).joinToString("\n") { "ori,$it,1,0,0,0,3" }
        assertEquals(10, SensorLogParser.parse(text, maxLines = 10).orientation.size)
        assertNull(SensorLogParser.parse("").durationS); assertNull(SensorLogParser.parse("").poseAt(0, ScreenRotation.ROT_0))
    }

    // ---- landmark calibration --------------------------------------------------------------------------------------------
    private fun ok(r: LandmarkResult) = (r as LandmarkResult.Ok).proposal

    @Test fun landmarkOffsetIsExpectedMinusMeasured() {
        val p = ok(LandmarkCalibration.propose(listOf(90.0, 90.2, 89.8, 90.1, 89.9, 90.0), 95.0, 2000.0, 5.0))
        near(5.0, p.headingOffsetDeg, 0.02); near(90.0, p.measuredTrueBearingDeg, 0.05); near(95.0, p.expectedBearingDeg, 1e-9)
        assertTrue(p.warnings.isEmpty()); near(Math.toDegrees(Math.atan2(5.0, 2000.0)), p.uncertaintyDeg, 1e-9)
        // applying it makes the corrected bearing equal the expected one
        near(95.0, CalibrationOffsets(headingDeg = p.headingOffsetDeg).correctHeading(90.0), 0.02)
    }

    @Test fun landmarkOffsetWrapsThroughNorth() {
        val p = ok(LandmarkCalibration.propose(listOf(359.0, 359.5, 0.5, 1.0, 0.0, 0.0), 3.0, 1000.0, 4.0))
        near(3.0, p.headingOffsetDeg, 0.05)
        near(-8.0, ok(LandmarkCalibration.propose(List(6) { 5.0 }, 357.0, 1000.0, 4.0)).headingOffsetDeg, 1e-9)
    }

    @Test fun landmarkWarnsWhenTheCompassReportsLowAccuracy() {
        assertTrue(ok(LandmarkCalibration.propose(List(6) { 10.0 }, 11.0, 1000.0, 4.0, lowSensorAccuracy = true)).warnings.any { it.contains("figure-8") })
        assertTrue(ok(LandmarkCalibration.propose(List(6) { 10.0 }, 11.0, 1000.0, 4.0)).warnings.none { it.contains("figure-8") })
    }

    @Test fun landmarkUncertaintyIncludesTheLandmarksOwnPositionErrorWhenGiven() {
        val p = ok(LandmarkCalibration.propose(List(6) { 10.0 }, 11.0, 1000.0, 3.0, landmarkAccuracyM = 4.0))
        near(Math.toDegrees(Math.atan2(5.0, 1000.0)), p.uncertaintyDeg, 1e-9)
    }

    @Test fun landmarkRejectsTooFewSamplesAndTooCloseLandmarks() {
        assertTrue(LandmarkCalibration.propose(listOf(10.0, 10.0), 10.0, 1000.0, 5.0) is LandmarkResult.Rejected)
        assertTrue(LandmarkCalibration.propose(List(8) { 10.0 }, 12.0, 30.0, 5.0) is LandmarkResult.Rejected)
        assertTrue(LandmarkCalibration.propose(List(8) { 10.0 }, 12.0, Double.NaN, 5.0) is LandmarkResult.Rejected)
    }

    @Test fun landmarkWarnsAboutNoiseLargeOffsetsAndPositionError() {
        val noisy = ok(LandmarkCalibration.propose(listOf(80.0, 90.0, 100.0, 85.0, 95.0, 90.0), 91.0, 2000.0, 5.0))
        assertTrue(noisy.warnings.any { it.contains("not steady") }); assertTrue(noisy.spreadDeg > LandmarkCalibration.MAX_SPREAD_DEG)
        assertTrue(ok(LandmarkCalibration.propose(List(6) { 10.0 }, 60.0, 2000.0, 5.0)).warnings.any { it.contains("large") })
        // 20 m GPS error at 100 m = 11.3 deg: a 3 deg offset is inside it
        assertTrue(ok(LandmarkCalibration.propose(List(6) { 10.0 }, 13.0, 100.0, 20.0)).warnings.any { it.contains("Position error") })
        val unknown = ok(LandmarkCalibration.propose(List(6) { 10.0 }, 11.0, 1000.0, null))
        assertNull(unknown.uncertaintyDeg); assertTrue(unknown.warnings.any { it.contains("accuracy unknown") })
    }
}

class PhotoPinTest {
    @Test fun pinsThePhotosOwnPositionWithTitleAndAccuracy() {
        val r = TestRecords.make(title = "Adit portal")
        val p = PhotoPin.from(r)!!
        assertEquals("Spot: Adit portal", p.name); assertEquals(38.9, p.latitude, 0.0); assertEquals(-120.8, p.longitude, 0.0)
        assertEquals(r.location.altitudeMslM, p.altitudeMslM); assertEquals("photo:" + r.captureId, p.source)
        assertTrue(p.note.contains(r.originalFilename)); assertTrue(p.note.contains("GPS ±6 m")); assertTrue(!p.note.contains("last-known"))
    }

    @Test fun fallsBackToFilenameWhenThereIsNoTitle() {
        val r = TestRecords.make(title = null)
        assertEquals("Spot: ${r.originalFilename}", PhotoPin.from(r)!!.name)
        assertEquals("Spot: ${r.originalFilename}", PhotoPin.from(TestRecords.make(title = "  "))!!.name)
    }

    @Test fun noPositionMeansNoPinAndStaleIsLabelled() {
        assertNull(PhotoPin.from(TestRecords.make(location = null)))
        val stale = TestRecords.make().let { it.copy(location = it.location.copy(isLastKnown = true, status = "last_known")) }
        assertTrue(PhotoPin.from(stale)!!.note.contains("last-known"))
        val bad = TestRecords.make().let { it.copy(location = it.location.copy(latitude = 123.0)) }
        assertNull(PhotoPin.from(bad))
    }

    @Test fun sourceIsStablePerCaptureAndDiffersBetweenCaptures() {
        val a = TestRecords.make(captureId = "a"); val b = TestRecords.make(captureId = "b")
        assertEquals(PhotoPin.sourceFor(a), PhotoPin.from(a)!!.source); assertTrue(PhotoPin.sourceFor(a) != PhotoPin.sourceFor(b))
    }
}

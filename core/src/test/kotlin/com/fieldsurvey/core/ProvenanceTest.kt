package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProvenanceTest {
    private val s22 = DeviceInfo("samsung", "SM-S906U", 36)

    @Test fun deviceKeyIgnoresCaseAndSpacesAndIsNullWhenNothingIsKnown() {
        assertEquals(DeviceInfo(" Samsung ", "sm-s906u").key, s22.key)
        assertNotEquals(DeviceInfo("samsung", "SM-G781U").key, s22.key)
        assertNull(DeviceInfo(null, null).key)
        assertNull(DeviceInfo(" ", "").key)
        assertEquals("unknown phone", DeviceInfo(null, null).label)
        assertEquals("samsung SM-S906U", s22.label)
    }

    @Test fun epochChangesOnlyWhenTheOffsetsChange() {
        val a = CalibrationOffsets(5.0, 0.0, 0.0)
        assertEquals("cal-1", CalibrationEpoch.next("cal-1", a, a) { "new" })
        assertEquals("new", CalibrationEpoch.next("cal-1", a, a.copy(headingDeg = 5.5)) { "new" })
        assertEquals("new", CalibrationEpoch.next("cal-1", a, a.copy(elevationDeg = 0.1)) { "new" })   // level offsets define the group too
        assertEquals("new", CalibrationEpoch.next(null, CalibrationOffsets.NONE, a) { "new" })
        assertNull(CalibrationEpoch.next(null, CalibrationOffsets.NONE, CalibrationOffsets.NONE) { "new" })
        assertNotEquals(CalibrationEpoch.newId(), CalibrationEpoch.newId())
    }

    @Test fun recordKeepsDeviceAndEpochThroughJson() {
        val r = TestRecords.make(device = s22, epochId = "cal-abc")
        val back = CaptureJson.decode(CaptureJson.encode(r))
        assertEquals(s22, back.device)
        assertEquals("cal-abc", back.calibration.epochIdAtCapture)
        assertEquals("cal-abc", back.calibration.epochId)
        assertEquals(r, back)
    }

    @Test fun recordsWithoutThemAreByteIdenticalToBeforeAndReadBackAsUnknown() {
        val r = TestRecords.make()
        val text = CaptureJson.encode(r)
        assertFalse(text.contains("\"device\"")); assertFalse(text.contains("epoch_id")); assertFalse(text.contains("height_estimates"))
        val back = CaptureJson.decode(text)
        assertNull(back.device); assertNull(back.calibration.epochId)
    }

    @Test fun epochIsOnlyKnownWhileTheOffsetsAreTheOnesUsedAtCapture() {
        val r = TestRecords.make(calibration = CalibrationOffsets(5.0, 0.0, 0.0), epochId = "cal-abc")
        assertEquals("cal-abc", r.calibration.epochId)
        val changed = r.recalibrated(CalibrationOffsets(7.0, 0.0, 0.0))
        assertNull("a manual per-photo change is not the capture epoch", changed.calibration.epochId)
        assertEquals("the capture epoch is still recorded", "cal-abc", changed.calibration.epochIdAtCapture)
        assertEquals("cal-abc", changed.recalibrated(CalibrationOffsets(5.0, 0.0, 0.0)).calibration.epochId)
    }

    @Test fun deviceWithNoNamesIsNotWrittenBack() {
        val text = CaptureJson.encode(TestRecords.make(device = DeviceInfo(null, null, 36)))
        assertNull(CaptureJson.decode(text).device)
    }

    @Test fun splitBearingSigmaKeepsTheSinglePhotoTotalUnchanged() {
        for (a in listOf(CompassAccuracy.HIGH, CompassAccuracy.MEDIUM, CompassAccuracy.LOW, CompassAccuracy.UNRELIABLE, CompassAccuracy.UNAVAILABLE, null)) {
            val total = TargetEstimator.bearingSigmaFor(a)
            val s = BearingSigma.defaultFor(a)
            assertEquals("$a total", total, s.totalDeg, 1e-12)
            assertTrue("$a random part is never larger than the total", s.randomDeg <= total + 1e-12)
            assertTrue(s.sharedDeg >= 0.0)
            assertFalse("defaults are not measured values", s.measured)
        }
        assertEquals(BearingSigma.DEFAULT_RANDOM_DEG, BearingSigma.defaultFor(CompassAccuracy.HIGH).randomDeg, 0.0)
    }

    @Test fun observationsForSinglePhotoEstimatesStillUseTheTotal() {
        val r = TestRecords.make(heading = 120.0, elev = -10.0)
        val o = TargetEstimator.observationOf(r)!!
        val acc = CompassAccuracy.values().first { it.label.equals(r.orientation.sensorAccuracyLabel, true) }
        assertEquals(TargetEstimator.bearingSigmaFor(acc), o.bearingSigmaDeg, 0.0)
    }
}

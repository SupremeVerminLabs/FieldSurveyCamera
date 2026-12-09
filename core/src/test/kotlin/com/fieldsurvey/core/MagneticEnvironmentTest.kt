package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MagneticEnvironmentTest {
    @Test fun bandsFollowTheDocumentedEarthRange() {
        assertEquals(MagneticBand.WITHIN_EARTH_RANGE, MagneticAssessment.bandOf(48.0))
        assertEquals(MagneticBand.WITHIN_EARTH_RANGE, MagneticAssessment.bandOf(25.0)); assertEquals(MagneticBand.WITHIN_EARTH_RANGE, MagneticAssessment.bandOf(65.0))
        assertEquals(MagneticBand.CHECK_NEARBY, MagneticAssessment.bandOf(22.0)); assertEquals(MagneticBand.CHECK_NEARBY, MagneticAssessment.bandOf(70.0))
        assertEquals(MagneticBand.ABNORMAL, MagneticAssessment.bandOf(12.0)); assertEquals(MagneticBand.ABNORMAL, MagneticAssessment.bandOf(120.0))
        assertEquals(MagneticBand.NOT_MEASURED, MagneticAssessment.bandOf(null)); assertEquals(MagneticBand.NOT_MEASURED, MagneticAssessment.bandOf(Double.NaN))
    }

    @Test fun deviationFromTheModelIsCalculatedNotJudged() {
        val e = MagneticAssessment.assess(fieldUt = 52.0, readingAgeMs = 40, expectedUt = 50.0, expectedSource = "WMM")
        assertEquals(52.0, e.fieldUt!!, 0.0); assertEquals(2.0, e.deviationUt!!, 1e-9); assertEquals(4.0, e.deviationPct!!, 1e-9)
        assertEquals(50.0, e.expectedUt!!, 0.0); assertEquals("WMM", e.expectedSource); assertEquals(40L, e.readingAgeMs)
        // a big deviation with a field still inside Earth's range stays WITHIN: the band is the absolute range only
        val big = MagneticAssessment.assess(60.0, 0, 30.0, "WMM")
        assertEquals(MagneticBand.WITHIN_EARTH_RANGE, big.band); assertEquals(100.0, big.deviationPct!!, 1e-9)
    }

    @Test fun missingPiecesStayNullNeverGuessed() {
        val noModel = MagneticAssessment.assess(48.0, 10, null, null)
        assertNull(noModel.expectedUt); assertNull(noModel.deviationUt); assertNull(noModel.deviationPct); assertNull(noModel.expectedSource)
        assertEquals(MagneticBand.WITHIN_EARTH_RANGE, noModel.band)
        val noReading = MagneticAssessment.assess(null, null, 50.0, "WMM")
        assertNull(noReading.fieldUt); assertNull(noReading.deviationUt); assertEquals(MagneticBand.NOT_MEASURED, noReading.band)
        assertEquals(50.0, noReading.expectedUt!!, 0.0)
        assertNull(MagneticAssessment.assess(Double.NaN, 5, Double.POSITIVE_INFINITY, "x").expectedUt)
        assertNull(MagneticAssessment.assess(48.0, 5, 0.0, "WMM").deviationPct)      // a zero model value cannot give a percentage
    }

    @Test fun aReadingOlderThanTheLimitIsNotUsed() {
        val old = MagneticAssessment.assess(48.0, MagneticAssessment.MAX_READING_AGE_MS + 1, 50.0, "WMM")
        assertNull(old.fieldUt); assertEquals(MagneticBand.NOT_MEASURED, old.band); assertNull(old.deviationUt)
        assertNotNull(MagneticAssessment.assess(48.0, MagneticAssessment.MAX_READING_AGE_MS, 50.0, "WMM").fieldUt)
    }

    @Test fun summaryNeverImpliesTheCompassIsGood() {
        for (f in listOf(48.0, 68.0, 120.0, null)) {
            val s = MagneticAssessment.summary(MagneticAssessment.assess(f, 5, 50.0, "WMM"))
            assertFalse(s, s.contains("accurate compass", ignoreCase = true) || s.contains("normal)", ignoreCase = true) || s.contains("good", ignoreCase = true))
        }
        val ok = MagneticAssessment.summary(MagneticAssessment.assess(48.0, 5, 50.0, "WMM"))
        assertTrue(ok, ok.contains("48") && ok.contains("does not show the compass is accurate", ignoreCase = true))
        assertTrue(MagneticAssessment.summary(MagneticAssessment.assess(null, null, null, null)).contains("not measured", ignoreCase = true))
        assertTrue(MagneticAssessment.summary(MagneticAssessment.assess(120.0, 5, 50.0, "WMM")).contains("may be wrong", ignoreCase = true))
    }

    @Test fun recordCarriesItAndItSurvivesJsonAndRecalibration() {
        val env = MagneticAssessment.assess(48.2, 35, 49.6, "android.hardware.GeomagneticField (device WMM model)")
        val r = TestRecords.make().let { it.copy(orientation = it.orientation.copy(magnetic = env)) }
        val back = CaptureJson.decode(CaptureJson.encode(r))
        assertEquals(env, back.orientation.magnetic)
        // the field is a measurement, not a correction: recalibration must keep it
        assertEquals(env, back.recalibrated(CalibrationOffsets(headingDeg = 3.0)).orientation.magnetic)
    }

    @Test fun olderRecordsWithoutTheBlockStillReadAndUnknownKeysAreIgnored() {
        val json = CaptureJson.encode(TestRecords.make())
        assertNull(CaptureJson.decode(json).orientation.magnetic)
        assertFalse(json.contains("magnetic_environment\": {"))                       // absent field is written as null, not a half-empty object
        assertTrue(json.contains("\"magnetic_environment\": null"))
        val withExtra = json.replace("\"magnetic_environment\": null", "\"magnetic_environment\": {\"field_ut\": 50.0, \"future_key\": 1, \"band\": \"WITHIN_EARTH_RANGE\"}")
        val m = CaptureJson.decode(withExtra).orientation.magnetic
        assertEquals(50.0, m!!.fieldUt!!, 0.0); assertEquals(MagneticBand.WITHIN_EARTH_RANGE, m.band)
    }

    @Test fun assemblerPutsTheEnvironmentOnTheRecordEvenWithoutAnOrientationSample() {
        val env = MagneticAssessment.assess(48.0, 5, 50.0, "WMM")
        assertEquals(env, TestRecords.make(magnetic = env).orientation.magnetic)
        assertEquals(env, TestRecords.make(heading = null, magnetic = env).orientation.magnetic)
    }
}

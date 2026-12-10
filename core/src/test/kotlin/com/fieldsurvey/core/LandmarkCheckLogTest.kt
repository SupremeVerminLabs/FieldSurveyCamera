package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LandmarkCheckLogTest {
    private val s22 = DeviceInfo("samsung", "SM-S906U")
    private val s20 = DeviceInfo("samsung", "SM-G781U")

    private fun check(id: String, offset: Double, lat: Double = 38.9, lon: Double = -120.8, device: DeviceInfo? = s22) =
        LandmarkCheck(id, "2026-12-09T10:00:00Z", lat, lon, "Tower", offset, 0.8, 0.4, 600.0, emptyList(), null, device)

    @Test fun noChecksSaysSoAndStaysAtDefaults() {
        val s = LandmarkChecks.summary(emptyList())
        assertEquals(0, s.checks); assertNull(s.meanOffsetDeg); assertNull(s.scatterDeg); assertFalse(s.enoughForMeasured)
        assertTrue(s.text.contains("default"))
    }

    @Test fun oneCheckGivesAMeanButNoScatterAndIsNotEnough() {
        val s = LandmarkChecks.summary(listOf(check("a", 4.0)))
        assertEquals(4.0, s.meanOffsetDeg!!, 1e-9); assertNull(s.scatterDeg); assertEquals(1, s.places); assertFalse(s.enoughForMeasured)
    }

    @Test fun repeatsAtOnePlaceAreOnePlaceAndNeverEnoughByThemselves() {
        val s = LandmarkChecks.summary(listOf(check("a", 4.0), check("b", 4.2, lat = 38.9005), check("c", 3.8, lon = -120.7995), check("d", 4.1)))
        assertEquals(4, s.checks); assertEquals(1, s.places); assertFalse(s.enoughForMeasured)
    }

    @Test fun threeSeparatePlacesAreEnoughAndScatterIsTheSampleStandardDeviation() {
        val s = LandmarkChecks.summary(listOf(check("a", 2.0), check("b", 4.0, lat = 38.95), check("c", 6.0, lon = -120.7)))
        assertEquals(3, s.places); assertTrue(s.enoughForMeasured)
        assertEquals(4.0, s.meanOffsetDeg!!, 1e-9)
        assertEquals(2.0, s.scatterDeg!!, 1e-9)      // sqrt(((-2)^2 + 0 + 2^2) / 2)
    }

    @Test fun offsetsAcrossNorthAreAveragedAsAngles() {
        val s = LandmarkChecks.summary(listOf(check("a", 179.0), check("b", -179.0, lat = 38.95)))
        assertEquals(180.0, Math.abs(s.meanOffsetDeg!!), 1e-6)
        assertEquals(1.414, s.scatterDeg!!, 0.01)
    }

    @Test fun checksAreKeptPerPhoneAndUnknownPhonesAreNotGuessedIntoOne() {
        val log = listOf(check("a", 1.0, device = s22), check("b", 9.0, device = s20), check("c", 2.0, device = null))
        assertEquals(listOf("a"), LandmarkChecks.forDevice(log, s22).map { it.id })
        assertEquals(listOf("b"), LandmarkChecks.forDevice(log, s20).map { it.id })
        assertTrue(LandmarkChecks.forDevice(log, null).isEmpty())
    }

    @Test fun aProposalIsLoggedExactlyAsProposedAndMarkedAppliedLater() {
        val p = (LandmarkCalibration.propose(List(8) { 100.0 }, 105.0, 800.0, 5.0) as LandmarkResult.Ok).proposal
        val c = LandmarkChecks.fromProposal(p, "lmk-1", "2026-12-09T10:00:00Z", 38.9, -120.8, "Tower", null, s22)
        assertEquals(p.headingOffsetDeg, c.offsetDeg, 0.0); assertEquals(p.uncertaintyDeg, c.uncertaintyDeg); assertEquals(p.spreadDeg, c.spreadDeg, 0.0)
        assertFalse(c.applied)
        val after = LandmarkChecks.markApplied(listOf(c, check("other", 1.0)), "lmk-1", "cal-9")
        assertTrue(after[0].applied); assertEquals("cal-9", after[0].appliedEpochId); assertFalse(after[1].applied)
        assertEquals("the offset itself is never edited", c.offsetDeg, after[0].offsetDeg, 0.0)
    }

    @Test fun jsonRoundTripsIncludingMagneticEnvironmentAndDevice() {
        val mag = MagneticAssessment.assess(48.0, 100L, 49.5, "WMM")
        val c = check("a", 4.0).copy(magnetic = mag, applied = true, appliedEpochId = "cal-1", warnings = listOf("w1"))
        val back = LandmarkCheckJson.decode(LandmarkCheckJson.encode(listOf(c))).single()
        assertEquals(c.copy(magnetic = null), back.copy(magnetic = null))
        assertEquals(mag.band, back.magnetic!!.band); assertEquals(48.0, back.magnetic!!.fieldUt!!, 1e-9)
    }

    @Test fun decodeIsTolerantOfDamageUnknownKeysAndDuplicates() {
        assertTrue(LandmarkCheckJson.decode("not json").isEmpty())
        assertTrue(LandmarkCheckJson.decode("{}").isEmpty())
        val text = """[ {"id":"a","utc_iso":"t","latitude":1,"longitude":2,"offset_deg":3,"future_key":[1,2]},
            {"id":"a","utc_iso":"t","latitude":1,"longitude":2,"offset_deg":9},
            {"id":"b","utc_iso":"t","latitude":1,"longitude":2},
            {"utc_iso":"t","latitude":1,"longitude":2,"offset_deg":3}, 5 ]"""
        val out = LandmarkCheckJson.decode(text)
        assertEquals(1, out.size); assertEquals(3.0, out[0].offsetDeg, 0.0)
        assertNotNull(out[0].warnings)
    }
}

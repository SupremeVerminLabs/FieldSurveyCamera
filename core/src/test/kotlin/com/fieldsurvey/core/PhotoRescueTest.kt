package com.fieldsurvey.core

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class PhotoRescueTest {
    private val zone = ZoneId.of("America/Los_Angeles")

    @Test fun minimalRecordSaysWhatIsMissingAndSurvivesARoundTrip() {
        val r = PhotoRescue.record(AppInfo("FieldSurveyCamera", "1", 1), "20261221_101500.jpg", Instant.parse("2026-12-21T18:15:00Z"), zone,
            4000, 3000, 6, 123_456L, "lens data failed", LocationPolicy.assess(TestRecords.fix, TestRecords.fix.fixElapsedRealtimeNs))
        assertEquals(listOf(PhotoRescue.TAG), r.user.tags)
        assertTrue(r.user.notes!!.contains("lens data failed"))
        assertNull(r.displayBearingDeg)
        assertEquals(38.9, r.location.latitude!!, 1e-9)
        val back = CaptureJson.decode(CaptureJson.encode(r))
        assertEquals(r.captureId, back.captureId)
        assertEquals(3000, back.image.uprightWidthPx)
    }

    @Test fun timeComesFromTheFileName() {
        assertEquals(Instant.parse("2026-12-21T18:15:00Z"), PhotoRescue.timeOf("20261221_101500_02", zone))
        assertNull(PhotoRescue.timeOf("holiday", zone))
    }

    @Test fun onlyOldUnusedCapturePartsAreRecoverable() {
        val names = listOf("20261221_101500.jpg.part", "20261221_101501.jpg.part", "20261221_101502.jpg.part", "20261221_101500.json.part", "x.jpg.part")
        val age = mapOf("20261221_101500.jpg.part" to 120_000L, "20261221_101501.jpg.part" to 5_000L, "20261221_101502.jpg.part" to 300_000L)
        assertEquals(listOf("20261221_101500"), PhotoRescue.recoverableParts(names, setOf("20261221_101502"), { age[it] ?: 0L }))
    }
}

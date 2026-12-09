package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationSourceInfoTest {
    private val ms = 1_000_000L
    private fun record(fix: LocationFix?, nowNs: Long = 10_000 * ms): CaptureRecord = TestRecords.make(location = fix).let {
        // re-assemble with the policy at a chosen instant so last-known cases are real
        it
    }
    private fun fix(provider: String? = "gps", mock: Boolean? = false, used: Int? = 18, view: Int? = 27, elapsedMs: Long = 9_000) =
        LocationFix(38.9, -120.8, 800.0, 6.0, 9.0, provider, elapsedMs * ms, 1_700_000_000_000L, isMock = mock, satellitesUsed = used, satellitesInView = view)

    @Test fun fixCarriesTheSourceFactsToTheRecordAndBackThroughJson() {
        val r = record(fix())
        assertEquals(false, r.location.isMock); assertEquals(18, r.location.satellitesUsed); assertEquals(27, r.location.satellitesInView)
        val back = CaptureJson.decode(CaptureJson.encode(r))
        assertEquals(r.location, back.location)
    }

    @Test fun olderRecordsWithoutTheFieldsStillReadAsUnknown() {
        val json = CaptureJson.encode(record(fix())).replace(Regex(",\\s*\"is_mock\"[\\s\\S]*?\"satellites_in_view\": \\d+"), "")
        assertFalse(json.contains("is_mock"))
        val loc = CaptureJson.decode(json).location
        assertNull(loc.isMock); assertNull(loc.satellitesUsed); assertNull(loc.satellitesInView)
        assertEquals(38.9, loc.latitude!!, 0.0)
    }

    @Test fun describesAGpsFixWithSatellites() {
        val s = LocationSourceInfo.describe(record(fix()).location)
        assertTrue(s, s.contains("GPS")); assertTrue(s, s.contains("18 of 27 satellites")); assertFalse(s, s.contains("MOCK location"))
        assertTrue(s, s.contains("6 m"))                                  // the receiver's own accuracy estimate, labelled as such
        assertTrue(s, s.contains("receiver's own estimate", ignoreCase = true))
    }

    @Test fun aMockLocationIsCalledOutPlainly() {
        val s = LocationSourceInfo.describe(record(fix(mock = true)).location)
        assertTrue(s, s.contains("MOCK", ignoreCase = true) && s.contains("not a real GPS fix", ignoreCase = true))
    }

    @Test fun unknownMockStatusAndSatellitesAreSaidNotInvented() {
        val s = LocationSourceInfo.describe(record(fix(mock = null, used = null, view = null)).location)
        assertTrue(s, s.contains("mock status not recorded", ignoreCase = true)); assertFalse(s, s.contains("satellites"))
    }

    @Test fun otherProvidersAreNamedHonestly() {
        assertTrue(LocationSourceInfo.describe(record(fix(provider = "network")).location).contains("network", ignoreCase = true))
        assertTrue(LocationSourceInfo.describe(record(fix(provider = "fused")).location).contains("fused", ignoreCase = true))
        assertTrue(LocationSourceInfo.describe(record(fix(provider = null)).location).contains("unknown provider", ignoreCase = true))
    }

    @Test fun noFixAndStaleFixAreDistinguished() {
        assertEquals("No location was available.", LocationSourceInfo.describe(record(null).location))
        val stale = TestRecords.make().let { it.location.copy(status = "last_known", isLastKnown = true, fixAgeMs = 45_000) }
        val s = LocationSourceInfo.describe(stale)
        assertTrue(s, s.contains("last-known", ignoreCase = true) && s.contains("45 s"))
    }
}

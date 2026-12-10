package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class FeatureTest {
    private fun photo(id: String, utc: String, feature: Feature? = null, lat: Double = 38.9, lon: Double = -120.8, project: String? = "Bottle Hill"): CaptureRecord {
        val base = TestRecords.make(base = id, captureId = id, instant = Instant.parse(utc), location = TestRecords.fix.copy(latitude = lat, longitude = lon), project = project)
        return if (feature == null) base else Features.assign(base, feature)
    }
    private val adit = Features.create("  Adit portal ", "2026-12-09T00:00:00Z", description = "Lower adit", project = "Bottle Hill")!!

    @Test fun createTrimsAndRejectsBlankNames() {
        assertEquals("Adit portal", adit.name); assertTrue(adit.id.startsWith("feat-"))
        assertNull(Features.create("   ", "2026-12-09T00:00:00Z")); assertNotEquals(Features.newId(), Features.newId())
    }

    @Test fun assignChangesOnlyTheUserSectionAndSurvivesJson() {
        val before = TestRecords.make(); val after = Features.assign(before, adit)
        assertEquals(before.orientation, after.orientation); assertEquals(before.location, after.location); assertEquals(before.target, after.target)
        val back = CaptureJson.decode(CaptureJson.encode(after))
        assertEquals(adit.id, back.user.featureId); assertEquals("Adit portal", back.user.featureName)
        assertNull(Features.unassign(after).user.featureId)
    }

    @Test fun photosWithoutAFeatureWriteNothingNewAndOldRecordsStillRead() {
        val json = CaptureJson.encode(TestRecords.make())
        assertFalse(json.contains("feature_id")); assertNull(CaptureJson.decode(json).user.featureId)
    }

    @Test fun photosAreOrderedByTimeAndGroupedIntoVisitsByLocalDay() {
        val a = photo("a", "2026-05-02T20:00:00Z", adit); val b = photo("b", "2026-05-02T21:30:00Z", adit); val c = photo("c", "2025-09-10T18:00:00Z", adit)
        val other = photo("z", "2026-05-02T20:00:00Z", null)
        val mine = Features.photosOf(adit.id, listOf(a, other, b, c))
        assertEquals(listOf("c", "a", "b"), mine.map { it.captureId })
        val v = Features.visits(mine)
        assertEquals(listOf("2025-09-10", "2026-05-02"), v.map { it.date }); assertEquals(2, v[1].photos.size)
        val s = Features.summary(mine)
        assertEquals(3, s.photoCount); assertEquals(2, s.visitCount); assertEquals("2025-09-10", s.firstDate); assertEquals("2026-05-02", s.lastDate)
    }

    @Test fun emptyFeatureHasAnEmptySummary() {
        val s = Features.summary(emptyList()); assertEquals(0, s.photoCount); assertNull(s.firstDate); assertNull(Features.photoCentroid(emptyList()))
    }

    @Test fun centroidIsTheMeanOfPhotosThatHaveAPosition() {
        val c = Features.photoCentroid(listOf(photo("a", "2026-05-02T20:00:00Z", adit, lat = 38.0, lon = -120.0), photo("b", "2026-05-02T20:01:00Z", adit, lat = 40.0, lon = -122.0)))!!
        assertEquals(39.0, c.first, 1e-9); assertEquals(-121.0, c.second, 1e-9)
    }

    @Test fun deletingAFeatureDoesNotTouchPhotosAndRenameKeepsTheAssignmentSnapshot() {
        val p = photo("a", "2026-05-02T20:00:00Z", adit)
        assertTrue(Features.withoutFeature(listOf(adit), adit.id).isEmpty()); assertEquals(adit.id, p.user.featureId)
        val renamed = Features.renamed(listOf(adit), adit.id, "Lower adit portal")
        assertEquals("Lower adit portal", renamed[0].name); assertEquals("Adit portal", p.user.featureName)   // history kept on the photo
        assertEquals(listOf(adit), Features.renamed(listOf(adit), adit.id, "  "))
    }

    @Test fun aLostFeaturesFileIsRecoveredFromThePhotoSnapshots() {
        val rec = Features.recoverMissing(listOf(photo("a", "2026-05-02T20:00:00Z", adit), photo("b", "2026-05-03T20:00:00Z", adit), photo("c", "2026-05-03T20:00:00Z")), emptyList())
        assertEquals(1, rec.size); assertEquals(adit.id, rec[0].id); assertEquals("Adit portal", rec[0].name); assertEquals("Bottle Hill", rec[0].project)
        assertTrue(Features.recoverMissing(listOf(photo("a", "2026-05-02T20:00:00Z", adit)), listOf(adit)).isEmpty())
    }

    @Test fun featureFileRoundTripsAndReadsTolerantly() {
        val f = adit.copy(latitude = 38.9, longitude = -120.8, altitudeMslM = 812.0, notes = "n", references = listOf(FeatureRef("Sheet 3, 1898 plat", "https://example.org/x"), FeatureRef("Mine report")))
        assertEquals(listOf(f), FeatureJson.decode(FeatureJson.encode(listOf(f))))
        assertTrue(FeatureJson.decode("not json").isEmpty()); assertTrue(FeatureJson.decode("{}").isEmpty())
        val odd = """[{"id":"a","name":"A","future":1,"references":[{"text":""},{"text":"ok"},5]},{"id":"a","name":"dup"},{"name":"noid"},{"id":"b","name":" "},7]"""
        val d = FeatureJson.decode(odd)
        assertEquals(1, d.size); assertEquals(listOf(FeatureRef("ok")), d[0].references); assertNotNull(d[0].id)
    }

    @Test fun repeatPhotosAreCounted() {
        val rep = TestRecords.make(base = "r", captureId = "r").let { it.copy(repeat = RepeatSection("ref", "ref.jpg", null, "visual", null, null, null, null, null, null, null, null)) }
        assertEquals(0, Features.summary(listOf(photo("a", "2026-05-02T20:00:00Z", adit))).repeatPhotoCount)
        assertEquals(1, Features.summary(listOf(Features.assign(rep, adit))).repeatPhotoCount)
    }
}

package com.fieldsurvey.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class ReconcileStoreTest {
    private val dev = DeviceInfo("samsung", "SM-S906U", 34)

    /** Two photos 170 m apart (east-west) both aimed at a point to the north: a fix exists. */
    private fun photoA(heading: Double = 7.0) = TestRecords.make(base = "a", captureId = "a", heading = heading, elev = 5.0, device = dev, epochId = "cal-1",
        location = TestRecords.fix.copy(longitude = -120.801))
    private fun photoB(heading: Double = 327.0) = TestRecords.make(base = "b", captureId = "b", heading = heading, elev = 5.0, device = dev, epochId = "cal-1",
        location = TestRecords.fix.copy(longitude = -120.799))

    private fun saved(records: List<CaptureRecord> = listOf(photoA(), photoB()), overrides: ReconcileOverrides = ReconcileOverrides()): StoredReconcile {
        val r = Reconcile.reconcile(records, FeatureSize.SMALL_STRUCTURE, overrides, computedUtcIso = "2026-12-10T16:00:00Z")
        assertTrue("expected a fix, got $r", r is ReconcileResult.Ok)
        return StoredReconcile("est-1", "2026-12-10T16:00:05Z", (r as ReconcileResult.Ok).estimate, overrides, "0.1.0")
    }

    @Test fun savedResultSurvivesTheRoundTripExactly() {
        val s = saved(overrides = ReconcileOverrides(excluded = mapOf("zz" to "wrong target"), includeLastKnown = setOf("q")))
        val back = ReconcileJson.decode(Json.parseToJsonElement(ReconcileJson.encode(s).toString()) as JsonObject)
        assertNotNull(back)
        assertEquals(s, back)
    }

    @Test fun featureWithEstimatesRoundTripsAndOldFilesAreUnchanged() {
        val plain = Feature("f1", "Portal")
        assertFalse("no estimates key when there are none", FeatureJson.encode(listOf(plain)).contains("estimates"))
        assertEquals(listOf(plain), FeatureJson.decode(FeatureJson.encode(listOf(plain))))
        val withEst = plain.copy(estimates = listOf(saved()))
        assertEquals(listOf(withEst), FeatureJson.decode(FeatureJson.encode(listOf(withEst))))
    }

    @Test fun damagedEstimateEntriesAreSkippedNotFatal() {
        val good = FeatureJson.encode(listOf(Feature("f1", "Portal", estimates = listOf(saved()))))
        val arr = Json.parseToJsonElement(good) as JsonArray
        val f = arr[0] as JsonObject
        val est = (f["estimates"] as JsonArray).toList()
        val mangled = JsonObject(f + ("estimates" to JsonArray(listOf(JsonPrimitive("junk"), JsonObject(mapOf("kind" to JsonPrimitive("reconcile"))), JsonObject(mapOf("kind" to JsonPrimitive("future-thing")))) + est)))
        val decoded = FeatureJson.decode(JsonArray(listOf(mangled)).toString())
        assertEquals(1, decoded.single().estimates.size)
    }

    // ---- staleness (8.1) -------------------------------------------------------------------------------------------------
    @Test fun unchangedPhotosAreNotStale() {
        val s = saved()
        val st = ReconcileStale.check(s, listOf(photoA(), photoB()))
        assertFalse(st.isStale); assertEquals(0, st.newPhotoCount)
    }

    @Test fun changedBearingPositionOrCalibrationMakesItStale() {
        val s = saved()
        assertTrue("bearing", ReconcileStale.check(s, listOf(photoA(heading = 9.0), photoB())).isStale)
        val moved = photoA().let { it.copy(location = it.location.copy(latitude = (it.location.latitude ?: 0.0) + 0.0001)) }
        assertTrue("position", ReconcileStale.check(s, listOf(moved, photoB())).isStale)
        val newEpoch = TestRecords.make(base = "a", captureId = "a", heading = 7.0, elev = 5.0, device = dev, epochId = "cal-2", location = TestRecords.fix.copy(longitude = -120.801))
        assertTrue("calibration epoch", ReconcileStale.check(s, listOf(newEpoch, photoB())).isStale)
        val reasons = ReconcileStale.check(s, listOf(photoA(heading = 9.0), photoB())).reasons
        assertTrue(reasons.single().contains("a.jpg"))
    }

    @Test fun aPhotoThatIsGoneMakesItStaleButNewPhotosOnlyCount() {
        val s = saved()
        assertTrue(ReconcileStale.check(s, listOf(photoA())).isStale)
        val extra = TestRecords.make(base = "c", captureId = "c")
        val st = ReconcileStale.check(s, listOf(photoA(), photoB(), extra))
        assertFalse(st.isStale); assertEquals(1, st.newPhotoCount)
    }

    @Test fun aPhotoLeftOutForTheSameReasonStaysNotStale() {
        val noPos = TestRecords.make(base = "n", captureId = "n", location = null)
        val s = saved(listOf(photoA(), photoB(), noPos))
        assertTrue(s.estimate.inputs.any { it.observation.id == "n" && it.exclusion != null })
        assertFalse(ReconcileStale.check(s, listOf(photoA(), photoB(), noPos)).isStale)
        // it gains a position later: now usable, so the saved result no longer describes it
        assertTrue(ReconcileStale.check(s, listOf(photoA(), photoB(), TestRecords.make(base = "n", captureId = "n"))).isStale)
    }

    // ---- map drawing -----------------------------------------------------------------------------------------------------
    @Test fun ellipseRingFollowsSizeAndOrientation() {
        val e = Ellipse(100.0, 20.0, 40.0)
        val ring = MapFeatures.ellipseRing(38.9, -120.8, e)
        assertEquals(ring.first(), ring.last())
        val d = ring.map { Geo.distanceBearing(38.9, -120.8, it.first, it.second) }
        assertEquals(100.0, d.maxOf { it.first }, 0.5); assertEquals(20.0, d.minOf { it.first }, 0.5)
        val far = d.maxByOrNull { it.first }!!.second
        val diff = Math.abs(((far - 40.0 + 540) % 360) - 180).let { minOf(it, 180 - it) }
        assertTrue("major axis near bearing 40 (or 220), was $far", diff < 4.0)
    }

    @Test fun mapGeoJsonHasEllipseFixLinesAndWedgesAndMarksStale() {
        val s = saved(listOf(photoA(), photoB(), TestRecords.make(base = "n", captureId = "n", location = null)))
        val json = MapFeatures.reconciled(listOf(MapRecon("est-1", "Portal", s.estimate, stale = true)))
        val root = Json.parseToJsonElement(json) as JsonObject
        val feats = (root["features"] as JsonArray).map { it as JsonObject }
        fun kinds() = feats.map { ((it["properties"] as JsonObject)["kind"] as JsonPrimitive).content }
        assertEquals(1, kinds().count { it == "recon-ellipse" }); assertEquals(1, kinds().count { it == "recon-fix" })
        assertEquals(2, kinds().count { it == "recon-line" }); assertEquals(2, kinds().count { it == "recon-wedge" })
        assertEquals("a photo with no position is never drawn", 0, kinds().count { it == "recon-excluded" })
        assertTrue(feats.all { ((it["properties"] as JsonObject)["stale"] as JsonPrimitive).content == "true" })
    }

    @Test fun excludedPhotosWithABearingAreDrawnGrey() {
        val extra = TestRecords.make(base = "c", captureId = "c", heading = 100.0, elev = 5.0, device = dev, epochId = "cal-1", location = TestRecords.fix.copy(latitude = 38.901))
        val s3 = saved(listOf(photoA(), photoB(), extra), ReconcileOverrides(excluded = mapOf("c" to "other thing")))
        val json = MapFeatures.reconciled(listOf(MapRecon("e", "x", s3.estimate, false)))
        assertTrue(json.contains("recon-excluded")); assertFalse(json.contains("\"stale\":true"))
    }

    @Test fun wedgeOpensByTwiceTheOneSigmaBearingError() {
        val s = saved()
        val i = s.estimate.inputs.first { it.included }
        val half = hypot(i.randomSigmaDeg, i.sharedSigmaDeg)
        val range = Geo.distanceBearing(i.observation.latitude, i.observation.longitude, s.estimate.latitude, s.estimate.longitude).first
        val ring = MapFeatures.wedge(i.observation.latitude, i.observation.longitude, i.observation.bearingTrueDeg, 2 * half, range)
        val edge = Geo.distanceBearing(ring[0].first, ring[0].second, ring[1].first, ring[1].second)
        assertEquals(Angles.normalize360(i.observation.bearingTrueDeg - half), edge.second, 0.2) // wedge points are spherical, distanceBearing is ellipsoidal
    }
}

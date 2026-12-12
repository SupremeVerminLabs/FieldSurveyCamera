package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.atan

class FindItAgainTest {
    private val lat0 = 38.9; private val lon0 = -120.8
    private fun north(m: Double) = Geo.offset(lat0, lon0, 0.0, m)
    private fun east(m: Double) = Geo.offset(lat0, lon0, 90.0, m)
    private fun find(at: Pair<Double, Double>, sigma: Double? = 10.0, alt: Double? = null) =
        Marker("f1", "odd rock", at.first, at.second, alt, null, "find", uncertaintyM = sigma, photoId = "cap-1", pixelU = 0.2, pixelV = -0.1)
    private val m = { d: Double -> "${Math.round(d)} m" }

    @Test fun searchCircleIsThe95PercentRadius() {
        assertEquals(24.48, FindItAgain.searchRadius95M(10.0)!!, 0.01)
        assertNull(FindItAgain.searchRadius95M(null)); assertNull(FindItAgain.searchRadius95M(0.0)); assertNull(FindItAgain.searchRadius95M(Double.NaN))
    }

    @Test fun gpsLimitIsTwiceTheAccuracyWithAFloor() {
        assertEquals(FindItAgain.GPS_FLOOR_M, FindItAgain.gpsLimitM(3.0), 1e-9)
        assertEquals(24.0, FindItAgain.gpsLimitM(12.0), 1e-9)
        assertEquals(2 * FindItAgain.DEFAULT_GPS_SIGMA_M, FindItAgain.gpsLimitM(null), 1e-9)
    }

    @Test fun phasesFollowDistance() {
        val t = find(north(200.0))
        val far = FindItAgain.guidance(lat0, lon0, null, 5.0, 350.0, t)
        assertEquals(10.0, far.turnDeg!!, 0.1)
        assertEquals(FindPhase.FOLLOW, far.phase); assertEquals(200.0, far.distanceM, 0.5)
        val p20 = north(180.0)   // 20 m away: inside the 24.5 m circle, outside the 10 m GPS limit
        assertEquals(FindPhase.IN_CIRCLE, FindItAgain.guidance(p20.first, p20.second, null, 4.0, null, t).phase)
        val p8 = north(192.0)
        assertEquals(FindPhase.GPS_LIMIT, FindItAgain.guidance(p8.first, p8.second, null, 4.0, null, t).phase)
        // a poor fix widens the GPS limit: 20 m away with ±15 m accuracy is past what GPS can resolve
        assertEquals(FindPhase.GPS_LIMIT, FindItAgain.guidance(p20.first, p20.second, null, 15.0, null, t).phase)
        // an ordinary marker (no uncertainty) has no circle phase
        assertEquals(FindPhase.FOLLOW, FindItAgain.guidance(p20.first, p20.second, null, 4.0, null, find(north(200.0), sigma = null)).phase)
    }

    @Test fun guideLineSaysWhatToDo() {
        val t = find(east(200.0), alt = 830.0)
        val g = FindItAgain.guidance(lat0, lon0, 800.0, 5.0, 110.0, t)
        val line = FindItAgain.guideLine("odd rock", g, m)
        assertTrue(line, line.startsWith("→ odd rock 200 m 90°")); assertTrue(line, line.contains("turn 20° L"))
        assertTrue(line, line.contains("30 m up")); assertTrue(line, line.contains("search ±24 m"))
        val p8 = east(195.0)
        assertTrue(FindItAgain.guideLine("odd rock", FindItAgain.guidance(p8.first, p8.second, null, 4.0, null, t), m).contains("search by the photo"))
    }

    @Test fun ringOnFlatGroundLiesBelowTheEyeAroundTheTarget() {
        val c = north(100.0)
        val ring = FindItAgain.ring(lat0, lon0, null, c.first, c.second, 10.0, null, null, 1.6, points = 36)
        assertEquals(37, ring.size)
        assertEquals(ring.first()!!.first, ring.last()!!.first, 1e-9)   // closes on itself
        val near = ring[18]!!; val far = ring[0]!!   // bearing 180° from the centre is nearest the camera
        assertEquals(0.0, FindItAgain.wrap180(near.first), 0.01); assertEquals(Math.toDegrees(atan(-1.6 / 90.0)), near.second, 0.02)
        assertTrue(far.second > near.second)   // the far side is nearer the horizon
        assertTrue(ring.filterNotNull().all { abs(FindItAgain.wrap180(it.first)) < 7.0 && it.second < 0 })
    }

    @Test fun ringUsesTerrainThenTheFallbackHeight() {
        val c = north(100.0)
        val onHill = FindItAgain.ring(lat0, lon0, 801.6, c.first, c.second, 10.0, { _, _ -> 820.0 }, null, 1.6)
        assertTrue(onHill.filterNotNull().all { it.second > 0 })   // ground 18 m above the eye: above the horizon
        val fallback = FindItAgain.ring(lat0, lon0, 801.6, c.first, c.second, 10.0, { _, _ -> null }, 820.0, 1.6)
        assertEquals(onHill[5]!!.second, fallback[5]!!.second, 1e-9)
    }

    @Test fun ringPointAtTheCameraHasNoDirection() {
        val ring = FindItAgain.ring(lat0, lon0, null, lat0, lon0, 0.5, null, null, 1.6, points = 8)
        assertTrue(ring.all { it == null })
    }

    @Test fun findMarkerRoundTripsAndOrdinaryMarkersAreWrittenAsBefore() {
        val f = find(north(50.0), alt = 812.5)
        val back = MarkerJson.decode(MarkerJson.encode(listOf(f))).single()
        assertEquals(f, back); assertTrue(back.isFind)
        val plain = Marker("p", "gate", 38.9, -120.8, null, null, "manual")
        val json = MarkerJson.encode(listOf(plain))
        assertFalse(json.contains("uncertainty_m")); assertFalse(json.contains("photo_id"))
        assertEquals(plain, MarkerJson.decode(json).single()); assertFalse(plain.isFind)
        // older files without the fields still read
        assertNotNull(MarkerJson.decode("""[{"id":"x","name":"n","latitude":1,"longitude":2,"source":"manual"}]""").single())
    }

    @Test fun noteNamesTheCircle() {
        val n = FindItAgain.note("IMG_1.jpg", 10.0, "terrain")
        assertTrue(n, n.contains("ESTIMATED") && n.contains("±10 m 1-sigma") && n.contains("±24 m (95%)"))
    }
}

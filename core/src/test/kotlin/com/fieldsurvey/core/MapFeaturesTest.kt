package com.fieldsurvey.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class MapFeaturesTest {
    private fun count(json: String) = ((Json.parseToJsonElement(json) as JsonObject)["features"] as JsonArray).size

    /** Quaternion for a rotation of [deg] about the world Up axis (counter-clockwise seen from above). */
    private fun yaw(deg: Double) = Math.toRadians(deg).let { Quaternion(cos(it / 2), 0.0, 0.0, sin(it / 2)) }

    @Test fun flatPhoneHeadingFollowsTheTopEdge() {
        // identity: device Y (top) points magnetic north
        assertEquals(0.0, MapHeading.magneticDeg(Quaternion(1.0, 0.0, 0.0, 0.0), 0)!!, 1e-9)
        // rotate the phone 90 degrees counter-clockwise (seen from above): the top now points west
        assertEquals(270.0, MapHeading.magneticDeg(yaw(90.0), 0)!!, 1e-9)
        // same pose, display rotated 90: screen-up is the device's +X edge, which now points north
        assertEquals(0.0, MapHeading.magneticDeg(yaw(90.0), 90)!!, 1e-9)
    }

    @Test fun uprightPhoneUsesTheCameraAxis() {
        // tilt the identity pose up 90 degrees about X: top points up, the rear camera (-Z) looks north
        val a = Math.toRadians(90.0); val q = Quaternion(cos(a / 2), sin(a / 2), 0.0, 0.0)
        assertEquals(0.0, MapHeading.magneticDeg(q, 0)!!, 1e-6)
    }

    @Test fun conesOnlyForPhotosWithTrueBearingAndFov() {
        val ps = listOf(MapPhoto("a", "A", 38.7, -120.8, 90.0, 60.0, 5.0, null), MapPhoto("b", "B", 38.7, -120.8, null, 60.0, 5.0, null), MapPhoto("c", "C", 38.7, -120.8, 90.0, null, 5.0, null))
        assertEquals(1, count(MapFeatures.cones(ps, 50.0)))
        assertEquals(3, count(MapFeatures.photos(ps)))
        val w = MapFeatures.wedge(38.7, -120.8, 90.0, 60.0, 50.0)
        val (d, b) = Geo.distanceBearing(38.7, -120.8, w[5].first, w[5].second)     // middle of the arc
        assertEquals(50.0, d, 0.2); assertEquals(90.0, b, 0.5)
    }

    @Test fun positionMeasureAndJsonEscaping() {
        assertEquals(3, count(MapFeatures.position(38.7, -120.8, 5.0, 45.0, false)))
        assertEquals(1, count(MapFeatures.position(38.7, -120.8, null, null, true)))
        assertEquals(3, count(MapFeatures.measure(listOf(38.7 to -120.8, 38.701 to -120.8))))
        assertEquals(111.0, MapFeatures.lengthM(listOf(38.7 to -120.8, 38.701 to -120.8)), 1.0)
        assertEquals(1, count(MapFeatures.points(listOf(MapPoint("x", "Shaft \"A\"\n", 38.7, -120.8, "marker")))))
        assertEquals(1, count(MapFeatures.uncertainty(listOf(MapPoint("x", "t", 38.7, -120.8, "target", 12.0)))))
    }
}

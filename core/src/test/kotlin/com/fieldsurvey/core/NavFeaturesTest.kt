package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NavFeaturesTest {
    // ---- coordinate formats --------------------------------------------------------------------------------------
    @Test fun degreesDecimalMinutes() {
        assertEquals("38°53.700'N 77°01.800'W", CoordFormat.ddmPair(38.895, -77.03))
        assertEquals("0°00.000'N 0°00.000'E", CoordFormat.ddmPair(0.0, 0.0))
    }

    @Test fun mgrsAtTheOriginIsTheTextbookValue() {
        assertEquals("31N AA 66021 00000", Mgrs.format(0.0, 0.0))
    }

    @Test fun mgrsLettersFollowTheUtmGrid() {
        val utm = Utm.fromLatLon(38.8895, -77.0352)!!
        val m = Mgrs.format(38.8895, -77.0352)!!
        assertTrue(m, m.startsWith("18S UJ "))
        val e = Math.floorMod(Math.floor(utm.easting).toLong(), 100_000L); val n = Math.floorMod(Math.floor(utm.northing).toLong(), 100_000L)
        assertEquals("18S UJ %05d %05d".format(e, n), m)
        assertEquals("18S UJ %03d %03d".format(e / 100, n / 100), Mgrs.format(38.8895, -77.0352, digits = 3))
        assertNull(Mgrs.format(85.0, 0.0))                          // polar regions use UPS, not covered
    }

    @Test fun mgrsSouthernHemisphereRowLettersStayInRange() {
        val m = Mgrs.format(-33.8688, 151.2093)!!
        assertTrue(m, Regex("""^56H [A-HJ-NP-Z]{2} \d{5} \d{5}$""").matches(m))
    }

    @Test fun maidenheadLocator() {
        assertEquals("FM18lv", Maidenhead.locator(38.9, -77.03))
        assertEquals("JJ00aa", Maidenhead.locator(0.0001, 0.0001))
    }

    @Test fun overlayUsesTheNewModes() {
        val r = TestRecords.make()
        val l = r.location
        assertTrue(OverlayLayout.lines(r, OverlayPresets.DETAILED.copy(coordinateMode = CoordMode.MGRS)).any { it.startsWith(Mgrs.format(l.latitude!!, l.longitude!!)!!) })
        assertTrue(OverlayLayout.lines(r, OverlayPresets.DETAILED.copy(coordinateMode = CoordMode.MAIDENHEAD)).any { it.startsWith(Maidenhead.locator(l.latitude!!, l.longitude!!)) })
    }

    // ---- geodesic inverse (nav calculator) ---------------------------------------------------------------------------
    @Test fun vincentyInverseClassicTestCase() {
        // Flinders Peak -> Buninyong (Vincenty 1975): 54 972.271 m, azimuth 306°52'05.37"
        val g = Geodesic.inverse(-(37 + 57 / 60.0 + 3.72030 / 3600), 144 + 25 / 60.0 + 29.52440 / 3600, -(37 + 39 / 60.0 + 10.15610 / 3600), 143 + 55 / 60.0 + 35.38390 / 3600)!!
        assertEquals(54972.271, g.distanceM, 0.01)
        assertEquals(306 + 52 / 60.0 + 5.37 / 3600, g.initialBearingDeg, 1e-4)
    }

    @Test fun navBetweenTwoPointsWithHeights() {
        val (lat2, lon2) = Geo.offset(38.9, -120.8, 90.0, 1000.0)
        val n = NavCalc.between(38.9, -120.8, 800.0, lat2, lon2, 900.0)
        assertEquals(1000.0, n.distanceM, 0.5)
        assertEquals(90.0, n.bearingDeg, 0.05)
        assertEquals(100.0, n.heightDiffM!!, 1e-9)
        assertEquals(Math.toDegrees(Math.atan(0.1)), n.slopeDeg!!, 0.01)
        assertEquals(270.0, n.backBearingDeg, 0.05)
        assertNull(NavCalc.between(38.9, -120.8, null, lat2, lon2, 900.0).heightDiffM)
    }

    // ---- markers ---------------------------------------------------------------------------------------------------
    private val kml = """<?xml version="1.0" encoding="UTF-8"?>
        <kml xmlns="http://www.opengis.net/kml/2.2"><Document><name>Mines</name>
        <Folder><name>Layer</name>
          <Placemark><name>Bottle Hill shaft</name><description><![CDATA[Collapsed <b>timber</b>]]></description>
            <Point><coordinates>
              -120.8123,38.9012,0
            </coordinates></Point></Placemark>
          <Placemark><name>Trail</name><LineString><coordinates>-120.8,38.9 -120.81,38.91</coordinates></LineString></Placemark>
          <Placemark><name>Spring &amp; trough</name><Point><altitudeMode>absolute</altitudeMode><coordinates>-120.79,38.89,512.5</coordinates></Point></Placemark>
        </Folder></Document></kml>"""

    @Test fun kmlPinsImportPointsOnly() {
        val pins = KmlPins.parse(kml)
        assertEquals(2, pins.size)
        assertEquals("Bottle Hill shaft", pins[0].name)
        assertEquals(38.9012, pins[0].latitude, 1e-9); assertEquals(-120.8123, pins[0].longitude, 1e-9)
        assertNull(pins[0].altitudeM)                                   // 0 in My Maps means "no altitude"
        assertEquals("Collapsed timber", pins[0].note)
        assertEquals("Spring & trough", pins[1].name)
        assertEquals(512.5, pins[1].altitudeM!!, 1e-9)
    }

    @Test fun markersRoundTripAsJsonAndKml() {
        val ms = listOf(Marker("a", "Shaft", 38.9, -120.8, 700.0, "note", "kml"), Marker("b", "Gate", 38.91, -120.81, null, null, "manual"))
        assertEquals(ms, MarkerJson.decode(MarkerJson.encode(ms)))
        val back = KmlPins.parse(MarkerJson.toKml(ms))
        assertEquals(listOf("Shaft", "Gate"), back.map { it.name })
    }

    @Test fun lookAngleToAMarkerIncludesCurvature() {
        val (lat2, lon2) = Geo.offset(38.9, -120.8, 45.0, 10_000.0)
        val la = MarkerMath.lookAngle(38.9, -120.8, 500.0, lat2, lon2, 500.0)
        assertEquals(10_000.0, la.distanceM, 2.0)
        assertEquals(45.0, la.bearingDeg, 0.05)
        // same height 10 km away appears slightly BELOW the horizon (curvature beats refraction)
        assertTrue(la.elevationDeg!! < 0 && la.elevationDeg!! > -0.05)
        assertNull(MarkerMath.lookAngle(38.9, -120.8, null, lat2, lon2, 500.0).elevationDeg)
    }

    @Test fun projectionIsTheInverseOfPixelDirection() {
        for ((u, v) in listOf(0.0 to 0.0, 0.7 to -0.4, -0.9 to 0.95)) {
            val (b, e) = ViewGeometry.direction(123.0, -8.0, 17.0, 66.0, 50.0, u, v)
            val p = ViewGeometry.project(123.0, -8.0, 17.0, 66.0, 50.0, b, e)!!
            assertEquals(u, p.first, 1e-9); assertEquals(v, p.second, 1e-9)
        }
        assertNull(ViewGeometry.project(0.0, 0.0, 0.0, 60.0, 40.0, 180.0, 0.0))     // behind the camera
    }

    // ---- guided orbit ------------------------------------------------------------------------------------------------
    @Test fun orbitTrackerUnwrapsAcross360() {
        val t = OrbitTracker(OrbitPlan.orbit(360.0, 30.0), lockedBearingDeg = 350.0)
        assertEquals(0.0, t.update(350.0), 1e-9)
        t.update(20.0); t.update(60.0); t.update(120.0); t.update(200.0); t.update(280.0)
        assertEquals(290.0, t.update(280.0), 1e-9)
        t.update(340.0)
        assertEquals(370.0, t.update(0.0), 1e-9)
    }

    @Test fun orbitStopsAndDirection() {
        val t = OrbitTracker(OrbitPlan.orbit(90.0, 30.0), lockedBearingDeg = 100.0)
        assertEquals(0.0, t.nextStop()!!, 1e-9)
        assertTrue(t.ready(100.4)); t.captured()
        // walking the other way round: stops become negative
        t.update(95.0)
        assertEquals(-30.0, t.nextStop()!!, 1e-9)
        assertFalse(t.ready(80.0))
        assertTrue(t.ready(70.6)); t.captured()
        t.captured(); t.captured()
        assertNull(t.nextStop())
        assertTrue(t.done)
    }

    @Test fun threeAnglePresetGoesBothWays() {
        val t = OrbitTracker(OrbitPlan.THREE_ANGLE, lockedBearingDeg = 0.0)
        assertEquals(listOf(0.0, 30.0, -30.0), OrbitPlan.THREE_ANGLE.stops)
        assertTrue(t.ready(0.0)); t.captured()
        assertEquals(30.0, t.nextStop()!!, 1e-9)
        assertTrue(t.ready(29.0)); t.captured()
        assertEquals(-30.0, t.nextStop()!!, 1e-9)
    }

    @Test fun steadiness() {
        assertTrue(Steady.isSteady(listOf(10.0 to 1.0, 10.2 to 1.1, 10.1 to 0.9, 10.3 to 1.0)))
        assertFalse(Steady.isSteady(listOf(10.0 to 1.0, 12.0 to 1.0, 10.1 to 0.9, 10.3 to 1.0)))
        assertFalse(Steady.isSteady(listOf(359.9 to 0.0)))                                    // too few samples
        assertTrue(Steady.isSteady(listOf(359.9 to 0.0, 0.1 to 0.0, 359.8 to 0.1, 0.2 to 0.0))) // across north
    }
}

class ScreenMappingTest {
    @Test fun horizonPointsComeFromTheExactProjection() {
        // level camera, no roll: the horizon is the row v = 0 everywhere
        val h = ScreenMapping.horizon(0.0, 0.0, 66.0, 50.0)
        assertTrue(h.all { kotlin.math.abs(it.second) < 1e-9 })
        // camera pitched up 10°: the horizon is BELOW the centre (negative v) and curved only through the exact projection
        val hp = ScreenMapping.horizon(10.0, 0.0, 66.0, 50.0)
        assertTrue(hp.all { it.second < 0 })
        val centre = hp.minByOrNull { kotlin.math.abs(it.first) }!!
        assertEquals(-kotlin.math.tan(Math.toRadians(10.0)) / kotlin.math.tan(Math.toRadians(25.0)), centre.second, 1e-9)
        // the point directly ahead on the horizon agrees with ViewGeometry.project
        val p = ViewGeometry.project(0.0, 10.0, 0.0, 66.0, 50.0, 0.0, 0.0)!!
        assertEquals(p.second, centre.second, 1e-9)
    }

    @Test fun rolledCameraTiltsTheHorizonTheOtherWay() {
        // camera rolled +20° (clockwise for the photographer, right edge dips): the horizon rises to the right on screen
        val h = ScreenMapping.horizon(0.0, 20.0, 66.0, 50.0)
        val left = h.first { it.first < -0.5 }; val right = h.first { it.first > 0.5 }
        assertTrue("left v=${left.second} right v=${right.second}", right.second > left.second)
    }

    @Test fun pitchLadderMarksSitWhereAPinAtThatElevationWould() {
        for (deg in listOf(-10.0, 5.0, 15.0)) {
            val mark = ScreenMapping.pitchMark(bearing = 100.0, elevation = 3.0, roll = -7.0, hFov = 66.0, vFov = 50.0, markElevation = deg)!!
            val pin = ViewGeometry.project(100.0, 3.0, -7.0, 66.0, 50.0, 100.0, deg)!!
            assertEquals(pin.first, mark.first, 1e-9); assertEquals(pin.second, mark.second, 1e-9)
        }
    }

    @Test fun screenAxesFollowTheDisplayedImage() {
        // the camera frame is drawn upright on screen; portrait screen => the sensor's long side is vertical
        assertEquals(50.0 to 66.0, ScreenMapping.screenFov(longFov = 66.0, shortFov = 50.0, landscapeScreen = false))
        assertEquals(66.0 to 50.0, ScreenMapping.screenFov(66.0, 50.0, landscapeScreen = true))
    }
}

class OrbitDirectionTest {
    @Test fun walkingLeftAroundTheTargetIncreasesTheBearingToIt() {
        // target 20 m north of the start; photographer steps 5 m to their LEFT (west) while keeping the target centred
        val (tLat, tLon) = Geo.offset(38.9, -120.8, 0.0, 20.0)
        val (pLat, pLon) = Geo.offset(38.9, -120.8, 270.0, 5.0)
        val before = Geo.distanceBearing(38.9, -120.8, tLat, tLon).second
        val after = Geo.distanceBearing(pLat, pLon, tLat, tLon).second
        var d = after - before; if (d > 180) d -= 360; if (d < -180) d += 360
        assertTrue("bearing change $d should be positive", d > 0)
        // so the guide's rule "next stop > current angle => walk LEFT" is the right instruction
        val t = OrbitTracker(OrbitPlan.orbit(90.0, 30.0), lockedBearingDeg = before)
        t.update(after); t.captured()                          // stop 0 taken at the start, direction now +
        assertTrue(t.nextStop()!! > t.angleDeg)
    }
}

package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.atan
import kotlin.math.tan

class ViewGeometryTest {
    private fun withFov(r: CaptureRecord, h: Double = 60.0, v: Double = 45.0) = r.copy(camera = r.camera.copy(horizontalFovDeg = h, verticalFovDeg = v))

    // ---- field of view ---------------------------------------------------------------------------------------------
    @Test fun fovFromEquivalentFocalLength() {
        // full-frame 50 mm on a 3:2 frame: 39.6° x 27.0°
        val (h, v) = ViewGeometry.fovForImage(50.0, 3000, 2000)
        assertEquals(Math.toDegrees(2 * atan(18.0 / 50)), h, 1e-6)
        assertEquals(Math.toDegrees(2 * atan(12.0 / 50)), v, 1e-6)
        // portrait image: the long side is vertical
        val (hp, vp) = ViewGeometry.fovForImage(50.0, 2000, 3000)
        assertEquals(v, hp, 1e-9); assertEquals(h, vp, 1e-9)
    }

    @Test fun cropKeepsTheSensorsHorizontalFieldAndLosesVertical() {
        // 4:3 sensor whose full frame is 4000x3000; a 16:9 "crop" size 4000x2250 shares the sensor width, so its horizontal
        // field of view is unchanged and only the vertical shrinks. The equivalent focal length is defined on the sensor diagonal.
        val eq = 23.0
        val (hFull, vFull) = ViewGeometry.fovForImage(eq, 4000, 3000, sensorAspect = 4.0 / 3.0)
        val (hCrop, vCrop) = ViewGeometry.fovForImage(eq, 4000, 2250, sensorAspect = 4.0 / 3.0)
        assertEquals(hFull, hCrop, 1e-9)
        assertTrue("$vCrop should be < $vFull", vCrop < vFull)
        // exact: the crop's half-height is (2250/3000) of the sensor's half-height on the focal plane
        val sensorDiagMm = LensMath.FULL_FRAME_DIAGONAL_MM
        val sensorHmm = sensorDiagMm * 3.0 / 5.0
        assertEquals(LensMath.fovDeg(eq, sensorHmm * 2250.0 / 3000.0), vCrop, 1e-9)
        // without a sensor aspect the old (diagonal-of-image) assumption is used, which is only right for uncropped images
        val (h0, _) = ViewGeometry.fovForImage(eq, 4000, 3000)
        assertEquals(hFull, h0, 1e-9)
    }

    @Test fun cropOfAPortraitImageUsesTheSensorsLongSide() {
        val eq = 23.0
        val (hP, vP) = ViewGeometry.fovForImage(eq, 2250, 4000, sensorAspect = 4.0 / 3.0)     // upright portrait 9:16 crop
        val (hL, vL) = ViewGeometry.fovForImage(eq, 4000, 2250, sensorAspect = 4.0 / 3.0)
        assertEquals(hL, vP, 1e-9); assertEquals(vL, hP, 1e-9)
    }

    // ---- pixel -> direction ------------------------------------------------------------------------------------------
    @Test fun centreAndEdgesWithoutRoll() {
        val c = ViewGeometry.direction(100.0, 0.0, 0.0, 60.0, 40.0, 0.0, 0.0)
        assertEquals(100.0, c.first, 1e-9); assertEquals(0.0, c.second, 1e-9)
        val right = ViewGeometry.direction(100.0, 0.0, 0.0, 60.0, 40.0, 1.0, 0.0)
        assertEquals(130.0, right.first, 1e-9); assertEquals(0.0, right.second, 1e-9)
        val top = ViewGeometry.direction(100.0, 0.0, 0.0, 60.0, 40.0, 0.0, 1.0)
        assertEquals(100.0, top.first, 1e-9); assertEquals(20.0, top.second, 1e-9)
    }

    @Test fun rollTurnsImageRightIntoWorldDown() {
        // camera rolled 90° clockwise (as seen by the photographer): the image's right edge points at the ground
        val right = ViewGeometry.direction(100.0, 0.0, 90.0, 60.0, 40.0, 1.0, 0.0)
        assertEquals(-30.0, right.second, 1e-9)
        assertEquals(100.0, right.first, 1e-9)
    }

    @Test fun bearingWrapsAndPitchedCameraIsConsistent() {
        assertEquals(29.0, ViewGeometry.direction(359.0, 0.0, 0.0, 60.0, 40.0, 1.0, 0.0).first, 1e-9)
        // pitched down 30°: the top-centre pixel is 10° down
        assertEquals(-10.0, ViewGeometry.direction(0.0, -30.0, 0.0, 60.0, 40.0, 0.0, 1.0).second, 1e-9)
        // a corner of a pitched camera: elevation follows the exact ray, not a sum of angles
        val (_, e) = ViewGeometry.direction(0.0, -30.0, 0.0, 60.0, 40.0, 1.0, 1.0)
        assertTrue(e > -10.0 && e < 0.0)
    }

    @Test fun recordDirectionUsesCorrectedTrueAngles() {
        val r = withFov(TestRecords.make(heading = 90.0, elev = 0.0))
        val (b, e) = ViewGeometry.forRecord(r, 0.0, 0.0)!!
        assertEquals(r.orientation.trueBearingCorrectedDeg!!, b, 1e-6); assertEquals(0.0, e, 1e-6)
        assertNull(ViewGeometry.forRecord(TestRecords.make(), 0.0, 0.0))        // no FOV stored -> no pixel geometry
    }

    // ---- footprint and cone -------------------------------------------------------------------------------------------
    @Test fun groundFootprintOfADownwardCamera() {
        val r = withFov(TestRecords.make(heading = 0.0, elev = -45.0), h = 20.0, v = 20.0)
        val fp = ViewGeometry.groundFootprint(r, cameraHeightM = 2.0, maxRangeM = 500.0)!!
        assertEquals(4, fp.size)
        assertTrue(fp.none { it.clipped })
        // bottom corners are nearer than top corners
        val lat0 = r.location.latitude!!; val lon0 = r.location.longitude!!
        val dTop = Geo.distanceBearing(lat0, lon0, fp[0].latitude, fp[0].longitude).first
        val dBottom = Geo.distanceBearing(lat0, lon0, fp[2].latitude, fp[2].longitude).first
        assertTrue("$dTop vs $dBottom", dTop > dBottom)
        val eCorner = ViewGeometry.direction(r.orientation.trueBearingCorrectedDeg!!, -45.0, r.orientation.rollCorrectedDeg!!, 20.0, 20.0, 1.0, -1.0).second
        assertEquals(2.0 / tan(Math.toRadians(-eCorner)), dBottom, 0.05)
    }

    @Test fun cornersAboveTheHorizonAreClipped() {
        val r = withFov(TestRecords.make(heading = 0.0, elev = 0.0), h = 60.0, v = 40.0)
        val fp = ViewGeometry.groundFootprint(r, 1.5, 300.0)!!
        assertTrue(fp[0].clipped && fp[1].clipped)             // top corners look up
        assertFalse(fp[2].clipped || fp[3].clipped)
    }

    @Test fun coneEdges() {
        val r = withFov(TestRecords.make(heading = 90.0, elev = 0.0), h = 60.0, v = 40.0)
        val (left, right) = ViewGeometry.coneEdges(r)!!
        val b = r.orientation.trueBearingCorrectedDeg!!
        assertEquals(Angles.normalize360(b - 30), left, 1e-6); assertEquals(Angles.normalize360(b + 30), right, 1e-6)
    }

    // ---- stadiametric ranging -----------------------------------------------------------------------------------------
    @Test fun stadiametricDistanceAndSize() {
        val ang = Math.toDegrees(2 * atan(1.0 / 100))                  // 2 m object at 100 m
        assertEquals(100.0, Stadia.distanceM(2.0, ang), 1e-9)
        assertEquals(2.0, Stadia.sizeM(100.0, ang), 1e-9)
        assertEquals(10.0, Stadia.angleBetweenDeg(0.0, 0.0, 10.0, 0.0), 1e-9)
        assertEquals(10.0, Stadia.angleBetweenDeg(0.0, 0.0, 0.0, 10.0), 1e-9)
        assertEquals(1.0, Stadia.MIL_DEG * 1000 / 360 * 6.4, 1e-12)        // NATO mil: 6400 per turn
    }

    // ---- field tags, voice notes, point estimates in the record ---------------------------------------------------
    @Test fun tagsVoiceAndPointsRoundTrip() {
        val r = TestRecords.make()
        val p = TargetEstimate(TargetMethodId.TERRAIN, 38.91, -120.79, 700.0, 900.0, 890.0, 50.0, "n", null, label = "roof NE corner", pixelU = 0.25, pixelV = -0.1)
        val x = r.copy(user = r.user.copy(tags = listOf("portal", "timber"), voiceNoteFile = "${"20261206_192530"}_VOICE.m4a", group = "g1", groupAngleDeg = -30.0), points = listOf(p))
        val back = CaptureJson.decode(CaptureJson.encode(x))
        assertEquals(x, back)
        assertEquals(emptyList<String>(), CaptureJson.decode(CaptureJson.encode(r)).user.tags)
        assertTrue(x.recalibrated(CalibrationOffsets(2.0, 0.0, 0.0)).points.isEmpty())     // derived from the old angles
    }

    @Test fun searchFindsTagsAndCsvListsThem() {
        val r = TestRecords.make(notes = null).let { it.copy(user = it.user.copy(tags = listOf("shaft", "collapsed"))) }
        assertTrue(CaptureSearch.matches(r, "tag:shaft"))
        assertTrue(CaptureSearch.matches(r, "collapsed"))
        assertFalse(CaptureSearch.matches(r, "tag:portal"))
        val csv = CsvExport.write(listOf(r)).trim().split("\r\n").map { it.split(",") }
        assertEquals("shaft;collapsed", csv[1][csv[0].indexOf("tags")])
    }

    // ---- Google Earth photo overlay -------------------------------------------------------------------------------
    @Test fun kmlViewConeFootprintAndPhotoOverlay() {
        val r = withFov(TestRecords.make(heading = 0.0, elev = -20.0), h = 50.0, v = 38.0)
        val kml = KmlExport.build(listOf(r), KmlOptions(photoHref = { "files/${it.originalFilename}" }))
        assertTrue(kml.contains("<PhotoOverlay>"))
        assertTrue(kml.contains("<leftFov>-25"))
        assertTrue(kml.contains("<topFov>19"))
        assertTrue(kml.contains("<href>files/20261206_192530.jpg</href>"))
        assertTrue(kml.contains("View cones"))
        val plain = KmlExport.build(listOf(r))
        assertFalse(plain.contains("<PhotoOverlay>"))
        assertNotNull(Regex("View cones").find(plain))
    }

    @Test fun photoOverlayRollSignFollowsKml() {
        // KML: a positive <roll> rolls the camera to the LEFT (counter-clockwise view). Our rollDeg is positive when the camera
        // was rolled CLOCKWISE for the photographer, so the exported value must be the negative of ours.
        val r = withFov(TestRecords.make(heading = 0.0, elev = 0.0, roll = 12.0))
        val kml = KmlExport.build(listOf(r), KmlOptions(photoHref = { "f" }))
        val roll = Regex("<roll>([-0-9.]+)</roll>").find(kml)!!.groupValues[1].toDouble()
        assertEquals(-r.orientation.rollCorrectedDeg!!, roll, 1e-6)
        assertTrue(kml.contains("<tilt>90"))               // level camera: tilt 90 = horizon
    }
}

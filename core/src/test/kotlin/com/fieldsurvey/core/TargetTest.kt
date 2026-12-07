package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.tan

class TargetTest {
    private val lat0 = 38.9; private val lon0 = -120.8

    private fun obs(bearing: Double, elev: Double, altMsl: Double? = 800.0, posSigma: Double? = 3.0, altSigma: Double? = 5.0) =
        Observation(lat0, lon0, altMsl, bearing, elev, bearingSigmaDeg = 3.0, elevationSigmaDeg = 0.5, positionSigmaM = posSigma, altitudeSigmaM = altSigma)

    private fun ok(r: TargetResult): TargetEstimate { assertTrue("expected Ok but was $r", r is TargetResult.Ok); return (r as TargetResult.Ok).estimate }

    // ---- local geodesy -----------------------------------------------------------------------------------------------
    @Test fun offsetAndInverseAgree() {
        val (lat, lon) = Geo.offset(lat0, lon0, 60.0, 2500.0)
        val (d, b) = Geo.distanceBearing(lat0, lon0, lat, lon)
        assertEquals(2500.0, d, 0.5); assertEquals(60.0, b, 0.01)
    }

    @Test fun oneMinuteOfLatitudeIsAboutANauticalMile() {
        val (lat, _) = Geo.offset(45.0, 0.0, 0.0, 1852.0)
        assertEquals(45.0 + 1.0 / 60.0, lat, 2e-5)
    }

    // ---- ground plane ------------------------------------------------------------------------------------------------
    @Test fun groundPlaneDistanceFromHeightAndDownAngle() {
        // 1.5 m camera, 45° down -> 1.5 m away; 10° down -> 8.5 m
        val e = ok(TargetEstimator.groundPlane(obs(90.0, -45.0), cameraHeightM = 1.5))
        assertEquals(1.5, e.horizontalRangeM, 1e-6)
        val e2 = ok(TargetEstimator.groundPlane(obs(90.0, -10.0), 1.5))
        assertEquals(1.5 / tan(Math.toRadians(10.0)), e2.horizontalRangeM, 1e-6)
        val (d, b) = Geo.distanceBearing(lat0, lon0, e2.latitude, e2.longitude)
        assertEquals(e2.horizontalRangeM, d, 0.01); assertEquals(90.0, b, 0.01)
        assertEquals(800.0 - 1.5, e2.altitudeMslM!!, 1e-6)
        assertEquals(TargetMethodId.GROUND_PLANE, e2.method)
    }

    @Test fun groundPlaneRefusesLevelOrUpwardAim() {
        assertTrue(TargetEstimator.groundPlane(obs(0.0, 2.0), 1.5) is TargetResult.NotApplicable)
        assertTrue(TargetEstimator.groundPlane(obs(0.0, -0.5), 1.5) is TargetResult.NotApplicable)
    }

    @Test fun shallowerAngleMeansLargerUncertainty() {
        val steep = ok(TargetEstimator.groundPlane(obs(0.0, -40.0), 1.5))
        val shallow = ok(TargetEstimator.groundPlane(obs(0.0, -3.0), 1.5))
        assertTrue("${shallow.uncertaintyM} vs ${steep.uncertaintyM}", shallow.uncertaintyM > steep.uncertaintyM * 2)
        assertTrue(steep.uncertaintyM >= 3.0)                 // never better than the GPS position
    }

    // ---- known target elevation ---------------------------------------------------------------------------------------
    @Test fun knownElevationOnFlatEarthLimit() {
        // ridge 100 m above the camera seen at +5.71° (tan = 0.1) -> ~1000 m (curvature adds well under 1 m here)
        val e = ok(TargetEstimator.knownElevation(obs(10.0, Math.toDegrees(Math.atan(0.1))), targetAltitudeMslM = 900.0))
        assertEquals(1000.0, e.horizontalRangeM, 1.0)
        assertEquals(900.0, e.altitudeMslM!!, 1e-9)
    }

    @Test fun curvatureMatters() {
        // a target at the camera's own height seen exactly level is not at infinity: the earth curves away (with refraction ~ 0.13)
        // so a slightly downward ray reaches the same height again far away; check the -0.1° case against the closed form
        val e = ok(TargetEstimator.knownElevation(obs(0.0, -0.1, altMsl = 1000.0), targetAltitudeMslM = 1000.0))
        val a = (1 - TargetEstimator.REFRACTION_K) / (2 * TargetEstimator.EARTH_RADIUS_M)
        assertEquals(tan(Math.toRadians(0.1)) / a, e.horizontalRangeM, 1.0)
    }

    @Test fun knownElevationNeedsCameraAltitudeAndConsistentSign() {
        assertTrue(TargetEstimator.knownElevation(obs(0.0, 5.0, altMsl = null), 900.0) is TargetResult.NotApplicable)
        // target above camera but aiming down at a steep angle: no solution within range
        assertTrue(TargetEstimator.knownElevation(obs(0.0, -20.0), 900.0) is TargetResult.NotApplicable)
    }

    // ---- terrain ray-cast --------------------------------------------------------------------------------------------
    /** A synthetic DEM: flat 500 m plain with a 900 m wall starting 3 km north of the camera. */
    private val wall = object : ElevationModel {
        override fun elevationMslM(lat: Double, lon: Double): Double? {
            val (d, b) = Geo.distanceBearing(lat0, lon0, lat, lon)
            val north = d * Math.cos(Math.toRadians(b))
            return if (north >= 3000.0) 900.0 else 500.0
        }
    }

    @Test fun terrainFindsTheFirstHit() {
        // camera on the plain (500 m + 1.5 m), looking north and slightly up: the ray meets the wall at 3 km
        val e = ok(TargetEstimator.terrain(obs(0.0, 1.0, altMsl = null), wall, cameraHeightM = 1.5))
        assertEquals(3000.0, e.horizontalRangeM, 5.0)
        assertNotNull(e.altitudeMslM)
        assertTrue(e.note, e.note.contains("terrain"))
    }

    @Test fun terrainHitsThePlainWhenAimingDown() {
        val e = ok(TargetEstimator.terrain(obs(0.0, -10.0, altMsl = null), wall, cameraHeightM = 1.5))
        assertEquals(1.5 / tan(Math.toRadians(10.0)), e.horizontalRangeM, 0.5)
    }

    @Test fun terrainWithoutDataOrHitIsNotApplicable() {
        val none = object : ElevationModel { override fun elevationMslM(lat: Double, lon: Double): Double? = null }
        assertTrue(TargetEstimator.terrain(obs(0.0, 1.0), none, 1.5) is TargetResult.NotApplicable)
        // looking south and up: the ray never comes down within range
        assertTrue(TargetEstimator.terrain(obs(180.0, 5.0, altMsl = null), wall, 1.5) is TargetResult.NotApplicable)
    }

    // ---- triangulation ----------------------------------------------------------------------------------------------
    @Test fun triangulationIntersectsTwoBearings() {
        val target = Geo.offset(lat0, lon0, 45.0, 2000.0)
        val p2 = Geo.offset(lat0, lon0, 90.0, 1000.0)
        val b2 = Geo.distanceBearing(p2.first, p2.second, target.first, target.second).second
        val r = TargetEstimator.triangulate(
            Observation(lat0, lon0, null, 45.0, 0.0, 2.0, 0.5, 3.0, null),
            Observation(p2.first, p2.second, null, b2, 0.0, 2.0, 0.5, 3.0, null))
        val e = ok(r)
        val (miss, _) = Geo.distanceBearing(target.first, target.second, e.latitude, e.longitude)
        assertTrue("miss $miss m", miss < 1.0)
        assertNull(e.altitudeMslM)
        assertEquals(TargetMethodId.TRIANGULATION, e.method)
    }

    @Test fun triangulationRejectsParallelOrBehind() {
        val p2 = Geo.offset(lat0, lon0, 90.0, 500.0)
        assertTrue(TargetEstimator.triangulate(Observation(lat0, lon0, null, 0.0, 0.0, 2.0, 0.5, 3.0, null),
            Observation(p2.first, p2.second, null, 0.5, 0.0, 2.0, 0.5, 3.0, null)) is TargetResult.NotApplicable)
        assertTrue(TargetEstimator.triangulate(Observation(lat0, lon0, null, 180.0, 0.0, 2.0, 0.5, 3.0, null),
            Observation(p2.first, p2.second, null, 200.0, 0.0, 2.0, 0.5, 3.0, null).copy(bearingTrueDeg = 300.0)) is TargetResult.NotApplicable)
    }

    // ---- SRTM .hgt tiles ---------------------------------------------------------------------------------------------
    @Test fun hgtTileNameParsingAndBilinearSampling() {
        assertEquals(37 to -122, HgtTiles.parseName("N37W122.hgt"))
        assertEquals(-34 to 18, HgtTiles.parseName("s34e018.HGT"))
        assertNull(HgtTiles.parseName("notatile.hgt"))
        val dir = kotlin.io.path.createTempDirectory("hgt").toFile()
        try {
            // a tiny synthetic 3x3 "tile" is not a real SRTM size, so build a 1201x1201 (3 arc-second) one with a gradient
            val n = 1201
            val buf = ByteBuffer.allocate(n * n * 2)
            for (row in 0 until n) for (col in 0 until n) buf.putShort((row * 2 + col).toShort())   // height grows southward/eastward
            File(dir, "N37W122.hgt").writeBytes(buf.array())
            val dem = HgtTiles(dir)
            // north-west corner = row 0 col 0 -> 0 m; one row south = 2 m; one col east = 1 m
            assertEquals(0.0, dem.elevationMslM(38.0, -122.0)!!, 1e-6)
            val step = 1.0 / (n - 1)
            assertEquals(2.0, dem.elevationMslM(38.0 - step, -122.0)!!, 1e-6)
            assertEquals(0.5, dem.elevationMslM(38.0, -122.0 + step / 2)!!, 1e-6)    // bilinear
            assertNull(dem.elevationMslM(10.0, 10.0))                                  // no tile
            assertEquals(listOf("N37W122.hgt"), dem.tileNames())
        } finally { dir.deleteRecursively() }
    }

    @Test fun hgtVoidsAreNull() {
        val dir = kotlin.io.path.createTempDirectory("hgt").toFile()
        try {
            val n = 1201
            val buf = ByteBuffer.allocate(n * n * 2)
            for (i in 0 until n * n) buf.putShort((-32768).toShort())
            File(dir, "N10E010.hgt").writeBytes(buf.array())
            assertNull(HgtTiles(dir).elevationMslM(10.5, 10.5))
        } finally { dir.deleteRecursively() }
    }

    // ---- record round trip --------------------------------------------------------------------------------------------
    @Test fun targetEstimateIsStoredSeparatelyAndSurvivesJson() {
        val r = TestRecords.make()
        val est = TargetEstimate(TargetMethodId.GROUND_PLANE, 38.90001, -120.79998, 798.5, 8.6, 8.5, 3.4, "ground plane; camera height 1.5 m", "2026-12-07T06:00:00Z")
        val withT = r.copy(target = est)
        val back = CaptureJson.decode(CaptureJson.encode(withT))
        assertEquals(est, back.target)
        assertNull(CaptureJson.decode(CaptureJson.encode(r)).target)
        // measured values are untouched by attaching an estimate
        assertEquals(r.orientation, back.orientation); assertEquals(r.location, back.location)
    }

    @Test fun recalibratingDropsTheEstimateBecauseItWasBuiltFromTheOldAngles() {
        val est = TargetEstimate(TargetMethodId.GROUND_PLANE, 38.9, -120.8, null, 9.0, 8.5, 3.0, "n")
        val r = TestRecords.make().copy(target = est)
        assertNull(r.recalibrated(CalibrationOffsets(1.0, 0.0, 0.0)).target)
        assertEquals(est, r.recalibrated(r.calibration.offsets).target)      // unchanged offsets keep it
    }

    // ---- exports --------------------------------------------------------------------------------------------------
    private fun withTarget() = TestRecords.make(notes = null).copy(target = TargetEstimate(TargetMethodId.TERRAIN, 38.95, -120.75, 1450.0, 5200.0, 5180.0, 290.0, "terrain"))

    @Test fun csvCarriesTheEstimateInItsOwnColumns() {
        val csv = CsvExport.write(listOf(withTarget(), TestRecords.make(base = "20261206_192531", notes = null)))
        val rows = csv.trim().split("\r\n").map { it.split(",") }
        val h = rows[0]
        assertEquals("terrain", rows[1][h.indexOf("target_method")])
        assertEquals("38.95", rows[1][h.indexOf("target_latitude")])
        assertEquals("290.0", rows[1][h.indexOf("target_uncertainty_m")])
        assertEquals("", rows[2][h.indexOf("target_latitude")])          // no estimate -> empty, never zero
    }

    @Test fun kmlAddsAnEstimatedTargetPlacemarkAndSightLine() {
        val kml = KmlExport.build(listOf(withTarget()))
        assertTrue(kml.contains("Estimated targets"))
        assertTrue(kml.contains("-120.75,38.95"))
        assertTrue(kml.contains("ESTIMATED"))
        assertTrue(!KmlExport.build(listOf(TestRecords.make())).contains("Estimated targets"))
    }

    @Test fun geojsonHasTargetProperties() {
        val g = GeoJsonExport.build(listOf(withTarget()))
        assertTrue(g.contains("\"target_latitude\": 38.95"))
        assertTrue(g.contains("\"target_method\": \"terrain\""))
    }
}

package com.fieldsurvey.core

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class TerrainTest {
    private val lat0 = 38.7; private val lon0 = -120.8
    private fun east(lon: Double) = (lon - lon0) * 111_320.0 * cos(lat0 * PI / 180)
    private fun north(lat: Double) = (lat - lat0) * 110_574.0

    private class FnLayer(override val source: ElevationSource, override val bounds: DoubleArray, val f: (Double, Double) -> Double?) : TerrainLayer {
        override fun elevation(lat: Double, lon: Double, stepM: Double) = if (lat < bounds[0] || lat > bounds[2] || lon < bounds[1] || lon > bounds[3]) null else f(lat, lon)
    }
    private fun src(id: String, res: Double) = ElevationSource(id, id, res, "NAVD88, metres", SurfaceKind.BARE_EARTH)
    private val everywhere = doubleArrayOf(-80.0, -179.0, 80.0, 179.0)
    private fun layer(id: String = "a", res: Double = 1.0, f: (Double, Double) -> Double?) = FnLayer(src(id, res), everywhere, f)

    // tile around (lat0, lon0) at z17 (~0.93 m pixels)
    private val z = 17
    private val tx: Int; private val ty: Int
    init { val (px, py) = WebMercator.toPixel(lat0, lon0, z); tx = (px / 256).toInt(); ty = (py / 256).toInt() }
    private fun grey(px: Int) = px and 0xFF

    @Test fun flatGroundHillshadeIsSinOfSunAltitude() {
        val t = CompositeTerrain(listOf(layer { _, _ -> 500.0 }))
        val px = TerrainRender.tile(t, z, tx, ty, TerrainStyle.HILLSHADE, TerrainParams(altitudeDeg = 45.0))!!
        assertEquals((255 * sin(PI / 4)).roundToInt().toDouble(), grey(px[128 * 256 + 128]).toDouble(), 1.0)
    }

    @Test fun slopeFacingTheSunIsBrighterThanSlopeFacingAway() {
        val t = CompositeTerrain(listOf(layer { _, lon -> 500 + 0.5 * east(lon) }))     // rises to the east: faces west
        val west = TerrainRender.tile(t, z, tx, ty, TerrainStyle.HILLSHADE, TerrainParams(azimuthDeg = 270.0))!![128 * 256 + 128]
        val eastLit = TerrainRender.tile(t, z, tx, ty, TerrainStyle.HILLSHADE, TerrainParams(azimuthDeg = 90.0))!![128 * 256 + 128]
        assertTrue("west light ${grey(west)} vs east light ${grey(eastLit)}", grey(west) > grey(eastLit) + 60)
        // analytic: normal (-0.5, 0, 1)/|n|, light at az 270 alt 45: (-cos45, 0, sin45)
        val expect = 255 * (0.5 * cos(PI / 4) + sin(PI / 4)) / sqrt(1.25)
        assertEquals(expect, grey(west).toDouble(), 3.0)
    }

    @Test fun slopeAngleOfA45DegreePlane() {
        assertEquals(45.0, TerrainRender.slopeDeg(1.0, 0.0), 1e-9)
        val t = CompositeTerrain(listOf(layer { lat, _ -> 500 + north(lat) }))
        val px = TerrainRender.tile(t, z, tx, ty, TerrainStyle.SLOPE, TerrainParams())!![100 * 256 + 100]
        assertNotEquals(0, px)
    }

    @Test fun contoursAppearEveryIntervalOnAnInclinedPlane() {
        // 1 m rise per 10 m north; tile is ~238 m tall -> ~24 m of relief -> 2 m contours (auto at z17) -> about 12 lines
        val t = CompositeTerrain(listOf(layer { lat, _ -> 500 + 0.1 * north(lat) }))
        val px = TerrainRender.tile(t, z, tx, ty, TerrainStyle.CONTOURS, TerrainParams())!!
        val rowsWithLine = (0 until 256).count { r -> px[r * 256 + 128] != 0 }
        assertTrue("got $rowsWithLine contour rows", rowsWithLine in 10..14)
        assertEquals(2.0, TerrainRender.autoContourInterval(WebMercator.metresPerPixel(lat0, z.toDouble())), 0.0)
    }

    @Test fun localReliefShowsAPitBelowItsSurroundings() {
        val t = CompositeTerrain(listOf(layer { lat, lon -> val e = east(lon); val n = north(lat); 500 + 0.2 * e - (if (e * e + n * n < 9.0) 1.0 else 0.0) }))
        val (px, py) = WebMercator.toPixel(lat0, lon0, z)
        val c = (px - tx * 256).toInt(); val r = (py - ty * 256).toInt()
        val out = TerrainRender.tile(t, z, tx, ty, TerrainStyle.LOCAL_RELIEF, TerrainParams(reliefRadiusM = 15.0, reliefRangeM = 1.0))!!
        val pit = out[r * 256 + c]; val far = out[r * 256 + (if (c < 128) c + 60 else c - 60)]
        assertTrue("pit should be blue: ${Integer.toHexString(pit)}", (pit and 0xFF) > ((pit shr 16) and 0xFF) + 40)
        // the plane itself has zero local relief: neutral (near-white) far from the pit
        assertTrue("plane should be neutral: ${Integer.toHexString(far)}", abs((far and 0xFF) - ((far shr 16) and 0xFF)) < 30)
    }

    @Test fun compositePrefersFinestDataUnlessPinnedAndFallsBack() {
        val fine = FnLayer(src("lidar", 1.0), doubleArrayOf(38.69, -120.81, 38.71, -120.79)) { _, _ -> 100.0 }
        val coarse = layer("srtm", 30.0) { _, _ -> 90.0 }
        val t = CompositeTerrain(listOf(coarse, fine))
        assertEquals("lidar", t.sample(lat0, lon0)!!.source.id)
        assertEquals("srtm", t.sample(38.8, lon0)!!.source.id)           // outside the LiDAR: fallback, labelled as such
        assertEquals("srtm", CompositeTerrain(listOf(coarse, fine), preferredId = "srtm").sample(lat0, lon0)!!.source.id)
        val holey = FnLayer(src("holes", 0.5), everywhere) { _, _ -> null }    // nodata: falls through to the next layer
        assertEquals("lidar", CompositeTerrain(listOf(holey, fine, coarse)).sample(lat0, lon0)!!.source.id)
        assertNull(TerrainRender.tile(CompositeTerrain(listOf(fine)), 17, 0, 0, TerrainStyle.HILLSHADE, TerrainParams()))
    }

    @Test fun profileAcrossAPlaneReportsRiseSlopeAndHoles() {
        val t = CompositeTerrain(listOf(FnLayer(src("lidar", 1.0), doubleArrayOf(38.69, -120.81, 38.71, -120.79)) { _, lon -> 500 + 0.1 * east(lon) }))
        val (lat2, lon2) = Geo.destination(lat0, lon0, 90.0, 200.0)
        val p = TerrainProfiles.profile(t, lat0, lon0, lat2, lon2)
        assertEquals(200.0, p.lengthM, 0.5)
        assertEquals(20.0, p.endM!! - p.startM!!, 0.3)
        assertEquals(atan(0.1) * 180 / PI, p.overallSlopeDeg!!, 0.2)
        assertEquals(20.0, p.climbM, 0.5); assertEquals(0.0, p.descentM, 0.1)
        assertEquals(0, p.missing); assertEquals(1.0, p.coarsestResolutionM!!, 0.0)
        // running off the data: samples beyond the edge are missing, not invented
        val (lat3, lon3) = Geo.destination(lat0, lon0, 90.0, 2500.0)
        assertTrue(TerrainProfiles.profile(t, lat0, lon0, lat3, lon3).missing > 0)
    }

    @Test fun realGeoTiffServesTiles() {
        val tiff = GeoTiff.open(ArraySource(javaClass.getResource("/geotiff/tiled_deflate_f32.tif")!!.readBytes()))
        val layer = GeoTiffLayer(tiff, src("t", tiff.cellSizeM))
        val t = CompositeTerrain(listOf(layer))
        val b = layer.bounds; val lat = (b[0] + b[2]) / 2; val lon = (b[1] + b[3]) / 2
        val (px, py) = WebMercator.toPixel(lat, lon, 18)
        val out = TerrainRender.tile(t, 18, (px / 256).toInt(), (py / 256).toInt(), TerrainStyle.MULTI_HILLSHADE, TerrainParams())
        assertNotNull(out); assertTrue(out!!.any { it != 0 })
    }
}

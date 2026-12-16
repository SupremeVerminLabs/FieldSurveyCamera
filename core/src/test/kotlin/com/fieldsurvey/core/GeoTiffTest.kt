package com.fieldsurvey.core

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.sin

/** Fixtures in test/resources/geotiff were written by real encoders (libtiff via Pillow, and tifffile); see docs/OFFLINE_MAP_DESIGN.md. */
class GeoTiffTest {
    private fun open(name: String): GeoTiff = GeoTiff.open(ArraySource(javaClass.getResource("/geotiff/$name")!!.readBytes()))
    private fun z(c: Int, r: Int): Float = (100 + 0.5 * c - 0.25 * r + 3 * sin(c / 5.0)).toFloat()
    private fun zi(c: Int, r: Int): Int = (z(c, r) * 10f).toInt()

    private fun assertGrid(t: GeoTiff, expect: (Int, Int) -> Double, tol: Double) {
        assertEquals(37, t.width); assertEquals(23, t.height)
        for (r in 0 until 23) for (c in 0 until 37) {
            val v = t.pixel(c, r)
            if (r == 5 && c == 7) assertTrue("nodata at (7,5) must be NaN, got $v", v.isNaN())
            else assertEquals("pixel ($c,$r)", expect(c, r), v.toDouble(), tol)
        }
    }

    @Test fun lzwWithFloatingPointPredictor() = open("lzw_pred3_f32.tif").use { assertGrid(it, { c, r -> z(c, r).toDouble() }, 1e-4) }
    @Test fun lzwWithoutPredictor() = open("lzw_pred1_f32.tif").use { assertGrid(it, { c, r -> z(c, r).toDouble() }, 1e-4) }
    @Test fun lzwWithHorizontalPredictorOnIntegers() = open("lzw_pred2_i16.tif").use { assertGrid(it, { c, r -> zi(c, r).toDouble() }, 1.01) }
    @Test fun deflateWithFloatingPointPredictor() = open("deflate_pred3_f32.tif").use { assertGrid(it, { c, r -> z(c, r).toDouble() }, 1e-4) }
    @Test fun tiledDeflate() = open("tiled_deflate_f32.tif").use { assertGrid(it, { c, r -> z(c, r).toDouble() }, 1e-4) }

    @Test fun bigTiffBigEndianStripsAndFeetAreConvertedToMetres() = open("strip_none_i16_feet_bigtiff.tif").use { t ->
        assertGrid(t, { c, r -> zi(c, r) * 0.3048 }, 0.31)
        assertTrue(t.verticalInfo, t.verticalInfo.contains("feet"))
    }

    @Test fun largeLzwStreamWithTableResets() = open("lzw_big_f32.tif").use { t ->
        assertEquals(300, t.width); assertEquals(200, t.height)
        for (r in 0 until 200 step 7) for (c in 0 until 300 step 3)
            assertEquals("($c,$r)", (sin(c * 0.37) * kotlin.math.cos(r * 0.21) * 50 + c * 0.1), t.pixel(c, r).toDouble(), 1e-4)
        assertEquals(6340, t.crs.epsg)          // NAD83(2011) / UTM 11N, as used by USGS 3DEP 1 m DEMs
        assertTrue(t.crs.datumNote!!.contains("NAD83"))
    }

    @Test fun utmPixelCentresBilinearAndBounds() = open("tiled_deflate_f32.tif").use { t ->
        assertEquals(32611, t.crs.epsg); assertTrue(t.verticalInfo.startsWith("NAVD88"))
        assertEquals(2.0, t.cellSizeM, 1e-9)
        // PixelIsArea: corner of pixel (0,0) at (500000, 4300000), 2 m pixels -> centre of (c, r) at (500001 + 2c, 4299999 - 2r)
        assertEquals(z(10, 3).toDouble(), t.sampleXY(500001.0 + 20, 4299999.0 - 6)!!, 1e-4)
        val mid = t.sampleXY(500001.0 + 21, 4299999.0 - 6)!!
        assertEquals((z(10, 3) + z(11, 3)) / 2.0, mid, 1e-4)
        assertNull("outside the raster", t.sampleXY(499000.0, 4299999.0))
        assertNull("touching nodata", t.sampleXY(500001.0 + 14.5, 4299999.0 - 10))
        val ll = Crs.fromEpsg(32611)!!.toLatLon(500001.0 + 20, 4299999.0 - 6)
        assertEquals(z(10, 3).toDouble(), t.sampleLatLon(ll.first, ll.second)!!, 1e-3)
        val b = t.boundsLatLon
        val sw = Crs.fromEpsg(32611)!!.toLatLon(500000.0, 4300000.0 - 46)
        assertEquals(sw.first, b[0], 1e-6); assertEquals(sw.second, b[1], 1e-6)
    }

    @Test fun geographicPixelIsPoint() = open("geographic_point.tif").use { t ->
        assertEquals(4269, t.crs.epsg); assertFalse(t.crs.projected)
        assertEquals(z(4, 3).toDouble(), t.sampleLatLon(38.5 - 0.0003, -120.5 + 0.0004)!!, 1e-4)
        assertTrue(t.verticalInfo.contains("not stated"))
        assertEquals(0.0001 * 111_320 * kotlin.math.cos(Math.toRadians(38.4989)), t.cellSizeM, 0.05)
    }

    @Test fun unsupportedCoordinateSystemIsRejectedWithAReason() {
        val e = assertThrows(GeoTiffException::class.java) { open("unsupported_crs.tif") }
        assertTrue(e.message!!, e.message!!.contains("EPSG:2227"))
    }

    @Test fun fileInOneHugeBlockIsRejectedWithAReason() {
        val bytes = javaClass.getResource("/geotiff/strip_none_i16_feet_bigtiff.tif")!!.readBytes()
        val e = assertThrows(GeoTiffException::class.java) { GeoTiff.open(ArraySource(bytes), maxBlockPixels = 10) }
        assertTrue(e.message!!, e.message!!.contains("one huge piece"))
    }

    @Test fun nonTiffIsRejected() {
        assertThrows(GeoTiffException::class.java) { GeoTiff.open(ArraySource(ByteArray(64) { 7 })) }
    }
}

package com.fieldsurvey.core

import kotlin.math.*

/** Where an elevation came from: shown next to every value so a 30 m SRTM number is never mistaken for 1 m LiDAR. */
data class ElevationSource(val id: String, val label: String, val resolutionM: Double, val verticalInfo: String, val surface: SurfaceKind)

/** Bare-earth (DTM) vs first-return surface (DSM: trees, buildings) vs unknown. Set by the user at import; never guessed. */
enum class SurfaceKind(val label: String) { BARE_EARTH("bare earth (DTM)"), SURFACE("surface (DSM)"), UNKNOWN("surface type not stated") }

data class ElevationSample(val elevationM: Double, val source: ElevationSource)

/** One elevation raster that can be sampled anywhere inside its lat/lon bounds. */
interface TerrainLayer {
    val source: ElevationSource
    /** (south, west, north, east) */
    val bounds: DoubleArray
    /** Elevation (m) at lat/lon; [stepM] is the ground spacing the caller needs, letting the layer read a coarser overview. */
    fun elevation(lat: Double, lon: Double, stepM: Double): Double?
}

class GeoTiffLayer(private val tiff: GeoTiff, override val source: ElevationSource) : TerrainLayer {
    override val bounds = tiff.boundsLatLon
    override fun elevation(lat: Double, lon: Double, stepM: Double): Double? {
        if (lat < bounds[0] || lat > bounds[2] || lon < bounds[1] || lon > bounds[3]) return null
        val lvl = if (stepM <= 0) 0 else tiff.levelFor(stepM)
        return tiff.sampleLatLon(lat, lon, lvl) ?: if (lvl != 0) tiff.sampleLatLon(lat, lon, 0) else null
    }
}

/** Adapter for the existing SRTM .hgt tiles (or anything implementing [ElevationModel]) as the lowest-priority fallback. */
class ModelLayer(private val model: ElevationModel, override val source: ElevationSource, override val bounds: DoubleArray = doubleArrayOf(-90.0, -180.0, 90.0, 180.0)) : TerrainLayer {
    override fun elevation(lat: Double, lon: Double, stepM: Double) = model.elevationMslM(lat, lon)
}

/**
 * Several overlapping elevation rasters. A query uses the highest-resolution layer that covers the point and has data there,
 * unless the user pinned a preferred layer. Implements [ElevationModel] so the crosshair target estimate uses LiDAR when it is available.
 */
class CompositeTerrain(layers: List<TerrainLayer>, preferredId: String? = null) : ElevationModel {
    val layers: List<TerrainLayer> = layers.sortedWith(compareBy<TerrainLayer>({ if (it.source.id == preferredId) 0 else 1 }, { it.source.resolutionM }))

    fun sample(lat: Double, lon: Double, stepM: Double = 0.0): ElevationSample? {
        for (l in layers) l.elevation(lat, lon, stepM)?.let { return ElevationSample(it, l.source) }
        return null
    }
    override fun elevationMslM(lat: Double, lon: Double): Double? = sample(lat, lon)?.elevationM
    fun covers(lat: Double, lon: Double) = layers.any { lat >= it.bounds[0] && lat <= it.bounds[2] && lon >= it.bounds[1] && lon <= it.bounds[3] }
}

enum class TerrainStyle(val label: String) {
    HILLSHADE("Hillshade"), MULTI_HILLSHADE("Multidirectional hillshade"), ELEVATION("Elevation colours"),
    SLOPE("Slope angle"), CONTOURS("Contours"), LOCAL_RELIEF("Local relief"),
}

data class TerrainParams(
    val azimuthDeg: Double = 315.0,
    val altitudeDeg: Double = 45.0,
    val exaggeration: Double = 1.0,
    /** Colour range for ELEVATION; null = derive from the tile (not seam-free, so the app passes the dataset range). */
    val minM: Double? = null, val maxM: Double? = null,
    /** Contour interval; null = automatic by zoom. */
    val contourM: Double? = null,
    /** Neighbourhood radius for LOCAL_RELIEF (elevation minus the local mean). */
    val reliefRadiusM: Double = 15.0,
    /** LOCAL_RELIEF colours saturate at +/- this many metres. */
    val reliefRangeM: Double = 1.0,
) {
    /** Stable key for tile caches: any change renders new tiles. */
    fun key(style: TerrainStyle) = when (style) {
        TerrainStyle.HILLSHADE -> "hs_${azimuthDeg.roundToInt()}_${altitudeDeg.roundToInt()}_${(exaggeration * 10).roundToInt()}"
        TerrainStyle.MULTI_HILLSHADE -> "mhs_${altitudeDeg.roundToInt()}_${(exaggeration * 10).roundToInt()}"
        TerrainStyle.ELEVATION -> "el_${minM?.roundToInt()}_${maxM?.roundToInt()}"
        TerrainStyle.SLOPE -> "sl"
        TerrainStyle.CONTOURS -> "ct_${contourM ?: "auto"}"
        TerrainStyle.LOCAL_RELIEF -> "lr_${reliefRadiusM.roundToInt()}_${(reliefRangeM * 10).roundToInt()}"
    }
}

object TerrainRender {
    const val SIZE = WebMercator.TILE

    fun autoContourInterval(mpp: Double): Double = when {
        mpp <= 0.6 -> 1.0; mpp <= 1.2 -> 2.0; mpp <= 3.0 -> 5.0; mpp <= 6.0 -> 10.0; mpp <= 12.0 -> 20.0; mpp <= 30.0 -> 50.0; mpp <= 60.0 -> 100.0; else -> 200.0
    }

    /**
     * Renders one 256 px XYZ tile as ARGB pixels; null when no layer has data anywhere in the tile.
     * Elevations are sampled at pixel centres (with a border, so neighbouring tiles join without seams) and gradients use the
     * true ground size of a Web Mercator pixel at that latitude.
     */
    fun tile(terrain: CompositeTerrain, z: Int, x: Int, y: Int, style: TerrainStyle, p: TerrainParams): IntArray? {
        val b = WebMercator.tileBounds(z, x, y)
        if (terrain.layers.none { it.bounds[0] <= b[2] && it.bounds[2] >= b[0] && it.bounds[1] <= b[3] && it.bounds[3] >= b[1] }) return null
        val midLat = (b[0] + b[2]) / 2
        val mpp = WebMercator.metresPerPixel(midLat, z.toDouble())
        val border = if (style == TerrainStyle.LOCAL_RELIEF) min(64, max(1, ceil(p.reliefRadiusM / mpp).toInt())) else 1
        val n = SIZE + 2 * border
        val grid = DoubleArray(n * n) { Double.NaN }
        val lats = DoubleArray(n) { i -> WebMercator.fromPixel(0.0, y * SIZE + i - border + 0.5, z).first }
        val lons = DoubleArray(n) { i -> WebMercator.fromPixel(x * SIZE + i - border + 0.5, 0.0, z).second }
        var any = false
        for (r in 0 until n) for (c in 0 until n) {
            val v = terrain.sample(lats[r], lons[c], mpp)?.elevationM
            if (v != null) { grid[r * n + c] = v; any = true }
        }
        if (!any) return null
        val out = IntArray(SIZE * SIZE)
        when (style) {
            TerrainStyle.HILLSHADE -> shade(grid, n, border, mpp, p, out, listOf(p.azimuthDeg))
            TerrainStyle.MULTI_HILLSHADE -> shade(grid, n, border, mpp, p, out, listOf(225.0, 270.0, 315.0, 360.0))
            TerrainStyle.SLOPE -> slope(grid, n, border, mpp, out)
            TerrainStyle.ELEVATION -> colour(grid, n, border, p, out)
            TerrainStyle.CONTOURS -> contours(grid, n, border, p.contourM ?: autoContourInterval(mpp), out)
            TerrainStyle.LOCAL_RELIEF -> relief(grid, n, border, mpp, p, out)
        }
        return out
    }

    /** dz/dEast and dz/dNorth (m/m) at grid cell (r, c) by central differences; null at nodata. */
    private inline fun gradient(g: DoubleArray, n: Int, r: Int, c: Int, mpp: Double, f: (Double, Double) -> Unit) {
        val l = g[r * n + c - 1]; val rr = g[r * n + c + 1]; val u = g[(r - 1) * n + c]; val d = g[(r + 1) * n + c]
        val ctr = g[r * n + c]
        if (ctr.isNaN()) return
        // fall back to one-sided differences at nodata edges
        val dzdx = when { !l.isNaN() && !rr.isNaN() -> (rr - l) / (2 * mpp); !rr.isNaN() -> (rr - ctr) / mpp; !l.isNaN() -> (ctr - l) / mpp; else -> 0.0 }
        val dzdy = when { !u.isNaN() && !d.isNaN() -> (u - d) / (2 * mpp); !u.isNaN() -> (u - ctr) / mpp; !d.isNaN() -> (ctr - d) / mpp; else -> 0.0 }   // rows go south: north = up
        f(dzdx, dzdy)
    }

    /** Lambertian hillshade: brightness = surface normal . light direction (azimuth clockwise from north). Several azimuths are averaged. */
    private fun shade(g: DoubleArray, n: Int, b: Int, mpp: Double, p: TerrainParams, out: IntArray, azimuths: List<Double>) {
        val alt = p.altitudeDeg * PI / 180
        val lights = azimuths.map { az -> val a = az * PI / 180; doubleArrayOf(sin(a) * cos(alt), cos(a) * cos(alt), sin(alt)) }
        for (r in 0 until SIZE) for (c in 0 until SIZE) {
            var px = 0
            gradient(g, n, r + b, c + b, mpp) { gx, gy ->
                val nx = -gx * p.exaggeration; val ny = -gy * p.exaggeration; val len = sqrt(nx * nx + ny * ny + 1)
                var s = 0.0
                for (l in lights) s += max(0.0, (nx * l[0] + ny * l[1] + l[2]) / len)
                val v = (255 * s / lights.size).roundToInt().coerceIn(0, 255)
                px = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
            }
            out[r * SIZE + c] = px
        }
    }

    private fun lerpColour(stops: List<Pair<Double, Int>>, t: Double, alpha: Int = 255): Int {
        val x = t.coerceIn(stops.first().first, stops.last().first)
        var i = 0; while (i < stops.size - 2 && x > stops[i + 1].first) i++
        val (t0, c0) = stops[i]; val (t1, c1) = stops[i + 1]
        val f = if (t1 == t0) 0.0 else (x - t0) / (t1 - t0)
        fun ch(sh: Int) = (((c0 shr sh) and 0xFF) * (1 - f) + ((c1 shr sh) and 0xFF) * f).roundToInt()
        return (alpha shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    private val HYPSO = listOf(0.0 to 0x2E7D32, 0.25 to 0x9CCC65, 0.5 to 0xFFF176, 0.75 to 0xA1887F, 1.0 to 0xFAFAFA)
    private val SLOPE_STOPS = listOf(0.0 to 0x1B5E20, 10.0 to 0x8BC34A, 20.0 to 0xFFEB3B, 30.0 to 0xFF9800, 40.0 to 0xE53935, 60.0 to 0x4A148C)
    private val RELIEF = listOf(-1.0 to 0x0D47A1, -0.5 to 0x64B5F6, 0.0 to 0xF5F5F5, 0.5 to 0xFF8A65, 1.0 to 0xB71C1C)

    private fun colour(g: DoubleArray, n: Int, b: Int, p: TerrainParams, out: IntArray) {
        var lo = p.minM; var hi = p.maxM
        if (lo == null || hi == null) { val v = g.filter { !it.isNaN() }; lo = v.minOrNull() ?: 0.0; hi = v.maxOrNull() ?: 1.0 }
        val span = max(1e-6, hi - lo)
        for (r in 0 until SIZE) for (c in 0 until SIZE) {
            val v = g[(r + b) * n + c + b]
            out[r * SIZE + c] = if (v.isNaN()) 0 else lerpColour(HYPSO, (v - lo) / span)
        }
    }

    /** Slope in degrees, coloured green (flat) through red (>= 40 degrees). */
    fun slopeDeg(gx: Double, gy: Double) = atan(sqrt(gx * gx + gy * gy)) * 180 / PI

    private fun slope(g: DoubleArray, n: Int, b: Int, mpp: Double, out: IntArray) {
        for (r in 0 until SIZE) for (c in 0 until SIZE) {
            var px = 0
            gradient(g, n, r + b, c + b, mpp) { gx, gy -> px = lerpColour(SLOPE_STOPS, slopeDeg(gx, gy)) }
            out[r * SIZE + c] = px
        }
    }

    /** One-pixel lines where the elevation crosses a multiple of the interval; every 5th line (index contour) is darker. */
    private fun contours(g: DoubleArray, n: Int, b: Int, interval: Double, out: IntArray) {
        val minor = (0xD0 shl 24) or 0x6D4C41; val index = (0xFF shl 24) or 0x3E2723
        for (r in 0 until SIZE) for (c in 0 until SIZE) {
            val v = g[(r + b) * n + c + b]; if (v.isNaN()) continue
            val k = floor(v / interval)
            var line = 0
            for ((dr, dc) in arrayOf(0 to 1, 1 to 0)) {
                val w = g[(r + b + dr) * n + c + b + dc]; if (w.isNaN()) continue
                val kw = floor(w / interval)
                if (kw != k) {
                    val crossed = max(k, kw)          // the contour level between the two pixels
                    line = if (((crossed % 5) + 5) % 5 == 0.0) index else if (line == 0) minor else line
                }
            }
            out[r * SIZE + c] = line
        }
    }

    /** Local relief model: elevation minus the mean within [TerrainParams.reliefRadiusM]; shows ditches, berms and pits that hillshade hides. */
    private fun relief(g: DoubleArray, n: Int, b: Int, mpp: Double, p: TerrainParams, out: IntArray) {
        // integral images of value and count (nodata excluded)
        val s = DoubleArray((n + 1) * (n + 1)); val k = IntArray((n + 1) * (n + 1))
        for (r in 0 until n) { var rs = 0.0; var rk = 0
            for (c in 0 until n) { val v = g[r * n + c]; if (!v.isNaN()) { rs += v; rk++ }
                s[(r + 1) * (n + 1) + c + 1] = s[r * (n + 1) + c + 1] + rs; k[(r + 1) * (n + 1) + c + 1] = k[r * (n + 1) + c + 1] + rk } }
        val rad = b
        for (r in 0 until SIZE) for (c in 0 until SIZE) {
            val v = g[(r + b) * n + c + b]; if (v.isNaN()) { out[r * SIZE + c] = 0; continue }
            val r0 = r + b - rad; val r1 = r + b + rad + 1; val c0 = c + b - rad; val c1 = c + b + rad + 1
            val sum = s[r1 * (n + 1) + c1] - s[r0 * (n + 1) + c1] - s[r1 * (n + 1) + c0] + s[r0 * (n + 1) + c0]
            val cnt = k[r1 * (n + 1) + c1] - k[r0 * (n + 1) + c1] - k[r1 * (n + 1) + c0] + k[r0 * (n + 1) + c0]
            val d = v - sum / max(1, cnt)
            out[r * SIZE + c] = lerpColour(RELIEF, d / max(0.05, p.reliefRangeM), 220)
        }
    }

    /** Neighbourhood radius actually used for LOCAL_RELIEF at this pixel size (bounded so a tile stays affordable). */
    fun effectiveReliefRadiusM(p: TerrainParams, mpp: Double) = min(64, max(1, ceil(p.reliefRadiusM / mpp).toInt())) * mpp
}

data class ProfileSample(val distanceM: Double, val lat: Double, val lon: Double, val elevationM: Double?, val source: ElevationSource?)

data class TerrainProfile(
    val samples: List<ProfileSample>,
    val lengthM: Double,
    val startM: Double?, val endM: Double?,
    val minM: Double?, val maxM: Double?,
    /** Sum of rises and drops along the profile (sample-to-sample). */
    val climbM: Double, val descentM: Double,
    /** Steepest sample-to-sample slope and the overall grade start-to-end, degrees. */
    val maxSlopeDeg: Double?, val overallSlopeDeg: Double?,
    /** Samples with no elevation data (the profile has holes there; nothing is interpolated across them). */
    val missing: Int,
    /** Coarsest source used anywhere along the line: the profile is no more detailed than this. */
    val coarsestResolutionM: Double?,
)

object TerrainProfiles {
    /** Elevation profile from A to B at roughly the finest source resolution (at most [maxSamples] points). */
    fun profile(t: CompositeTerrain, lat1: Double, lon1: Double, lat2: Double, lon2: Double, maxSamples: Int = 512): TerrainProfile {
        val (len, brg) = Geo.distanceBearing(lat1, lon1, lat2, lon2)
        val finest = t.sample(lat1, lon1)?.source?.resolutionM ?: t.sample(lat2, lon2)?.source?.resolutionM ?: 30.0
        val n = (len / max(0.5, finest)).roundToInt().coerceIn(2, maxSamples)
        val samples = (0..n).map { i ->
            val d = len * i / n
            val (la, lo) = if (i == 0) lat1 to lon1 else if (i == n) lat2 to lon2 else Geo.destination(lat1, lon1, brg, d)
            val s = t.sample(la, lo)
            ProfileSample(d, la, lo, s?.elevationM, s?.source)
        }
        var climb = 0.0; var desc = 0.0; var maxSl: Double? = null
        for (i in 1 until samples.size) {
            val a = samples[i - 1].elevationM ?: continue; val b = samples[i].elevationM ?: continue
            val dz = b - a; if (dz > 0) climb += dz else desc -= dz
            val run = samples[i].distanceM - samples[i - 1].distanceM
            if (run > 0) { val sl = atan(abs(dz) / run) * 180 / PI; maxSl = max(maxSl ?: 0.0, sl) }
        }
        val el = samples.mapNotNull { it.elevationM }
        val start = samples.first().elevationM; val end = samples.last().elevationM
        return TerrainProfile(samples, len, start, end, el.minOrNull(), el.maxOrNull(), climb, desc, maxSl,
            if (start != null && end != null && len > 0) atan((end - start) / len) * 180 / PI else null,
            samples.count { it.elevationM == null }, samples.mapNotNull { it.source?.resolutionM }.maxOrNull())
    }
}

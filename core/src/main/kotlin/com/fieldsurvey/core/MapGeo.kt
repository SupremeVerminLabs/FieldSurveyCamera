package com.fieldsurvey.core

import kotlin.math.*

/** Web Mercator (EPSG:3857) tile/pixel maths for 256-px XYZ tiles, as used by MapLibre. */
object WebMercator {
    const val TILE = 256
    private const val R = 6_378_137.0
    const val MAX_LAT = 85.05112878

    /** World pixel coordinates at [zoom] (0..256*2^z). */
    fun toPixel(lat: Double, lon: Double, zoom: Int): Pair<Double, Double> {
        val n = TILE * 2.0.pow(zoom)
        val la = lat.coerceIn(-MAX_LAT, MAX_LAT) * PI / 180
        return Pair((lon + 180.0) / 360.0 * n, (1 - ln(tan(la) + 1 / cos(la)) / PI) / 2 * n)
    }

    fun fromPixel(px: Double, py: Double, zoom: Int): Pair<Double, Double> {
        val n = TILE * 2.0.pow(zoom)
        val lon = px / n * 360.0 - 180.0
        val lat = atan(sinh(PI * (1 - 2 * py / n))) * 180 / PI
        return Pair(lat, lon)
    }

    /** Ground metres per pixel at [lat] and [zoom]. */
    fun metresPerPixel(lat: Double, zoom: Double): Double = cos(lat * PI / 180) * 2 * PI * R / (TILE * 2.0.pow(zoom))

    /** Bounds of tile z/x/y as (south, west, north, east). */
    fun tileBounds(z: Int, x: Int, y: Int): DoubleArray {
        val (n, w) = fromPixel(x * TILE.toDouble(), y * TILE.toDouble(), z)
        val (s, e) = fromPixel((x + 1) * TILE.toDouble(), (y + 1) * TILE.toDouble(), z)
        return doubleArrayOf(s, w, n, e)
    }

    /** Smallest zoom whose pixel is no larger than [cellM] at [lat]: zooming past it only magnifies, it adds no detail. */
    fun nativeZoom(cellM: Double, lat: Double): Int {
        val z = log2(cos(lat * PI / 180) * 2 * PI * R / (TILE * cellM))
        return ceil(z).toInt().coerceIn(0, 22)
    }
}

/**
 * Transverse Mercator on the GRS80/WGS84 ellipsoid, Krüger series to n^6 (Karney 2011): sub-millimetre within a UTM zone.
 * Verified against an independent Snyder (USGS PP 1395) implementation and the published UTM of the White House (18N 323394 E 4307395 N).
 */
class TransverseMercator(private val lon0Deg: Double, private val k0: Double = 0.9996, private val falseEasting: Double = 500_000.0, private val falseNorthing: Double = 0.0,
                         a: Double = 6_378_137.0, f: Double = 1 / 298.257223563) {
    private val e = sqrt(f * (2 - f))
    private val bigA: Double
    private val alpha: DoubleArray
    private val beta: DoubleArray
    init {
        val n = f / (2 - f); val n2 = n * n; val n3 = n2 * n; val n4 = n3 * n; val n5 = n4 * n; val n6 = n5 * n
        bigA = a / (1 + n) * (1 + n2 / 4 + n4 / 64 + n6 / 256)
        alpha = doubleArrayOf(
            n / 2 - 2 * n2 / 3 + 5 * n3 / 16 + 41 * n4 / 180 - 127 * n5 / 288 + 7891 * n6 / 37800,
            13 * n2 / 48 - 3 * n3 / 5 + 557 * n4 / 1440 + 281 * n5 / 630 - 1983433 * n6 / 1935360,
            61 * n3 / 240 - 103 * n4 / 140 + 15061 * n5 / 26880 + 167603 * n6 / 181440,
            49561 * n4 / 161280 - 179 * n5 / 168 + 6601661 * n6 / 7257600,
            34729 * n5 / 80640 - 3418889 * n6 / 1995840,
            212378941 * n6 / 319334400)
        beta = doubleArrayOf(
            n / 2 - 2 * n2 / 3 + 37 * n3 / 96 - n4 / 360 - 81 * n5 / 512 + 96199 * n6 / 604800,
            n2 / 48 + n3 / 15 - 437 * n4 / 1440 + 46 * n5 / 105 - 1118711 * n6 / 3870720,
            17 * n3 / 480 - 37 * n4 / 840 - 209 * n5 / 4480 + 5569 * n6 / 90720,
            4397 * n4 / 161280 - 11 * n5 / 504 - 830251 * n6 / 7257600,
            4583 * n5 / 161280 - 108847 * n6 / 3991680,
            20648693 * n6 / 638668800)
    }

    /** (lat, lon) degrees -> (easting, northing) metres. */
    fun forward(latDeg: Double, lonDeg: Double): Pair<Double, Double> {
        val phi = latDeg * PI / 180
        var dl = lonDeg - lon0Deg
        if (dl > 180) dl -= 360; if (dl < -180) dl += 360
        val lam = dl * PI / 180
        val s = sin(phi)
        val t = sinh(atanh(s) - e * atanh(e * s))
        val xi0 = atan2(t, cos(lam)); val eta0 = atanh(sin(lam) / sqrt(1 + t * t))
        var xi = xi0; var eta = eta0
        for (j in 1..6) { xi += alpha[j - 1] * sin(2 * j * xi0) * cosh(2 * j * eta0); eta += alpha[j - 1] * cos(2 * j * xi0) * sinh(2 * j * eta0) }
        return Pair(falseEasting + k0 * bigA * eta, falseNorthing + k0 * bigA * xi)
    }

    /** (easting, northing) metres -> (lat, lon) degrees. */
    fun inverse(easting: Double, northing: Double): Pair<Double, Double> {
        val eta = (easting - falseEasting) / (k0 * bigA); val xi = (northing - falseNorthing) / (k0 * bigA)
        var xi0 = xi; var eta0 = eta
        for (j in 1..6) { xi0 -= beta[j - 1] * sin(2 * j * xi) * cosh(2 * j * eta); eta0 -= beta[j - 1] * cos(2 * j * xi) * sinh(2 * j * eta) }
        val tau0 = sin(xi0) / sqrt(sinh(eta0).pow(2) + cos(xi0).pow(2))
        val lam = atan2(sinh(eta0), cos(xi0))
        var ti = tau0
        val e2 = e * e
        repeat(10) {
            val si = sinh(e * atanh(e * ti / sqrt(1 + ti * ti)))
            val tip = ti * sqrt(1 + si * si) - si * sqrt(1 + ti * ti)
            val d = (tau0 - tip) / sqrt(1 + tip * tip) * (1 + (1 - e2) * ti * ti) / ((1 - e2) * sqrt(1 + ti * ti))
            ti += d
            if (abs(d) < 1e-14) return Pair(atan(ti) * 180 / PI, normLon(lon0Deg + lam * 180 / PI))
        }
        return Pair(atan(ti) * 180 / PI, normLon(lon0Deg + lam * 180 / PI))
    }

    private fun normLon(l: Double) = ((l + 540.0) % 360.0) - 180.0
}

/**
 * A horizontal coordinate system this app can place correctly. Anything else is REJECTED with a message:
 * a dataset is never drawn in the wrong place.
 *
 * NAD83 and WGS84 are treated as the same datum (they differ by roughly 1-2 m in the contiguous US today); the dataset info says so.
 */
sealed class Crs(val epsg: Int, val label: String, val datumNote: String?) {
    abstract fun toLatLon(x: Double, y: Double): Pair<Double, Double>
    abstract fun fromLatLon(lat: Double, lon: Double): Pair<Double, Double>
    /** True when x/y are metres (projected); false for degrees. */
    abstract val projected: Boolean

    class Geographic(epsg: Int, label: String, datumNote: String?) : Crs(epsg, label, datumNote) {
        override val projected = false
        override fun toLatLon(x: Double, y: Double) = Pair(y, x)
        override fun fromLatLon(lat: Double, lon: Double) = Pair(lon, lat)
    }

    class Utm(epsg: Int, val zone: Int, val south: Boolean, datum: String, datumNote: String?) :
        Crs(epsg, "$datum / UTM zone $zone${if (south) "S" else "N"} (EPSG:$epsg)", datumNote) {
        override val projected = true
        private val tm = TransverseMercator(-183.0 + 6 * zone, falseNorthing = if (south) 10_000_000.0 else 0.0)
        override fun toLatLon(x: Double, y: Double) = tm.inverse(x, y)
        override fun fromLatLon(lat: Double, lon: Double) = tm.forward(lat, lon)
    }

    companion object {
        const val NAD83_NOTE = "NAD83 treated as WGS84 (about 1-2 m apart in the contiguous US)"

        /** Supported EPSG codes; null when unsupported (caller reports it, never guesses). */
        fun fromEpsg(code: Int): Crs? = when (code) {
            4326 -> Geographic(4326, "WGS 84 geographic (EPSG:4326)", null)
            4269 -> Geographic(4269, "NAD83 geographic (EPSG:4269)", NAD83_NOTE)
            6318 -> Geographic(6318, "NAD83(2011) geographic (EPSG:6318)", NAD83_NOTE)
            4759 -> Geographic(4759, "NAD83(NSRS2007) geographic (EPSG:4759)", NAD83_NOTE)
            in 32601..32660 -> Utm(code, code - 32600, false, "WGS 84", null)
            in 32701..32760 -> Utm(code, code - 32700, true, "WGS 84", null)
            in 26901..26923 -> Utm(code, code - 26900, false, "NAD83", NAD83_NOTE)
            // NAD83(2011) UTM: 6328 = zone 59N, 6329 = 60N, 6330..6348 = zones 1N..19N (used by recent USGS 3DEP 1 m DEMs)
            6328 -> Utm(code, 59, false, "NAD83(2011)", NAD83_NOTE)
            6329 -> Utm(code, 60, false, "NAD83(2011)", NAD83_NOTE)
            in 6330..6348 -> Utm(code, code - 6329, false, "NAD83(2011)", NAD83_NOTE)
            // NAD83(HARN) / NAD83(NSRS2007) UTM zones 10-19 are less common; added on demand
            else -> null
        }
    }
}

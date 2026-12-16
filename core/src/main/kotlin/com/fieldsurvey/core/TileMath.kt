package com.fieldsurvey.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan

/** Web Mercator tile numbers (the z/x/y scheme map tile services use, y counted from the north). */
object TileMath {
    private const val MAX_LAT = 85.05112878

    fun x(lon: Double, z: Int): Int { val n = 1 shl z; return floor((lon + 180.0) / 360.0 * n).toInt().coerceIn(0, n - 1) }

    fun y(lat: Double, z: Int): Int {
        val n = 1 shl z; val r = Math.toRadians(lat.coerceIn(-MAX_LAT, MAX_LAT))
        return floor((1.0 - ln(tan(r) + 1.0 / cos(r)) / PI) / 2.0 * n).toInt().coerceIn(0, n - 1)
    }

    /** Number of tiles covering the box (south, west, north, east in degrees) at zooms [zMin]..[zMax]. */
    fun count(s: Double, w: Double, n: Double, e: Double, zMin: Int, zMax: Int): Long =
        (zMin..zMax).sumOf { z -> (x(e, z) - x(w, z) + 1).toLong() * (y(s, z) - y(n, z) + 1) }

    /** Every tile covering the box at zooms [zMin]..[zMax], coarsest first. */
    fun tiles(s: Double, w: Double, n: Double, e: Double, zMin: Int, zMax: Int): Sequence<Triple<Int, Int, Int>> = sequence {
        for (z in zMin..zMax) for (x in x(w, z)..x(e, z)) for (y in y(n, z)..y(s, z)) yield(Triple(z, x, y))
    }

    /** The tile's box in Web Mercator metres (EPSG:3857), as west, south, east, north. */
    fun bbox3857(z: Int, x: Int, y: Int): DoubleArray {
        val half = PI * 6378137.0; val size = 2 * half / (1 shl z)
        return doubleArrayOf(-half + x * size, half - (y + 1) * size, -half + (x + 1) * size, half - y * size)
    }
}

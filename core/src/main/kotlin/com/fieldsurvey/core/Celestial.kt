package com.fieldsurvey.core

import kotlin.math.*

/**
 * Offline sky positions of the Sun, Moon and naked-eye planets from the clock and the GPS fix. Nothing is stored or fetched:
 * every value is CALCULATED, never measured, and is labelled that way wherever it is shown.
 *
 * Accuracy (checked against published examples, see CelestialTest): Sun ~0.01°, Moon ~0.05° after topocentric parallax,
 * planets within roughly 0.5°. Atmospheric refraction is not applied (up to ~0.5° near the horizon). True azimuth, clockwise from true north.
 */
data class SkyBody(val name: String, val azimuthDeg: Double, val elevationDeg: Double, val kind: Kind) {
    enum class Kind { SUN, MOON, PLANET }
    val aboveHorizon: Boolean get() = elevationDeg > 0.0
}

object Celestial {
    private const val D2R = PI / 180.0
    private fun norm360(x: Double): Double { val r = x % 360.0; return if (r < 0) r + 360.0 else r }

    fun julianDay(epochMs: Long): Double = epochMs / 86_400_000.0 + 2_440_587.5

    /** All bodies for the given instant and observer (latitude/longitude in degrees, east-positive longitude). */
    fun positions(epochMs: Long, latDeg: Double, lonDeg: Double, includePlanets: Boolean = true): List<SkyBody> {
        val jd = julianDay(epochMs)
        val out = ArrayList<SkyBody>()
        out += sun(jd, latDeg, lonDeg)
        out += moon(jd, latDeg, lonDeg)
        if (includePlanets) for (p in PLANETS) out += planet(p, jd, latDeg, lonDeg)
        return out
    }

    // ---- Sun (Meeus ch.25, apparent) --------------------------------------------------------------------------------
    internal fun sunEquatorial(jd: Double): Pair<Double, Double> {
        val t = (jd - 2_451_545.0) / 36_525.0
        val l0 = 280.46646 + 36000.76983 * t
        val m = (357.52911 + 35999.05029 * t) * D2R
        val c = (1.914602 - 0.004817 * t) * sin(m) + (0.019993 - 0.000101 * t) * sin(2 * m) + 0.000289 * sin(3 * m)
        val om = (125.04 - 1934.136 * t) * D2R
        val lam = (l0 + c - 0.00569 - 0.00478 * sin(om)) * D2R
        val eps = (23.439291 - 0.0130042 * t + 0.00256 * cos(om)) * D2R
        return eclipticToEquatorial(lam, 0.0, eps)
    }

    private fun sun(jd: Double, lat: Double, lon: Double): SkyBody {
        val (ra, dec) = sunEquatorial(jd)
        val (az, el) = altAz(ra, dec, jd, lat, lon)
        return SkyBody("Sun", az, el, SkyBody.Kind.SUN)
    }

    // ---- Moon (Meeus ch.47, main periodic terms; ~0.001° vs the book's worked example) ------------------------------
    // rows: D, M, M', F, longitude (1e-6 deg), distance (1e-3 km) for the first block; latitude rows are separate.
    private val MOON_LON = arrayOf(
        intArrayOf(0, 0, 1, 0, 6288774), intArrayOf(2, 0, -1, 0, 1274027), intArrayOf(2, 0, 0, 0, 658314), intArrayOf(0, 0, 2, 0, 213618),
        intArrayOf(0, 1, 0, 0, -185116), intArrayOf(0, 0, 0, 2, -114332), intArrayOf(2, 0, -2, 0, 58793), intArrayOf(2, -1, -1, 0, 57066),
        intArrayOf(2, 0, 1, 0, 53322), intArrayOf(2, -1, 0, 0, 45758), intArrayOf(0, 1, -1, 0, -40923), intArrayOf(1, 0, 0, 0, -34720),
        intArrayOf(0, 1, 1, 0, -30383), intArrayOf(2, 0, 0, -2, 15327), intArrayOf(0, 0, 1, 2, -12528), intArrayOf(0, 0, 1, -2, 10980),
        intArrayOf(4, 0, -1, 0, 10675), intArrayOf(0, 0, 3, 0, 10034), intArrayOf(4, 0, -2, 0, 8548), intArrayOf(2, 1, -1, 0, -7888),
        intArrayOf(2, 1, 0, 0, -6766), intArrayOf(1, 0, -1, 0, -5163), intArrayOf(1, 1, 0, 0, 4987), intArrayOf(2, -1, 1, 0, 4036),
        intArrayOf(2, 0, 2, 0, 3994), intArrayOf(4, 0, 0, 0, 3861), intArrayOf(2, 0, -3, 0, 3665), intArrayOf(0, 1, -2, 0, -2689),
        intArrayOf(2, 0, -1, 2, -2602), intArrayOf(2, -1, -2, 0, 2390), intArrayOf(1, 0, 1, 0, -2348), intArrayOf(2, -2, 0, 0, 2236),
        intArrayOf(0, 1, 2, 0, -2120), intArrayOf(0, 2, 0, 0, -2069), intArrayOf(2, -2, -1, 0, 2048), intArrayOf(2, 0, 1, -2, -1773),
        intArrayOf(2, 0, 0, 2, -1595), intArrayOf(4, -1, -1, 0, 1215), intArrayOf(0, 0, 2, 2, -1110), intArrayOf(3, 0, -1, 0, -892),
        intArrayOf(2, 1, 1, 0, -810), intArrayOf(4, -1, -2, 0, 759), intArrayOf(0, 2, -1, 0, -713), intArrayOf(2, 2, -1, 0, -700),
        intArrayOf(2, 1, -2, 0, 691), intArrayOf(2, -1, 0, -2, 596), intArrayOf(4, 0, 1, 0, 549), intArrayOf(0, 0, 4, 0, 537),
        intArrayOf(4, -1, 0, 0, 520), intArrayOf(1, 0, -2, 0, -487))
    private val MOON_LAT = arrayOf(
        intArrayOf(0, 0, 0, 1, 5128122), intArrayOf(0, 0, 1, 1, 280602), intArrayOf(0, 0, 1, -1, 277693), intArrayOf(2, 0, 0, -1, 173237),
        intArrayOf(2, 0, -1, 1, 55413), intArrayOf(2, 0, -1, -1, 46271), intArrayOf(2, 0, 0, 1, 32573), intArrayOf(0, 0, 2, 1, 17198),
        intArrayOf(2, 0, 1, -1, 9266), intArrayOf(0, 0, 2, -1, 8822), intArrayOf(2, -1, 0, -1, 8216), intArrayOf(2, 0, -2, -1, 4324),
        intArrayOf(2, 0, 1, 1, 4200), intArrayOf(2, 1, 0, -1, -3359), intArrayOf(2, -1, -1, 1, 2463), intArrayOf(2, -1, 0, 1, 2211),
        intArrayOf(2, -1, -1, -1, 2065), intArrayOf(0, 1, -1, -1, -1870), intArrayOf(4, 0, -1, -1, 1828), intArrayOf(0, 1, 0, 1, -1794),
        intArrayOf(0, 0, 0, 3, -1749), intArrayOf(0, 1, -1, 1, -1565), intArrayOf(1, 0, 0, 1, -1491), intArrayOf(0, 1, 1, 1, -1475),
        intArrayOf(0, 1, 1, -1, -1410), intArrayOf(0, 1, 0, -1, -1344), intArrayOf(1, 0, 0, -1, -1335), intArrayOf(0, 0, 3, 1, 1107),
        intArrayOf(4, 0, 0, -1, 1021), intArrayOf(4, 0, -1, 1, 833))
    private val MOON_DIST = arrayOf(
        intArrayOf(0, 0, 1, 0, -20905355), intArrayOf(2, 0, -1, 0, -3699111), intArrayOf(2, 0, 0, 0, -2955968), intArrayOf(0, 0, 2, 0, -569925),
        intArrayOf(0, 1, 0, 0, 48888), intArrayOf(0, 0, 0, 2, -3149), intArrayOf(2, 0, -2, 0, 246158), intArrayOf(2, -1, -1, 0, -152138),
        intArrayOf(2, 0, 1, 0, -170733), intArrayOf(2, -1, 0, 0, -204586), intArrayOf(0, 1, -1, 0, -129620), intArrayOf(1, 0, 0, 0, 108743),
        intArrayOf(0, 1, 1, 0, 104755), intArrayOf(2, 0, 0, -2, 10321), intArrayOf(0, 0, 1, -2, 79661), intArrayOf(4, 0, -1, 0, -34782),
        intArrayOf(0, 0, 3, 0, -23210), intArrayOf(4, 0, -2, 0, -21636), intArrayOf(2, 1, -1, 0, 24208), intArrayOf(2, 1, 0, 0, 30824),
        intArrayOf(1, 0, -1, 0, -8379), intArrayOf(1, 1, 0, 0, -16675), intArrayOf(2, -1, 1, 0, -12831), intArrayOf(2, 0, 2, 0, -10445),
        intArrayOf(4, 0, 0, 0, -11650), intArrayOf(2, 0, -3, 0, 14403))

    /** Geocentric ecliptic longitude/latitude (degrees, of date) and distance (km). */
    internal fun moonEcliptic(jd: Double): Triple<Double, Double, Double> {
        val t = (jd - 2_451_545.0) / 36_525.0
        val lp = 218.3164477 + 481267.88123421 * t
        val d = 297.8501921 + 445267.1114034 * t
        val m = 357.5291092 + 35999.0502909 * t
        val mp = 134.9633964 + 477198.8675055 * t
        val f = 93.2720950 + 483202.0175233 * t
        val e = 1 - 0.002516 * t - 0.0000074 * t * t
        fun sum(tab: Array<IntArray>, trig: (Double) -> Double): Double {
            var s = 0.0
            for (r in tab) {
                val arg = (r[0] * d + r[1] * m + r[2] * mp + r[3] * f) * D2R
                s += r[4] * e.pow(abs(r[1])) * trig(arg)
            }
            return s
        }
        var sl = sum(MOON_LON, ::sin); var sb = sum(MOON_LAT, ::sin); val sr = sum(MOON_DIST, ::cos)
        val a1 = (119.75 + 131.849 * t) * D2R; val a2 = (53.09 + 479264.290 * t) * D2R; val a3 = (313.45 + 481266.484 * t) * D2R
        sl += 3958 * sin(a1) + 1962 * sin((lp - f) * D2R) + 318 * sin(a2)
        sb += -2235 * sin(lp * D2R) + 382 * sin(a3) + 175 * sin(a1 - f * D2R) + 175 * sin(a1 + f * D2R) +
            127 * sin((lp - mp) * D2R) - 115 * sin((lp + mp) * D2R)
        return Triple(norm360(lp + sl / 1e6), sb / 1e6, 385000.56 + sr / 1000.0)
    }

    private fun moon(jd: Double, lat: Double, lon: Double): SkyBody {
        val (l, b, r) = moonEcliptic(jd)
        val t = (jd - 2_451_545.0) / 36_525.0
        val eps = (23.439291 - 0.0130042 * t) * D2R
        val (ra, dec) = eclipticToEquatorial(l * D2R, b * D2R, eps)
        val (az, elGeo) = altAz(ra, dec, jd, lat, lon)
        // topocentric parallax: the Moon is close enough to shift by up to ~1° against the stars
        val parallaxDeg = asin(6378.14 / r) / D2R
        return SkyBody("Moon", az, elGeo - parallaxDeg * cos(elGeo * D2R), SkyBody.Kind.MOON)
    }

    // ---- Planets: JPL approximate Keplerian elements, valid 1800-2050 (a AU, e, I deg, L deg, long.peri deg, long.node deg; value + rate/century)
    private class Elements(val name: String, val v: DoubleArray)
    private val PLANETS = listOf(
        Elements("Mercury", doubleArrayOf(0.38709927, 0.00000037, 0.20563593, 0.00001906, 7.00497902, -0.00594749, 252.25032350, 149472.67411175, 77.45779628, 0.16047689, 48.33076593, -0.12534081)),
        Elements("Venus", doubleArrayOf(0.72333566, 0.00000390, 0.00677672, -0.00004107, 3.39467605, -0.00078890, 181.97909950, 58517.81538729, 131.60246718, 0.00268329, 76.67984255, -0.27769418)),
        Elements("Mars", doubleArrayOf(1.52371034, 0.00001847, 0.09339410, 0.00007882, 1.84969142, -0.00813131, -4.55343205, 19140.30268499, -23.94362959, 0.44441088, 49.55953891, -0.29257343)),
        Elements("Jupiter", doubleArrayOf(5.20288700, -0.00011607, 0.04838624, -0.00013253, 1.30439695, -0.00183714, 34.39644051, 3034.74612775, 14.72847983, 0.21252668, 100.47390909, 0.20469106)),
        Elements("Saturn", doubleArrayOf(9.53667594, -0.00125060, 0.05386179, -0.00050991, 2.48599187, 0.00193609, 49.95424423, 1222.49362201, 92.59887831, -0.41897216, 113.66242448, -0.28867794)))
    private val EARTH = Elements("Earth", doubleArrayOf(1.00000261, 0.00000562, 0.01671123, -0.00004392, -0.00001531, -0.01294668, 100.46457166, 35999.37244981, 102.93768193, 0.32327364, 0.0, 0.0))

    private fun helio(p: Elements, t: Double): DoubleArray {
        val v = p.v
        val a = v[0] + v[1] * t; val e = v[2] + v[3] * t; val inc = (v[4] + v[5] * t) * D2R
        val l = v[6] + v[7] * t; val w = v[8] + v[9] * t; val node = (v[10] + v[11] * t) * D2R
        val mDeg = ((l - w + 180.0) % 360.0 + 360.0) % 360.0 - 180.0
        val mean = mDeg * D2R
        var ea = mean + e * sin(mean)
        repeat(8) { ea -= (ea - e * sin(ea) - mean) / (1 - e * cos(ea)) }
        val xp = a * (cos(ea) - e); val yp = a * sqrt(1 - e * e) * sin(ea)
        val om = w * D2R - node
        val x = (cos(om) * cos(node) - sin(om) * sin(node) * cos(inc)) * xp + (-sin(om) * cos(node) - cos(om) * sin(node) * cos(inc)) * yp
        val y = (cos(om) * sin(node) + sin(om) * cos(node) * cos(inc)) * xp + (-sin(om) * sin(node) + cos(om) * cos(node) * cos(inc)) * yp
        val z = sin(om) * sin(inc) * xp + cos(om) * sin(inc) * yp
        return doubleArrayOf(x, y, z)
    }

    private fun planet(p: Elements, jd: Double, lat: Double, lon: Double): SkyBody {
        val t = (jd - 2_451_545.0) / 36_525.0
        val h = helio(p, t); val e = helio(EARTH, t)
        val x = h[0] - e[0]; val y = h[1] - e[1]; val z = h[2] - e[2]
        // elements are in the J2000 ecliptic frame: add precession (about 1.397° per century) to reach the equinox of date
        val lam = (atan2(y, x) / D2R + 1.396971 * t) * D2R
        val beta = atan2(z, hypot(x, y))
        val eps = (23.439291 - 0.0130042 * t) * D2R
        val (ra, dec) = eclipticToEquatorial(lam, beta, eps)
        val (az, el) = altAz(ra, dec, jd, lat, lon)
        return SkyBody(p.name, az, el, SkyBody.Kind.PLANET)
    }

    // ---- shared geometry ------------------------------------------------------------------------------------------
    internal fun eclipticToEquatorial(lam: Double, beta: Double, eps: Double): Pair<Double, Double> {
        val ra = atan2(sin(lam) * cos(eps) - tan(beta) * sin(eps), cos(lam))
        val dec = asin(sin(beta) * cos(eps) + cos(beta) * sin(eps) * sin(lam))
        return Pair((ra + 2 * PI) % (2 * PI), dec)
    }

    /** True azimuth (clockwise from north, degrees) and geometric elevation (degrees, no refraction). */
    internal fun altAz(ra: Double, dec: Double, jd: Double, latDeg: Double, lonDeg: Double): Pair<Double, Double> {
        val t = (jd - 2_451_545.0) / 36_525.0
        val gmst = norm360(280.46061837 + 360.98564736629 * (jd - 2_451_545.0) + 0.000387933 * t * t)
        val h = (gmst + lonDeg) * D2R - ra
        val phi = latDeg * D2R
        val el = asin(sin(phi) * sin(dec) + cos(phi) * cos(dec) * cos(h))
        val az = atan2(sin(h), cos(h) * sin(phi) - tan(dec) * cos(phi)) + PI
        return Pair(norm360(az / D2R), el / D2R)
    }
}

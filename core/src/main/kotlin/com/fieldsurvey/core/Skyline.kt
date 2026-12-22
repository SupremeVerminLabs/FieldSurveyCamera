package com.fieldsurvey.core

import java.time.Instant
import java.time.ZoneId
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/** The terrain skyline in one direction: how high above level it looks, and how far away the point that makes it is. */
data class SkylinePoint(val azimuthDeg: Double, val elevationDeg: Double, val distanceM: Double)

/** A named place (a peak, a marker) that sits on the skyline, with where it appears. */
data class SkylineLabel(val name: String, val azimuthDeg: Double, val elevationDeg: Double, val distanceM: Double)

/**
 * Skyline from elevation data, CALCULATED: for each direction, the steepest angle up to any terrain out to [maxDistM], with
 * the earth's curvature and normal refraction taken off. It is as good as the elevation data: SRTM (about 30 m) gives the shape
 * of distant ridges, lidar the near ones. Trees and buildings are not in bare-earth data, so the real skyline can sit higher.
 */
object Skyline {
    private const val R = 6_371_000.0
    /** Standard refraction coefficient: light bends down slightly, so far terrain looks a little higher than straight geometry says. */
    private const val K = 0.13

    fun compute(terrain: (Double, Double) -> Double?, lat: Double, lon: Double, eyeMslM: Double,
                stepDeg: Double = 1.0, maxDistM: Double = 40_000.0, firstM: Double = 15.0, growth: Double = 1.015): List<SkylinePoint?> {
        val n = Math.round(360.0 / stepDeg).toInt()
        return (0 until n).map { i ->
            val az = i * stepDeg
            var d = firstM; var best = -90.0; var bestD = 0.0; var any = false
            while (d <= maxDistM) {
                val (la, lo) = destination(lat, lon, az, d)
                val h = terrain(la, lo)
                if (h != null && h.isFinite()) {
                    any = true
                    val drop = d * d / (2 * R) * (1 - K)
                    val a = Math.toDegrees(atan2(h - drop - eyeMslM, d))
                    if (a > best) { best = a; bestD = d }
                }
                d = maxOf(d * growth, d + firstM)
            }
            if (any) SkylinePoint(az, best, bestD) else null
        }
    }

    /** Skyline height in direction [azDeg], interpolated between the computed directions; null where there was no data. */
    fun at(points: List<SkylinePoint?>, azDeg: Double): Double? {
        if (points.isEmpty()) return null
        val step = 360.0 / points.size
        val f = Angles.normalize360(azDeg) / step
        val i0 = floor(f).toInt() % points.size; val i1 = (i0 + 1) % points.size
        val a = points[i0]?.elevationDeg ?: return points[i1]?.elevationDeg
        val b = points[i1]?.elevationDeg ?: return a
        val t = f - floor(f)
        return a + (b - a) * t
    }

    /** Named places that sit on the skyline (within [toleranceDeg] of it and closer than [maxDistM]): what the ridge line shows. */
    fun labels(points: List<SkylinePoint?>, places: List<Triple<String, Double, Double>>, heights: (Triple<String, Double, Double>) -> Double?,
               lat: Double, lon: Double, eyeMslM: Double, maxDistM: Double = 40_000.0, toleranceDeg: Double = 0.6): List<SkylineLabel> =
        places.mapNotNull { p ->
            val h = heights(p) ?: return@mapNotNull null
            val (d, az) = Geo.distanceBearing(lat, lon, p.second, p.third)
            if (d < 50 || d > maxDistM) return@mapNotNull null
            val drop = d * d / (2 * R) * (1 - K)
            val el = Math.toDegrees(atan2(h - drop - eyeMslM, d))
            val sky = at(points, az) ?: return@mapNotNull null
            if (el < sky - toleranceDeg) null else SkylineLabel(p.first, az, el, d)
        }

    internal fun destination(lat: Double, lon: Double, azDeg: Double, d: Double): Pair<Double, Double> {
        val p1 = Math.toRadians(lat); val l1 = Math.toRadians(lon); val th = Math.toRadians(azDeg); val dr = d / R
        val p2 = asin(sin(p1) * cos(dr) + cos(p1) * sin(dr) * cos(th))
        val l2 = l1 + atan2(sin(th) * sin(dr) * cos(p1), cos(dr) - sin(p1) * sin(p2))
        return Math.toDegrees(p2) to Angles.normalize180(Math.toDegrees(l2))
    }
}

data class SunPathPoint(val epochMs: Long, val azimuthDeg: Double, val elevationDeg: Double)

/** Today's Sun path and when the Sun clears or drops behind the skyline. CALCULATED from the clock and position. */
data class SunDay(
    val path: List<SunPathPoint>,
    /** Whole hours with the Sun above the level horizon, for hour marks. */
    val hours: List<SunPathPoint>,
    /** When the Sun rises above / sets below a level horizon (sea-level times, Sun's upper edge with refraction). */
    val riseMs: Long?, val setMs: Long?,
    /** When the Sun clears / drops behind the terrain skyline; null with no skyline or when it never does today. */
    val overRidgeMs: Long?, val behindRidgeMs: Long?,
)

object SunPath {
    private const val LEVEL = -0.833

    fun day(epochMs: Long, zone: ZoneId, lat: Double, lon: Double, skyline: List<SkylinePoint?> = emptyList(), stepMin: Int = 5): SunDay {
        val start = Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
        val all = (0..(24 * 60 / stepMin)).map { k ->
            val t = start + k * stepMin * 60_000L
            val s = Celestial.positions(t, lat, lon, includePlanets = false).first { it.kind == SkyBody.Kind.SUN }
            SunPathPoint(t, s.azimuthDeg, s.elevationDeg)
        }
        val noon = all.maxByOrNull { it.elevationDeg }!!
        val iNoon = all.indexOf(noon)
        fun crossing(test: (SunPathPoint) -> Boolean, forward: Boolean): Long? {
            if (!test(noon)) return null
            val idx = if (forward) (iNoon + 1 until all.size) else (iNoon - 1 downTo 0)
            var prev = noon
            for (i in idx) {
                val p = all[i]
                if (!test(p)) return (prev.epochMs + p.epochMs) / 2
                prev = p
            }
            return null
        }
        val above = { p: SunPathPoint -> p.elevationDeg > LEVEL }
        val clear = { p: SunPathPoint -> Skyline.at(skyline, p.azimuthDeg)?.let { p.elevationDeg > it } ?: (p.elevationDeg > LEVEL) }
        val hasSky = skyline.any { it != null }
        val hourStep = 60 / stepMin
        return SunDay(
            path = all.filter { it.elevationDeg > -2.0 },
            hours = all.filterIndexed { i, p -> i % hourStep == 0 && p.elevationDeg > 0.0 },
            riseMs = crossing(above, false), setMs = crossing(above, true),
            overRidgeMs = if (hasSky) crossing(clear, false) else null, behindRidgeMs = if (hasSky) crossing(clear, true) else null,
        )
    }
}

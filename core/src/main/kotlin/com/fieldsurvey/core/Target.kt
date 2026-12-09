package com.fieldsurvey.core

import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

enum class TargetMethodId { GROUND_PLANE, KNOWN_ELEVATION, TERRAIN, TRIANGULATION,
    /** The distance came from the user (a rangefinder, a map, pacing it off), not from the app. */
    MANUAL_RANGE }

enum class RangeKind { SLANT, HORIZONTAL }

/** What the crosshair pointed at, as measured: position, camera MSL altitude (if known), TRUE bearing and elevation, with 1-sigma errors. */
data class Observation(
    val latitude: Double, val longitude: Double, val altitudeMslM: Double?,
    val bearingTrueDeg: Double, val elevationDeg: Double,
    val bearingSigmaDeg: Double, val elevationSigmaDeg: Double,
    val positionSigmaM: Double?, val altitudeSigmaM: Double?,
)

/** An ESTIMATED target position. [uncertaintyM] is a rough 1-sigma horizontal radius from the angle and position errors. */
data class TargetEstimate(
    val method: TargetMethodId,
    val latitude: Double, val longitude: Double,
    val altitudeMslM: Double?,
    val slantRangeM: Double, val horizontalRangeM: Double,
    val uncertaintyM: Double,
    val note: String,
    val computedUtcIso: String? = null,
    /** For tapped points: a user label and the tapped position in the upright image (u right, v up, both -1..1). */
    val label: String? = null,
    val pixelU: Double? = null,
    val pixelV: Double? = null,
)

sealed interface TargetResult {
    data class Ok(val estimate: TargetEstimate) : TargetResult
    data class NotApplicable(val reason: String) : TargetResult
}

/** Terrain heights above mean sea level. */
interface ElevationModel { fun elevationMslM(lat: Double, lon: Double): Double? }

/** Local geodesy on the WGS84 ellipsoid via the meridian / prime-vertical radii: better than 0.1 % over tens of km. */
object GeoLocal {
    private const val A = 6_378_137.0
    private const val E2 = 6.69437999014e-3
    fun meridianRadius(latDeg: Double): Double { val s = sin(Math.toRadians(latDeg)); return A * (1 - E2) / Math.pow(1 - E2 * s * s, 1.5) }
    fun primeVerticalRadius(latDeg: Double): Double { val s = sin(Math.toRadians(latDeg)); return A / sqrt(1 - E2 * s * s) }
}

fun Geo.offset(latDeg: Double, lonDeg: Double, bearingDeg: Double, distanceM: Double): Pair<Double, Double> {
    // integrate in two half-steps so the radii are evaluated near the middle of the move
    val b = Math.toRadians(bearingDeg)
    val dn = distanceM * cos(b); val de = distanceM * sin(b)
    val midLat = latDeg + Math.toDegrees(dn / 2 / GeoLocal.meridianRadius(latDeg))
    val lat = latDeg + Math.toDegrees(dn / GeoLocal.meridianRadius(midLat))
    val lon = lonDeg + Math.toDegrees(de / (GeoLocal.primeVerticalRadius(midLat) * cos(Math.toRadians(midLat))))
    return lat to (((lon + 540.0) % 360.0) - 180.0)
}

/** (distance m, bearing deg) from point 1 to point 2, local-plane approximation (for the short ranges used here). */
fun Geo.distanceBearing(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Pair<Double, Double> {
    val midLat = (lat1 + lat2) / 2
    var dLon = lon2 - lon1
    if (dLon > 180) dLon -= 360; if (dLon < -180) dLon += 360
    val dn = Math.toRadians(lat2 - lat1) * GeoLocal.meridianRadius(midLat)
    val de = Math.toRadians(dLon) * GeoLocal.primeVerticalRadius(midLat) * cos(Math.toRadians(midLat))
    return hypot(dn, de) to Angles.normalize360(Math.toDegrees(atan2(de, dn)))
}

/**
 * Crosshair target estimation. Every method returns an ESTIMATE with a rough uncertainty radius obtained by perturbing the
 * inputs by their 1-sigma errors; nothing here is ever written over measured values.
 */
object TargetEstimator {
    const val EARTH_RADIUS_M = 6_371_000.0
    /** Standard terrestrial refraction coefficient. */
    const val REFRACTION_K = 0.13
    const val MAX_RANGE_M = 50_000.0
    private const val CURV = (1 - REFRACTION_K) / (2 * EARTH_RADIUS_M)
    private const val HEIGHT_SIGMA_M = 0.1

    /** Ray height above the start point's sea-level surface after horizontal distance d (earth curvature + refraction). */
    fun rayHeight(z0: Double, elevDeg: Double, d: Double) = z0 + d * tan(Math.toRadians(elevDeg)) + CURV * d * d

    private fun result(method: TargetMethodId, o: Observation, d: Double, alt: Double?, uncertainty: Double, note: String): TargetResult.Ok {
        val (lat, lon) = Geo.offset(o.latitude, o.longitude, o.bearingTrueDeg, d)
        val slant = d / cos(Math.toRadians(o.elevationDeg)).coerceAtLeast(1e-6)
        return TargetResult.Ok(TargetEstimate(method, lat, lon, alt, slant, d, uncertainty, note))
    }

    private fun combine(d: Double, along: Double, o: Observation): Double {
        val cross = d * Math.toRadians(o.bearingSigmaDeg)
        return sqrt(along * along + cross * cross + (o.positionSigmaM ?: 10.0).let { it * it })
    }

    // ---- ground plane: flat ground at the camera's foot, best for close-up shots of the ground ----------------------
    fun groundPlane(o: Observation, cameraHeightM: Double): TargetResult {
        if (o.elevationDeg > -1.0) return TargetResult.NotApplicable("Aim below the horizon (at least 1° down) to use the ground plane")
        if (cameraHeightM <= 0) return TargetResult.NotApplicable("Camera height must be positive")
        fun dist(e: Double, h: Double) = h / tan(Math.toRadians(-e))
        val d = dist(o.elevationDeg, cameraHeightM)
        val eHi = (o.elevationDeg - o.elevationSigmaDeg).coerceAtLeast(-89.9)
        val eLo = (o.elevationDeg + o.elevationSigmaDeg).coerceAtMost(-0.05)
        val along = maxOf(abs(dist(eLo, cameraHeightM) - d), abs(dist(eHi, cameraHeightM) - d), abs(dist(o.elevationDeg, cameraHeightM + HEIGHT_SIGMA_M) - d))
        return result(TargetMethodId.GROUND_PLANE, o, d, o.altitudeMslM?.let { it - cameraHeightM }, combine(d, along, o),
            "ground plane; camera ${"%.2f".format(cameraHeightM)} m above flat ground")
    }

    // ---- manual range: the user supplies the distance, the app supplies the direction ---------------------------------
    /**
     * Places a point at a USER-ENTERED distance along the measured direction. [rangeSigmaM] is the user's own estimate of the distance error;
     * when null nothing is assumed and the note says so, so the stated uncertainty covers bearing and position error only.
     */
    fun manualRange(o: Observation, rangeM: Double, kind: RangeKind, rangeSigmaM: Double?): TargetResult {
        if (!rangeM.isFinite() || rangeM <= 0.0) return TargetResult.NotApplicable("Enter a positive distance in metres")
        if (rangeM > MAX_RANGE_M) return TargetResult.NotApplicable("Distances over ${(MAX_RANGE_M / 1000).toInt()} km are not supported")
        if (rangeSigmaM != null && (!rangeSigmaM.isFinite() || rangeSigmaM < 0.0)) return TargetResult.NotApplicable("Distance uncertainty must be zero or positive")
        val cosE = cos(Math.toRadians(o.elevationDeg))
        val d = when (kind) {
            RangeKind.HORIZONTAL -> rangeM
            RangeKind.SLANT -> {
                if (cosE < 0.02) return TargetResult.NotApplicable("A slant distance aimed almost straight up or down says little about where on the ground; enter a horizontal distance instead")
                rangeM * cosE
            }
        }
        val alt = o.altitudeMslM?.let { rayHeight(it, o.elevationDeg, d) }
        val kindText = if (kind == RangeKind.SLANT) "slant" else "horizontal"
        val sigmaText = rangeSigmaM?.let { "±${"%.1f".format(it)} m" } ?: "range uncertainty not given"
        return result(TargetMethodId.MANUAL_RANGE, o, d, alt, combine(d, rangeSigmaM ?: 0.0, o),
            "user-entered $kindText distance ${"%.1f".format(rangeM)} m ($sigmaText) along the measured bearing and elevation")
    }

    // ---- known target elevation: e.g. a summit/ridge height read from a topo map --------------------------------------
    private fun solveKnown(z0: Double, e: Double, target: Double): Double? {
        val a = CURV; val b = tan(Math.toRadians(e)); val c = z0 - target
        val disc = b * b - 4 * a * c
        if (disc < 0) return null
        val s = sqrt(disc)
        return listOf((-b - s) / (2 * a), (-b + s) / (2 * a)).filter { it > 1.0 && it <= MAX_RANGE_M }.minOrNull()
    }

    fun knownElevation(o: Observation, targetAltitudeMslM: Double): TargetResult {
        val z0 = o.altitudeMslM ?: return TargetResult.NotApplicable("Needs the camera's MSL altitude (no GPS altitude in this record)")
        val d = solveKnown(z0, o.elevationDeg, targetAltitudeMslM)
            ?: return TargetResult.NotApplicable("No point along the crosshair reaches ${"%.0f".format(targetAltitudeMslM)} m within ${(MAX_RANGE_M / 1000).toInt()} km")
        val zs = o.altitudeSigmaM ?: 10.0
        val alts = listOfNotNull(
            solveKnown(z0, o.elevationDeg + o.elevationSigmaDeg, targetAltitudeMslM), solveKnown(z0, o.elevationDeg - o.elevationSigmaDeg, targetAltitudeMslM),
            solveKnown(z0 + zs, o.elevationDeg, targetAltitudeMslM), solveKnown(z0 - zs, o.elevationDeg, targetAltitudeMslM))
        val along = if (alts.size < 4) d else alts.maxOf { abs(it - d) }      // a perturbation with no solution => range barely constrained
        return result(TargetMethodId.KNOWN_ELEVATION, o, d, targetAltitudeMslM, combine(d, along, o),
            "known target elevation ${"%.0f".format(targetAltitudeMslM)} m MSL; curvature+refraction k=$REFRACTION_K")
    }

    // ---- terrain: march along the ray until it meets the elevation model ----------------------------------------------
    private fun march(o: Observation, dem: ElevationModel, z0: Double, e: Double, bearing: Double): Double? {
        var prev = 0.0
        var d = 1.0
        while (d <= MAX_RANGE_M) {
            val (lat, lon) = Geo.offset(o.latitude, o.longitude, bearing, d)
            val ground = dem.elevationMslM(lat, lon) ?: return null
            if (rayHeight(z0, e, d) <= ground) {
                var lo = prev; var hi = d
                while (hi - lo > 0.05) {
                    val mid = (lo + hi) / 2
                    val (la, lo2) = Geo.offset(o.latitude, o.longitude, bearing, mid)
                    val g = dem.elevationMslM(la, lo2) ?: return null
                    if (rayHeight(z0, e, mid) <= g) hi = mid else lo = mid
                }
                return hi
            }
            prev = d
            d += maxOf(1.0, d * 0.01)
        }
        return null
    }

    /**
     * @param cameraHeightM height of the camera above the ground at its own position; the camera altitude is taken from the
     * terrain model + this height (consistent with the model's datum and usually better than GPS altitude). If the model has no
     * value at the camera, the observation's MSL altitude is used instead.
     */
    fun terrain(o: Observation, dem: ElevationModel, cameraHeightM: Double): TargetResult {
        val groundHere = dem.elevationMslM(o.latitude, o.longitude)
        val z0 = groundHere?.let { it + cameraHeightM } ?: o.altitudeMslM
            ?: return TargetResult.NotApplicable("No terrain data at the camera position (import the tile covering it)")
        val d = march(o, dem, z0, o.elevationDeg, o.bearingTrueDeg)
            ?: return TargetResult.NotApplicable("The crosshair ray does not meet the terrain within ${(MAX_RANGE_M / 1000).toInt()} km, or leaves the imported tiles")
        val zs = if (groundHere != null) 5.0 else (o.altitudeSigmaM ?: 10.0)
        val alts = listOfNotNull(
            march(o, dem, z0, o.elevationDeg + o.elevationSigmaDeg, o.bearingTrueDeg), march(o, dem, z0, o.elevationDeg - o.elevationSigmaDeg, o.bearingTrueDeg),
            march(o, dem, z0 + zs, o.elevationDeg, o.bearingTrueDeg))
        val along = if (alts.size < 3) d else alts.maxOf { abs(it - d) }
        val (lat, lon) = Geo.offset(o.latitude, o.longitude, o.bearingTrueDeg, d)
        val alt = dem.elevationMslM(lat, lon)
        return result(TargetMethodId.TERRAIN, o, d, alt, combine(d, along, o),
            "terrain model ray-cast; camera at " + (if (groundHere != null) "terrain + ${"%.1f".format(cameraHeightM)} m" else "GPS MSL altitude"))
    }

    // ---- triangulation: two photos of the same feature from different places -----------------------------------------
    fun triangulate(a: Observation, b: Observation): TargetResult {
        val (base, baseBearing) = Geo.distanceBearing(a.latitude, a.longitude, b.latitude, b.longitude)
        if (base < 5.0) return TargetResult.NotApplicable("The two photos were taken less than 5 m apart")
        // local plane with A at the origin: x east, y north
        val bx = base * sin(Math.toRadians(baseBearing)); val by = base * cos(Math.toRadians(baseBearing))
        val ax = sin(Math.toRadians(a.bearingTrueDeg)); val ay = cos(Math.toRadians(a.bearingTrueDeg))
        val cx = sin(Math.toRadians(b.bearingTrueDeg)); val cy = cos(Math.toRadians(b.bearingTrueDeg))
        val angle = Math.toDegrees(Math.acos((ax * cx + ay * cy).coerceIn(-1.0, 1.0)))
        if (angle < 2.0 || angle > 178.0) return TargetResult.NotApplicable("The two bearings are almost parallel (${"%.1f".format(angle)}° apart)")
        val det = ax * (-cy) - ay * (-cx)
        val t = (bx * (-cy) - by * (-cx)) / det
        val u = (ax * by - ay * bx) / det
        if (t <= 0 || u <= 0) return TargetResult.NotApplicable("The bearings cross behind one of the cameras")
        if (t > MAX_RANGE_M) return TargetResult.NotApplicable("Intersection is more than ${(MAX_RANGE_M / 1000).toInt()} km away")
        // bearing errors move each line sideways by range*sigma; the intersection error grows as 1/sin(angle)
        val s1 = t * Math.toRadians(a.bearingSigmaDeg); val s2 = u * Math.toRadians(b.bearingSigmaDeg)
        val unc = sqrt(s1 * s1 + s2 * s2) / sin(Math.toRadians(angle)) + maxOf(a.positionSigmaM ?: 10.0, b.positionSigmaM ?: 10.0)
        val (lat, lon) = Geo.offset(a.latitude, a.longitude, a.bearingTrueDeg, t)
        return TargetResult.Ok(TargetEstimate(TargetMethodId.TRIANGULATION, lat, lon, null, t, t, unc,
            "intersection of two bearings ${"%.0f".format(base)} m apart, crossing at ${"%.0f".format(angle)}°"))
    }

    /** Default 1-sigma heading error by Android compass accuracy level (rotation-vector sensor). */
    fun bearingSigmaFor(accuracy: CompassAccuracy?): Double = when (accuracy) {
        CompassAccuracy.HIGH -> 3.0
        CompassAccuracy.MEDIUM -> 7.0
        CompassAccuracy.LOW -> 15.0
        else -> 30.0
    }

    /** Builds an observation from a record's corrected TRUE bearing; null when the record has no usable bearing/position. */
    fun observationOf(r: CaptureRecord): Observation? {
        val lat = r.location.latitude ?: return null; val lon = r.location.longitude ?: return null
        val b = r.orientation.trueBearingCorrectedDeg ?: return null
        if (r.orientation.bearingStatus != BearingStatus.MEASURED.name) return null
        val e = r.orientation.elevationCorrectedDeg ?: return null
        val acc = CompassAccuracy.values().firstOrNull { it.label.equals(r.orientation.sensorAccuracyLabel, ignoreCase = true) }
        return Observation(lat, lon, r.location.altitudeMslM, b, e, bearingSigmaFor(acc), 0.5,
            r.location.horizontalAccuracyM, r.location.altitudeMslAccuracyM ?: r.location.verticalAccuracyM)
    }
}

/**
 * SRTM/NASADEM ".hgt" tiles in one folder (1 or 3 arc-second, 16-bit big-endian, metres above the EGM96 geoid, -32768 = void).
 * Tile "N37W122.hgt" covers 37..38 N, 122..121 W; row 0 is the northern edge.
 */
class HgtTiles(private val dir: File) : ElevationModel {
    private val open = HashMap<String, Pair<RandomAccessFile, Int>?>()

    fun tileNames(): List<String> = dir.listFiles()?.map { it.name }?.filter { parseName(it) != null }?.sorted() ?: emptyList()

    private fun tile(latFloor: Int, lonFloor: Int): Pair<RandomAccessFile, Int>? {
        val name = (if (latFloor >= 0) "N" else "S") + "%02d".format(abs(latFloor)) + (if (lonFloor >= 0) "E" else "W") + "%03d".format(abs(lonFloor)) + ".hgt"
        return open.getOrPut(name) {
            val f = dir.listFiles()?.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: return@getOrPut null
            val n = when (f.length()) { 3601L * 3601 * 2 -> 3601; 1201L * 1201 * 2 -> 1201; else -> return@getOrPut null }
            RandomAccessFile(f, "r") to n
        }
    }

    @Synchronized
    override fun elevationMslM(lat: Double, lon: Double): Double? {
        var la = floor(lat).toInt(); val lo = floor(lon).toInt()
        // an exact integer latitude is also the northern edge row of the tile below it
        val t = tile(la, lo) ?: (if (lat == la.toDouble()) tile(la - 1, lo)?.also { la -= 1 } else null) ?: return null
        val (raf, n) = t
        val fy = (la + 1 - lat) * (n - 1); val fx = (lon - lo) * (n - 1)
        val r0 = floor(fy).toInt().coerceIn(0, n - 1); val c0 = floor(fx).toInt().coerceIn(0, n - 1)
        val r1 = (r0 + 1).coerceAtMost(n - 1); val c1 = (c0 + 1).coerceAtMost(n - 1)
        fun h(r: Int, c: Int): Double? { raf.seek(((r.toLong() * n) + c) * 2); val v = raf.readShort().toInt(); return if (v == -32768) null else v.toDouble() }
        val h00 = h(r0, c0) ?: return null; val h01 = h(r0, c1) ?: return null; val h10 = h(r1, c0) ?: return null; val h11 = h(r1, c1) ?: return null
        val ty = fy - r0; val tx = fx - c0
        return (h00 * (1 - tx) + h01 * tx) * (1 - ty) + (h10 * (1 - tx) + h11 * tx) * ty
    }

    @Synchronized fun close() { open.values.filterNotNull().forEach { it.first.close() }; open.clear() }

    companion object {
        private val RE = Regex("""^([NS])(\d{2})([EW])(\d{3})\.hgt$""", RegexOption.IGNORE_CASE)
        fun parseName(name: String): Pair<Int, Int>? {
            val m = RE.find(name) ?: return null
            val lat = m.groupValues[2].toInt() * if (m.groupValues[1].equals("S", true)) -1 else 1
            val lon = m.groupValues[4].toInt() * if (m.groupValues[3].equals("W", true)) -1 else 1
            return lat to lon
        }
    }
}


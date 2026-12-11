package com.fieldsurvey.core

import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * "Find it again": walking back to something first noticed in a photo afterwards. A find marker keeps the estimate's 1-sigma radius; this
 * turns it into a 95 % search circle, a guidance phase that is honest about where phone GPS stops being able to point the way, and the ring
 * the live camera draws on the ground. Everything here is ESTIMATED from the photo, the GPS fix and the compass; nothing is measured.
 */
enum class FindPhase {
    /** Far enough that the arrow means something. */
    FOLLOW,
    /** Inside the 95 % search circle, but GPS still resolves the direction: search around here. */
    IN_CIRCLE,
    /** Closer than GPS can resolve: the arrow would point at random, so the photo and landmarks take over. */
    GPS_LIMIT,
}

data class FindGuidance(
    val distanceM: Double,
    /** TRUE bearing from here to the marker. */
    val bearingDeg: Double,
    /** Turn from the phone's TRUE heading to the marker, -180..180, positive = right; null without a heading. */
    val turnDeg: Double?,
    /** Marker height minus this position's, metres; null unless both are known. */
    val heightDiffM: Double?,
    /** 95 % search radius, metres; null when the marker carries no uncertainty. */
    val searchRadiusM: Double?,
    /** Distance under which GPS cannot point the way. */
    val gpsLimitM: Double,
    val phase: FindPhase,
)

object FindItAgain {
    /** Below this a phone GPS cannot point the way reliably, whatever accuracy it reports. */
    const val GPS_FLOOR_M = 10.0
    /** Used when the receiver reports no accuracy. */
    const val DEFAULT_GPS_SIGMA_M = 8.0
    /** Ring drawn when a marker has no uncertainty (an ordinary marker): a fixed "about here" circle, labelled as such. */
    const val DEFAULT_RING_M = 5.0

    /** 2-D 95 % radius of a 1-sigma horizontal uncertainty (circular case of the Reconcile ellipse scale). */
    fun searchRadius95M(sigmaM: Double?): Double? = sigmaM?.takeIf { it.isFinite() && it > 0 }?.let { it * Ellipse.K95 }

    /** Twice the reported horizontal accuracy (about 95 % for a circular error), never under [GPS_FLOOR_M]. */
    fun gpsLimitM(gpsAccuracyM: Double?): Double = max(GPS_FLOOR_M, 2 * (gpsAccuracyM?.takeIf { it.isFinite() && it > 0 } ?: DEFAULT_GPS_SIGMA_M))

    fun wrap180(d: Double): Double { var r = d % 360.0; if (r > 180) r -= 360; if (r < -180) r += 360; return r }

    fun guidance(lat: Double, lon: Double, altMslM: Double?, gpsAccuracyM: Double?, headingTrueDeg: Double?, m: Marker): FindGuidance {
        val la = MarkerMath.lookAngle(lat, lon, altMslM, m.latitude, m.longitude, m.altitudeMslM)
        val radius = searchRadius95M(m.uncertaintyM)
        val limit = gpsLimitM(gpsAccuracyM)
        val phase = when {
            la.distanceM <= limit -> FindPhase.GPS_LIMIT
            radius != null && la.distanceM <= radius -> FindPhase.IN_CIRCLE
            else -> FindPhase.FOLLOW
        }
        return FindGuidance(la.distanceM, la.bearingDeg, headingTrueDeg?.let { wrap180(la.bearingDeg - it) },
            if (altMslM != null && m.altitudeMslM != null) m.altitudeMslM - altMslM else null, radius, limit, phase)
    }

    /** One HUD line for the guided marker. [dist] formats a distance in the user's units. */
    fun guideLine(name: String, g: FindGuidance, dist: (Double) -> String): String {
        val turn = g.turnDeg?.let { t -> if (abs(t) < 3) " (ahead)" else " (turn ${abs(t).roundToInt()}° ${if (t >= 0) "R" else "L"})" } ?: ""
        val climb = g.heightDiffM?.takeIf { abs(it) >= 3 }?.let { h -> " · ${dist(abs(h))} ${if (h > 0) "up" else "down"}" } ?: ""
        val circle = g.searchRadiusM?.let { " · search ±${dist(it)}" } ?: ""
        return when (g.phase) {
            FindPhase.FOLLOW -> "→ $name ${dist(g.distanceM)} ${g.bearingDeg.roundToInt()}°$turn$climb$circle"
            FindPhase.IN_CIRCLE -> "◎ $name: inside the search circle, ${dist(g.distanceM)} ${g.bearingDeg.roundToInt()}°$turn · look around"
            FindPhase.GPS_LIMIT -> "◎ $name: within GPS error (±${dist(g.gpsLimitM)}) · " +
                if (g.searchRadiusM != null) "search by the photo and landmarks" else "look around"
        }
    }

    /**
     * The search circle as world directions from the camera, one per point around the ring (closing back on the first), for the live view
     * to project like the AR pins. Each ring point sits on the ground: [groundMsl] (a terrain model; may answer null) first, then
     * [fallbackGroundMslM] (usually the marker's own height). The eye is at [eyeMslM]. When either height is missing the ground is taken as
     * flat, [flatEyeHeightM] below the eye. A point within a metre of the camera has no direction and is null.
     */
    fun ring(
        cameraLat: Double, cameraLon: Double, eyeMslM: Double?,
        centerLat: Double, centerLon: Double, radiusM: Double,
        groundMsl: ((Double, Double) -> Double?)?, fallbackGroundMslM: Double?, flatEyeHeightM: Double,
        points: Int = 48,
    ): List<Pair<Double, Double>?> {
        require(points >= 8) { "too few ring points" }
        val out = ArrayList<Pair<Double, Double>?>(points + 1)
        for (i in 0..points) {
            val (la, lo) = Geo.offset(centerLat, centerLon, 360.0 * (i % points) / points, radiusM)
            val (d, b) = Geo.distanceBearing(cameraLat, cameraLon, la, lo)
            if (d < 1.0) { out += null; continue }
            val ground = groundMsl?.invoke(la, lo)?.takeIf { it.isFinite() } ?: fallbackGroundMslM
            val rise = if (eyeMslM != null && ground != null) ground - eyeMslM else -flatEyeHeightM
            val drop = d * d * (1 - TargetEstimator.REFRACTION_K) / (2 * TargetEstimator.EARTH_RADIUS_M)
            out += b to Math.toDegrees(atan((rise - drop) / d))
        }
        return out
    }

    /** A short note for a find marker, saying what the circle means. */
    fun note(photoName: String, sigmaM: Double, method: String): String =
        String.format(Locale.ROOT, "Find marker, ESTIMATED from a point tapped on %s (%s), ±%.0f m 1-sigma, search circle ±%.0f m (95%%).",
            photoName, method, sigmaM, sigmaM * Ellipse.K95)
}

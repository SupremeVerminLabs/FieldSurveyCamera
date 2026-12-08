package com.fieldsurvey.core

import java.net.URLDecoder
import java.net.URLEncoder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * One recorded GPS sample. Everything the platform did not provide stays null: nothing is filled in or smoothed here.
 * [segment] increases after a pause (or a resume after an interruption), so a pause is never drawn as continuous movement.
 */
data class TrackPoint(
    val timeMs: Long,
    val lat: Double,
    val lon: Double,
    val ellipsoidAltM: Double?,
    val mslAltM: Double?,
    val hAccM: Double?,
    val vAccM: Double?,
    val speedMps: Double?,
    val bearingDeg: Double?,
    /** Age of the fix when it was recorded (now - fix time); null when unknown. */
    val fixAgeMs: Long?,
    val segment: Int,
)

data class TrackWaypoint(val timeMs: Long, val lat: Double, val lon: Double, val mslAltM: Double?, val name: String)

data class TrackEvent(val timeMs: Long, val kind: String)

/** A track's raw content as persisted: samples, waypoints and start/pause/resume/stop events. */
data class TrackData(val points: List<TrackPoint>, val waypoints: List<TrackWaypoint>, val events: List<TrackEvent>, val skippedLines: Int = 0)

/**
 * Crash-safe line format: one self-contained line per sample, appended and flushed as it happens. A line cut off by a crash or
 * power loss is detected (wrong field count / unparsable) and skipped; every earlier line is intact.
 *   p,<timeMs>,<lat>,<lon>,<ellipsoidAlt>,<mslAlt>,<hAcc>,<vAcc>,<speed>,<bearing>,<fixAgeMs>,<segment>
 *   w,<timeMs>,<lat>,<lon>,<mslAlt>,<url-encoded name>
 *   e,<timeMs>,<kind>
 */
object TrackLog {
    private fun f(v: Double?) = v?.takeIf { it.isFinite() }?.toString() ?: ""
    private fun g(v: Long?) = v?.toString() ?: ""

    fun pointLine(p: TrackPoint) = "p,${p.timeMs},${p.lat},${p.lon},${f(p.ellipsoidAltM)},${f(p.mslAltM)},${f(p.hAccM)},${f(p.vAccM)},${f(p.speedMps)},${f(p.bearingDeg)},${g(p.fixAgeMs)},${p.segment}"
    fun waypointLine(w: TrackWaypoint) = "w,${w.timeMs},${w.lat},${w.lon},${f(w.mslAltM)},${URLEncoder.encode(w.name, "UTF-8")}"
    fun eventLine(e: TrackEvent) = "e,${e.timeMs},${e.kind}"

    fun parse(text: String): TrackData {
        val pts = ArrayList<TrackPoint>(); val wps = ArrayList<TrackWaypoint>(); val evs = ArrayList<TrackEvent>(); var bad = 0
        for (raw in text.lineSequence()) {
            val line = raw.trim(); if (line.isEmpty()) continue
            val c = line.split(',')
            try {
                when (c[0]) {
                    "p" -> {
                        require(c.size == 12)
                        pts += TrackPoint(c[1].toLong(), c[2].toDouble(), c[3].toDouble(), c[4].toDoubleOrNull(), c[5].toDoubleOrNull(), c[6].toDoubleOrNull(),
                            c[7].toDoubleOrNull(), c[8].toDoubleOrNull(), c[9].toDoubleOrNull(), c[10].toLongOrNull(), c[11].toInt())
                    }
                    "w" -> { require(c.size == 6); wps += TrackWaypoint(c[1].toLong(), c[2].toDouble(), c[3].toDouble(), c[4].toDoubleOrNull(), URLDecoder.decode(c[5], "UTF-8")) }
                    "e" -> { require(c.size == 3); evs += TrackEvent(c[1].toLong(), c[2]) }
                    else -> bad++
                }
            } catch (_: Exception) { bad++ }
        }
        return TrackData(pts, wps, evs, bad)
    }
}

data class ProfilePoint(val distanceM: Double, val altM: Double)

data class TrackStats(
    val pointCount: Int,
    /** Wall-clock span first to last sample, pauses included. */
    val elapsedMs: Long,
    /** Time actually recorded: the sum of intervals inside a segment, excluding pauses and GPS gaps. */
    val recordedMs: Long,
    /** Recorded time during which the position moved beyond GPS noise. */
    val movingMs: Long,
    /** Distance with stationary GPS drift removed; the raw samples are untouched. */
    val distanceM: Double,
    /** Naive sum of every consecutive step (what a drifting stationary phone would inflate); shown for comparison. */
    val rawDistanceM: Double,
    val elevationGainM: Double?,
    val elevationLossM: Double?,
    val minAltM: Double?,
    val maxAltM: Double?,
    /** "MSL" or "ellipsoid": which altitude series the elevation figures come from (never mixed). */
    val altitudeBasis: String?,
    val gapCount: Int,
    val gapTotalMs: Long,
    val segmentCount: Int,
    val medianIntervalMs: Long?,
    val hAccMeanM: Double?, val hAccMedianM: Double?, val hAccMaxM: Double?, val hAccP95M: Double?,
    val pointsWithoutAccuracy: Int,
    val profile: List<ProfilePoint>,
)

object TrackStatsCalc {
    /** A step shorter than this (or than the GPS accuracy) is treated as noise while standing still. */
    const val MIN_STEP_M = 2.0
    /** Elevation changes smaller than this are noise: gain/loss only count once the smoothed altitude has moved this far from the last turning point. */
    const val ELEVATION_NOISE_M = 3.0
    private const val SMOOTH_WINDOW = 5

    fun compute(points: List<TrackPoint>): TrackStats {
        if (points.isEmpty()) return TrackStats(0, 0, 0, 0, 0.0, 0.0, null, null, null, null, null, 0, 0, 0, null, null, null, null, null, 0, emptyList())
        val sorted = points.sortedBy { it.timeMs }
        val intervals = ArrayList<Long>()
        for (i in 1 until sorted.size) if (sorted[i].segment == sorted[i - 1].segment) intervals += sorted[i].timeMs - sorted[i - 1].timeMs
        val med = intervals.sorted().let { if (it.isEmpty()) null else it[it.size / 2] }
        // A gap is a hole inside one segment far longer than the usual sampling interval: GPS lost, not movement.
        val gapThreshold = max(30_000L, (med ?: 1000L) * 5)

        var recorded = 0L; var dist = 0.0; var raw = 0.0; var gaps = 0; var gapMs = 0L
        val profile = ArrayList<ProfilePoint>()
        var anchor = sorted[0]
        var segStart = 0
        val segStartOf = IntArray(sorted.size)   // first index of the unbroken stretch each sample belongs to
        profile += ProfilePoint(0.0, altOf(sorted[0], preferMsl(sorted)) ?: Double.NaN)
        val basisMsl = preferMsl(sorted)
        for (i in 1 until sorted.size) {
            val prev = sorted[i - 1]; val cur = sorted[i]
            segStartOf[i] = segStart
            if (cur.segment != prev.segment) { anchor = cur; segStart = i; segStartOf[i] = i; continue }          // pause: no distance across it
            val dt = cur.timeMs - prev.timeMs
            if (dt > gapThreshold) { gaps++; gapMs += dt; anchor = cur; segStart = i; segStartOf[i] = i; continue } // GPS hole: not movement, not recorded time
            recorded += dt
            raw += Geo.distanceBearing(prev.lat, prev.lon, cur.lat, cur.lon).first
            val d = Geo.distanceBearing(anchor.lat, anchor.lon, cur.lat, cur.lon).first
            val noise = max(MIN_STEP_M, 0.5 * ((anchor.hAccM ?: 0.0) + (cur.hAccM ?: 0.0)))
            if (d > noise) {
                dist += d; anchor = cur
                altOf(cur, basisMsl)?.let { profile += ProfilePoint(dist, it) }
            }
        }
        // Moving time: an interval counts when the position moved beyond GPS noise over the last ~10 s (never across a pause or gap).
        var moving = 0L; var j = 0
        for (i in 1 until sorted.size) {
            val cur = sorted[i]
            if (segStartOf[i] == i) { j = i; continue }
            j = max(j, segStartOf[i])
            while (j + 1 < i && cur.timeMs - sorted[j + 1].timeMs >= 10_000) j++
            val ref = sorted[j]
            if (cur.timeMs - ref.timeMs < 3_000) continue
            val noise = max(MIN_STEP_M, 0.5 * ((ref.hAccM ?: 0.0) + (cur.hAccM ?: 0.0)))
            if (Geo.distanceBearing(ref.lat, ref.lon, cur.lat, cur.lon).first > noise) moving += cur.timeMs - sorted[i - 1].timeMs
        }
        val alts = sorted.mapNotNull { altOf(it, basisMsl) }
        var gain: Double? = null; var loss: Double? = null
        if (alts.size >= 2) {
            val sm = smooth(alts)
            var pivot = sm[0]; var g = 0.0; var l = 0.0
            for (a in sm) {
                val diff = a - pivot
                if (diff >= ELEVATION_NOISE_M) { g += diff; pivot = a }
                else if (diff <= -ELEVATION_NOISE_M) { l += -diff; pivot = a }
            }
            gain = g; loss = l
        }
        val acc = sorted.mapNotNull { it.hAccM }.sorted()
        return TrackStats(
            pointCount = sorted.size, elapsedMs = sorted.last().timeMs - sorted.first().timeMs, recordedMs = recorded, movingMs = moving,
            distanceM = dist, rawDistanceM = raw, elevationGainM = gain, elevationLossM = loss,
            minAltM = alts.minOrNull(), maxAltM = alts.maxOrNull(), altitudeBasis = if (alts.isEmpty()) null else if (basisMsl) "MSL" else "ellipsoid",
            gapCount = gaps, gapTotalMs = gapMs, segmentCount = sorted.map { it.segment }.distinct().size, medianIntervalMs = med,
            hAccMeanM = if (acc.isEmpty()) null else acc.average(), hAccMedianM = acc.getOrNull(acc.size / 2), hAccMaxM = acc.lastOrNull(),
            hAccP95M = if (acc.isEmpty()) null else acc[min(acc.size - 1, (acc.size * 0.95).toInt())],
            pointsWithoutAccuracy = sorted.count { it.hAccM == null }, profile = profile.filter { !it.altM.isNaN() },
        )
    }

    /** Use MSL only when most samples have it, otherwise ellipsoid: one datum per figure, never mixed. */
    private fun preferMsl(pts: List<TrackPoint>) = pts.count { it.mslAltM != null } * 5 >= pts.size * 4
    private fun altOf(p: TrackPoint, msl: Boolean): Double? = if (msl) p.mslAltM else p.ellipsoidAltM

    private fun smooth(v: List<Double>): List<Double> = v.indices.map { i ->
        val lo = max(0, i - SMOOTH_WINDOW / 2); val hi = min(v.size - 1, i + SMOOTH_WINDOW / 2)
        (lo..hi).map { v[it] }.sorted().let { it[it.size / 2] }   // moving median: spikes do not become gain
    }
}

/** Requested sampling. These are REQUESTS: Android decides what it delivers, so the real interval is always measured from the samples (TrackStats.medianIntervalMs). */
enum class TrackPreset(val label: String, val intervalMs: Long, val minDistanceM: Float) {
    HIGH("High detail (~1 s)", 1_000L, 0f),
    STANDARD("Standard (~5 s)", 5_000L, 0f),
    SAVER("Battery saver (~15 s)", 15_000L, 0f),
    DISTANCE("Every ~5 m", 1_000L, 5f),
}

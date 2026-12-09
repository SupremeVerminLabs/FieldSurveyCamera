package com.fieldsurvey.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.min

/**
 * How the live HUD follows the phone. This changes only what is drawn on the live preview; saved photos always use the
 * orientation sample matched to the exposure time, whatever mode is chosen.
 */
enum class HudTracking(val label: String, val blurb: String) {
    FAST("Fast", "Graphics follow the raw sensor every frame. Tightest tracking in quick swings; a little jitter when held still."),
    SMOOTH("Smooth", "Frame-rate tracking with light smoothing that backs off while you move. Steady when held still, almost as quick as Fast in a swing."),
    PRECISE("Precise", "Same smooth graphics, but the numbers show a half-second average and a 'steady' marker. Best for reading a bearing by eye.");

    companion object {
        fun parse(name: String?): HudTracking = values().firstOrNull { it.name == name } ?: SMOOTH
    }
}

/**
 * Adaptive low-pass filter (the "1 Euro" design) for the three pose angles drawn over the preview. Heavy smoothing when the phone
 * is nearly still, almost none when it is moving fast, so a pan keeps up and a held phone does not shimmer.
 * Bearing and roll wrap (360 and ±180); the filter works on the unwrapped angle so crossing north never swings through south.
 * A missing channel (null in) is null out and restarts that channel; a gap over [MAX_GAP_S] restarts everything rather than dragging old values.
 */
class PoseFilter(private val tracking: HudTracking) {
    data class Pose(val bearingDeg: Double?, val elevationDeg: Double?, val rollDeg: Double?)

    private class Channel(val wrap: Double?) {
        var started = false; var tNs = 0L; var rawPrev = 0.0; var unwrapped = 0.0; var xHat = 0.0; var dxHat = 0.0
        fun reset() { started = false }
    }

    private val bearing = Channel(360.0); private val elevation = Channel(null); private val roll = Channel(360.0)

    fun reset() { bearing.reset(); elevation.reset(); roll.reset() }

    fun update(tNs: Long, bearingDeg: Double?, elevationDeg: Double?, rollDeg: Double?): Pose? {
        if (tracking == HudTracking.FAST) return Pose(bearingDeg, elevationDeg, rollDeg)
        return Pose(step(bearing, tNs, bearingDeg)?.let { wrap360(it) }, step(elevation, tNs, elevationDeg), step(roll, tNs, rollDeg)?.let { wrap180(it) })
    }

    private fun step(ch: Channel, tNs: Long, raw: Double?): Double? {
        if (raw == null) { ch.reset(); return null }
        val dt = (tNs - ch.tNs) / 1e9
        if (!ch.started || dt <= 0.0 || dt > MAX_GAP_S) {
            ch.started = true; ch.tNs = tNs; ch.rawPrev = raw; ch.unwrapped = raw; ch.xHat = raw; ch.dxHat = 0.0
            return raw
        }
        val w = ch.wrap
        val delta = if (w == null) raw - ch.rawPrev else { var d = (raw - ch.rawPrev) % w; if (d > w / 2) d -= w; if (d < -w / 2) d += w; d }
        val u = ch.unwrapped + delta
        val dx = delta / dt
        val aD = alpha(dt, D_CUTOFF_HZ)
        ch.dxHat = aD * dx + (1 - aD) * ch.dxHat
        val a = alpha(dt, MIN_CUTOFF_HZ + BETA * abs(ch.dxHat))
        ch.xHat = a * u + (1 - a) * ch.xHat
        ch.unwrapped = u; ch.rawPrev = raw; ch.tNs = tNs
        return ch.xHat
    }

    private fun alpha(dt: Double, cutoffHz: Double): Double { val tau = 1.0 / (2 * PI * cutoffHz); return 1.0 / (1.0 + tau / dt) }
    private fun wrap360(x: Double): Double { val r = x % 360.0; return if (r < 0) r + 360.0 else r }
    private fun wrap180(x: Double): Double { var r = (x + 180.0) % 360.0; if (r < 0) r += 360.0; return r - 180.0 }

    companion object {
        const val MIN_CUTOFF_HZ = 1.5      // at rest: about 0.1 s of smoothing
        const val BETA = 0.3               // each deg/s of speed lifts the cutoff by 0.3 Hz: a 20 deg/s pan => ~7.5 Hz (about 20 ms of lag), 200 deg/s => ~60 Hz (none)
        const val D_CUTOFF_HZ = 1.0
        const val MAX_GAP_S = 0.5
    }
}


/**
 * Mean orientation of every sample at or after [sinceNs], or null when there is none. Quaternions are sign-aligned to the newest
 * sample first (q and -q are the same rotation) and then summed and normalised, which is accurate for the sub-degree spread of a held phone.
 * The accuracy is the WORST in the window, so a poor reading is never hidden by averaging.
 */
fun SensorHistory.mean(sinceNs: Long): OrientationSample? {
    val s = samplesSince(sinceNs); if (s.isEmpty()) return null
    val ref = s.last().quaternion
    var w = 0.0; var x = 0.0; var y = 0.0; var z = 0.0
    for (o in s) {
        val q = o.quaternion; val sign = if (q.w * ref.w + q.x * ref.x + q.y * ref.y + q.z * ref.z < 0) -1.0 else 1.0
        w += sign * q.w; x += sign * q.x; y += sign * q.y; z += sign * q.z
    }
    return OrientationSample(s.last().timestampNs, Quaternion(w, x, y, z).normalized(), s.minOf { it.accuracy })
}

/** Largest angle (degrees) between the window's mean orientation and any sample in it: how still the phone has been. Null when empty. */
fun SensorHistory.spreadDeg(sinceNs: Long): Double? {
    val m = mean(sinceNs)?.quaternion ?: return null
    return samplesSince(sinceNs).maxOf { angleBetweenDeg(m, it.quaternion) }
}

internal fun angleBetweenDeg(a: Quaternion, b: Quaternion): Double {
    val na = a.normalized(); val nb = b.normalized()
    val dot = abs(na.w * nb.w + na.x * nb.x + na.y * nb.y + na.z * nb.z)
    return Math.toDegrees(2.0 * acos(min(1.0, dot)))
}

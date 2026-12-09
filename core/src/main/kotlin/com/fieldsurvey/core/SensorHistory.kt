package com.fieldsurvey.core

/** One orientation sample. [timestampNs] is SensorEvent.timestamp (SystemClock.elapsedRealtimeNanos timebase). */
data class OrientationSample(val timestampNs: Long, val quaternion: Quaternion, val accuracy: Int)

enum class SelectionEdge { WITHIN, BEFORE_OLDEST, AFTER_NEWEST }

/**
 * Result of looking up the orientation at a target time.
 *  - interpolated: true when slerped between two bracketing samples.
 *  - nearestOffsetNs: distance from the target to the closest real sample (>= 0).
 *  - bracketGapNs: spacing of the two bracketing samples when interpolated, else null.
 *  - edge: WITHIN, or the target lay outside the buffer (the nearest sample is then *held*, never extrapolated).
 */
data class SampleSelection(
    val quaternion: Quaternion,
    val accuracy: Int,
    val targetNs: Long,
    val interpolated: Boolean,
    val nearestOffsetNs: Long,
    val bracketGapNs: Long?,
    val edge: SelectionEdge,
) {
    /** Conservative timing uncertainty: half the bracket gap when interpolating, otherwise the offset to the held sample. */
    val timingUncertaintyMs: Double
        get() = (if (bracketGapNs != null) bracketGapNs / 2.0 else nearestOffsetNs.toDouble()) / 1e6
}

/** Fixed-capacity, time-ordered ring of recent orientation samples. Not thread-safe; callers synchronise. */
class SensorHistory(private val capacity: Int = 512) {
    companion object {
        /** Bracketing samples further apart than this are not slerped (normal delivery is ~10-20 ms). */
        const val MAX_INTERPOLATION_GAP_NS = 200_000_000L
    }

    private val samples = ArrayDeque<OrientationSample>()

    val size: Int get() = samples.size
    val oldestTimestampNs: Long? get() = samples.firstOrNull()?.timestampNs
    val newestTimestampNs: Long? get() = samples.lastOrNull()?.timestampNs
    val latest: OrientationSample? get() = samples.lastOrNull()

    fun add(sample: OrientationSample) {
        val newest = samples.lastOrNull()
        if (newest != null && sample.timestampNs <= newest.timestampNs) return   // out-of-order / duplicate
        samples.addLast(sample)
        while (samples.size > capacity) samples.removeFirst()
    }

    fun clear() = samples.clear()

    /** Samples at or after [sinceNs], oldest first (a copy, safe to use after the caller releases its lock). */
    fun samplesSince(sinceNs: Long): List<OrientationSample> = samples.filter { it.timestampNs >= sinceNs }

    fun newestAgeMs(nowNs: Long): Long? = newestTimestampNs?.let { (nowNs - it) / 1_000_000L }

    fun select(targetNs: Long): SampleSelection? {
        if (samples.isEmpty()) return null
        val first = samples.first(); val last = samples.last()
        if (targetNs < first.timestampNs) {
            return SampleSelection(first.quaternion, first.accuracy, targetNs, false, first.timestampNs - targetNs, null, SelectionEdge.BEFORE_OLDEST)
        }
        if (targetNs > last.timestampNs) {
            return SampleSelection(last.quaternion, last.accuracy, targetNs, false, targetNs - last.timestampNs, null, SelectionEdge.AFTER_NEWEST)
        }
        // newest-first scan: the target is almost always near the end
        var i = samples.size - 1
        while (i > 0 && samples[i].timestampNs > targetNs) i--
        val a = samples[i]
        if (a.timestampNs == targetNs || i == samples.size - 1) {
            return SampleSelection(a.quaternion, a.accuracy, targetNs, false, 0L, null, SelectionEdge.WITHIN)
        }
        val b = samples[i + 1]
        val gap = b.timestampNs - a.timestampNs
        if (gap > MAX_INTERPOLATION_GAP_NS) {
            // A gap this long means the sensor was paused or starved; interpolating would invent an orientation. Hold the nearest real sample.
            val nearA = targetNs - a.timestampNs <= b.timestampNs - targetNs
            val n = if (nearA) a else b
            return SampleSelection(n.quaternion, n.accuracy, targetNs, false, kotlin.math.abs(targetNs - n.timestampNs), null, SelectionEdge.WITHIN)
        }
        val t = (targetNs - a.timestampNs).toDouble() / gap.toDouble()
        return SampleSelection(
            Quaternion.slerp(a.quaternion, b.quaternion, t), minOf(a.accuracy, b.accuracy), targetNs, true,
            minOf(targetNs - a.timestampNs, b.timestampNs - targetNs), gap, SelectionEdge.WITHIN,
        )
    }
}

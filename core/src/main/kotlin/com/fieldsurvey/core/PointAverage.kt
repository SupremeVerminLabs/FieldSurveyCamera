package com.fieldsurvey.core

import kotlin.math.cos
import kotlin.math.sqrt

/**
 * A position averaged from many GPS fixes taken while standing still.
 * [spreadM] is how far the used fixes scatter around the mean (RMS, horizontal). [estimateM] is the stated 1-sigma uncertainty
 * of the mean. GPS errors stay correlated for tens of seconds, so fixes are not counted as independent: one independent
 * sample per [DECORRELATION_S] seconds, and never better than [FLOOR_M]. [singleFixM] is the phone's own median accuracy for one fix,
 * for comparison.
 */
data class AveragedPoint(
    val latitude: Double, val longitude: Double, val altitudeMslM: Double?,
    val used: Int, val rejected: Int, val durationS: Double,
    val spreadM: Double, val estimateM: Double, val singleFixM: Double?,
)

class PointAverager(private val maxAccuracyM: Double = 30.0) {
    private val fixes = ArrayList<LocationFix>()
    private var skipped = 0

    val count: Int get() = fixes.size

    /** Adds a fix; false when it is a repeat of the last one or too poor ([maxAccuracyM]) to use. */
    fun add(f: LocationFix): Boolean {
        if (fixes.lastOrNull()?.fixUtcMs == f.fixUtcMs) return false
        val acc = f.horizontalAccuracyM
        if (acc == null || !acc.isFinite() || acc <= 0 || acc > maxAccuracyM || !f.latitude.isFinite() || !f.longitude.isFinite()) { skipped++; return false }
        fixes += f
        return true
    }

    fun clear() { fixes.clear(); skipped = 0 }

    fun result(): AveragedPoint? {
        if (fixes.size < 2) return null
        var used = fixes.toList()
        var mean = weightedMean(used)
        // drop fixes far from the rest (a multipath jump), then average again
        val d = used.map { dist(it, mean) }
        val cut = maxOf(5.0, 3.0 * d.sorted()[d.size / 2])
        val kept = used.filterIndexed { i, _ -> d[i] <= cut }
        if (kept.size >= 2 && kept.size < used.size) { used = kept; mean = weightedMean(used) }
        val spread = sqrt(used.sumOf { val x = dist(it, mean); x * x } / used.size)
        val duration = (used.maxOf { it.fixUtcMs } - used.minOf { it.fixUtcMs }) / 1000.0
        val independent = maxOf(1.0, minOf(used.size.toDouble(), duration / DECORRELATION_S))
        val accs = used.mapNotNull { it.horizontalAccuracyM }.sorted()
        val single = accs.getOrNull(accs.size / 2)
        // the scatter alone can look tiny when the receiver holds one solution; the phone's own accuracy over the independent count is the other floor
        val estimate = maxOf(FLOOR_M, spread / sqrt(independent), (single ?: 0.0) / sqrt(independent))
        val alts = used.mapNotNull { it.altitudeMslM }
        return AveragedPoint(mean.first, mean.second, alts.takeIf { it.isNotEmpty() }?.average(), used.size, fixes.size - used.size + skipped,
            duration, spread, estimate, single)
    }

    private fun weightedMean(list: List<LocationFix>): Pair<Double, Double> {
        var w = 0.0; var la = 0.0; var lo = 0.0
        val lon0 = list.first().longitude
        for (f in list) {
            val wi = 1.0 / (f.horizontalAccuracyM!! * f.horizontalAccuracyM)
            w += wi; la += wi * f.latitude; lo += wi * Angles.normalize180(f.longitude - lon0)
        }
        return la / w to Angles.normalize180(lon0 + lo / w)
    }

    private fun dist(f: LocationFix, m: Pair<Double, Double>): Double {
        val dy = (f.latitude - m.first) * M_PER_DEG
        val dx = Angles.normalize180(f.longitude - m.second) * M_PER_DEG * cos(Math.toRadians(m.first))
        return sqrt(dx * dx + dy * dy)
    }

    companion object {
        const val DECORRELATION_S = 30.0
        const val FLOOR_M = 0.5
        private const val M_PER_DEG = 111_320.0
    }
}

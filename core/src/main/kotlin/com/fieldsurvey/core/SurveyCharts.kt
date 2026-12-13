package com.fieldsurvey.core

import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Small, print-first charts drawn straight onto a [PdfPage]. One value axis per chart; text in black and grey, never in series colours. */
object SurveyCharts {
    const val INK = 0x1A1A1A
    const val GREY = 0x555555
    const val MUTED = 0x8A9099
    const val GRID = 0xDDE1E6
    const val AXIS = 0x9AA1AA

    // Categorical series colours (in this fixed order) and the status colours, from the data-viz reference palette.
    const val SERIES_1 = 0x257DE0      // blue
    const val SERIES_2 = 0xF47230      // orange
    const val SERIES_3 = 0x6A4CE2      // violet
    const val GOOD = 0x0AAC23
    const val WARNING = 0xFBB315
    const val CRITICAL = 0xDC3C3D

    /** About [target] round tick values covering [lo]..[hi] (1, 2, 2.5 or 5 times a power of ten apart). */
    fun niceTicks(lo0: Double, hi0: Double, target: Int = 5): List<Double> {
        var lo = lo0; var hi = hi0
        if (!lo.isFinite() || !hi.isFinite()) return listOf(0.0, 1.0)
        if (hi - lo < 1e-9) { lo -= 1.0; hi += 1.0 }
        val raw = (hi - lo) / target
        val e = 10.0.pow(floor(log10(raw)))
        val step = e * listOf(1.0, 2.0, 2.5, 5.0, 10.0).first { it * e >= raw - 1e-12 }
        val start = floor(lo / step + 1e-9) * step
        val end = ceil(hi / step - 1e-9) * step
        val n = ((end - start) / step).toInt()
        return (0..n).map { start + it * step }.map { if (abs(it) < step * 1e-9) 0.0 else it }
    }

    fun tickLabel(v: Double, step: Double): String {
        val d = if (step >= 1) 0 else ceil(-log10(step) - 1e-9).toInt().coerceIn(0, 4)
        return String.format(Locale.ROOT, "%,.${d}f", v)
    }

    /** Round time steps (ms) and how to print them; [offsetMs] shifts labels to the survey's local clock. */
    fun timeTicks(t0: Long, t1: Long, offsetMs: Long, target: Int = 6): Pair<List<Long>, (Long) -> String> {
        val minute = 60_000L; val hour = 60 * minute; val day = 24 * hour
        val steps = listOf(minute, 2 * minute, 5 * minute, 10 * minute, 15 * minute, 30 * minute, hour, 2 * hour, 3 * hour, 6 * hour, 12 * hour, day, 2 * day, 7 * day, 14 * day, 30 * day)
        val span = max(t1 - t0, minute)
        val step = steps.firstOrNull { span / it <= target } ?: steps.last()
        val first = Math.floorDiv(t0 + offsetMs, step) * step - offsetMs
        val ticks = generateSequence(first) { it + step }.takeWhile { it <= t1 + step }.filter { it >= t0 - step / 2 }.toList()
        val fmt: (Long) -> String = { t ->
            val local = java.time.Instant.ofEpochMilli(t + offsetMs).atOffset(java.time.ZoneOffset.UTC)
            if (step >= day) String.format(Locale.ROOT, "%02d-%02d", local.monthValue, local.dayOfMonth)
            else String.format(Locale.ROOT, "%02d:%02d", local.hour, local.minute)
        }
        return ticks to fmt
    }

    data class Rect(val x: Double, val y: Double, val w: Double, val h: Double)

    /** Chart title in bold with an optional grey note on the right; returns the plot area under it. */
    fun titled(p: PdfPage, r: Rect, title: String, note: String? = null): Rect {
        p.fill(INK); p.text(r.x, r.y + 9, PdfText.fit(title, 8.5, r.w * 0.6, true), 8.5, bold = true)
        if (note != null) { p.fill(MUTED); p.textRight(r.x + r.w, r.y + 9, PdfText.fit(note, 6.8, r.w * 0.45), 6.8) }
        return Rect(r.x, r.y + 16, r.w, r.h - 16)
    }

    data class Series(val label: String, val color: Int, val points: List<Pair<Double, Double>>, val line: Boolean, val marker: Boolean, val errors: List<Double?> = emptyList(), val breaks: Set<Int> = emptySet())

    /**
     * A value-over-x chart with one y axis. [xTicks]/[xLabel] print the x axis (numbers or times). Lines break before any index
     * in a series' [Series.breaks]. Returns false when nothing could be drawn.
     */
    fun xyChart(
        p: PdfPage, area: Rect, series: List<Series>, xRange: Pair<Double, Double>, xTicks: List<Double>, xLabel: (Double) -> String,
        yUnit: String, emptyText: String,
    ): Boolean {
        val ys = series.flatMap { s -> s.points.mapIndexed { i, pt -> listOf(pt.second - (s.errors.getOrNull(i) ?: 0.0), pt.second + (s.errors.getOrNull(i) ?: 0.0)) }.flatten() }
        val left = area.x + 38; val bottom = area.y + area.h - 16; val top = area.y + 13; val right = area.x + area.w - 6
        if (ys.isEmpty()) {
            frame(p, left, top, right, bottom)
            p.fill(MUTED); p.textCenter((left + right) / 2, (top + bottom) / 2, emptyText, 7.5); return false
        }
        val yt = niceTicks(ys.min(), ys.max(), 4)
        val y0 = yt.first(); val y1 = yt.last()
        val (x0, x1) = xRange.let { if (it.second - it.first < 1e-9) (it.first - 1) to (it.second + 1) else it }
        fun px(v: Double) = left + (v - x0) / (x1 - x0) * (right - left)
        fun py(v: Double) = bottom - (v - y0) / (y1 - y0) * (bottom - top)
        val step = if (yt.size > 1) yt[1] - yt[0] else 1.0
        p.lineWidth(0.4)
        for (t in yt) {
            p.stroke(GRID); p.line(left, py(t), right, py(t))
            p.fill(GREY); p.textRight(left - 3, py(t) + 2.3, tickLabel(t, step), 6.3)
        }
        p.fill(MUTED); p.text(area.x, area.y + 5, yUnit, 6.0)
        frame(p, left, top, right, bottom)
        for (t in xTicks) if (t >= x0 - 1e-9 && t <= x1 + 1e-9) {
            p.stroke(AXIS); p.lineWidth(0.4); p.line(px(t), bottom, px(t), bottom + 2.5)
            p.fill(GREY); p.textCenter(px(t), bottom + 9, xLabel(t), 6.3)
        }
        for (s in series) {
            val pts = s.points.map { px(it.first) to py(it.second) }
            if (s.line && pts.size > 1) {
                p.stroke(s.color); p.lineWidth(if (s.marker) 1.0 else 1.3)
                var run = ArrayList<Pair<Double, Double>>()
                pts.forEachIndexed { i, pt -> if (i in s.breaks && run.size > 0) { p.polyline(run); run = ArrayList() }; run += pt }
                p.polyline(run)
            }
            if (s.marker) {
                pts.forEachIndexed { i, (x, y) ->
                    s.errors.getOrNull(i)?.takeIf { it > 0 }?.let { e ->
                        p.stroke(s.color); p.lineWidth(0.6)
                        val ya = py(s.points[i].second + e); val yb = py(s.points[i].second - e)
                        p.line(x, ya, x, yb); p.line(x - 1.6, ya, x + 1.6, ya); p.line(x - 1.6, yb, x + 1.6, yb)
                    }
                    p.fill(0xFFFFFF); p.circle(x, y, 2.6, fill = true, stroke = false)
                    p.fill(s.color); p.circle(x, y, 1.9, fill = true, stroke = false)
                }
            }
        }
        return true
    }

    private fun frame(p: PdfPage, left: Double, top: Double, right: Double, bottom: Double) {
        p.stroke(AXIS); p.lineWidth(0.6); p.line(left, bottom, right, bottom); p.line(left, top, left, bottom)
    }

    /** Legend chips in one row: a colour swatch (dot or line) and its label in ink. */
    fun legend(p: PdfPage, x: Double, y: Double, items: List<Triple<String, Int, Boolean>>) {
        var cx = x
        for ((label, color, line) in items) {
            if (line) { p.stroke(color); p.lineWidth(1.4); p.line(cx, y - 2.3, cx + 10, y - 2.3); cx += 13 }
            else { p.fill(color); p.circle(cx + 2.5, y - 2.3, 2.2, fill = true, stroke = false); cx += 8 }
            p.fill(INK); p.text(cx, y, label, 6.5); cx += PdfText.width(label, 6.5) + 10
        }
    }

    data class Bar(val label: String, val value: Double?, val color: Int)

    /** Vertical bars from zero, one per item, labels thinned to fit. A null value leaves a gap marked with a dash. */
    fun barChart(p: PdfPage, area: Rect, bars: List<Bar>, yUnit: String, guides: List<Pair<Double, String>> = emptyList()) {
        val left = area.x + 34; val bottom = area.y + area.h - 16; val top = area.y + 13; val right = area.x + area.w - 6
        val maxV = (bars.mapNotNull { it.value } + guides.map { it.first }).maxOrNull() ?: 1.0
        val yt = niceTicks(0.0, max(maxV, 1e-6), 4)
        val y1 = yt.last()
        fun py(v: Double) = bottom - v / y1 * (bottom - top)
        val step = if (yt.size > 1) yt[1] - yt[0] else 1.0
        p.lineWidth(0.4)
        for (t in yt) { p.stroke(GRID); p.line(left, py(t), right, py(t)); p.fill(GREY); p.textRight(left - 3, py(t) + 2.3, tickLabel(t, step), 6.3) }
        p.fill(MUTED); p.text(area.x, area.y + 5, yUnit, 6.0)
        val slot = (right - left) / max(1, bars.size)
        val bw = (slot - 2.0).coerceIn(0.6, 14.0)
        val labelEvery = max(1, ceil(bars.size / ((right - left) / 22.0)).toInt())
        bars.forEachIndexed { i, b ->
            val cx = left + slot * (i + 0.5)
            if (b.value == null) { p.fill(MUTED); p.textCenter(cx, bottom - 2, "-", 6.0) }
            else { p.fill(b.color); p.rect(cx - bw / 2, py(b.value), bw, bottom - py(b.value), fill = true, stroke = false) }
            if (i % labelEvery == 0) { p.fill(GREY); p.textCenter(cx, bottom + 9, PdfText.fit(b.label, 6.0, slot * labelEvery - 2), 6.0) }
        }
        for ((v, label) in guides) {
            p.stroke(GREY); p.lineWidth(0.6); p.dash(2.0, 2.0); p.line(left, py(v), right, py(v)); p.solid()
            p.fill(GREY); p.textRight(right - 1, py(v) - 2, label, 5.8)
        }
        frame(p, left, top, right, bottom)
    }

    /** A 16-sector compass rose of how many photos face each way; north up, counts on rings. */
    fun rose(p: PdfPage, cx: Double, cy: Double, r: Double, bearings: List<Double>, color: Int) {
        val counts = IntArray(16)
        for (b in bearings) counts[(Math.floorMod(Math.round(Angles.normalize360(b) / 22.5).toInt(), 16))]++
        val maxC = max(1, counts.maxOrNull() ?: 1)
        val ringStep = niceTicks(0.0, maxC.toDouble(), 3).let { if (it.size > 1) it[1] - it[0] else 1.0 }.let { max(1.0, floor(it)) }
        val top = ceil(maxC / ringStep) * ringStep
        p.lineWidth(0.4); p.stroke(GRID)
        var ring = ringStep
        while (ring <= top + 1e-9) { p.circle(cx, cy, r * ring / top); ring += ringStep }
        for (k in 0 until 8) { val a = Math.toRadians(k * 45.0); p.line(cx, cy, cx + r * kotlin.math.sin(a), cy - r * kotlin.math.cos(a)) }
        for (k in 0 until 16) {
            if (counts[k] == 0) continue
            val rr = r * counts[k] / top
            val pts = ArrayList<Pair<Double, Double>>()
            pts += cx to cy
            var a = k * 22.5 - 10.0
            while (a <= k * 22.5 + 10.0 + 1e-9) { val ar = Math.toRadians(a); pts += (cx + rr * kotlin.math.sin(ar)) to (cy - rr * kotlin.math.cos(ar)); a += 2.5 }
            p.fill(color); p.stroke(0xFFFFFF); p.lineWidth(0.8); p.polyline(pts, close = true, fill = true, stroke = true)
        }
        p.fill(INK)
        p.textCenter(cx, cy - r - 3, "N", 7.0, bold = true); p.textCenter(cx, cy + r + 8, "S", 6.5)
        p.text(cx + r + 3, cy + 2.3, "E", 6.5); p.textRight(cx - r - 3, cy + 2.3, "W", 6.5)
        p.fill(MUTED)
        ring = ringStep
        while (ring <= top + 1e-9) { p.text(cx + 1.5, cy - r * ring / top + 6, "${ring.toInt()}", 5.3); ring += ringStep }
    }

    /** Smallest and largest of the non-null values, or null. */
    fun range(vs: List<Double?>): Pair<Double, Double>? { val f = vs.filterNotNull(); return if (f.isEmpty()) null else f.min() to f.max() }

    fun median(vs: List<Double>): Double? {
        if (vs.isEmpty()) return null
        val s = vs.sorted(); val m = s.size / 2
        return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) / 2
    }
}

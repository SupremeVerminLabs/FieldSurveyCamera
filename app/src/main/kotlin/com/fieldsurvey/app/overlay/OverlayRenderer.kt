package com.fieldsurvey.app.overlay

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import com.fieldsurvey.core.CaptureRecord
import com.fieldsurvey.core.ExifOrientation
import com.fieldsurvey.core.OverlayConfig
import com.fieldsurvey.core.OverlayExtras
import com.fieldsurvey.core.OverlayGraphics
import com.fieldsurvey.core.PinKind
import com.fieldsurvey.core.OverlayLayout
import com.fieldsurvey.core.OverlayPlacement
import com.fieldsurvey.core.OverlayPlan
import java.io.File
import java.io.OutputStream
import kotlin.math.max

sealed interface OverlayOutcome {
    data class Ok(val bytesWritten: Long) : OverlayOutcome
    data class Failed(val message: String) : OverlayOutcome
}

/**
 * Draws an [OverlayPlan] (all text/layout decided by tested pure code in :core) onto a copy of the image.
 * The ORIGINAL file is only ever read. The output is upright (EXIF orientation applied to the pixels, tag = 1).
 * The stored->upright geometry is derived from the unit-tested ExifOrientation mapping, not hand-written matrices.
 */
object OverlayRenderer {

    /** Full-resolution overlay copy written to [out]. Returns Failed (never throws) so the original capture is unaffected. */
    fun renderFull(original: File, record: CaptureRecord, config: OverlayConfig, jpegQuality: Int, out: OutputStream, extras: OverlayExtras = OverlayExtras()): OverlayOutcome {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(original.path, bounds)
            if (bounds.outWidth <= 0) return OverlayOutcome.Failed("Could not read image dimensions")
            val needBytes = 2L * bounds.outWidth.toLong() * bounds.outHeight.toLong() * 4L
            if (needBytes > Runtime.getRuntime().maxMemory() * 9 / 10) {
                return OverlayOutcome.Failed("Image too large to render in memory (${bounds.outWidth}x${bounds.outHeight}); original is unaffected")
            }
            val stored = BitmapFactory.decodeFile(original.path, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 })
                ?: return OverlayOutcome.Failed("Could not decode image")
            try {
                val orientation = record.image.exifOrientation
                val plan = OverlayLayout.compute(record, config, stored.width, stored.height, orientation, extras)
                val upright = drawUpright(stored, orientation, plan, 1.0)
                try {
                    upright.compress(Bitmap.CompressFormat.JPEG, jpegQuality.coerceIn(50, 100), out)
                    OverlayOutcome.Ok(0L)
                } finally { upright.recycle() }
            } finally { stored.recycle() }
        } catch (e: OutOfMemoryError) {
            OverlayOutcome.Failed("Out of memory while rendering overlay; original is unaffected")
        } catch (e: Exception) {
            OverlayOutcome.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    /** Down-sampled preview of the overlay for the gallery (never written to disk). */
    fun renderPreview(original: File, record: CaptureRecord, config: OverlayConfig, maxDimPx: Int, extras: OverlayExtras = OverlayExtras()): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(original.path, bounds)
            if (bounds.outWidth <= 0) return null
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / sample > maxDimPx * 2) sample *= 2
            val stored = BitmapFactory.decodeFile(original.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
            try {
                val orientation = record.image.exifOrientation
                // Layout is computed against the FULL-resolution geometry, then scaled to the preview bitmap.
                val full = OverlayLayout.compute(record, config, record.image.widthPx, record.image.heightPx, orientation, extras)
                val scale = ExifOrientation.uprightSize(stored.width, stored.height, orientation).first.toDouble() / full.uprightWidth
                drawUpright(stored, orientation, full, scale)
            } finally { stored.recycle() }
        } catch (e: Exception) { null } catch (e: OutOfMemoryError) { null }
    }

    private fun drawUpright(stored: Bitmap, orientation: Int, plan: OverlayPlan, scale: Double): Bitmap {
        val (uw, uh) = ExifOrientation.uprightSize(stored.width, stored.height, orientation)
        val out = Bitmap.createBitmap(uw, uh, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawBitmap(stored, storedToUprightMatrix(stored.width, stored.height, orientation), Paint(Paint.FILTER_BITMAP_FLAG))
        drawPlan(canvas, plan, scale)
        return out
    }

    /** Matrix taking stored-bitmap coordinates to upright coordinates, built from three mapped corners of the tested geometry. */
    internal fun storedToUprightMatrix(w: Int, h: Int, orientation: Int): Matrix {
        fun map(x: Double, y: Double) = ExifOrientation.storedToUpright(x, y, w.toDouble(), h.toDouble(), orientation)
        val (x0, y0) = map(0.0, 0.0); val (x1, y1) = map(w.toDouble(), 0.0); val (x2, y2) = map(0.0, h.toDouble())
        val src = floatArrayOf(0f, 0f, w.toFloat(), 0f, 0f, h.toFloat())
        val dst = floatArrayOf(x0.toFloat(), y0.toFloat(), x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat())
        return Matrix().also { it.setPolyToPoly(src, 0, dst, 0, 3) }
    }

    private const val HORIZON = 0xCC6EE7FF.toInt()
    private const val PIN_MARKER = 0xFFFF6EC7.toInt()
    private const val PIN_NO_HEIGHT = 0xFFFFB0E0.toInt()
    private const val PIN_SKY = 0xFFFFC040.toInt()
    private const val ACCENT = 0xFFFFD54F.toInt()

    private fun pinColor(k: PinKind) = when (k) { PinKind.MARKER -> PIN_MARKER; PinKind.MARKER_NO_HEIGHT -> PIN_NO_HEIGHT; PinKind.SKY -> PIN_SKY }

    /** Text with a dark outline so it reads on sky and on rock. */
    private fun outlined(canvas: Canvas, text: String, x: Float, y: Float, paint: Paint) {
        val fill = paint.color
        paint.style = Paint.Style.STROKE; paint.strokeWidth = paint.textSize * 0.16f; paint.color = 0xCC000000.toInt()
        canvas.drawText(text, x, y, paint)
        paint.style = Paint.Style.FILL; paint.color = fill
        canvas.drawText(text, x, y, paint)
    }

    /** AR graphics: grid, horizon, pitch ladder, pins, then the compass tape on top. Coordinates are upright-image pixels times [s]. */
    private fun drawGraphics(canvas: Canvas, g: OverlayGraphics, s: Double) {
        val w = canvas.width.toFloat(); val h = canvas.height.toFloat()
        val sw = (g.strokePx * s).toFloat().coerceAtLeast(1f)
        val lp = (g.labelPx * s).toFloat()
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = sw; strokeCap = Paint.Cap.ROUND }
        val shadow = Paint(line).apply { color = 0x88000000.toInt(); strokeWidth = sw * 2.2f }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = lp; typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) }
        fun X(v: Double) = (v * s).toFloat()

        if (g.grid) {
            line.color = 0x66FFFFFF
            for (i in 1..2) { canvas.drawLine(w * i / 3f, 0f, w * i / 3f, h, line); canvas.drawLine(0f, h * i / 3f, w, h * i / 3f, line) }
        }
        if (g.horizon.size >= 2) {
            line.color = HORIZON
            val cx = w / 2f; val gap = w * 0.06f
            for (k in 0 until g.horizon.size - 1) {
                val a = g.horizon[k]; val b = g.horizon[k + 1]
                if (kotlin.math.abs(X(a.x) - cx) < gap && kotlin.math.abs(X(b.x) - cx) < gap) continue
                canvas.drawLine(X(a.x), X(a.y), X(b.x), X(b.y), shadow); canvas.drawLine(X(a.x), X(a.y), X(b.x), X(b.y), line)
            }
        }
        if (g.ladder.isNotEmpty()) {
            line.color = HORIZON; text.color = HORIZON; text.textSize = lp * 0.8f
            for (m in g.ladder) {
                canvas.save(); canvas.rotate(m.rotationDeg.toFloat(), X(m.x), X(m.y))
                val l = X(m.halfLenPx)
                canvas.drawLine(X(m.x) - l, X(m.y), X(m.x) + l, X(m.y), shadow); canvas.drawLine(X(m.x) - l, X(m.y), X(m.x) + l, X(m.y), line)
                m.label?.let { outlined(canvas, it, X(m.x) + l + lp * 0.3f, X(m.y) + lp * 0.3f, text) }
                canvas.restore()
            }
            text.textSize = lp
        }
        for (p in g.pins) {
            val c = pinColor(p.kind); val x = X(p.x); val y = X(p.y); val r = lp * 0.38f
            val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c }
            canvas.drawCircle(x, y, r + sw, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCC000000.toInt() })
            canvas.drawCircle(x, y, r, fill)
            text.color = c
            val tw = text.measureText(p.label)
            val tx = (x - tw / 2f).coerceIn(lp * 0.3f, w - tw - lp * 0.3f)
            val ty = if (y - r * 2.2f - lp < 0) y + r * 2.2f + lp else y - r * 2.2f
            outlined(canvas, p.label, tx, ty, text)
        }
        g.tape?.let { t ->
            val th = X(t.heightPx)
            canvas.drawRect(0f, 0f, w, th, Paint().apply { color = 0x99000000.toInt() })
            line.color = 0xFFF2F5F2.toInt(); text.color = 0xFFF2F5F2.toInt(); text.textSize = lp * 0.85f
            for (k in t.ticks) {
                val x = X(k.x)
                canvas.drawLine(x, 0f, x, th * (if (k.major) 0.38f else 0.2f), line)
                k.label?.let { canvas.drawText(it, x - text.measureText(it) / 2f, th * 0.38f + lp * 0.85f, text) }
            }
            for ((x0, kind) in t.marks) {
                val x = X(x0); val tri = android.graphics.Path().apply { moveTo(x, th - lp * 0.55f); lineTo(x - lp * 0.35f, th); lineTo(x + lp * 0.35f, th); close() }
                canvas.drawPath(tri, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = pinColor(kind) })
            }
            // centre pointer and the bearing it points at
            text.textSize = lp; text.color = ACCENT
            val label = t.centerLabel; val tw = text.measureText(label)
            canvas.drawRect(w / 2f - tw / 2f - lp * 0.3f, th, w / 2f + tw / 2f + lp * 0.3f, th + lp * 1.3f, Paint().apply { color = 0xCC0B0F0B.toInt() })
            canvas.drawText(label, w / 2f - tw / 2f, th + lp * 1.0f, text)
            line.color = ACCENT; canvas.drawLine(w / 2f, 0f, w / 2f, th, line)
        }
    }

    private fun drawPlan(canvas: Canvas, plan: OverlayPlan, s: Double) {
        plan.crosshair?.let { c ->
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c.colorArgb; strokeWidth = (c.thicknessPx * s).toFloat().coerceAtLeast(1f); style = Paint.Style.STROKE }
            val cx = (c.centerX * s).toFloat(); val cy = (c.centerY * s).toFloat(); val r = (c.halfSizePx * s).toFloat()
            val gap = r * 0.25f
            canvas.drawLine(cx - r, cy, cx - gap, cy, p); canvas.drawLine(cx + gap, cy, cx + r, cy, p)
            canvas.drawLine(cx, cy - r, cx, cy - gap, p); canvas.drawLine(cx, cy + gap, cx, cy + r, p)
        }
        plan.graphics?.let { drawGraphics(canvas, it, s) }
        if (plan.lines.isEmpty()) return

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = plan.textColorArgb; textSize = (plan.textSizePx * s).toFloat(); typeface = Typeface.MONOSPACE
        }
        val margin = (plan.marginPx * s).toFloat()
        val maxW = (plan.maxTextWidthPx * s).toFloat()
        val spacing = (plan.lineSpacingPx * s).toFloat()

        val wrapped = plan.lines.flatMap { wrap(it, textPaint, maxW) }
        val blockW = wrapped.maxOf { textPaint.measureText(it) }
        val blockH = spacing * wrapped.size
        val pad = margin * 0.5f
        val w = canvas.width.toFloat(); val h = canvas.height.toFloat()

        val left = when (plan.placement) {
            OverlayPlacement.TOP_LEFT, OverlayPlacement.BOTTOM_LEFT -> margin
            OverlayPlacement.TOP_CENTER, OverlayPlacement.BOTTOM_CENTER -> (w - blockW) / 2f
            OverlayPlacement.TOP_RIGHT, OverlayPlacement.BOTTOM_RIGHT -> w - margin - blockW
        }
        val tapeH = plan.graphics?.tape?.let { (it.heightPx * s).toFloat() } ?: 0f
        val top = when (plan.placement) {
            OverlayPlacement.TOP_LEFT, OverlayPlacement.TOP_CENTER, OverlayPlacement.TOP_RIGHT -> margin + tapeH   // below the compass tape
            else -> h - margin - blockH
        }
        plan.backgroundArgb?.let { bg ->
            canvas.drawRect(RectF(left - pad, top - pad, left + blockW + pad, top + blockH + pad), Paint().apply { color = bg })
        }
        val fm = textPaint.fontMetrics
        wrapped.forEachIndexed { i, line ->
            val lineW = textPaint.measureText(line)
            val x = if (plan.placement == OverlayPlacement.TOP_CENTER || plan.placement == OverlayPlacement.BOTTOM_CENTER) left + (blockW - lineW) / 2f else left
            val baseline = top + spacing * i + (spacing - (fm.descent - fm.ascent)) / 2f - fm.ascent
            canvas.drawText(line, x, baseline, textPaint)
        }
    }

    /** Greedy word wrap; words longer than the width are split by characters. Never drops text. */
    internal fun wrap(text: String, paint: Paint, maxWidth: Float): List<String> {
        if (paint.measureText(text) <= maxWidth) return listOf(text)
        val out = ArrayList<String>(); var cur = StringBuilder()
        fun flush() { if (cur.isNotEmpty()) { out += cur.toString(); cur = StringBuilder() } }
        for (word in text.split(' ')) {
            val candidate = if (cur.isEmpty()) word else "$cur $word"
            if (paint.measureText(candidate) <= maxWidth) { cur = StringBuilder(candidate); continue }
            flush()
            if (paint.measureText(word) <= maxWidth) { cur = StringBuilder(word); continue }
            for (ch in word) {
                if (paint.measureText(cur.toString() + ch) > maxWidth) flush()
                cur.append(ch)
            }
        }
        flush()
        return out
    }
}

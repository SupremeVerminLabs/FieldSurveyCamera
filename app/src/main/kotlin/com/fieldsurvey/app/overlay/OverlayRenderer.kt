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
    fun renderFull(original: File, record: CaptureRecord, config: OverlayConfig, jpegQuality: Int, out: OutputStream): OverlayOutcome {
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
                val plan = OverlayLayout.compute(record, config, stored.width, stored.height, orientation)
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
    fun renderPreview(original: File, record: CaptureRecord, config: OverlayConfig, maxDimPx: Int): Bitmap? {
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
                val full = OverlayLayout.compute(record, config, record.image.widthPx, record.image.heightPx, orientation)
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

    private fun drawPlan(canvas: Canvas, plan: OverlayPlan, s: Double) {
        plan.crosshair?.let { c ->
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c.colorArgb; strokeWidth = (c.thicknessPx * s).toFloat().coerceAtLeast(1f); style = Paint.Style.STROKE }
            val cx = (c.centerX * s).toFloat(); val cy = (c.centerY * s).toFloat(); val r = (c.halfSizePx * s).toFloat()
            val gap = r * 0.25f
            canvas.drawLine(cx - r, cy, cx - gap, cy, p); canvas.drawLine(cx + gap, cy, cx + r, cy, p)
            canvas.drawLine(cx, cy - r, cx, cy - gap, p); canvas.drawLine(cx, cy + gap, cx, cy + r, p)
        }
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
        val top = when (plan.placement) {
            OverlayPlacement.TOP_LEFT, OverlayPlacement.TOP_CENTER, OverlayPlacement.TOP_RIGHT -> margin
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

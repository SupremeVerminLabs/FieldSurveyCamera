package com.fieldsurvey.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.fieldsurvey.app.overlay.OverlayRenderer
import java.io.File
import kotlin.math.max

/** Down-sampled, orientation-corrected decoding for the gallery. Display only: files on disk are never modified. */
object ImageLoading {
    private val cache = object : LruCache<String, Bitmap>(24 * 1024) {          // 24 MB of thumbnails
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024
    }

    /** Cached: callers must never recycle the result, because the cache hands the same bitmap to the next caller. */
    fun loadUpright(file: File, exifOrientation: Int, maxDimPx: Int): Bitmap? {
        val key = "${file.path}|${file.lastModified()}|$exifOrientation|$maxDimPx"
        cache.get(key)?.let { return it }
        val out = decodeUpright(file, exifOrientation, maxDimPx) ?: return null
        cache.put(key, out)
        return out
    }

    /**
     * Not cached, so the caller owns the bitmap and may recycle it (exports). The longest side is at least [maxDimPx] and under twice
     * that (or the photo's own size when smaller).
     */
    fun decodeUpright(file: File, exifOrientation: Int, maxDimPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxDimPx) sample *= 2
        val src = try { BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) } catch (e: OutOfMemoryError) { null } ?: return null
        return if (exifOrientation == 1) src else {
            val m = OverlayRenderer.storedToUprightMatrix(src.width, src.height, exifOrientation)
            Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true).also { if (it !== src) src.recycle() }
        }
    }
}

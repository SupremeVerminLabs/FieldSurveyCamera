package com.fieldsurvey.app.export

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import com.fieldsurvey.app.AppContainer
import com.fieldsurvey.app.map.DatasetKind
import com.fieldsurvey.app.map.LocalTileServer
import com.fieldsurvey.core.BasemapImage
import com.fieldsurvey.core.BasemapRequest
import com.fieldsurvey.core.CaptureRecord
import com.fieldsurvey.core.CompositeTerrain
import com.fieldsurvey.core.SurveyBasemap
import com.fieldsurvey.core.SurveyReportExtras
import com.fieldsurvey.core.SurveyTrack
import com.fieldsurvey.core.TerrainParams
import com.fieldsurvey.core.TerrainRender
import com.fieldsurvey.core.TerrainStyle
import com.fieldsurvey.core.TileMosaic
import okhttp3.CacheControl
import okhttp3.Request
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

/**
 * What the survey PDF's maps and charts can use from the phone, gathered once per export (call off the main thread).
 * Nothing here goes online: map pictures come from imported imagery, USGS tiles already saved from earlier map viewing,
 * or terrain shading from the phone's elevation data. Tracks are the GPS tracks recorded while the photos were taken.
 */
object SurveyPdfMaps {
    /** Extras for [records]: basemap and terrain only when [maps] is on, tracks only when [tracks] is on. */
    fun extras(c: AppContainer, records: List<CaptureRecord>, maps: Boolean = true, tracks: Boolean = true): SurveyReportExtras {
        val terrain = runCatching { c.datasets.terrain() }.getOrNull()
        return SurveyReportExtras(
            basemap = if (maps) Basemap(c, terrain) else null,
            tracks = if (tracks) surveyTracks(c, records) else emptyList(),
            terrain = terrain,
        )
    }

    private const val TRACK_MARGIN_MS = 15 * 60_000L

    /** Tracks whose recording overlaps the photos' time span (plus 15 minutes either side), cut to that window. */
    fun surveyTracks(c: AppContainer, records: List<CaptureRecord>): List<SurveyTrack> {
        if (records.isEmpty()) return emptyList()
        val t0 = records.minOf { it.time.epochMs } - TRACK_MARGIN_MS
        val t1 = records.maxOf { it.time.epochMs } + TRACK_MARGIN_MS
        return runCatching {
            c.tracks.list()
                .filter { m -> m.createdMs <= t1 && (m.endedMs ?: Long.MAX_VALUE) >= t0 }
                .mapNotNull { m ->
                    val pts = c.tracks.load(m.id).points.filter { it.timeMs in t0..t1 }
                    if (pts.size >= 2) SurveyTrack(m.name, pts) else null
                }
                .take(5)
        }.getOrDefault(emptyList())
    }

    /** USGS imagery tiles stop at zoom 16 (matching the map screen); deeper maps magnify those. */
    private const val USGS_MAX_ZOOM = 16
    /** Terrain shading is drawn no deeper than this; SRTM and most imported DEMs hold no more detail. */
    private const val SHADE_MAX_ZOOM = 16

    private class Basemap(private val c: AppContainer, private val terrain: CompositeTerrain?) : SurveyBasemap {
        private val cache = object : LinkedHashMap<String, Bitmap?>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap?>): Boolean = size > 48
        }
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

        private fun cached(key: String, load: () -> Bitmap?): Bitmap? = synchronized(cache) {
            if (cache.containsKey(key)) cache[key] else load().also { cache[key] = it }
        }

        private fun decode(bytes: ByteArray?): Bitmap? = bytes?.takeIf { it.isNotEmpty() }?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull() }

        /** A tile of one source at z/x/y, or null when that source has nothing there. */
        private fun usgs(z: Int, x: Int, y: Int): Bitmap? = cached("usgs/$z/$x/$y") {
            val req = Request.Builder().url("${LocalTileServer.ONLINE_BASE}/${LocalTileServer.USGS_IMAGERY}/MapServer/tile/$z/$y/$x").cacheControl(CacheControl.FORCE_CACHE).build()
            runCatching { c.tileServer.client.newCall(req).execute().use { r -> if (r.isSuccessful) decode(r.body?.bytes()) else null } }.getOrNull()
        }

        private fun mbtiles(id: String, z: Int, x: Int, y: Int): Bitmap? = cached("mbt/$id/$z/$x/$y") { decode(runCatching { c.datasets.mbtilesTile(id, z, x, y) }.getOrNull()) }

        private fun shade(z: Int, x: Int, y: Int): Bitmap? = cached("ter/$z/$x/$y") {
            val t = terrain ?: return@cached null
            runCatching { TerrainRender.tile(t, z, x, y, TerrainStyle.MULTI_HILLSHADE, TerrainParams()) }.getOrNull()
                ?.let { Bitmap.createBitmap(it, TerrainRender.SIZE, TerrainRender.SIZE, Bitmap.Config.ARGB_8888) }
        }

        override fun render(req: BasemapRequest): BasemapImage? {
            val (s, w, n, e) = req.bounds().let { listOf(it[0], it[1], it[2], it[3]) }
            val imagery = c.datasets.datasets.value.filter { d ->
                d.kind == DatasetKind.IMAGERY && d.enabled && (d.bounds?.let { b -> b[0] <= n && b[2] >= s && b[1] <= e && b[3] >= w } ?: true)
            }
            val out = Bitmap.createBitmap(req.outWidthPx, req.outHeightPx, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            canvas.drawColor(Color.rgb(244, 241, 234))
            val used = LinkedHashSet<String>()
            var drawn = 0
            for (piece in TileMosaic.pieces(req)) {
                val dst = RectF(piece.left.toFloat(), piece.top.toFloat(), piece.right.toFloat(), piece.bottom.toFloat())
                fun draw(maxZoom: Int, label: String, get: (Int, Int, Int) -> Bitmap?): Boolean {
                    val crop = TileMosaic.fromAncestor(piece.z, piece.x, piece.y, maxZoom)
                    val bmp = get(crop.z, crop.x, crop.y) ?: return false
                    val k = bmp.width / 256.0
                    val src = Rect((crop.left * k).roundToInt(), (crop.top * k).roundToInt(), ((crop.left + crop.size) * k).roundToInt(), ((crop.top + crop.size) * k).roundToInt())
                    canvas.drawBitmap(bmp, src, dst, paint)
                    used += label; drawn++
                    return true
                }
                imagery.any { d ->
                    val label = "Imported imagery: ${d.name}" + (d.attribution?.let { " ($it)" } ?: "")
                    (d.minZoom ?: 0) <= piece.z && draw(d.maxZoom ?: 18, label) { z, x, y -> mbtiles(d.id, z, x, y) }
                } || draw(USGS_MAX_ZOOM, "USGS The National Map imagery (public domain), saved on the phone from earlier map viewing") { z, x, y -> usgs(z, x, y) }
                    || draw(SHADE_MAX_ZOOM, "Shaded relief from the phone's elevation data") { z, x, y -> shade(z, x, y) }
            }
            if (drawn == 0) { out.recycle(); return null }
            val bytes = ByteArrayOutputStream().also { out.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
            out.recycle()
            return BasemapImage(bytes, used.joinToString("; "))
        }
    }
}

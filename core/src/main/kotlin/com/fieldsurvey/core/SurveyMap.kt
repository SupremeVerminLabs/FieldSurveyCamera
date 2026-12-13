package com.fieldsurvey.core

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * A window of the Web Mercator world for a map picture: at tile zoom [zoom], world pixels [x0]..[x0]+[spanX] across and
 * [y0]..[y0]+[spanY] down, to be drawn into an [outWidthPx] x [outHeightPx] picture (which may magnify or shrink the tiles).
 */
data class BasemapRequest(val zoom: Int, val x0: Double, val y0: Double, val spanX: Double, val spanY: Double, val outWidthPx: Int, val outHeightPx: Int) {
    /** (south, west, north, east) of the window. */
    fun bounds(): DoubleArray {
        val (n, w) = WebMercator.fromPixel(x0, y0, zoom)
        val (s, e) = WebMercator.fromPixel(x0 + spanX, y0 + spanY, zoom)
        return doubleArrayOf(s, w, n, e)
    }
}

/** The picture for a [BasemapRequest] as a JPEG covering exactly the requested window. [source] names what it shows, for the map's caption. */
class BasemapImage(val jpeg: ByteArray, val source: String)

/** Supplies map pictures from whatever the phone has offline (imported imagery, cached online tiles, shaded terrain); null when it has nothing there. */
fun interface SurveyBasemap {
    fun render(req: BasemapRequest): BasemapImage?
}

/** A recorded GPS track to draw on the site map and chart. */
data class SurveyTrack(val name: String, val points: List<TrackPoint>)

/**
 * Optional material for the survey report beyond the photos: a basemap, GPS tracks recorded during the survey, and an elevation
 * model for the ground height at each photo. Everything is optional; with none of it the report still has every page, with plain maps.
 */
data class SurveyReportExtras(
    val basemap: SurveyBasemap? = null,
    val tracks: List<SurveyTrack> = emptyList(),
    val terrain: CompositeTerrain? = null,
)

/** One 256-px tile placed in a basemap picture: where tile z/x/y lands, in output pixels. */
data class TilePiece(val z: Int, val x: Int, val y: Int, val left: Double, val top: Double, val right: Double, val bottom: Double)

/** The part of an ancestor tile that holds a deeper tile, for sources that stop at a lower zoom. */
data class TileCrop(val z: Int, val x: Int, val y: Int, val left: Double, val top: Double, val size: Double)

object TileMosaic {
    /** Every tile the window needs and where it goes in the output picture. Tiles outside the world are left out. */
    fun pieces(req: BasemapRequest): List<TilePiece> {
        val t = WebMercator.TILE.toDouble()
        val n = 1 shl req.zoom
        val kx = req.outWidthPx / req.spanX; val ky = req.outHeightPx / req.spanY
        val out = ArrayList<TilePiece>()
        for (ty in floor(req.y0 / t).toInt()..floor((req.y0 + req.spanY - 1e-9) / t).toInt()) {
            if (ty < 0 || ty >= n) continue
            for (tx in floor(req.x0 / t).toInt()..floor((req.x0 + req.spanX - 1e-9) / t).toInt()) {
                if (tx < 0 || tx >= n) continue
                out += TilePiece(req.zoom, tx, ty, (tx * t - req.x0) * kx, (ty * t - req.y0) * ky, ((tx + 1) * t - req.x0) * kx, ((ty + 1) * t - req.y0) * ky)
            }
        }
        return out
    }

    /** Tile z/x/y taken from its ancestor at [maxZoom] (or itself when z <= maxZoom): which ancestor, and the square inside it. */
    fun fromAncestor(z: Int, x: Int, y: Int, maxZoom: Int): TileCrop {
        if (z <= maxZoom) return TileCrop(z, x, y, 0.0, 0.0, WebMercator.TILE.toDouble())
        val d = z - maxZoom
        val size = WebMercator.TILE.toDouble() / (1 shl d)
        return TileCrop(maxZoom, x shr d, y shr d, (x - ((x shr d) shl d)) * size, (y - ((y shr d) shl d)) * size, size)
    }
}

/**
 * A map drawn in a rectangle of a PDF page ([x], [y], [w], [h] in points): Web Mercator at tile zoom [zoom], world pixel
 * ([wx0], [wy0]) at the top-left corner and [pxPerPt] world pixels per point. North is up.
 */
class MapFrame(val x: Double, val y: Double, val w: Double, val h: Double, val zoom: Int, val wx0: Double, val wy0: Double, val pxPerPt: Double, private val outRes: Double) {
    fun toPage(lat: Double, lon: Double): Pair<Double, Double> {
        val (px, py) = WebMercator.toPixel(lat, lon, zoom)
        return (x + (px - wx0) / pxPerPt) to (y + (py - wy0) / pxPerPt)
    }

    fun latLonAt(pageX: Double, pageY: Double): Pair<Double, Double> = WebMercator.fromPixel(wx0 + (pageX - x) * pxPerPt, wy0 + (pageY - y) * pxPerPt, zoom)

    val centerLat: Double get() = latLonAt(x + w / 2, y + h / 2).first

    /** Ground metres per point at the map's centre (Web Mercator scale changes with latitude; small over a site). */
    val metresPerPt: Double get() = WebMercator.metresPerPixel(centerLat, zoom.toDouble()) * pxPerPt

    /** Paper scale when printed at 100 %: 1 : this. */
    val scaleDenominator: Double get() = metresPerPt / (0.0254 / 72.0)

    fun contains(px: Double, py: Double, pad: Double = 0.0) = px >= x - pad && px <= x + w + pad && py >= y - pad && py <= y + h + pad

    fun request(): BasemapRequest = BasemapRequest(zoom, wx0, wy0, w * pxPerPt, h * pxPerPt,
        max(1, (w * outRes).roundToInt()), max(1, (h * outRes).roundToInt()))

    companion object {
        private const val R = 6_378_137.0

        /**
         * Frames [points] (lat, lon) in the rectangle with a [margin] fraction of space around them, never closer in than
         * [minSpanM] across. The picture is about [dpi] (at most [maxPx] on its longest side); the tile zoom is the one whose
         * tiles best match that resolution, capped at [maxZoom].
         */
        fun fit(
            x: Double, y: Double, w: Double, h: Double, points: List<Pair<Double, Double>>, minSpanM: Double,
            margin: Double = 0.12, dpi: Double = 170.0, maxPx: Int = 2200, maxZoom: Int = 19,
        ): MapFrame {
            require(points.isNotEmpty())
            val z0 = points.map { WebMercator.toPixel(it.first, it.second, 0) }
            val minX = z0.minOf { it.first }; val maxX = z0.maxOf { it.first }
            val minY = z0.minOf { it.second }; val maxY = z0.maxOf { it.second }
            val lat = points.map { it.first }.average()
            val mpp0 = 2 * PI * R * cos(Math.toRadians(lat)) / WebMercator.TILE        // metres per zoom-0 world pixel
            val minSpan0 = minSpanM / mpp0
            val spanX = max(maxX - minX, minSpan0) * (1 + 2 * margin)
            val spanY = max(maxY - minY, minSpan0) * (1 + 2 * margin)
            val ptPer0 = min(w / spanX, h / spanY)                                       // points per zoom-0 world pixel
            val outRes = min(dpi / 72.0, maxPx / max(w, h))
            val z = (ln(outRes * ptPer0) / ln(2.0)).roundToInt().coerceIn(0, maxZoom)
            val pxPerPt = 2.0.pow(z) / ptPer0
            val cx = (minX + maxX) / 2 * 2.0.pow(z); val cy = (minY + maxY) / 2 * 2.0.pow(z)
            return MapFrame(x, y, w, h, z, cx - w / 2 * pxPerPt, cy - h / 2 * pxPerPt, pxPerPt, outRes)
        }

        /** Grid step for lat/lon ticks: 1, 2 or 5 times a power of ten degrees, giving about [target] lines across [spanDeg]. */
        fun gridStep(spanDeg: Double, target: Int = 4): Double {
            if (spanDeg <= 0) return 1.0
            val raw = spanDeg / target
            val e = 10.0.pow(floor(log10(raw)))
            val f = raw / e
            return e * when { f >= 5 -> 5.0; f >= 2 -> 2.0; else -> 1.0 }
        }

        /** Decimals needed to show grid values [step] apart. */
        fun gridDecimals(step: Double) = ceil(-log10(step) - 1e-9).toInt().coerceIn(0, 6)
    }
}

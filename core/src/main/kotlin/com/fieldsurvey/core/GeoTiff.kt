package com.fieldsurvey.core

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.zip.Inflater
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Random-access bytes (a file, or an array in tests). Reads are positional, so several threads may share one source. */
interface ByteSource : AutoCloseable {
    val size: Long
    fun read(pos: Long, len: Int): ByteArray
}

class ArraySource(private val b: ByteArray) : ByteSource {
    override val size get() = b.size.toLong()
    override fun read(pos: Long, len: Int): ByteArray {
        require(pos >= 0 && pos + len <= b.size) { "read past end of data" }
        return b.copyOfRange(pos.toInt(), pos.toInt() + len)
    }
    override fun close() {}
}

class FileSource(path: Path) : ByteSource {
    private val ch = FileChannel.open(path, StandardOpenOption.READ)
    override val size: Long = ch.size()
    override fun read(pos: Long, len: Int): ByteArray {
        require(pos >= 0 && pos + len <= size) { "read past end of file (truncated dataset?)" }
        val bb = ByteBuffer.allocate(len); var p = pos
        while (bb.hasRemaining()) { val n = ch.read(bb, p); if (n < 0) throw java.io.EOFException("unexpected end of file"); p += n }
        return bb.array()
    }
    override fun close() = ch.close()
}

class GeoTiffException(msg: String) : Exception(msg)

/** One resolution level of a single-band raster: level 0 is full resolution, later levels are the file's own overviews. */
class RasterLevel internal constructor(
    val width: Int, val height: Int,
    internal val blockW: Int, internal val blockH: Int, internal val tiled: Boolean,
    internal val offsets: LongArray, internal val counts: LongArray,
    /** Ground size of one pixel in CRS units along x and y (dy is negative for north-up rasters). */
    val dx: Double, val dy: Double,
    /** CRS coordinates of the CENTRE of pixel (0, 0). */
    val x0: Double, val y0: Double,
)

/**
 * Minimal, dependency-free GeoTIFF reader for single-band elevation rasters (e.g. USGS 3DEP 1 m / 1/3" DEMs, GDAL output).
 * Supports classic TIFF and BigTIFF, strips and tiles, no/LZW/Deflate/PackBits compression, predictors 1/2/3, 8-64-bit int and float
 * samples, overviews in later IFDs, GDAL_NODATA, PixelIsArea/PixelIsPoint, vertical units in metres or feet.
 * Anything it cannot place or read correctly is REJECTED with a reason ([GeoTiffException]); it never guesses.
 * Reads are windowed: only the blocks a query touches are read and decoded (with a small LRU cache), never the whole raster.
 */
class GeoTiff private constructor(
    private val src: ByteSource,
    private val order: ByteOrder,
    val levels: List<RasterLevel>,
    private val bitsPerSample: Int,
    private val sampleFormat: Int,
    private val compression: Int,
    private val predictor: Int,
    val crs: Crs,
    val noData: Double?,
    /** Multiply raw values by this to get metres (1.0 unless the file states feet). */
    val verticalScale: Double,
    /** Human-readable vertical datum / units, e.g. "NAVD88 (EPSG:5703), metres" or "not stated (assumed metres)". */
    val verticalInfo: String,
    private val cacheBlocks: Int,
) : AutoCloseable {

    val width get() = levels[0].width
    val height get() = levels[0].height

    /** Pixel size of the full-resolution level in ground metres (approximate for geographic rasters, at the raster's centre). */
    val cellSizeM: Double by lazy { cellM(levels[0]) }

    fun cellM(l: RasterLevel): Double = if (crs.projected) min(abs(l.dx), abs(l.dy)) else {
        val lat = (l.y0 + l.dy * l.height / 2.0) * Math.PI / 180
        min(abs(l.dx) * 111_320.0 * kotlin.math.cos(lat), abs(l.dy) * 110_574.0)
    }

    /** Bounding box in lat/lon (south, west, north, east), from the projected corners and edge midpoints. */
    val boundsLatLon: DoubleArray by lazy {
        val l = levels[0]
        val xs = listOf(l.x0 - l.dx / 2, l.x0 + l.dx * (l.width - 0.5)); val ys = listOf(l.y0 - l.dy / 2, l.y0 + l.dy * (l.height - 0.5))
        val pts = buildList {
            for (x in xs) for (y in ys) add(crs.toLatLon(x, y))
            add(crs.toLatLon((xs[0] + xs[1]) / 2, ys[0])); add(crs.toLatLon((xs[0] + xs[1]) / 2, ys[1]))
            add(crs.toLatLon(xs[0], (ys[0] + ys[1]) / 2)); add(crs.toLatLon(xs[1], (ys[0] + ys[1]) / 2))
        }
        doubleArrayOf(pts.minOf { it.first }, pts.minOf { it.second }, pts.maxOf { it.first }, pts.maxOf { it.second })
    }

    // ---- windowed block access -----------------------------------------------------------------------------------------
    private data class BlockKey(val level: Int, val index: Int)
    private val cache = object : LinkedHashMap<BlockKey, FloatArray>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<BlockKey, FloatArray>?) = size > cacheBlocks
    }

    private fun block(levelIndex: Int, index: Int): FloatArray {
        val key = BlockKey(levelIndex, index)
        synchronized(cache) { cache[key]?.let { return it } }
        val l = levels[levelIndex]
        val decoded = decodeBlock(l, index)
        synchronized(cache) { cache[key] = decoded }
        return decoded
    }

    /** Raw value (metres, NaN for nodata or outside) of pixel (col, row) at [levelIndex]. */
    fun pixel(col: Int, row: Int, levelIndex: Int = 0): Float {
        val l = levels[levelIndex]
        if (col < 0 || row < 0 || col >= l.width || row >= l.height) return Float.NaN
        val bx = col / l.blockW; val by = row / l.blockH
        val perRow = if (l.tiled) (l.width + l.blockW - 1) / l.blockW else 1
        val idx = by * perRow + bx
        if (idx >= l.offsets.size) return Float.NaN
        val b = block(levelIndex, idx)
        val lc = col - bx * l.blockW; val lr = row - by * l.blockH
        return b[lr * l.blockW + lc]
    }

    /** Bilinear elevation (metres) at CRS coordinates; null outside the raster or when any of the 4 neighbours is nodata. */
    fun sampleXY(x: Double, y: Double, levelIndex: Int = 0): Double? {
        val l = levels[levelIndex]
        val fc = (x - l.x0) / l.dx; val fr = (y - l.y0) / l.dy
        if (fc < -0.5 || fr < -0.5 || fc > l.width - 0.5 || fr > l.height - 0.5) return null
        val c0 = floor(fc).toInt().coerceIn(0, max(0, l.width - 2)); val r0 = floor(fr).toInt().coerceIn(0, max(0, l.height - 2))
        val tx = (fc - c0).coerceIn(0.0, 1.0); val ty = (fr - r0).coerceIn(0.0, 1.0)
        val c1 = min(c0 + 1, l.width - 1); val r1 = min(r0 + 1, l.height - 1)
        val a = pixel(c0, r0, levelIndex); val b = pixel(c1, r0, levelIndex); val c = pixel(c0, r1, levelIndex); val d = pixel(c1, r1, levelIndex)
        if (a.isNaN() || b.isNaN() || c.isNaN() || d.isNaN()) return null
        return (a * (1 - tx) * (1 - ty) + b * tx * (1 - ty) + c * (1 - tx) * ty + d * tx * ty)
    }

    fun sampleLatLon(lat: Double, lon: Double, levelIndex: Int = 0): Double? {
        val (x, y) = crs.fromLatLon(lat, lon)
        return sampleXY(x, y, levelIndex)
    }

    /** Coarsest level whose pixel is no larger than [maxCellM]; level 0 if none is fine enough. Used to read overviews when zoomed out. */
    fun levelFor(maxCellM: Double): Int {
        var best = 0
        for (i in levels.indices) if (cellM(levels[i]) <= maxCellM) best = i
        return best
    }

    override fun close() = src.close()

    // ---- decoding -----------------------------------------------------------------------------------------------------
    private fun decodeBlock(l: RasterLevel, index: Int): FloatArray {
        val n = l.blockW * l.blockH
        val out = FloatArray(n) { Float.NaN }
        val off = l.offsets[index]; val cnt = l.counts[index]
        if (off == 0L || cnt == 0L) return out              // sparse (empty) block: nodata
        if (cnt > 256L * 1024 * 1024) throw GeoTiffException("Block too large ($cnt bytes)")
        val raw = src.read(off, cnt.toInt())
        val bps = bitsPerSample / 8
        // rows actually present in this block (last strip may be short)
        val rows = if (l.tiled) l.blockH else min(l.blockH, l.height - index * l.blockH)
        val expected = l.blockW * rows * bps
        val data = when (compression) {
            1 -> raw
            5 -> Lzw.decode(raw, expected)
            8, 32946 -> inflate(raw, expected)
            32773 -> packBits(raw, expected)
            else -> throw GeoTiffException("unsupported compression $compression")
        }
        if (data.size < expected) throw GeoTiffException("Block $index decoded to ${data.size} bytes, expected $expected (corrupt or truncated file)")
        val rowBytes = l.blockW * bps
        if (predictor == 3) {
            val tmp = ByteArray(rowBytes)
            for (r in 0 until rows) {
                val base = r * rowBytes
                for (i in 1 until rowBytes) data[base + i] = (data[base + i] + data[base + i - 1]).toByte()
                System.arraycopy(data, base, tmp, 0, rowBytes)
                // byte planes are stored most-significant first; rebuild each sample big-endian
                for (k in 0 until l.blockW) for (b in 0 until bps) data[base + k * bps + b] = tmp[b * l.blockW + k]
            }
        }
        val bb = ByteBuffer.wrap(data, 0, expected).order(if (predictor == 3) ByteOrder.BIG_ENDIAN else order)
        val nd = noData
        for (i in 0 until l.blockW * rows) {
            var v: Double = when (sampleFormat) {
                3 -> if (bps == 4) bb.getFloat(i * 4).toDouble() else bb.getDouble(i * 8)
                2 -> when (bps) { 1 -> bb.get(i).toDouble(); 2 -> bb.getShort(i * 2).toDouble(); 4 -> bb.getInt(i * 4).toDouble(); else -> bb.getLong(i * 8).toDouble() }
                else -> when (bps) { 1 -> (bb.get(i).toInt() and 0xFF).toDouble(); 2 -> (bb.getShort(i * 2).toInt() and 0xFFFF).toDouble(); 4 -> (bb.getInt(i * 4).toLong() and 0xFFFFFFFFL).toDouble(); else -> bb.getLong(i * 8).toDouble() }
            }
            out[i] = v.toFloat()
        }
        if (predictor == 2) {      // horizontal differencing of integers: undo per row, on the integer values
            for (r in 0 until rows) {
                val base = r * l.blockW
                for (c in 1 until l.blockW) {
                    val s = out[base + c].toDouble() + out[base + c - 1].toDouble()
                    out[base + c] = wrapInt(s).toFloat()
                }
            }
        }
        for (i in 0 until l.blockW * rows) {
            val v = out[i]
            out[i] = if (v.isNaN() || (nd != null && (v.toDouble() == nd || abs(v - nd) < 1e-3 * max(1.0, abs(nd)))) || v < -1e10f || v > 1e10f) Float.NaN else (v * verticalScale).toFloat()
        }
        return out
    }

    private fun wrapInt(s: Double): Double {
        val bits = bitsPerSample
        val mod = Math.pow(2.0, bits.toDouble())
        var v = s % mod; if (v < 0) v += mod
        return if (sampleFormat == 2 && v >= mod / 2) v - mod else v
    }

    private fun inflate(raw: ByteArray, expected: Int): ByteArray {
        val inf = Inflater(); inf.setInput(raw)
        val out = ByteArray(expected); var n = 0
        try { while (n < expected && !inf.finished()) { val k = inf.inflate(out, n, expected - n); if (k == 0 && (inf.needsInput() || inf.needsDictionary())) break; n += k } } finally { inf.end() }
        return if (n == expected) out else out.copyOf(n)
    }

    private fun packBits(raw: ByteArray, expected: Int): ByteArray {
        val o = ByteArrayOutputStream(expected); var i = 0
        while (i < raw.size && o.size() < expected) {
            val h = raw[i++].toInt()
            when {
                h >= 0 -> { val n = min(h + 1, raw.size - i); o.write(raw, i, n); i += n }
                h != -128 -> { val n = -h + 1; val b = raw[i++].toInt(); repeat(n) { o.write(b) } }
            }
        }
        return o.toByteArray()
    }

    companion object {
        /** Opens and validates. [cacheBlocks] bounds memory: typical 256x256 float blocks are 256 KB each. */
        /** Largest block read in one piece (pixels). A file stored as one huge block would need hundreds of MB at once. */
        const val MAX_BLOCK_PIXELS = 16_000_000L

        fun open(src: ByteSource, cacheBlocks: Int = 96, maxBlockPixels: Long = MAX_BLOCK_PIXELS): GeoTiff {
            try { return parse(src, cacheBlocks, maxBlockPixels) } catch (e: GeoTiffException) { src.close(); throw e } catch (e: Exception) { src.close(); throw GeoTiffException("Not a readable TIFF: ${e.message}") }
        }

        private class Ifd(val tags: Map<Int, Entry>)
        private class Entry(val type: Int, val count: Long, val valueOrOffset: ByteArray)

        private fun typeSize(t: Int) = when (t) { 1, 2, 6, 7 -> 1; 3, 8 -> 2; 4, 9, 11, 13 -> 4; 5, 10, 12, 16, 17, 18 -> 8; else -> 0 }

        private fun parse(src: ByteSource, cacheBlocks: Int, maxBlockPixels: Long): GeoTiff {
            if (src.size < 16) throw GeoTiffException("File too small to be a TIFF")
            val h = src.read(0, 16)
            val order = when { h[0] == 'I'.code.toByte() && h[1] == 'I'.code.toByte() -> ByteOrder.LITTLE_ENDIAN; h[0] == 'M'.code.toByte() && h[1] == 'M'.code.toByte() -> ByteOrder.BIG_ENDIAN; else -> throw GeoTiffException("Not a TIFF file") }
            val hb = ByteBuffer.wrap(h).order(order)
            val magic = hb.getShort(2).toInt()
            val big = when (magic) { 42 -> false; 43 -> true; else -> throw GeoTiffException("Not a TIFF file (magic $magic)") }
            var ifdOff = if (big) hb.getLong(8) else (hb.getInt(4).toLong() and 0xFFFFFFFFL)
            val ifds = ArrayList<Ifd>(); val seen = HashSet<Long>()
            while (ifdOff != 0L && ifds.size < 32 && seen.add(ifdOff)) {
                val cntBytes = src.read(ifdOff, if (big) 8 else 2)
                val n = if (big) ByteBuffer.wrap(cntBytes).order(order).long else (ByteBuffer.wrap(cntBytes).order(order).short.toLong() and 0xFFFF)
                if (n <= 0 || n > 4096) throw GeoTiffException("Bad IFD entry count $n")
                val es = if (big) 20 else 12
                val body = ByteBuffer.wrap(src.read(ifdOff + (if (big) 8 else 2), (n * es + (if (big) 8 else 4)).toInt())).order(order)
                val tags = HashMap<Int, Entry>()
                for (i in 0 until n.toInt()) {
                    val p = i * es
                    val tag = body.getShort(p).toInt() and 0xFFFF; val type = body.getShort(p + 2).toInt() and 0xFFFF
                    val count = if (big) body.getLong(p + 4) else (body.getInt(p + 4).toLong() and 0xFFFFFFFFL)
                    val inlineSize = if (big) 8 else 4
                    val total = count * typeSize(type)
                    val vbytes = if (total <= inlineSize) ByteArray(total.toInt()).also { body.position(p + (if (big) 12 else 8)); body.get(it) } else {
                        if (total > 64L * 1024 * 1024) throw GeoTiffException("Tag $tag too large")
                        val off = if (big) body.getLong(p + 12) else (body.getInt(p + 8).toLong() and 0xFFFFFFFFL)
                        src.read(off, total.toInt())
                    }
                    tags[tag] = Entry(type, count, vbytes)
                }
                ifds += Ifd(tags)
                ifdOff = if (big) body.getLong((n * es).toInt()) else (body.getInt((n * es).toInt()).toLong() and 0xFFFFFFFFL)
            }
            if (ifds.isEmpty()) throw GeoTiffException("TIFF has no images")

            fun nums(e: Entry?): DoubleArray? {
                if (e == null) return null
                val b = ByteBuffer.wrap(e.valueOrOffset).order(order)
                return DoubleArray(e.count.toInt()) { i ->
                    when (e.type) {
                        1, 7 -> (b.get(i).toInt() and 0xFF).toDouble(); 6 -> b.get(i).toDouble()
                        3 -> (b.getShort(i * 2).toInt() and 0xFFFF).toDouble(); 8 -> b.getShort(i * 2).toDouble()
                        4, 13 -> (b.getInt(i * 4).toLong() and 0xFFFFFFFFL).toDouble(); 9 -> b.getInt(i * 4).toDouble()
                        16, 18 -> b.getLong(i * 8).toDouble(); 17 -> b.getLong(i * 8).toDouble()
                        11 -> b.getFloat(i * 4).toDouble(); 12 -> b.getDouble(i * 8)
                        5 -> (b.getInt(i * 8).toLong() and 0xFFFFFFFFL).toDouble() / (b.getInt(i * 8 + 4).toLong() and 0xFFFFFFFFL).toDouble()
                        10 -> b.getInt(i * 8).toDouble() / b.getInt(i * 8 + 4).toDouble()
                        else -> throw GeoTiffException("Unsupported TIFF field type ${e.type}")
                    }
                }
            }
            fun longs(e: Entry?): LongArray? {
                if (e == null) return null
                val b = ByteBuffer.wrap(e.valueOrOffset).order(order)
                return LongArray(e.count.toInt()) { i -> when (e.type) { 3 -> (b.getShort(i * 2).toInt() and 0xFFFF).toLong(); 4, 13 -> b.getInt(i * 4).toLong() and 0xFFFFFFFFL; 16, 18 -> b.getLong(i * 8); else -> throw GeoTiffException("Bad offset type ${e.type}") } }
            }
            fun ascii(e: Entry?): String? = e?.valueOrOffset?.toString(Charsets.US_ASCII)?.trimEnd('\u0000', ' ', '|')

            val main = ifds[0].tags
            val spp = nums(main[277])?.get(0)?.toInt() ?: 1
            if (spp != 1) throw GeoTiffException("This file has $spp bands; an elevation raster must have exactly 1 (imagery should be converted to MBTiles)")
            val bits = nums(main[258])?.get(0)?.toInt() ?: 1
            val fmt = nums(main[339])?.get(0)?.toInt() ?: 1
            if (bits !in listOf(8, 16, 32, 64) || fmt !in 1..3 || (fmt == 3 && bits !in listOf(32, 64))) throw GeoTiffException("Unsupported sample type ($bits-bit, format $fmt)")
            val comp = nums(main[259])?.get(0)?.toInt() ?: 1
            if (comp !in listOf(1, 5, 8, 32946, 32773)) throw GeoTiffException(
                if (comp == 34887) "LERC compression is not supported; re-save with: gdal_translate -co COMPRESS=DEFLATE -co PREDICTOR=3 -co TILED=YES in.tif out.tif"
                else "Compression $comp is not supported (use none, LZW or DEFLATE)")
            val pred = nums(main[317])?.get(0)?.toInt() ?: 1
            if (pred !in 1..3 || (pred == 3 && fmt != 3) || (pred == 2 && fmt == 3)) throw GeoTiffException("Unsupported predictor $pred for this sample type")

            // ---- georeferencing ----
            val keys = nums(main[34735]) ?: throw GeoTiffException("No GeoTIFF georeferencing (GeoKeyDirectory missing): cannot place this raster")
            val dbl = nums(main[34736]); val asc = ascii(main[34737])
            val geo = HashMap<Int, Any>()
            val nk = keys[3].toInt()
            for (k in 0 until nk) {
                val id = keys[4 + k * 4].toInt(); val loc = keys[5 + k * 4].toInt(); val cnt = keys[6 + k * 4].toInt(); val v = keys[7 + k * 4].toInt()
                geo[id] = when (loc) { 0 -> v; 34736 -> dbl?.getOrNull(v) ?: 0.0; 34737 -> asc?.substring(v.coerceAtMost(asc.length), (v + cnt).coerceAtMost(asc.length))?.trimEnd('|') ?: ""; else -> v }
            }
            val modelType = (geo[1024] as? Int) ?: 0
            val rasterType = (geo[1025] as? Int) ?: 1
            val epsg = when (modelType) {
                1 -> (geo[3072] as? Int) ?: 0
                2 -> (geo[2048] as? Int) ?: 0
                else -> (geo[3072] as? Int) ?: (geo[2048] as? Int) ?: 0
            }
            if (epsg == 32767 || epsg == 0) throw GeoTiffException("Coordinate system is user-defined or missing; reproject first: gdalwarp -t_srs EPSG:32611 in.tif out.tif (pick your UTM zone)")
            val crs = Crs.fromEpsg(epsg) ?: throw GeoTiffException("Coordinate system EPSG:$epsg is not supported yet. Supported: WGS84/NAD83 geographic, WGS84/NAD83/NAD83(2011) UTM. Reproject with: gdalwarp -t_srs EPSG:326NN in.tif out.tif")
            if (crs.projected) {
                val lin = (geo[3076] as? Int) ?: 9001
                if (lin != 9001) throw GeoTiffException("Horizontal units are not metres (unit code $lin); reproject to a metric UTM zone first")
            }

            val vUnits = (geo[4099] as? Int)
            val vScale = when (vUnits) { null, 9001 -> 1.0; 9002 -> 0.3048; 9003 -> 1200.0 / 3937.0; else -> throw GeoTiffException("Unsupported vertical unit code $vUnits") }
            val vCs = (geo[4096] as? Int)
            val vName = when (vCs) { 5703 -> "NAVD88 (EPSG:5703)"; 5773 -> "EGM96 geoid (EPSG:5773)"; 3855 -> "EGM2008 geoid (EPSG:3855)"; 4326, 4979 -> "WGS84 ellipsoid"; null -> "datum not stated"; else -> "EPSG:$vCs" }
            val vInfo = "$vName, " + when (vUnits) { null -> "units not stated (assumed metres)"; 9001 -> "metres"; 9002 -> "feet (converted to metres)"; else -> "US survey feet (converted to metres)" }

            val noData = ascii(ifds[0].tags[42113])?.trim()?.toDoubleOrNull()

            // affine: tiepoint + scale, or a transformation matrix without rotation
            val scale = nums(main[33550]); val tie = nums(main[33922]); val mat = nums(main[34264])
            var dx: Double; var dy: Double; var ox: Double; var oy: Double
            if (scale != null && tie != null && tie.size >= 6) {
                dx = scale[0]; dy = -scale[1]
                ox = tie[3] - tie[0] * dx; oy = tie[4] - tie[1] * dy
            } else if (mat != null && mat.size >= 16) {
                if (abs(mat[1]) > 1e-12 || abs(mat[4]) > 1e-12) throw GeoTiffException("Rotated or sheared rasters are not supported; warp to a north-up grid first (gdalwarp)")
                dx = mat[0]; dy = mat[5]; ox = mat[3]; oy = mat[7]
            } else throw GeoTiffException("No pixel-to-map transform in the file: cannot place this raster")
            if (dx == 0.0 || dy == 0.0) throw GeoTiffException("Zero pixel size in the georeferencing")
            // ox/oy are the outer corner of pixel (0,0) for PixelIsArea; the centre for PixelIsPoint
            val cx0 = if (rasterType == 2) ox else ox + dx / 2; val cy0 = if (rasterType == 2) oy else oy + dy / 2

            val w0 = nums(main[256])?.firstOrNull()?.toInt() ?: throw GeoTiffException("Image width is missing"); val h0 = nums(main[257])?.firstOrNull()?.toInt() ?: throw GeoTiffException("Image height is missing")
            val levels = ArrayList<RasterLevel>()
            for ((i, ifd) in ifds.withIndex()) {
                val t = ifd.tags
                if (i > 0) {
                    val sub = nums(t[254])?.get(0)?.toInt() ?: 0
                    if (sub and 1 == 0) continue                                    // not a reduced-resolution image (e.g. a mask or page)
                    if ((nums(t[277])?.get(0)?.toInt() ?: 1) != 1 || (nums(t[258])?.get(0)?.toInt() ?: 1) != bits) continue
                    if ((nums(t[259])?.get(0)?.toInt() ?: 1) != comp || (nums(t[317])?.get(0)?.toInt() ?: 1) != pred) continue
                }
                val w = nums(t[256])?.get(0)?.toInt() ?: continue; val hh = nums(t[257])?.get(0)?.toInt() ?: continue
                val tiled = t.containsKey(322)
                val bw = if (tiled) nums(t[322])?.firstOrNull()?.toInt() ?: throw GeoTiffException("Tile width is missing") else w
                val bh = if (tiled) nums(t[323])?.firstOrNull()?.toInt() ?: throw GeoTiffException("Tile height is missing") else (nums(t[278])?.get(0)?.toLong()?.coerceAtMost(hh.toLong())?.toInt() ?: hh)
                if (bw.toLong() * bh > maxBlockPixels) {
                    if (i > 0) continue                                             // an overview stored in one huge piece: just don't use it
                    throw GeoTiffException("This file is stored in one huge piece (${bw} × ${bh} pixels), too big to read on a phone. Re-export it tiled (for example GDAL -co TILED=YES) and import it again.")
                }
                val offs = longs(if (tiled) t[324] else t[273]) ?: throw GeoTiffException("Missing data offsets")
                val cnts = longs(if (tiled) t[325] else t[279]) ?: throw GeoTiffException("Missing data byte counts")
                val sx = w0.toDouble() / w; val sy = h0.toDouble() / hh
                // overview pixel centres: the overview covers the same extent with larger pixels
                val ldx = dx * sx; val ldy = dy * sy
                val lx0 = (cx0 - dx / 2) + ldx / 2; val ly0 = (cy0 - dy / 2) + ldy / 2
                levels += RasterLevel(w, hh, bw, bh, tiled, offs, cnts, ldx, ldy, if (i == 0) cx0 else lx0, if (i == 0) cy0 else ly0)
            }
            return GeoTiff(src, order, levels.sortedBy { -it.width.toLong() * it.height }, bits, fmt, comp, pred, crs, noData, vScale, vInfo, cacheBlocks)
        }
    }
}

/** TIFF LZW (MSB-first codes, 9-12 bits, ClearCode 256, EOI 257, "early change"). */
object Lzw {
    fun decode(input: ByteArray, expected: Int): ByteArray {
        val out = ByteArrayOutputStream(max(16, expected))
        val prefix = IntArray(4096); val suffix = ByteArray(4096); val length = IntArray(4096)
        for (i in 0 until 256) { suffix[i] = i.toByte(); length[i] = 1; prefix[i] = -1 }
        var bits = 9; var next = 258; var old = -1
        var bitPos = 0L; val totalBits = input.size * 8L
        val buf = ByteArray(4096)
        fun firstByte(code: Int): Byte { var c = code; while (prefix[c] >= 0) c = prefix[c]; return suffix[c] }
        fun emit(code: Int) {
            val len = length[code]; var c = code; var i = len - 1
            while (i >= 0) { buf[i] = suffix[c]; c = prefix[c]; i-- }
            out.write(buf, 0, len)
        }
        while (bitPos + bits <= totalBits && out.size() < expected) {
            var code = 0
            for (k in 0 until bits) { val p = bitPos + k; code = (code shl 1) or ((input[(p ushr 3).toInt()].toInt() ushr (7 - (p and 7).toInt())) and 1) }
            bitPos += bits
            if (code == 257) break
            if (code == 256) { bits = 9; next = 258; old = -1; continue }
            if (old == -1) { if (code > 255) break; emit(code); old = code; continue }
            if (code < next) {
                emit(code)
                if (next < 4096) { prefix[next] = old; suffix[next] = firstByte(code); length[next] = length[old] + 1; next++ }
            } else if (code == next) {
                if (next < 4096) { prefix[next] = old; suffix[next] = firstByte(old); length[next] = length[old] + 1; next++ }
                emit(code)
            } else break   // corrupt stream
            old = code
            if (next + 1 >= (1 shl bits) && bits < 12) bits++
        }
        return out.toByteArray()
    }
}

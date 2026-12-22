package com.fieldsurvey.app.map

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import com.fieldsurvey.app.data.DiagnosticLog
import com.fieldsurvey.core.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Largest side, in pixels, of a ground-overlay image kept for drawing (4096² ARGB is 64 MB in memory). */
private const val MAX_OVERLAY_PX = 4096
private const val MAX_KMZ_BYTES = 256L * 1024 * 1024
private const val MAX_VECTOR_TEXT_BYTES = 96L * 1024 * 1024

enum class DatasetKind(val label: String) { DEM("Elevation (GeoTIFF)"), IMAGERY("Imagery (MBTiles)"), VECTOR("Vector (KML/KMZ/GPX/GeoJSON)") }

data class DatasetInfo(
    val id: String, val kind: DatasetKind, val name: String, val originalName: String, val bytes: Long, val addedMs: Long,
    val enabled: Boolean,
    /** south, west, north, east */
    val bounds: DoubleArray?,
    val resolutionM: Double?, val crs: String?, val datumNote: String?, val verticalInfo: String?,
    val surface: SurfaceKind = SurfaceKind.UNKNOWN,
    val minM: Double? = null, val maxM: Double? = null,
    val minZoom: Int? = null, val maxZoom: Int? = null, val format: String? = null,
    val attribution: String? = null, val featureCount: Int? = null, val overlayCount: Int? = null,
    val warnings: List<String> = emptyList(),
    /** Number of reduced-resolution levels in a DEM (0 = none: slower and noisier when zoomed out). */
    val overviews: Int? = null,
) {
    fun covers(lat: Double, lon: Double) = bounds != null && lat >= bounds[0] && lat <= bounds[2] && lon >= bounds[1] && lon <= bounds[3]

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("kind", kind.name); put("name", name); put("originalName", originalName); put("bytes", bytes); put("addedMs", addedMs); put("enabled", enabled)
        bounds?.let { put("bounds", JSONArray(it.toList())) }
        put("resolutionM", resolutionM ?: JSONObject.NULL); put("crs", crs ?: JSONObject.NULL); put("datumNote", datumNote ?: JSONObject.NULL)
        put("verticalInfo", verticalInfo ?: JSONObject.NULL); put("surface", surface.name); put("minM", minM ?: JSONObject.NULL); put("maxM", maxM ?: JSONObject.NULL)
        put("minZoom", minZoom ?: JSONObject.NULL); put("maxZoom", maxZoom ?: JSONObject.NULL); put("format", format ?: JSONObject.NULL)
        put("attribution", attribution ?: JSONObject.NULL); put("featureCount", featureCount ?: JSONObject.NULL); put("overlayCount", overlayCount ?: JSONObject.NULL)
        put("warnings", JSONArray(warnings)); put("overviews", overviews ?: JSONObject.NULL)
    }

    companion object {
        private fun JSONObject.d(k: String) = if (isNull(k) || !has(k)) null else getDouble(k)
        private fun JSONObject.i(k: String) = if (isNull(k) || !has(k)) null else getInt(k)
        private fun JSONObject.s(k: String) = if (isNull(k) || !has(k)) null else getString(k)
        fun fromJson(j: JSONObject) = DatasetInfo(
            j.getString("id"), DatasetKind.valueOf(j.getString("kind")), j.getString("name"), j.optString("originalName"), j.optLong("bytes"), j.optLong("addedMs"),
            j.optBoolean("enabled", true), j.optJSONArray("bounds")?.let { a -> DoubleArray(4) { a.getDouble(it) } },
            j.d("resolutionM"), j.s("crs"), j.s("datumNote"), j.s("verticalInfo"),
            runCatching { SurfaceKind.valueOf(j.getString("surface")) }.getOrDefault(SurfaceKind.UNKNOWN), j.d("minM"), j.d("maxM"),
            j.i("minZoom"), j.i("maxZoom"), j.s("format"), j.s("attribution"), j.i("featureCount"), j.i("overlayCount"),
            j.optJSONArray("warnings")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(), j.i("overviews"))
    }
}

data class ImportProgress(val name: String, val copied: Long, val total: Long?, val stage: String)

class ImportCancelled : Exception("Import cancelled")

/**
 * Offline map and terrain datasets, each in files/datasets/<id>/:
 *   original.<ext>  byte-for-byte copy of the imported file (never modified)
 *   features.geojson, img/...  derived from vector files
 *   manifest.json   written LAST and atomically: a folder without it is an interrupted import and is removed on start.
 */
class DatasetStore(private val context: Context, private val hgt: () -> Pair<ElevationModel, DoubleArray>?) {
    private val root = File(context.filesDir, "datasets").also { it.mkdirs() }
    private val _list = MutableStateFlow<List<DatasetInfo>>(emptyList())
    val datasets: StateFlow<List<DatasetInfo>> = _list
    private val tiffs = ConcurrentHashMap<String, GeoTiff>()
    private val mbtiles = ConcurrentHashMap<String, SQLiteDatabase>()
    @Volatile private var preferredDem: String? = null
    private val prefs = context.getSharedPreferences("datasets", Context.MODE_PRIVATE)
    /** Bumped whenever the terrain set changes, so tile caches and the map style refresh. */
    val terrainVersion = MutableStateFlow(0)

    init {
        preferredDem = prefs.getString("preferred_dem", null)
        // interrupted imports: found now, deleted on a background thread, since a half-copied map of several GB can take long enough
        // to freeze the start. Only folders that exist now are touched, so an import started meanwhile is safe.
        val leftovers = (root.listFiles() ?: emptyArray()).filter { it.isDirectory && !File(it, "manifest.json").exists() }
        if (leftovers.isNotEmpty()) Thread({ leftovers.forEach { it.deleteRecursively() } }, "dataset-cleanup").apply { isDaemon = true; start() }
        reload()
    }

    fun dir(id: String) = File(root, id)
    private fun original(info: DatasetInfo) = File(dir(info.id), "original." + info.originalName.substringAfterLast('.', "bin").lowercase())

    @Synchronized private fun reload() {
        _list.value = (root.listFiles() ?: emptyArray()).mapNotNull { d -> runCatching { DatasetInfo.fromJson(JSONObject(File(d, "manifest.json").readText())) }.getOrNull() }.sortedBy { it.addedMs }
    }

    private fun writeManifest(info: DatasetInfo) {
        val tmp = File(dir(info.id), "manifest.json.tmp"); tmp.writeText(info.toJson().toString())
        if (!tmp.renameTo(File(dir(info.id), "manifest.json"))) { File(dir(info.id), "manifest.json").delete(); tmp.renameTo(File(dir(info.id), "manifest.json")) }
    }

    @Synchronized fun update(id: String, f: (DatasetInfo) -> DatasetInfo) {
        val cur = _list.value.firstOrNull { it.id == id } ?: return
        writeManifest(f(cur)); reload()
        if (cur.kind == DatasetKind.DEM) { closeDem(id); terrainVersion.value++ }
    }

    fun preferred(): String? = preferredDem
    fun setPreferred(id: String?) { preferredDem = id; prefs.edit().putString("preferred_dem", id).apply(); terrainVersion.value++ }

    @Synchronized fun delete(id: String) {
        closeDem(id); mbtiles.remove(id)?.close()
        dir(id).deleteRecursively(); if (preferredDem == id) setPreferred(null)
        reload(); terrainVersion.value++
    }

    private fun closeDem(id: String) { tiffs.remove(id)?.close() }

    // ---------------------------------------------------------------- import
    private fun displayName(uri: Uri): String = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "dataset"

    private fun sizeOf(uri: Uri): Long? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }
    }.getOrNull()

    /**
     * Copies, validates and registers one file. Throws with a user-readable message on anything unsupported; nothing is left behind on failure.
     * [cancelled] is polled during the copy and between stages.
     */
    fun import(uri: Uri, surface: SurfaceKind, progress: (ImportProgress) -> Unit, cancelled: () -> Boolean): DatasetInfo {
        val name = displayName(uri)
        val ext = name.substringAfterLast('.', "").lowercase()
        val kind = when (ext) {
            "tif", "tiff" -> DatasetKind.DEM
            "mbtiles" -> DatasetKind.IMAGERY
            "kml", "kmz", "gpx", "geojson", "json" -> DatasetKind.VECTOR
            "las", "laz", "copc" -> throw IllegalArgumentException("Raw LiDAR point clouds ($ext) are not processed on the phone. Make a bare-earth DEM GeoTIFF on a computer first (see the Offline data help).")
            "hgt", "zip" -> throw IllegalArgumentException("SRTM .hgt tiles are imported in Settings → Crosshair coordinates (they stay the fallback terrain).")
            else -> throw IllegalArgumentException("Unsupported file type .$ext. Supported: GeoTIFF elevation (.tif), MBTiles imagery, KML/KMZ, GPX, GeoJSON.")
        }
        val id = "ds_" + UUID.randomUUID().toString().take(8)
        val d = dir(id); d.mkdirs()
        try {
            val total = sizeOf(uri)
            val part = File(d, "original.$ext.part")
            context.contentResolver.openInputStream(uri)?.use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(1 shl 16); var n: Int; var copied = 0L; var last = 0L
                    while (input.read(buf).also { n = it } > 0) {
                        if (cancelled()) throw ImportCancelled()
                        out.write(buf, 0, n); copied += n
                        if (copied - last > (1 shl 20)) { last = copied; progress(ImportProgress(name, copied, total, "Copying")) }
                    }
                }
            } ?: throw IllegalArgumentException("Cannot open the file")
            val orig = File(d, "original.$ext"); if (!part.renameTo(orig)) throw IllegalStateException("Could not save the copy")
            if (cancelled()) throw ImportCancelled()
            progress(ImportProgress(name, orig.length(), orig.length(), "Checking"))
            val base = DatasetInfo(id, kind, name.substringBeforeLast('.'), name, orig.length(), System.currentTimeMillis(), true, null, null, null, null, null, surface)
            val info = when (kind) {
                DatasetKind.DEM -> validateDem(base, orig, cancelled)
                DatasetKind.IMAGERY -> validateMbtiles(base, orig)
                DatasetKind.VECTOR -> validateVector(base, orig, ext)
            }
            if (cancelled()) throw ImportCancelled()
            writeManifest(info); reload()
            if (kind == DatasetKind.DEM) terrainVersion.value++
            return info
        } catch (e: Throwable) {
            d.deleteRecursively()
            if (e !is ImportCancelled) DiagnosticLog.add("Dataset import failed for $name: ${e.message}")
            throw e
        }
    }

    private fun validateDem(base: DatasetInfo, f: File, cancelled: () -> Boolean): DatasetInfo {
        val t = try { GeoTiff.open(FileSource(f.toPath()), cacheBlocks = 32) } catch (e: GeoTiffException) { throw IllegalArgumentException(e.message) }
        t.use { tiff ->
            // elevation range from a coarse grid on the smallest level (for the colour ramp); every block read is bounded by the LRU cache
            val lvl = tiff.levels.size - 1; val l = tiff.levels[lvl]
            var lo = Double.MAX_VALUE; var hi = -Double.MAX_VALUE; var any = false
            val steps = 32
            for (i in 0 until steps) { if (cancelled()) throw ImportCancelled()
                for (j in 0 until steps) {
                    val v = tiff.pixel((l.width - 1) * j / (steps - 1), (l.height - 1) * i / (steps - 1), lvl)
                    if (!v.isNaN()) { any = true; lo = minOf(lo, v.toDouble()); hi = maxOf(hi, v.toDouble()) }
                } }
            val warn = buildList {
                if (!any) add("No elevation values found on a sample grid: the raster may be empty or all nodata")
                if (tiff.levels.size == 1 && tiff.width * tiff.height > 4096 * 4096) add("No overviews: zoomed-out terrain will draw slowly. Add them on a computer with: gdaladdo -r average file.tif 2 4 8 16 32")
                if (tiff.noData == null) add("No nodata value declared: missing areas may show as real elevations")
            }
            return base.copy(bounds = tiff.boundsLatLon, resolutionM = tiff.cellSizeM, crs = tiff.crs.label, datumNote = tiff.crs.datumNote, verticalInfo = tiff.verticalInfo,
                minM = if (any) lo else null, maxM = if (any) hi else null, warnings = warn, overviews = tiff.levels.size - 1,
                maxZoom = WebMercator.nativeZoom(tiff.cellSizeM, (tiff.boundsLatLon[0] + tiff.boundsLatLon[2]) / 2))
        }
    }

    private fun validateMbtiles(base: DatasetInfo, f: File): DatasetInfo {
        val db = try { SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READONLY) } catch (e: Exception) { throw IllegalArgumentException("Not a readable MBTiles (SQLite) file: ${e.message}") }
        db.use {
            val meta = HashMap<String, String>()
            runCatching { it.rawQuery("SELECT name, value FROM metadata", null).use { c -> while (c.moveToNext()) meta[c.getString(0)] = c.getString(1) } }
            val fmt = meta["format"]?.lowercase() ?: sniffFormat(it)
            if (fmt == "pbf" || fmt == "mvt") throw IllegalArgumentException("This MBTiles holds vector tiles, which need a style; only raster (PNG/JPEG/WebP) MBTiles are supported for now")
            if (fmt !in listOf("png", "jpg", "jpeg", "webp")) throw IllegalArgumentException("Unknown tile format '$fmt' in this MBTiles")
            val zr = it.rawQuery("SELECT MIN(zoom_level), MAX(zoom_level) FROM tiles", null).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getInt(0) to c.getInt(1) else null }
                ?: throw IllegalArgumentException("This MBTiles contains no tiles")
            val minZ = meta["minzoom"]?.toIntOrNull() ?: zr.first; val maxZ = meta["maxzoom"]?.toIntOrNull() ?: zr.second
            val b = meta["bounds"]?.split(',')?.mapNotNull { s -> s.trim().toDoubleOrNull() }?.takeIf { l -> l.size == 4 }?.let { l -> doubleArrayOf(l[1], l[0], l[3], l[2]) }
                ?: boundsFromTiles(it, zr.second)
            if (b[0] < -90 || b[2] > 90 || b[1] < -180 || b[3] > 180 || b[0] >= b[2]) throw IllegalArgumentException("The bounds in this MBTiles are invalid; cannot place it")
            val mid = (b[0] + b[2]) / 2
            return base.copy(name = meta["name"]?.takeIf { n -> n.isNotBlank() } ?: base.name, bounds = b, format = fmt, minZoom = minZ, maxZoom = maxZ,
                attribution = meta["attribution"], resolutionM = WebMercator.metresPerPixel(mid, maxZ.toDouble()), crs = "Web Mercator tiles (EPSG:3857)")
        }
    }

    private fun sniffFormat(db: SQLiteDatabase): String = db.rawQuery("SELECT tile_data FROM tiles LIMIT 1", null).use { c ->
        if (!c.moveToFirst()) return "unknown"
        val b = c.getBlob(0)
        when { b.size > 3 && b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte() -> "png"; b.size > 2 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() -> "jpg"
            b.size > 12 && String(b, 8, 4, Charsets.US_ASCII) == "WEBP" -> "webp"; b.size > 1 && b[0] == 0x1F.toByte() -> "pbf"; else -> "unknown" }
    }

    private fun boundsFromTiles(db: SQLiteDatabase, z: Int): DoubleArray = db.rawQuery("SELECT MIN(tile_column), MAX(tile_column), MIN(tile_row), MAX(tile_row) FROM tiles WHERE zoom_level = ?", arrayOf(z.toString())).use { c ->
        c.moveToFirst()
        val n = 1 shl z
        val x0 = c.getInt(0); val x1 = c.getInt(1); val yTop = n - 1 - c.getInt(3); val yBot = n - 1 - c.getInt(2)   // TMS rows -> XYZ
        val nw = WebMercator.tileBounds(z, x0, yTop); val se = WebMercator.tileBounds(z, x1, yBot)
        doubleArrayOf(se[0], nw[1], nw[2], se[3])
    }

    /**
     * The map decodes a whole ground-overlay image into memory to draw it, so a large scan could run the phone out of memory.
     * Images over [MAX_OVERLAY_PX] on a side are reduced here, once, at import (with a warning); the original file is kept unchanged.
     */
    private fun fitOverlay(img: ByteArray, ext: String, name: String, warn: MutableList<String>): Pair<ByteArray, String>? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(img, 0, img.size, o)
        val w = o.outWidth; val h = o.outHeight
        if (w <= 0 || h <= 0) { warn += "Ground overlay \"$name\": the image could not be read"; return null }
        if (maxOf(w, h) <= MAX_OVERLAY_PX) return img to ext
        var sample = 1; while (maxOf(w, h) / (sample * 2) >= MAX_OVERLAY_PX) sample *= 2
        val decoded = try { BitmapFactory.decodeByteArray(img, 0, img.size, BitmapFactory.Options().apply { inSampleSize = sample }) } catch (e: OutOfMemoryError) { null }
            ?: run { warn += "Ground overlay \"$name\" (${w}×$h pixels) is too large to reduce on this phone; shrink it on a computer first"; return null }
        val k = MAX_OVERLAY_PX.toDouble() / maxOf(decoded.width, decoded.height)
        val fitted = if (k < 1) Bitmap.createScaledBitmap(decoded, (decoded.width * k).toInt().coerceAtLeast(1), (decoded.height * k).toInt().coerceAtLeast(1), true).also { if (it !== decoded) decoded.recycle() } else decoded
        val png = ext != "jpg" && ext != "jpeg"          // PNG and WebP may be transparent; keep that
        val out = java.io.ByteArrayOutputStream()
        fitted.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 90, out)
        warn += "Ground overlay \"$name\" was reduced from ${w}×$h to ${fitted.width}×${fitted.height} pixels so the phone can draw it; the original file is kept"
        fitted.recycle()
        return out.toByteArray() to if (png) "png" else "jpg"
    }

    private fun validateVector(base: DatasetInfo, f: File, ext: String): DatasetInfo {
        // checked before reading: the whole file is read into memory, and KML/GPX/GeoJSON are parsed as one document
        val limit = if (ext == "kmz") MAX_KMZ_BYTES else MAX_VECTOR_TEXT_BYTES
        if (f.length() > limit) throw IllegalArgumentException("This ${ext.uppercase()} file is ${f.length() / 1_000_000} MB; the phone can import up to ${limit / 1_000_000} MB. Split it or simplify it on a computer first")
        val bytes = try { f.readBytes() } catch (e: OutOfMemoryError) { throw IllegalArgumentException("This ${ext.uppercase()} file is too large for the phone's memory; split it on a computer first") }
        val images = HashMap<String, ByteArray>()
        val data = try {
            when (ext) { "kmz" -> VectorImport.kmz(bytes, images); "kml" -> VectorImport.kml(bytes); "gpx" -> VectorImport.gpx(bytes); else -> VectorImport.geoJson(bytes) }
        } catch (e: VectorImportException) { throw IllegalArgumentException(e.message) }
        catch (e: OutOfMemoryError) { throw IllegalArgumentException("This file has too much in it for the phone's memory; split it on a computer first") }
        val warn = data.warnings.toMutableList()
        val imgDir = File(dir(base.id), "img"); var overlays = 0
        val kept = JSONArray()
        data.overlays.forEachIndexed { i, o ->
            val img = images[o.href] ?: images.entries.firstOrNull { it.key.endsWith("/" + o.href.substringAfterLast('/')) }?.value
            if (img == null) { warn += "Ground overlay \"${o.name ?: o.href}\": image ${o.href} not found in the file"; return@forEachIndexed }
            val ext2 = o.href.substringAfterLast('.', "png").lowercase().takeIf { it in listOf("png", "jpg", "jpeg", "webp") }
                ?: run { warn += "Ground overlay \"${o.name ?: o.href}\": image type not supported"; return@forEachIndexed }
            val (bytes, ext3) = fitOverlay(img, ext2, o.name ?: o.href, warn) ?: return@forEachIndexed
            imgDir.mkdirs(); File(imgDir, "o$i.$ext3").writeBytes(bytes); overlays++
            kept.put(JSONObject().put("file", "o$i.$ext3").put("name", o.name ?: "Overlay ${i + 1}")
                .put("corners", JSONArray(o.corners.map { JSONArray(listOf(it.second, it.first)) })))
        }
        File(dir(base.id), "overlays.json").writeText(kept.toString())
        File(dir(base.id), "features.geojson").writeText(VectorImport.toMapGeoJson(data.features, base.id + "_"))
        // names for search and labels
        File(dir(base.id), "names.json").writeText(JSONArray(data.features.mapIndexedNotNull { i, ft ->
            val p = ft.parts.firstOrNull()?.firstOrNull() ?: return@mapIndexedNotNull null
            if (ft.name == null) null else JSONObject().put("id", "${base.id}_$i").put("name", ft.name).put("lat", p[0]).put("lon", p[1]).put("point", ft.kind == GeomKind.POINT)
        }).toString())
        return base.copy(bounds = data.bounds(), featureCount = data.features.size, overlayCount = overlays, warnings = warn, crs = "WGS84 longitude/latitude")
    }

    // ---------------------------------------------------------------- access for the map
    fun features(id: String): String = runCatching { File(dir(id), "features.geojson").readText() }.getOrDefault(MapFeatures.empty())

    data class Overlay(val file: String, val name: String, val corners: List<List<Double>>)
    fun overlays(id: String): List<Overlay> = runCatching {
        val a = JSONArray(File(dir(id), "overlays.json").readText())
        (0 until a.length()).map { i -> val o = a.getJSONObject(i); val c = o.getJSONArray("corners")
            Overlay(o.getString("file"), o.getString("name"), (0 until c.length()).map { k -> listOf(c.getJSONArray(k).getDouble(0), c.getJSONArray(k).getDouble(1)) }) }
    }.getOrDefault(emptyList())

    data class NamedPoint(val id: String, val name: String, val lat: Double, val lon: Double, val isPoint: Boolean, val datasetId: String)
    fun names(id: String): List<NamedPoint> = runCatching {
        val a = JSONArray(File(dir(id), "names.json").readText())
        (0 until a.length()).map { i -> val o = a.getJSONObject(i); NamedPoint(o.getString("id"), o.getString("name"), o.getDouble("lat"), o.getDouble("lon"), o.optBoolean("point"), id) }
    }.getOrDefault(emptyList())

    fun imageFile(id: String, name: String): File? = File(File(dir(id), "img"), name).takeIf { it.isFile && it.parentFile?.parentFile == dir(id) }

    fun mbtilesTile(id: String, z: Int, x: Int, y: Int): ByteArray? {
        val info = _list.value.firstOrNull { it.id == id && it.kind == DatasetKind.IMAGERY } ?: return null
        // computeIfAbsent: two tiles drawn at once must not both open the file and leave one copy open
        val db = mbtiles.computeIfAbsent(id) { SQLiteDatabase.openDatabase(original(info).path, null, SQLiteDatabase.OPEN_READONLY) }
        val row = (1 shl z) - 1 - y
        return db.rawQuery("SELECT tile_data FROM tiles WHERE zoom_level = ? AND tile_column = ? AND tile_row = ?", arrayOf(z.toString(), x.toString(), row.toString())).use { c ->
            if (c.moveToFirst()) c.getBlob(0) else null
        }
    }

    private fun demLayer(info: DatasetInfo): TerrainLayer? {
        // opened under a lock, so two tiles asking at the same moment open the file once; a failed open stores nothing
        val t = tiffs[info.id] ?: synchronized(tiffs) {
            tiffs[info.id] ?: runCatching { GeoTiff.open(FileSource(original(info).toPath()), cacheBlocks = 64) }.onFailure {
                DiagnosticLog.add("Could not open DEM ${info.name}: ${it.message}")
            }.getOrNull()?.also { tiffs[info.id] = it }
        } ?: return null
        return GeoTiffLayer(t, ElevationSource(info.id, info.name, info.resolutionM ?: t.cellSizeM, info.verticalInfo ?: t.verticalInfo, info.surface))
    }

    /** Enabled DEMs (finest first, or the pinned one) with the SRTM tiles as fallback. Includes [surfaces] only: bare earth vs surface models. */
    fun terrain(includeSrtm: Boolean = true, surfaces: Set<SurfaceKind> = SurfaceKind.values().toSet()): CompositeTerrain {
        val layers = ArrayList<TerrainLayer>()
        _list.value.filter { it.kind == DatasetKind.DEM && it.enabled && it.surface in surfaces }.forEach { info -> demLayer(info)?.let { layers += it } }
        if (includeSrtm) hgt()?.let { (m, b) -> layers += ModelLayer(SyncModel(m), ElevationSource("srtm", "SRTM (.hgt)", 30.0, "EGM96 geoid, metres", SurfaceKind.SURFACE), b) }
        return CompositeTerrain(layers, preferredDem)
    }

    /** Elevation colour range over enabled DEMs, so tiles share one ramp (no seams). */
    fun elevationRange(): Pair<Double, Double>? {
        val d = _list.value.filter { it.kind == DatasetKind.DEM && it.enabled && it.minM != null && it.maxM != null }
        if (d.isEmpty()) return null
        return d.minOf { it.minM!! } to d.maxOf { it.maxM!! }
    }

    /** SRTM tiles are not thread-safe; the map renders on several threads. */
    private class SyncModel(private val m: ElevationModel) : ElevationModel { override fun elevationMslM(lat: Double, lon: Double) = synchronized(m) { m.elevationMslM(lat, lon) } }
}

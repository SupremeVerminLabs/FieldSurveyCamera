package com.fieldsurvey.app.map

import android.content.Context
import android.graphics.Bitmap
import com.fieldsurvey.app.data.DiagnosticLog
import com.fieldsurvey.core.TerrainParams
import com.fieldsurvey.core.TerrainRender
import com.fieldsurvey.core.TerrainStyle
import com.fieldsurvey.core.PlaceSearch
import com.fieldsurvey.core.Usgs3dep
import okhttp3.Dispatcher
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Serves every map tile from the phone. MapLibre asks for https://fsc.local/...; this OkHttp application interceptor answers
 * before any connection is made, so nothing leaves the device:
 *   /mbt/<dataset>/<z>/<x>/<y>              raster MBTiles
 *   /ter/<style>/<paramsKey>/<z>/<x>/<y>    terrain rendered from the enabled DEMs (+ SRTM fallback), PNG-cached
 *   /img/<dataset>/<file>                   ground-overlay images from KMZ files
 *   /osm/<z>/<x>/<y>.pbf                    street map tiles: saved areas first, else OpenFreeMap (online cache when offline)
 *   /fonts/<font>/<range>.pbf               label glyphs for the street map, kept on the phone once fetched
 *   /lidar/<drawing>/<z>/<x>/<y>.png        lidar drawings from the USGS 3DEP elevation service: saved areas first, else kept once fetched
 * The only outside hosts ever contacted are the USGS National Map tile service (public domain) and OpenTopoMap, for the
 * "Online" layers the user has switched on, the USGS 3DEP elevation service for the lidar layers, and OpenFreeMap
 * (OpenStreetMap data) for the street map. Any other host is refused.
 */
class LocalTileServer(private val context: Context, private val store: DatasetStore, val streets: StreetMapStore, val lidarAreas: LidarAreaStore) {
    companion object { const val HOST = "fsc.local"; const val BASE = "https://$HOST"; const val ONLINE_HOST = "basemap.nationalmap.gov"; const val ONLINE_BASE = "https://$ONLINE_HOST/arcgis/rest/services"
        const val USGS_TOPO = "USGSTopo"
        /** Streams, rivers and lakes with their names, drawn on a see-through background to lay over another map. */
        const val USGS_HYDRO = "USGSHydroCached"
        /** OpenTopoMap: a topo map from OpenStreetMap and elevation data (CC-BY-SA), contours and hillshade built in, zoom 17 at most. */
        const val OPENTOPO_HOST = "tile.opentopomap.org"
        const val OPENTOPO_TILES = "https://$OPENTOPO_HOST/{z}/{x}/{y}.png"
        const val OPENTOPO_ATTRIBUTION = "Map data © OpenStreetMap contributors, SRTM | Map style © OpenTopoMap (CC-BY-SA)"
        /** Aerial photos only. USGS retired "USGSImageryTopo" (imagery with roads and names) on 16 November 2026; that service now answers 404 for every tile. */
        const val USGS_IMAGERY = "USGSImageryOnly"
        /** After this many online tiles in a row fail, the map says so (no signal, or the service is down). */
        const val ONLINE_FAIL_LIMIT = 12
        val BASE_FILES = setOf("usa.geojson", "roads.geojson", "peaks.geojson")
        /** Lidar hillshade tiles kept on the phone: above this the oldest are dropped. */
        const val LIDAR_CACHE_MAX_BYTES = 200L * 1024 * 1024
        /** Tests only: behave as if the phone had no signal (online requests fail; saved areas and caches still answer). */
        @Volatile var testOffline = false }

    private val cacheRoot = File(context.cacheDir, "tiles")
    private val lidarRoot = File(context.cacheDir, "lidar")
    private val lidarWrites = java.util.concurrent.atomic.AtomicInteger(0)
    // lidar pictures from before drawings could be chosen (smaller, stored straight under zoom folders) are dropped once
    init { Thread { runCatching { lidarRoot.listFiles()?.filter { it.isDirectory && it.name.all(Char::isDigit) }?.forEach { it.deleteRecursively() } } }.start() }
    /** Sent with every online request so tile services can tell this app apart (some ask apps to identify themselves). Holds nothing about the user. */
    private val userAgent = "FieldSurveyCamera/" + (runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "dev") + " (Android)"
    private val onlineFailures = java.util.concurrent.atomic.AtomicInteger(0)
    private val _onlineFailing = kotlinx.coroutines.flow.MutableStateFlow(false)
    /** True while the online layers keep failing (counted in a row; one good tile clears it). */
    val onlineFailing: kotlinx.coroutines.flow.StateFlow<Boolean> = _onlineFailing
    private val refusalsLogged = ConcurrentHashMap.newKeySet<String>()
    private fun logRefusal(code: Int, service: String) { if (refusalsLogged.add("$code $service")) DiagnosticLog.add("Online map tile refused (HTTP $code): $service") }
    private fun onlineResult(ok: Boolean) {
        if (ok) { onlineFailures.set(0); _onlineFailing.value = false }
        else if (onlineFailures.incrementAndGet() >= ONLINE_FAIL_LIMIT) _onlineFailing.value = true
    }
    private val streetMisses = java.util.concurrent.atomic.AtomicInteger(0)
    private val _streetsMissing = kotlinx.coroutines.flow.MutableStateFlow(false)
    /** True while street map tiles keep coming back empty: no signal and this area wasn't saved. One good tile clears it. */
    val streetsMissing: kotlinx.coroutines.flow.StateFlow<Boolean> = _streetsMissing
    private fun streetResult(ok: Boolean) {
        if (ok) { streetMisses.set(0); _streetsMissing.value = false }
        else if (streetMisses.incrementAndGet() >= 6) _streetsMissing.value = true
    }

    /** One GET through this client (so it gets the User-Agent and the online cache). Null if it failed. */
    private fun fetchBytes(url: String, cacheOnly: Boolean = false): Pair<Int, ByteArray?> = try {
        val req = okhttp3.Request.Builder().url(url).apply { if (cacheOnly) cacheControl(okhttp3.CacheControl.FORCE_CACHE) }.build()
        client.newCall(req).execute().use { r -> r.code to (if (r.isSuccessful) r.body?.bytes() else null) }
    } catch (e: java.io.IOException) { -1 to null }

    /**
     * Streams a larger download (lidar heights) to [to] through this server's client, which only lets the allowed hosts through.
     * Generous timeouts: USGS builds the file on request. False on any failure or when [cancelled]; a partial file is deleted.
     */
    fun download(url: String, to: File, cancelled: () -> Boolean, progress: (Long) -> Unit): Boolean = try {
        val slow = client.newBuilder().readTimeout(180, java.util.concurrent.TimeUnit.SECONDS).callTimeout(15, java.util.concurrent.TimeUnit.MINUTES).build()
        slow.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) { logRefusal(r.code, "3DEP heights"); false }
            else {
                val body = r.body ?: return false
                var n = 0L; var last = 0L
                body.byteStream().use { input -> to.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (cancelled()) break
                        val k = input.read(buf); if (k < 0) break
                        out.write(buf, 0, k); n += k
                        if (n - last > 512 * 1024) { last = n; progress(n) }
                    }
                } }
                !cancelled() && n > 0
            }
        }
    } catch (e: java.io.IOException) { false }.also { if (!it) to.delete() }

    /** One street map tile from OpenFreeMap, or from the online cache when there is no signal. */
    fun onlineStreetTile(z: Int, x: Int, y: Int): ByteArray? {
        val t = streets.template { fetchBytes(it).second ?: fetchBytes(it, cacheOnly = true).second } ?: return null
        val (code, b) = fetchBytes(streets.tileUrl(t, z, x, y))
        if (b != null) return b
        if (code == 404) streets.template(force = true) { fetchBytes(it).second }?.takeIf { it != t }?.let { t2 -> fetchBytes(streets.tileUrl(t2, z, x, y)).second?.let { return it } }
        return fetchBytes(streets.tileUrl(t, z, x, y), cacheOnly = true).second
    }

    /** One glyph range for map labels: kept on the phone after the first fetch. */
    fun font(stack: String, range: String): ByteArray? = streets.savedFont(stack, range)
        ?: fetchBytes("https://${StreetMapStore.HOST}/fonts/" + java.net.URLEncoder.encode(stack, "UTF-8").replace("+", "%20") + "/$range.pbf").second?.also { streets.saveFont(stack, range, it) }

    private val placeAnswers = object : LinkedHashMap<String, List<PlaceSearch.Place>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<PlaceSearch.Place>>?) = size > 100
    }
    private val placeRefusals = java.util.concurrent.atomic.AtomicInteger(0)

    /**
     * Cities and places by name, for the map's search box (see [PlaceSearch]). Null when there's no signal or the service said no.
     * Answers are remembered until the app closes, so going back over the same words asks nothing again.
     */
    /** The 1 m lidar projects covering a point (newest first), or null with no signal or a refused answer. */
    fun lidarProjectsAt(lat: Double, lon: Double): List<Usgs3dep.LidarProject>? {
        val (code, bytes) = fetchBytes(Usgs3dep.projectsUrl(lat, lon))
        if (bytes == null) { if (code > 0) logRefusal(code, "3DEP index"); return null }
        return Usgs3dep.parseProjects(bytes.toString(Charsets.UTF_8))
    }

    fun searchPlaces(query: String, nearLat: Double?, nearLon: Double?): List<PlaceSearch.Place>? {
        val key = query.trim().lowercase()
        synchronized(placeAnswers) { placeAnswers[key]?.let { return it } }
        val (code, bytes) = fetchBytes(PlaceSearch.url(query, nearLat, nearLon))
        if (bytes == null) {
            if (code > 0 && placeRefusals.getAndIncrement() < 3) DiagnosticLog.add("Place search refused (HTTP $code)")
            return null
        }
        val found = PlaceSearch.parse(String(bytes, Charsets.UTF_8))
        synchronized(placeAnswers) { placeAnswers[key] = found }
        return found
    }

    /** Saves the street map for a box on the phone (see [StreetMapStore.saveArea]). */
    fun saveStreetArea(name: String, s: Double, w: Double, n: Double, e: Double) = streets.saveArea(name, s, w, n, e, { z, x, y -> onlineStreetTile(z, x, y) }, { f, r -> font(f, r) })

    /** Current terrain parameters per style (set by the map from the layer settings). */
    private val params = ConcurrentHashMap<TerrainStyle, TerrainParams>()
    fun setParams(style: TerrainStyle, p: TerrainParams) { params[style] = p }

    val client: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(Dispatcher().apply { maxRequestsPerHost = 4; maxRequests = 16 })   // bounds terrain rendering threads
        .connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS).readTimeout(12, java.util.concurrent.TimeUnit.SECONDS)
        .cache(okhttp3.Cache(File(context.cacheDir, "online_tiles"), 100L * 1024 * 1024))   // recently viewed online tiles stay usable offline; Android "clear cache" removes them
        .addInterceptor(Interceptor { chain -> serve(chain) })
        .build()

    private fun respond(chain: Interceptor.Chain, code: Int, bytes: ByteArray?, mime: String = "image/png"): Response =
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message(if (code == 200) "OK" else "Not Found")
            .header("Cache-Control", "no-cache")
            .body((bytes ?: ByteArray(0)).toResponseBody(mime.toMediaType())).build()

    private fun serve(chain: Interceptor.Chain): Response {
        val url = chain.request().url
        if (url.host == StreetMapStore.HOST) {
            // street map tiles, fonts and the tile list, asked for by this server itself (never by MapLibre directly)
            if (testOffline && chain.request().cacheControl.onlyIfCached.not()) throw java.io.IOException("offline (test)")
            return chain.proceed(chain.request().newBuilder().header("User-Agent", userAgent).build())
        }
        if (url.host == PlaceSearch.HOST && url.encodedPath == "/api/") {
            // place search for the map's search box, asked for by this server itself
            if (testOffline) throw java.io.IOException("offline (test)")
            return chain.proceed(chain.request().newBuilder().header("User-Agent", userAgent).build())
        }
        if (url.host == Usgs3dep.INDEX_HOST && url.encodedPath.startsWith(Usgs3dep.INDEX_PATH)) {
            // where 1 m lidar exists (outline pictures and project lookups), asked for by this server itself
            if (testOffline) throw java.io.IOException("offline (test)")
            return chain.proceed(chain.request().newBuilder().header("User-Agent", userAgent).build())
        }
        if (url.host == Usgs3dep.HOST) {
            // lidar hillshade, asked for by this server itself (never by MapLibre directly)
            if (testOffline) throw java.io.IOException("offline (test)")
            return chain.proceed(chain.request().newBuilder().header("User-Agent", userAgent).build())
        }
        if ((url.host == ONLINE_HOST && url.encodedPath.startsWith("/arcgis/rest/services/USGS") && url.encodedPath.contains("/MapServer/tile/")) ||
            (url.host == OPENTOPO_HOST && url.pathSegments.size == 3)) {
            // online basemap: a failed or missing tile is just a transparent hole, so the offline map underneath stays visible
            val req = chain.request().newBuilder().header("User-Agent", userAgent).build()
            return try {
                chain.proceed(req).let { r ->
                    onlineResult(r.isSuccessful)
                    if (r.isSuccessful) r else { logRefusal(r.code, if (url.host == OPENTOPO_HOST) "OpenTopoMap" else url.encodedPath.substringBefore("/MapServer")); r.close(); respond(chain, 404, null) }
                }
            } catch (e: java.io.IOException) {
                if (!chain.call().isCanceled()) onlineResult(false)    // a tile MapLibre no longer wants is not a failure
                respond(chain, 404, null)
            }
        }
        if (url.host != HOST) return respond(chain, 404, null)           // no other host is ever contacted
        val s = url.pathSegments
        return try {
            when (s.firstOrNull()) {
                "mbt" -> { val (z, x, y) = zxy(s, 2); store.mbtilesTile(s[1], z, x, y)?.let { respond(chain, 200, it, mime(it)) } ?: respond(chain, 404, null) }
                "ter" -> {
                    val style = TerrainStyle.valueOf(s[1]); val (z, x, y) = zxy(s, 3)
                    if (chain.call().isCanceled()) respond(chain, 404, null) else terrainTile(style, s[2], z, x, y)?.let { respond(chain, 200, it) } ?: respond(chain, 404, null)
                }
                "osm" -> {
                    val (z, x, y) = zxy(s, 1)
                    val b = if (z > StreetMapStore.MAX_ZOOM) null else streets.savedTile(z, x, y) ?: if (chain.call().isCanceled()) null else onlineStreetTile(z, x, y)
                    if (!chain.call().isCanceled()) streetResult(b != null)
                    if (b != null) respond(chain, 200, b, "application/x-protobuf") else respond(chain, 404, null)
                }
                // /lidar/<drawing>/z/x/y.png, the drawing being a Usgs3dep.View or Usgs3dep.Contours key
                "lidar" -> { val key = s[1]; val (z, x, y) = zxy(s, 2); (if (chain.call().isCanceled()) null else lidarTile(key, z, x, y, chain.call()))?.let { respond(chain, 200, it) } ?: respond(chain, 404, null) }
                "fonts" -> font(s[1], s[2].substringBefore(".pbf"))?.let { respond(chain, 200, it, "application/x-protobuf") } ?: respond(chain, 404, null)
                "base" -> if (s.getOrNull(1) in BASE_FILES) respond(chain, 200, context.assets.open("basemap/${s[1]}").use { it.readBytes() }, "application/json") else respond(chain, 404, null)
                "img" -> store.imageFile(s[1], s[2])?.let { f -> respond(chain, 200, f.readBytes(), if (f.name.endsWith("png")) "image/png" else if (f.name.endsWith("webp")) "image/webp" else "image/jpeg") } ?: respond(chain, 404, null)
                else -> respond(chain, 404, null)
            }
        } catch (e: Exception) {
            DiagnosticLog.add("Tile ${url.encodedPath} failed: ${e.javaClass.simpleName}: ${e.message}")
            respond(chain, 404, null)
        }
    }

    private fun zxy(s: List<String>, from: Int) = Triple(s[from].toInt(), s[from + 1].toInt(), s[from + 2].substringBefore('.').toInt())
    private fun mime(b: ByteArray) = when { b.size > 2 && b[0] == 0xFF.toByte() -> "image/jpeg"; b.size > 12 && String(b, 8, 4, Charsets.US_ASCII) == "WEBP" -> "image/webp"; else -> "image/png" }

    /**
     * One lidar hillshade tile: from the phone if it was fetched before (so areas already looked at work with no signal),
     * else from the USGS 3DEP service. Areas USGS has no elevation for come back as a transparent tile and are kept too.
     */
    /** One lidar picture: from a saved area, else from the cache of pictures looked at, else from USGS (then kept in that cache). */
    private fun lidarTile(key: String, z: Int, x: Int, y: Int, call: okhttp3.Call?, keep: Boolean = true): ByteArray? {
        if (!key.matches(Regex("[a-z0-9]{1,8}"))) return null
        lidarAreas.saved(key, z, x, y)?.let { return it }
        val f = File(lidarRoot, "$key/$z/$x/$y.png")
        if (f.isFile) return f.readBytes().takeIf { it.isNotEmpty() }
        val url = Usgs3dep.urlFor(key, z, x, y) ?: return null
        val (code, b) = fetchBytes(url)
        val png = b != null && b.size > 8 && b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte()
        if (!png) {
            // the service answers some errors with a 200 and a JSON message instead of a picture
            if (call?.isCanceled() != true) { onlineResult(false); if (code > 0) logRefusal(code, "3DEP elevation" + if (b != null) " (not a picture)" else "") }
            return null
        }
        onlineResult(true)
        if (!keep) return b      // a saved area keeps its own copy
        f.parentFile?.mkdirs()
        val tmp = File.createTempFile(f.name, ".tmp", f.parentFile); tmp.writeBytes(b!!); if (!tmp.renameTo(f)) tmp.delete()
        if (lidarWrites.incrementAndGet() % 200 == 0) pruneLidar()
        return b
    }

    /** Saves the lidar drawings [keys] for a box (south, west, north, east) on the phone, for use with no signal. */
    fun saveLidarArea(name: String, s: Double, w: Double, n: Double, e: Double, keys: List<String>) =
        lidarAreas.saveArea(name, s, w, n, e, keys) { k, z, x, y -> lidarTile(k, z, x, y, null, keep = false) }

    /** Keeps the lidar tile store under its size limit by dropping the tiles fetched longest ago. */
    private fun pruneLidar() = runCatching {
        val files = lidarRoot.walkTopDown().filter { it.isFile }.toList()
        var total = files.sumOf { it.length() }
        if (total <= LIDAR_CACHE_MAX_BYTES) return@runCatching
        for (f in files.sortedBy { it.lastModified() }) { if (total <= LIDAR_CACHE_MAX_BYTES * 3 / 4) break; total -= f.length(); f.delete() }
    }

    private fun terrainTile(style: TerrainStyle, key: String, z: Int, x: Int, y: Int): ByteArray? {
        val f = File(cacheRoot, "$key/$z/$x/$y.png")
        if (f.isFile) return f.readBytes().takeIf { it.isNotEmpty() }
        val p = params[style] ?: TerrainParams()
        val px = TerrainRender.tile(store.terrain(), z, x, y, style, p)
        if (px == null) { f.parentFile?.mkdirs(); f.writeBytes(ByteArray(0)); return null }       // remember "no data here"
        val bmp = Bitmap.createBitmap(px, TerrainRender.SIZE, TerrainRender.SIZE, Bitmap.Config.ARGB_8888)
        val out = ByteArrayOutputStream(); bmp.compress(Bitmap.CompressFormat.PNG, 100, out); bmp.recycle()
        val bytes = out.toByteArray()
        f.parentFile?.mkdirs()
        // a unique temp name: two requests for the same tile at once must not write into one temp file
        val tmp = File.createTempFile(f.name, ".tmp", f.parentFile); tmp.writeBytes(bytes); if (!tmp.renameTo(f)) tmp.delete()
        return bytes
    }

    /** Drops rendered terrain tiles (after datasets change). Tiles are a cache: deleting them only costs re-rendering. */
    fun clearTerrainCache() { cacheRoot.deleteRecursively() }

    /** Cache key: style parameters plus the set of enabled terrain datasets, so any change renders fresh tiles. */
    fun key(style: TerrainStyle, p: TerrainParams): String {
        val ds = store.datasets.value.filter { it.kind == DatasetKind.DEM && it.enabled }.joinToString("+") { it.id + it.surface.name.take(1) } + "|" + (store.preferred() ?: "")
        return (style.name + "_" + p.key(style) + "_" + ds.hashCode().toUInt().toString(16)).replace(Regex("[^A-Za-z0-9_.-]"), "_")
    }
}

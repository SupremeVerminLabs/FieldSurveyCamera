package com.fieldsurvey.app.map

import android.content.Context
import android.graphics.Bitmap
import com.fieldsurvey.app.data.DiagnosticLog
import com.fieldsurvey.core.TerrainParams
import com.fieldsurvey.core.TerrainRender
import com.fieldsurvey.core.TerrainStyle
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
 * The only outside host ever contacted is the USGS National Map tile service (public domain), and only for the "Online" layers the
 * user has switched on; tiles come from a small disk cache when offline. Any other host is refused.
 */
class LocalTileServer(private val context: Context, private val store: DatasetStore) {
    companion object { const val HOST = "fsc.local"; const val BASE = "https://$HOST"; const val ONLINE_HOST = "basemap.nationalmap.gov"; const val ONLINE_BASE = "https://$ONLINE_HOST/arcgis/rest/services"; val BASE_FILES = setOf("usa.geojson", "roads.geojson", "peaks.geojson") }

    private val cacheRoot = File(context.cacheDir, "tiles")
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
        if (url.host == ONLINE_HOST && url.encodedPath.startsWith("/arcgis/rest/services/USGS") && url.encodedPath.contains("/MapServer/tile/")) {
            // online basemap: a failed or missing tile is just a transparent hole, so the offline map underneath stays visible
            return try { chain.proceed(chain.request()).let { if (it.isSuccessful) it else { it.close(); respond(chain, 404, null) } } } catch (e: java.io.IOException) { respond(chain, 404, null) }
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

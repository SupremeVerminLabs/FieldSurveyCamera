package com.fieldsurvey.app.map

import android.content.Context
import com.fieldsurvey.app.data.DiagnosticLog
import com.fieldsurvey.core.TileMath
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/** One area the user saved for offline use: a box in degrees and what it took on the phone. */
data class OfflineArea(val id: String, val name: String, val s: Double, val w: Double, val n: Double, val e: Double, val tiles: Int, val bytes: Long, val complete: Boolean, val savedMs: Long)

/** What the download in progress has done so far (null when none is running). */
data class AreaDownload(val done: Int, val total: Int, val bytes: Long, val message: String? = null, val running: Boolean = true)

/**
 * The street map: OpenStreetMap vector tiles from OpenFreeMap (free, no key), drawn by MapLibre with the app's own style.
 * Areas the user saves are kept as files under filesDir/osm, so they work with no signal; anywhere else tiles come from the
 * network and stay in the small online cache. OpenFreeMap's terms for in-app offline downloads: at most 3,000 tiles and 50 MB
 * per download, at most 4 requests at a time, and a User-Agent naming the app. Those limits are enforced here.
 */
class StreetMapStore(context: Context) {
    companion object {
        const val HOST = "tiles.openfreemap.org"
        const val TILEJSON = "https://$HOST/planet"
        const val MAX_ZOOM = 14
        const val MAX_TILES = 3000
        const val MAX_BYTES = 50L * 1024 * 1024
        const val PARALLEL = 4
        val FONTS = listOf("Noto Sans Regular", "Noto Sans Bold", "Noto Sans Italic")
        /** Latin, Latin extended, and punctuation: enough for US names. Other ranges are fetched when a label needs them. */
        val FONT_RANGES = listOf("0-255", "256-511", "8192-8447")
        const val ATTRIBUTION = "<a href=\"https://openfreemap.org\">OpenFreeMap</a> <a href=\"https://www.openmaptiles.org/\">© OpenMapTiles</a> Data from <a href=\"https://www.openstreetmap.org/copyright\">OpenStreetMap</a>"
    }

    private val root = File(context.filesDir, "osm")
    private val tileDir = File(root, "tiles")
    private val fontDir = File(root, "fonts")
    private val areasFile = File(root, "areas.json")
    private val prefs = context.getSharedPreferences("street_map", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private val stop = java.util.concurrent.atomic.AtomicBoolean(false)

    private val _areas = MutableStateFlow(loadAreas())
    val areas: StateFlow<List<OfflineArea>> = _areas
    private val _download = MutableStateFlow<AreaDownload?>(null)
    val download: StateFlow<AreaDownload?> = _download

    // ---- saved tiles and fonts ----
    private fun tileFile(z: Int, x: Int, y: Int) = File(tileDir, "$z/$x/$y.pbf")
    fun savedTile(z: Int, x: Int, y: Int): ByteArray? = tileFile(z, x, y).takeIf { it.isFile }?.readBytes()
    private fun fontFile(stack: String, range: String) = File(fontDir, "${stack.replace(Regex("[^A-Za-z0-9 ]"), "_")}/$range.pbf")
    fun savedFont(stack: String, range: String): ByteArray? = fontFile(stack, range).takeIf { it.isFile && it.length() > 0 }?.readBytes()
    fun saveFont(stack: String, range: String, bytes: ByteArray) { runCatching { writeAtomic(fontFile(stack, range), bytes) } }

    private fun writeAtomic(f: File, bytes: ByteArray) {
        f.parentFile?.mkdirs()
        val tmp = File.createTempFile(f.name, ".tmp", f.parentFile); tmp.writeBytes(bytes); if (!tmp.renameTo(f)) tmp.delete()
    }

    // ---- where tiles live online: the TileJSON names a weekly build folder, so it is read again once a day ----
    @Volatile private var template: String? = prefs.getString("template", null)
    @Volatile private var templateAt: Long = prefs.getLong("templateAt", 0)
    private val templateLock = Any()

    /** The tile URL template ({z}/{x}/{y}), read through [fetch] when missing, older than a day, or [force]d after a 404. */
    fun template(force: Boolean = false, fetch: (String) -> ByteArray?): String? {
        val now = System.currentTimeMillis()
        if (!force && template != null && now - templateAt < 24 * 3600_000L) return template
        synchronized(templateLock) {
            if (!force && template != null && System.currentTimeMillis() - templateAt < 24 * 3600_000L) return template
            if (force && now - templateAt < 5 * 60_000L) return template           // one refresh after a 404 is enough for a while
            val t = runCatching { fetch(TILEJSON)?.let { JSONObject(String(it)).getJSONArray("tiles").getString(0) } }.getOrNull()
            if (t != null && t.startsWith("https://$HOST/")) {
                template = t; templateAt = System.currentTimeMillis()
                prefs.edit().putString("template", t).putLong("templateAt", templateAt).apply()
            } else if (template != null) templateAt = System.currentTimeMillis() - 23 * 3600_000L   // keep the old one, try again in an hour
            return template
        }
    }

    fun tileUrl(t: String, z: Int, x: Int, y: Int) = t.replace("{z}", "$z").replace("{x}", "$x").replace("{y}", "$y")

    // ---- areas ----
    fun tileCount(s: Double, w: Double, n: Double, e: Double): Long = TileMath.count(s, w, n, e, 0, MAX_ZOOM)

    /**
     * Saves every street map tile in the box, zoom 0 to 14 (closer zooms reuse zoom 14). [fetchTile] gets one tile from the
     * network (null if it failed); [fetchFont] one glyph range. Refuses boxes over 3,000 tiles and stops before 50 MB.
     */
    fun saveArea(name: String, s: Double, w: Double, n: Double, e: Double, fetchTile: (Int, Int, Int) -> ByteArray?, fetchFont: (String, String) -> ByteArray?): Boolean {
        if (job?.isActive == true) return false
        val total = tileCount(s, w, n, e)
        if (total > MAX_TILES) { _download.value = AreaDownload(0, total.toInt(), 0, "This area needs ${"%,d".format(total)} map pieces; one download can take ${"%,d".format(MAX_TILES)}. Zoom in and try again.", running = false); return false }
        val id = "a" + System.currentTimeMillis()
        _download.value = AreaDownload(0, total.toInt(), 0)
        stop.set(false)
        job = scope.launch {
            val bytes = AtomicLong(0); val fetched = AtomicLong(0); val done = java.util.concurrent.atomic.AtomicInteger(0); val failed = java.util.concurrent.atomic.AtomicInteger(0)
            val tooBigFlag = java.util.concurrent.atomic.AtomicBoolean(false)
            val gate = Semaphore(PARALLEL)
            // fonts first (small), so names show offline too
            for (f in FONTS) for (r in FONT_RANGES) if (savedFont(f, r) == null) gate.withPermit { fetchFont(f, r)?.let { saveFont(f, r, it) } }
            TileMath.tiles(s, w, n, e, 0, MAX_ZOOM).chunked(64).forEach { chunk ->
                if (stop.get() || tooBigFlag.get()) return@forEach
                chunk.map { (z, x, y) -> async {
                    gate.withPermit {
                        if (tooBigFlag.get() || stop.get()) return@withPermit
                        val f = tileFile(z, x, y)
                        if (f.isFile) { bytes.addAndGet(f.length()) } else {
                            val b = runCatching { fetchTile(z, x, y) }.getOrNull()
                            if (b == null) failed.incrementAndGet()
                            else if (fetched.addAndGet(b.size.toLong()) > MAX_BYTES) { fetched.addAndGet(-b.size.toLong()); tooBigFlag.set(true) }
                            else { writeAtomic(f, b); bytes.addAndGet(b.size.toLong()) }
                        }
                        _download.value = AreaDownload(done.incrementAndGet(), total.toInt(), bytes.get())
                    }
                } }.awaitAll()
            }
            val tooBig = tooBigFlag.get()
            val stopped = stop.get()
            val complete = !tooBig && !stopped && failed.get() == 0
            val area = OfflineArea(id, name, s, w, n, e, done.get() - failed.get(), bytes.get(), complete, System.currentTimeMillis())
            if (done.get() - failed.get() > 0) { _areas.value = _areas.value + area; saveAreas() }
            val msg = when {
                stopped -> "Stopped. The pieces saved so far are kept."
                tooBig -> "Stopped at 50 MB, the most one download can take. Zoom in and save a smaller area."
                failed.get() > 0 -> "${failed.get()} of $total map pieces didn't download (weak signal?). Save the area again to fill the gaps."
                else -> "Saved: ${area.tiles} map pieces, ${mb(area.bytes)}."
            }
            if (failed.get() > 0) DiagnosticLog.add("Street map area: ${failed.get()} of $total tiles failed")
            _download.value = AreaDownload(done.get(), total.toInt(), bytes.get(), msg, running = false)
        }
        return true
    }

    fun cancel() { stop.set(true) }
    fun clearMessage() { if (_download.value?.running == false) _download.value = null }

    /** Deletes an area's tiles, except those another saved area still covers. */
    fun delete(id: String) {
        val a = _areas.value.firstOrNull { it.id == id } ?: return
        val rest = _areas.value.filter { it.id != id }
        _areas.value = rest; saveAreas()
        scope.launch {
            val keep = HashSet<Triple<Int, Int, Int>>()
            for (o in rest) TileMath.tiles(o.s, o.w, o.n, o.e, 0, MAX_ZOOM).forEach { keep += it }
            TileMath.tiles(a.s, a.w, a.n, a.e, 0, MAX_ZOOM).forEach { t -> if (t !in keep) tileFile(t.first, t.second, t.third).delete() }
        }
    }

    private fun loadAreas(): List<OfflineArea> = runCatching {
        val arr = JSONArray(areasFile.readText())
        (0 until arr.length()).map { val o = arr.getJSONObject(it)
            OfflineArea(o.getString("id"), o.getString("name"), o.getDouble("s"), o.getDouble("w"), o.getDouble("n"), o.getDouble("e"), o.getInt("tiles"), o.getLong("bytes"), o.optBoolean("complete", true), o.optLong("saved")) }
    }.getOrDefault(emptyList())

    private fun saveAreas() = runCatching {
        writeAtomic(areasFile, JSONArray(_areas.value.map { a -> JSONObject().put("id", a.id).put("name", a.name).put("s", a.s).put("w", a.w).put("n", a.n).put("e", a.e)
            .put("tiles", a.tiles).put("bytes", a.bytes).put("complete", a.complete).put("saved", a.savedMs) }).toString().toByteArray())
    }.onFailure { DiagnosticLog.add("Saved map areas list not written: ${it.message}") }
}

fun mb(bytes: Long): String = if (bytes < 1024 * 1024) "${(bytes + 1023) / 1024} KB" else String.format(java.util.Locale.ROOT, "%.1f MB", bytes / 1048576.0)

package com.fieldsurvey.app.map

import android.content.Context
import com.fieldsurvey.app.data.DiagnosticLog
import com.fieldsurvey.core.TileMath
import com.fieldsurvey.core.Usgs3dep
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** A box of lidar saved on the phone: which drawings ([keys], see [Usgs3dep.View] and [Usgs3dep.Contours]) and how much. */
data class LidarArea(val id: String, val name: String, val s: Double, val w: Double, val n: Double, val e: Double, val keys: List<String>, val tiles: Int, val bytes: Long, val complete: Boolean, val savedMs: Long)

/**
 * Lidar the user saved for use with no signal, kept as files under filesDir/lidar (Android's "clear cache" leaves them). Each
 * saved area holds every lidar picture of the chosen drawings from zoom 5 to 17 in its box; closer zooms magnify zoom 17.
 * Downloads are kept gentle on the free USGS service: 3 requests at a time, at most 2,000 pictures and 400 MB each.
 */
class LidarAreaStore(context: Context) {
    companion object {
        const val MAX_TILES = 2000
        const val MAX_BYTES = 400L * 1024 * 1024
        const val PARALLEL = 3
    }

    private val root = File(context.filesDir, "lidar")
    private val areasFile = File(root, "areas.json")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private val stop = AtomicBoolean(false)

    private val _areas = MutableStateFlow(loadAreas())
    val areas: StateFlow<List<LidarArea>> = _areas
    private val _download = MutableStateFlow<AreaDownload?>(null)
    val download: StateFlow<AreaDownload?> = _download

    private fun file(key: String, z: Int, x: Int, y: Int) = File(root, "$key/$z/$x/$y.png")
    fun saved(key: String, z: Int, x: Int, y: Int): ByteArray? = file(key, z, x, y).takeIf { it.isFile && it.length() > 0 }?.readBytes()

    private fun minZoom(key: String) = if (key.startsWith("c")) Usgs3dep.CONTOUR_MIN_ZOOM else Usgs3dep.MIN_ZOOM
    private fun tiles(a: Double, b: Double, c: Double, d: Double, key: String) = TileMath.tiles(a, b, c, d, minZoom(key), Usgs3dep.MAX_ZOOM)

    fun tileCount(s: Double, w: Double, n: Double, e: Double, keys: List<String>): Long = keys.sumOf { TileMath.count(s, w, n, e, minZoom(it), Usgs3dep.MAX_ZOOM) }

    private fun writeAtomic(f: File, bytes: ByteArray) {
        f.parentFile?.mkdirs()
        val tmp = File.createTempFile(f.name, ".tmp", f.parentFile)
        tmp.writeBytes(bytes); if (!tmp.renameTo(f)) { tmp.delete(); throw java.io.IOException("could not save ${f.name}") }
    }

    /** Saves the box for each drawing in [keys]. [fetch] gets one picture (from the online cache or the network), null if it failed. */
    fun saveArea(name: String, s: Double, w: Double, n: Double, e: Double, keys: List<String>, fetch: (String, Int, Int, Int) -> ByteArray?): Boolean {
        if (job?.isActive == true || keys.isEmpty()) return false
        val total = tileCount(s, w, n, e, keys)
        if (total > MAX_TILES) { _download.value = AreaDownload(0, total.toInt(), 0, "This area needs ${"%,d".format(total)} lidar pictures; one download can take ${"%,d".format(MAX_TILES)}. Zoom in and try again.", running = false); return false }
        val id = "l" + System.currentTimeMillis()
        _download.value = AreaDownload(0, total.toInt(), 0)
        stop.set(false)
        job = scope.launch {
            val bytes = AtomicLong(0); val fetched = AtomicLong(0); val done = AtomicInteger(0); val failed = AtomicInteger(0); val tooBig = AtomicBoolean(false)
            val gate = Semaphore(PARALLEL)
            keys.asSequence().flatMap { k -> tiles(s, w, n, e, k).map { k to it } }.chunked(48).forEach { chunk ->
                if (stop.get() || tooBig.get()) return@forEach
                chunk.map { (k, t) -> async {
                    gate.withPermit {
                        if (stop.get() || tooBig.get()) return@withPermit
                        val f = file(k, t.first, t.second, t.third)
                        if (f.isFile && f.length() > 0) bytes.addAndGet(f.length()) else {
                            val b = runCatching { fetch(k, t.first, t.second, t.third) }.getOrNull()
                            when {
                                b == null -> failed.incrementAndGet()
                                fetched.addAndGet(b.size.toLong()) > MAX_BYTES -> tooBig.set(true)
                                else -> runCatching { writeAtomic(f, b); bytes.addAndGet(b.size.toLong()) }.onFailure { failed.incrementAndGet() }
                            }
                        }
                        _download.value = AreaDownload(done.incrementAndGet(), total.toInt(), bytes.get())
                    }
                } }.awaitAll()
            }
            val stopped = stop.get()
            val got = done.get() - failed.get()
            val area = LidarArea(id, name, s, w, n, e, keys, got, bytes.get(), !stopped && !tooBig.get() && failed.get() == 0, System.currentTimeMillis())
            if (got > 0) { _areas.value = _areas.value + area; saveAreas() }
            val msg = when {
                stopped -> "Stopped. The lidar saved so far is kept."
                tooBig.get() -> "Stopped at 400 MB, the most one download can take. Zoom in and save a smaller area."
                failed.get() > 0 -> "${failed.get()} of $total lidar pictures didn't download (weak signal, or USGS busy). Save the area again to fill the gaps."
                else -> "Saved: $got lidar pictures, ${mb(area.bytes)}."
            }
            if (failed.get() > 0) DiagnosticLog.add("Lidar area: ${failed.get()} of $total pictures failed")
            _download.value = AreaDownload(done.get(), total.toInt(), bytes.get(), msg, running = false)
        }
        return true
    }

    fun cancel() { stop.set(true) }
    fun clearMessage() { if (_download.value?.running == false) _download.value = null }

    /** Deletes an area's pictures, except those another saved area still uses. */
    fun delete(id: String) {
        val a = _areas.value.firstOrNull { it.id == id } ?: return
        val rest = _areas.value.filter { it.id != id }
        _areas.value = rest; saveAreas()
        scope.launch {
            val keep = HashSet<String>()
            for (o in rest) for (k in o.keys) tiles(o.s, o.w, o.n, o.e, k).forEach { keep += "$k/${it.first}/${it.second}/${it.third}" }
            for (k in a.keys) tiles(a.s, a.w, a.n, a.e, k).forEach { t -> if ("$k/${t.first}/${t.second}/${t.third}" !in keep) file(k, t.first, t.second, t.third).delete() }
        }
    }

    private fun loadAreas(): List<LidarArea> = runCatching {
        val arr = JSONArray(areasFile.readText())
        (0 until arr.length()).map { val o = arr.getJSONObject(it); val k = o.getJSONArray("keys")
            LidarArea(o.getString("id"), o.getString("name"), o.getDouble("s"), o.getDouble("w"), o.getDouble("n"), o.getDouble("e"), (0 until k.length()).map { i -> k.getString(i) },
                o.getInt("tiles"), o.getLong("bytes"), o.optBoolean("complete", true), o.optLong("saved")) }
    }.getOrDefault(emptyList())

    private fun saveAreas() = runCatching {
        writeAtomic(areasFile, JSONArray(_areas.value.map { a -> JSONObject().put("id", a.id).put("name", a.name).put("s", a.s).put("w", a.w).put("n", a.n).put("e", a.e)
            .put("keys", JSONArray(a.keys)).put("tiles", a.tiles).put("bytes", a.bytes).put("complete", a.complete).put("saved", a.savedMs) }).toString().toByteArray())
    }.onFailure { DiagnosticLog.add("Saved lidar areas list not written: ${it.message}") }
}

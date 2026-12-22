package com.fieldsurvey.app.map

import android.net.Uri
import com.fieldsurvey.app.data.DiagnosticLog
import com.fieldsurvey.core.CoordFormat
import com.fieldsurvey.core.SurfaceKind
import com.fieldsurvey.core.Usgs3dep
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Saves raw lidar heights (not a picture) for an area as an elevation dataset, so target distances, profiles and heights use
 * 1 m lidar with no signal. Downloads a GeoTIFF from the USGS 3DEP service through the tile server's client, then imports it
 * exactly like a GeoTIFF the user picked, so it shows in Offline data and can be switched off or deleted there.
 */
class LidarHeights(private val cacheDir: File, private val tiles: LocalTileServer, private val datasets: DatasetStore) {
    data class Status(val running: Boolean, val message: String, val bytes: Long = 0)

    private val _status = MutableStateFlow<Status?>(null)
    val status: StateFlow<Status?> = _status
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var job: Job? = null
    @Volatile private var cancelled = false

    fun save(s: Double, w: Double, n: Double, e: Double) {
        if (job?.isActive == true) return
        val req = Usgs3dep.heightsRequest(s, w, n, e) ?: run { _status.value = Status(false, "That area can't be saved; zoom in and try again."); return }
        cancelled = false
        val name = "Lidar heights " + CoordFormat.decimal((s + n) / 2, (w + e) / 2, 3).replace(",", "") + ".tif"
        job = scope.launch {
            val f = File(File(cacheDir, "lidar-heights").apply { mkdirs() }, name.replace(' ', '_'))
            try {
                _status.value = Status(true, "Asking USGS for ${req.widthPx}×${req.heightPx} heights (${cellText(req.cellM)} each)…")
                val ok = tiles.download(req.url, f, { cancelled }) { b -> _status.value = Status(true, "Downloading lidar heights, ${mb(b)}", b) }
                if (cancelled) { _status.value = Status(false, "Stopped."); return@launch }
                if (!ok) { _status.value = Status(false, "Couldn't download the heights; this needs signal. Nothing was saved."); return@launch }
                if (!isTiff(f)) { _status.value = Status(false, "USGS answered with an error instead of heights. Nothing was saved."); return@launch }
                _status.value = Status(true, "Checking the heights…", f.length())
                val info = datasets.import(Uri.fromFile(f), SurfaceKind.BARE_EARTH, { }, { cancelled })
                _status.value = Status(false, "Saved \"${info.name}\" (${mb(f.length())}, ${cellText(req.cellM)} cells). Target distances, profiles and heights now use it here, with or without signal; it's listed under Offline data.")
            } catch (e: Exception) {
                DiagnosticLog.add("Lidar heights failed: ${e.message}")
                _status.value = Status(false, if (cancelled) "Stopped." else "Saving the heights failed: ${e.message}")
            } finally { f.delete() }
        }
    }

    fun cancel() { cancelled = true }
    fun clearMessage() { if (_status.value?.running != true) _status.value = null }

    private fun cellText(m: Double) = if (m <= 1.0) "1 m" else String.format(java.util.Locale.ROOT, "%.0f m", m)
    private fun isTiff(f: File): Boolean = f.length() > 8 && f.inputStream().use { i ->
        val b = ByteArray(4); i.read(b) == 4 && ((b[0] == 'I'.code.toByte() && b[1] == 'I'.code.toByte()) || (b[0] == 'M'.code.toByte() && b[1] == 'M'.code.toByte()))
    }
}

package com.fieldsurvey.app.track

import android.content.Context
import com.fieldsurvey.core.TrackData
import com.fieldsurvey.core.TrackLog
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

data class TrackMeta(
    val id: String, val name: String, val project: String?, val createdMs: Long, val endedMs: Long?, val preset: String,
    /** True when recording stopped without the user pressing Stop (app killed, power loss, crash). The samples up to then are intact. */
    val interrupted: Boolean,
)

/**
 * Tracks live in filesDir/tracks/<id>/: points.csv (append-only, see TrackLog) and meta.json. Photos, markers and tracks are kept separate.
 * Samples are appended the moment they arrive, so a crash or power loss costs at most the line being written.
 */
class TrackStore(context: Context) {
    private val root = File(context.filesDir, "tracks").also { it.mkdirs() }
    private fun dir(id: String) = File(root, id)
    private fun metaFile(id: String) = File(dir(id), "meta.json")
    private fun pointsFile(id: String) = File(dir(id), "points.csv")

    @Synchronized fun create(name: String, project: String?, preset: String, nowMs: Long): TrackMeta {
        val id = "trk_" + UUID.randomUUID().toString().take(8)
        dir(id).mkdirs()
        val m = TrackMeta(id, name.ifBlank { "Track " + java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.ROOT).format(java.util.Date(nowMs)) }, project?.takeIf { it.isNotBlank() }, nowMs, null, preset, false)
        writeMeta(m); pointsFile(id).createNewFile()
        return m
    }

    private fun writeMeta(m: TrackMeta) {
        val tmp = File(dir(m.id), "meta.json.tmp")
        tmp.writeText(JSONObject().put("id", m.id).put("name", m.name).put("project", m.project ?: JSONObject.NULL).put("createdMs", m.createdMs)
            .put("endedMs", m.endedMs ?: JSONObject.NULL).put("preset", m.preset).put("interrupted", m.interrupted).toString())
        if (!tmp.renameTo(metaFile(m.id))) { metaFile(m.id).delete(); tmp.renameTo(metaFile(m.id)) }
    }

    private fun readMeta(id: String): TrackMeta? = try {
        val j = JSONObject(metaFile(id).readText())
        TrackMeta(j.getString("id"), j.getString("name"), j.optString("project").takeIf { it.isNotBlank() && it != "null" }, j.getLong("createdMs"),
            if (j.isNull("endedMs")) null else j.getLong("endedMs"), j.optString("preset", "STANDARD"), j.optBoolean("interrupted", false))
    } catch (_: Exception) { null }

    @Synchronized fun list(): List<TrackMeta> = (root.listFiles() ?: emptyArray()).filter { it.isDirectory }.mapNotNull { readMeta(it.name) }.sortedByDescending { it.createdMs }
    @Synchronized fun get(id: String): TrackMeta? = readMeta(id)
    fun load(id: String): TrackData = TrackLog.parse(runCatching { pointsFile(id).readText() }.getOrDefault(""))

    @Synchronized fun rename(id: String, name: String) { readMeta(id)?.let { writeMeta(it.copy(name = name.trim().ifBlank { it.name })) } }
    @Synchronized fun setProject(id: String, project: String?) { readMeta(id)?.let { writeMeta(it.copy(project = project?.trim()?.takeIf { p -> p.isNotEmpty() })) } }
    @Synchronized fun finish(id: String, endedMs: Long, interrupted: Boolean = false) { readMeta(id)?.let { writeMeta(it.copy(endedMs = endedMs, interrupted = interrupted)) } }
    @Synchronized fun delete(id: String) { dir(id).deleteRecursively() }

    /** Any track with no end time that is not the one being recorded right now was cut short: close it at its last sample and flag it. */
    @Synchronized fun recoverInterrupted(activeId: String?) {
        for (m in list()) if (m.endedMs == null && m.id != activeId) {
            val last = load(m.id).let { d -> (d.points.map { it.timeMs } + d.events.map { it.timeMs } + d.waypoints.map { it.timeMs }).maxOrNull() }
            finish(m.id, last ?: m.createdMs, interrupted = true)
        }
    }

    /**
     * Append-only writer held open while recording; every line goes to the OS immediately and is forced to disk every [syncEvery] lines.
     * Never throws: a GPS fix still queued on the location thread can arrive just after Stop closed the file, and a full disk must not
     * crash the app mid-track. Such a line is dropped, counted in [failedWrites] and logged once.
     */
    inner class Appender(private val id: String, private val syncEvery: Int = 20) {
        private val out = FileOutputStream(pointsFile(id), true)
        private var n = 0
        private var closed = false
        var failedWrites = 0; private set
        /** Returns false when the line could not be written (writer closed, or an I/O error such as a full disk). */
        @Synchronized fun write(line: String): Boolean {
            if (closed) return false
            return try {
                out.write((line + "\n").toByteArray(Charsets.UTF_8)); out.flush()
                if (++n % syncEvery == 0) runCatching { out.fd.sync() }
                true
            } catch (e: java.io.IOException) {
                if (failedWrites++ == 0) com.fieldsurvey.app.data.DiagnosticLog.add("Track $id: could not write to the track file (${e.message}); later samples may be missing")
                false
            }
        }
        @Synchronized fun sync() { if (!closed) runCatching { out.fd.sync() } }
        @Synchronized fun close() { if (closed) return; closed = true; runCatching { out.fd.sync() }; runCatching { out.close() } }
    }
    fun appender(id: String) = Appender(id)
}

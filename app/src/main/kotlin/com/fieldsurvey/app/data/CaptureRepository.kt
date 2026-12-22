package com.fieldsurvey.app.data

import com.fieldsurvey.core.CaptureJson
import com.fieldsurvey.core.CaptureRecord
import com.fieldsurvey.core.CaptureSort
import com.fieldsurvey.core.InvalidRecordException
import com.fieldsurvey.core.ScanResult
import com.fieldsurvey.core.SidecarScan
import com.fieldsurvey.core.UnsupportedSchemaException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** A sidecar that could not be read. Shown in diagnostics and the gallery; the files are never deleted automatically. */
data class UnreadableSidecar(val base: String, val reason: String)

data class RepositorySnapshot(
    val records: List<CaptureRecord> = emptyList(),
    val unreadable: List<UnreadableSidecar> = emptyList(),
    val scan: ScanResult? = null,
)

/** In-memory view over the sidecars in [CaptureStorage]. Rebuilt from disk by [refresh]; the disk is always authoritative. */
class CaptureRepository(private val storage: CaptureStorage) {
    private val _state = MutableStateFlow(RepositorySnapshot())
    val state: StateFlow<RepositorySnapshot> = _state

    /**
     * One writer at a time. Every sidecar write goes through the same `<base>.json.part` file, and every edit reads the
     * record before it writes, so two edits at once (autosave plus leaving the screen, a voice note finishing while
     * typing) could mix their bytes or undo each other without this.
     */
    private val writeLock = Mutex()

    suspend fun refresh() = withContext(Dispatchers.IO) {
        val names = storage.fileNames()
        val scan = SidecarScan.analyze(names)
        val records = ArrayList<CaptureRecord>()
        val bad = ArrayList<UnreadableSidecar>()
        for (base in (scan.complete + scan.sidecarsWithoutImage)) {
            try {
                records += CaptureJson.decode(storage.sidecar(base).readText(Charsets.UTF_8))
            } catch (e: InvalidRecordException) {
                bad += UnreadableSidecar(base, e.message ?: "invalid")
            } catch (e: UnsupportedSchemaException) {
                bad += UnreadableSidecar(base, e.message ?: "newer schema")
            } catch (e: java.io.IOException) {
                bad += UnreadableSidecar(base, "I/O error: ${e.message}")
            }
        }
        records.sortWith(CaptureSort.timeDescending)
        _state.value = RepositorySnapshot(records, bad, scan)
    }

    fun baseOf(record: CaptureRecord): String = record.originalFilename.removeSuffix(".jpg").removeSuffix(".JPG")

    /**
     * Reads the newest copy of a photo's record, changes it and writes it, all under [writeLock], so no other edit can
     * land in between. [change] returns null to skip the write. Returns the saved record, or null when the photo is
     * gone or nothing was written. [change] runs off the main thread: keep it to working out the new record.
     */
    suspend fun update(captureId: String, change: (CaptureRecord) -> CaptureRecord?): CaptureRecord? = withContext(Dispatchers.IO) {
        writeLock.withLock {
            val cur = find(captureId) ?: return@withLock null
            val next = change(cur) ?: return@withLock null
            write(next)
            next
        }
    }

    /** Persist a whole record as given. Prefer [update] for an edit, so a change made meanwhile is not overwritten. */
    suspend fun save(record: CaptureRecord) = withContext(Dispatchers.IO) { writeLock.withLock { write(record) } }

    /** Sidecar write is atomic; the image is never touched. Call only while holding [writeLock]. */
    private fun write(record: CaptureRecord) {
        storage.writeSidecarAtomic(baseOf(record), CaptureJson.encode(record))
        _state.update { s -> s.copy(records = s.records.map { if (it.captureId == record.captureId) record else it }) }
    }

    suspend fun delete(records: Collection<CaptureRecord>) = withContext(Dispatchers.IO) {
        // under the lock, and off the list before the lock opens, so a waiting edit cannot write a sidecar back for a deleted photo
        val ids = records.mapTo(HashSet()) { it.captureId }
        writeLock.withLock {
            records.forEach { storage.deleteCapture(baseOf(it)) }
            _state.update { s -> s.copy(records = s.records.filterNot { it.captureId in ids }) }
        }
        // no full rescan: the deleted photos are already off the list, and re-reading every record gets slow on big libraries
    }

    /** Adds a freshly saved capture without re-reading the whole folder. */
    fun add(record: CaptureRecord) {
        _state.update { s -> s.copy(records = (listOf(record) + s.records).sortedWith(CaptureSort.timeDescending)) }
    }

    fun find(captureId: String): CaptureRecord? = _state.value.records.firstOrNull { it.captureId == captureId }
}

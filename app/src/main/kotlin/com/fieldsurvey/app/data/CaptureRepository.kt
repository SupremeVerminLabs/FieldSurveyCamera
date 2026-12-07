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

    /** Persist an edited record (title/notes/project/recalibration). Sidecar write is atomic; the image is never touched. */
    suspend fun save(record: CaptureRecord) = withContext(Dispatchers.IO) {
        storage.writeSidecarAtomic(baseOf(record), CaptureJson.encode(record))
        val updated = _state.value.records.map { if (it.captureId == record.captureId) record else it }
        _state.value = _state.value.copy(records = updated)
    }

    suspend fun delete(records: Collection<CaptureRecord>) = withContext(Dispatchers.IO) {
        records.forEach { storage.deleteCapture(baseOf(it)) }
        refresh()
    }

    /** Adds a freshly saved capture without re-reading the whole folder. */
    fun add(record: CaptureRecord) {
        _state.value = _state.value.copy(records = (listOf(record) + _state.value.records).sortedWith(CaptureSort.timeDescending))
    }

    fun find(captureId: String): CaptureRecord? = _state.value.records.firstOrNull { it.captureId == captureId }
}

package com.fieldsurvey.app.data

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.fieldsurvey.core.AiResults
import com.fieldsurvey.core.BoundedZip
import com.fieldsurvey.core.CaptureNaming
import com.fieldsurvey.core.EmbeddedRead
import com.fieldsurvey.core.EmbeddedRecord
import com.fieldsurvey.core.ImportPlan
import com.fieldsurvey.core.PhotoImport
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class PhotoImportReport(val imported: Int, val alreadyHere: Int, val skipped: List<String>) {
    fun summary(): String = "Photos: $imported imported" +
        (if (alreadyHere > 0) ", $alreadyHere already here" else "") +
        (if (skipped.isNotEmpty()) ", ${skipped.size} skipped: " + skipped.take(3).joinToString("; ") + (if (skipped.size > 3) " (+${skipped.size - 3} more)" else "") else "")
}

/**
 * Brings exported photos back, on this phone or a new one, from the record inside each JPEG. A voice note or AI result
 * picked along with its photo comes too. An existing photo is never overwritten.
 */
class PhotoImporter(private val context: Context, private val storage: CaptureStorage, private val repository: CaptureRepository) {
    suspend fun import(uris: List<Uri>): PhotoImportReport = withContext(Dispatchers.IO) {
        repository.refresh()
        val named = uris.map { (DocumentFile.fromSingleUri(context, it)?.name ?: it.lastPathSegment?.substringAfterLast('/') ?: "file") to it }
        val extras = named.filter { (n, _) -> n.endsWith(".m4a", true) || n.endsWith(".json", true) }.toMap()
        var imported = 0; var already = 0
        val skipped = ArrayList<String>()
        val known = repository.state.value.records.mapTo(HashSet()) { it.captureId }
        for ((name, uri) in named) {
            if (name in extras) continue
            try {
                when (val found = open(uri).buffered().use { EmbeddedRecord.read(it) }) {
                    EmbeddedRead.None -> skipped += "$name: no survey data inside"
                    is EmbeddedRead.Damaged -> skipped += "$name: ${found.reason}"
                    is EmbeddedRead.Found -> when (val plan = PhotoImport.plan(found.json, known, storage.takenBases())) {
                        ImportPlan.Duplicate -> already++
                        is ImportPlan.Refused -> skipped += "$name: ${plan.reason}"
                        is ImportPlan.Add -> {
                            save(uri, plan)
                            known += plan.record.captureId
                            repository.add(plan.record)
                            imported++
                            val oldBase = CaptureNaming.baseOf(com.fieldsurvey.core.CaptureJson.decode(found.json).originalFilename)
                            if (oldBase != null) saveExtras(oldBase, plan, extras, skipped)
                        }
                    }
                }
            } catch (e: Exception) { skipped += "$name: ${e.message ?: e.javaClass.simpleName}" }
        }
        repository.refresh()
        PhotoImportReport(imported, already, skipped)
    }

    private fun open(uri: Uri) = context.contentResolver.openInputStream(uri) ?: throw java.io.IOException("could not be opened")

    /** Removing the embedded record gives back the original file byte for byte; the record goes to the sidecar. */
    private fun save(uri: Uri, plan: ImportPlan.Add) {
        if (!storage.tryReserve(plan.base)) throw java.io.IOException("the file name is in use, try again")
        try {
            FileOutputStream(storage.jpegPart(plan.base)).use { out ->
                open(uri).buffered().use { EmbeddedRecord.write(it, out, null) }
                out.fd.sync()
            }
            storage.finalizeCapture(plan.base, plan.json)
        } catch (e: Exception) { storage.discardPartial(plan.base); throw e }
    }

    private fun saveExtras(oldBase: String, plan: ImportPlan.Add, extras: Map<String, Uri>, skipped: MutableList<String>) {
        extras[storage.voiceName(oldBase)]?.let { uri ->
            val part: File = storage.voicePart(plan.base)
            try {
                open(uri).use { input -> part.outputStream().use { input.copyTo(it) } }
                Files.move(part.toPath(), storage.voice(plan.base).toPath(), StandardCopyOption.REPLACE_EXISTING)
            } catch (e: Exception) { part.delete(); skipped += "${storage.voiceName(oldBase)}: ${e.message}" }
        }
        extras["${oldBase}_AI.json"]?.let { uri ->
            val text = open(uri).use { BoundedZip.readCapped(it, BoundedZip.MAX_ENTRY_BYTES) }?.toString(Charsets.UTF_8)
            if (text != null && AiResults.parse(text)?.captureId == plan.record.captureId) storage.writeAiAtomic(plan.base, text)
            else skipped += "${oldBase}_AI.json: does not belong to that photo"
        }
    }
}

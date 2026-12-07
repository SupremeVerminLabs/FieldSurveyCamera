package com.fieldsurvey.app.data

import android.content.Context
import android.net.Uri
import com.fieldsurvey.core.AiResult
import com.fieldsurvey.core.AiResults
import com.fieldsurvey.core.BoundedZip

data class AiImportReport(val imported: Int, val replaced: Int, val skipped: List<String>)

/**
 * Imports `<base>_AI.json` files written by tools/analyze_export.py and stores each next to its photo.
 * Input is untrusted: sizes, entry counts and totals are capped (BoundedZip), names are never used as paths,
 * each result is validated by AiResults.parse and written atomically.
 */
class AiImport(private val context: Context, private val storage: CaptureStorage, private val repository: CaptureRepository) {
    fun load(base: String): AiResult? = storage.aiResult(base).takeIf { it.exists() && it.length() <= BoundedZip.MAX_ENTRY_BYTES }
        ?.let { AiResults.parse(it.readText()) }

    fun import(uris: List<Uri>): AiImportReport {
        var imported = 0; var replaced = 0
        val skipped = ArrayList<String>()
        val seen = HashSet<String>()
        fun take(name: String, bytes: ByteArray) {
            val text = bytes.toString(Charsets.UTF_8)
            val r = AiResults.parse(text) ?: run { skipped += "$name: not a Field Survey AI result"; return }
            if (!seen.add(r.captureId)) { skipped += "$name: duplicate result for the same photo (first one kept)"; return }
            val rec = repository.find(r.captureId) ?: run { skipped += "$name: no photo with this capture id on this phone"; return }
            try {
                if (storage.writeAiAtomic(repository.baseOf(rec), text)) replaced++ else imported++
            } catch (e: Exception) { skipped += "$name: could not be saved (${e.message})" }
        }
        for (u in uris) {
            val name = u.lastPathSegment?.substringAfterLast('/') ?: "file"
            try {
                context.contentResolver.openInputStream(u)?.use { input ->
                    val head = java.io.BufferedInputStream(input).also { it.mark(4) }
                    val isZip = head.read() == 'P'.code && head.read() == 'K'.code
                    head.reset()
                    if (isZip) {
                        val z = BoundedZip.read(head, nameFilter = { it.endsWith(".json", ignoreCase = true) })
                        skipped += z.problems.map { "$name: $it" }
                        z.entries.forEach { (n, b) -> take(n, b) }
                    } else {
                        val b = BoundedZip.readCapped(head, BoundedZip.MAX_ENTRY_BYTES)
                        if (b == null) skipped += "$name: larger than ${BoundedZip.MAX_ENTRY_BYTES / 1024} KB, not an AI result" else take(name, b)
                    }
                } ?: run { skipped += "$name: could not be opened" }
            } catch (e: Exception) { skipped += "$name: ${e.message ?: e.javaClass.simpleName}" }
        }
        return AiImportReport(imported, replaced, skipped)
    }
}

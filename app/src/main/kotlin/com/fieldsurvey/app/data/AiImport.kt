package com.fieldsurvey.app.data

import android.content.Context
import android.net.Uri
import com.fieldsurvey.core.AiResult
import com.fieldsurvey.core.AiResults
import java.util.zip.ZipInputStream

/** Imports `<base>_AI.json` files written by tools/analyze_export.py and stores each next to its photo. */
class AiImport(private val context: Context, private val storage: CaptureStorage, private val repository: CaptureRepository) {
    fun file(base: String) = storage.dir.resolve("${base}_AI.json")

    fun load(base: String): AiResult? = file(base).takeIf { it.exists() }?.let { AiResults.parse(it.readText()) }

    /** Returns (imported, skipped-with-reason). */
    fun import(uris: List<Uri>): Pair<Int, List<String>> {
        var ok = 0; val bad = ArrayList<String>()
        fun take(name: String, text: String) {
            val r = AiResults.parse(text) ?: run { bad += "$name: not a Field Survey AI result"; return }
            val rec = repository.find(r.captureId) ?: run { bad += "$name: no photo with this capture id here"; return }
            val f = file(repository.baseOf(rec))
            val part = java.io.File(f.path + ".part"); part.writeText(text); part.renameTo(f); ok++
        }
        for (u in uris) {
            val name = u.lastPathSegment?.substringAfterLast('/') ?: "file"
            try {
                val bytes = context.contentResolver.openInputStream(u)?.use { it.readBytes() } ?: run { bad += "$name: unreadable"; continue }
                if (bytes.size > 2 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) {
                    ZipInputStream(bytes.inputStream()).use { z ->
                        var e = z.nextEntry
                        while (e != null) { if (e.name.endsWith(".json", true)) take(e.name, z.readBytes().toString(Charsets.UTF_8)); e = z.nextEntry }
                    }
                } else take(name, bytes.toString(Charsets.UTF_8))
            } catch (e: Exception) { bad += "$name: ${e.message}" }
        }
        return ok to bad
    }
}

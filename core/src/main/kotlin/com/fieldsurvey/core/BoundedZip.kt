package com.fieldsurvey.core

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

/** Entries read from an untrusted ZIP, and the reasons anything was skipped. */
data class BoundedZipResult(val entries: List<Pair<String, ByteArray>>, val problems: List<String>)

/**
 * Reads untrusted ZIP/JSON input with hard limits, so a huge file or a "zip bomb" is reported instead of exhausting memory.
 * Entry names are reduced to their last path segment and never used as file paths by callers.
 */
object BoundedZip {
    const val MAX_ENTRY_BYTES = 256 * 1024
    const val MAX_ENTRIES = 10_000
    const val MAX_TOTAL_BYTES = 64L * 1024 * 1024

    /** Reads at most [max] bytes; null if the stream is longer. */
    fun readCapped(input: InputStream, max: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buf); if (n < 0) break
            total += n
            if (total > max) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    fun read(
        input: InputStream, nameFilter: (String) -> Boolean,
        maxEntries: Int = MAX_ENTRIES, maxEntryBytes: Int = MAX_ENTRY_BYTES, maxTotalBytes: Long = MAX_TOTAL_BYTES,
    ): BoundedZipResult {
        val entries = ArrayList<Pair<String, ByteArray>>(); val problems = ArrayList<String>()
        var total = 0L
        ZipInputStream(input).use { z ->
            var e = z.nextEntry
            while (e != null) {
                val name = e.name.substringAfterLast('/')
                if (!e.isDirectory && nameFilter(name)) {
                    if (entries.size >= maxEntries) { problems += "more than $maxEntries results; the rest were skipped"; break }
                    val bytes = readCapped(z, maxEntryBytes)
                    when {
                        bytes == null -> problems += "$name: larger than ${maxEntryBytes / 1024} KB, skipped"
                        total + bytes.size > maxTotalBytes -> { problems += "import larger than ${maxTotalBytes / (1024 * 1024)} MB; the rest were skipped"; break }
                        else -> { total += bytes.size; entries += name to bytes }
                    }
                }
                e = z.nextEntry
            }
        }
        return BoundedZipResult(entries, problems)
    }
}

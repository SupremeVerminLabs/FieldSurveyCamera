package com.fieldsurvey.core

import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Small JSON files the app owns (markers, features, landmark checks): written so a power cut can't leave them cut off,
 * and read so an unreadable file is set aside instead of being overwritten by the next save.
 */
object SafeFile {
    /** Writes [text] to a temporary file, forces it onto storage, then renames it over [file]. */
    fun writeAtomic(file: File, text: String) {
        val part = File(file.path + ".part")
        FileOutputStream(part).use { it.write(text.toByteArray()); it.fd.sync() }
        if (!part.renameTo(file)) { part.delete(); throw IOException("could not replace ${file.name}") }
    }

    /** The result of [read]: the decoded value, and where an unreadable file was moved to (null when it read fine or didn't exist). */
    data class Read<T>(val value: T, val setAsideAs: File?, val error: String?)

    /**
     * Decodes [file]; a missing file gives [empty]. A file that can't be decoded is renamed to name.bad (name.bad2, ... if taken)
     * so the next save can't overwrite what may still be recoverable, and [empty] is returned.
     */
    fun <T> read(file: File, empty: T, decode: (String) -> T): Read<T> {
        if (!file.exists()) return Read(empty, null, null)
        return try { Read(decode(file.readText()), null, null) } catch (e: Exception) {
            var bad = File(file.path + ".bad"); var n = 2
            while (bad.exists()) bad = File(file.path + ".bad" + n++)
            Read(empty, if (file.renameTo(bad)) bad else null, e.message ?: e.javaClass.simpleName)
        }
    }
}

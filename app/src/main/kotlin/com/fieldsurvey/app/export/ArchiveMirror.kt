package com.fieldsurvey.app.export

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.OutputStream

/**
 * Optional second copy of each capture in a user-chosen SAF folder (e.g. on an SD card or synced folder).
 * Best effort: a failure is reported but never affects the primary copy. Existing files are never overwritten.
 */
class ArchiveFile(val name: String, val write: (OutputStream) -> Unit)

class ArchiveMirror(private val context: Context) {
    /** @return null on success, otherwise a short human-readable error. */
    fun copy(treeUri: String, files: List<ArchiveFile>): String? {
        return try {
            val tree = DocumentFile.fromTreeUri(context, Uri.parse(treeUri)) ?: return "Archive folder is not accessible"
            if (!tree.canWrite()) return "Archive folder is not writable (permission may have been revoked)"
            // one listing per copy: on Android every findFile() lists the whole folder, which gets slow on big archives
            val present = HashMap<String, DocumentFile>()
            tree.listFiles().forEach { d -> d.name?.let { present[it] = d } }
            for (f in files) {
                if (f.name in present) continue
                // a part file left by an earlier cut-off copy (card full or pulled) is removed and the copy is done again
                present[f.name + PART]?.delete()
                copyOne(tree, f)?.let { return it }
            }
            null
        } catch (e: Exception) {
            e.message ?: e.javaClass.simpleName
        }
    }

    /**
     * Written under a temporary name and renamed when complete, so a copy cut off half way never takes the real name (which is
     * skipped forever once present). Folders that cannot rename get a direct write, deleted again if it fails.
     */
    private fun copyOne(tree: DocumentFile, f: ArchiveFile): String? {
        val part = tree.createFile("application/octet-stream", f.name + PART) ?: return "Could not create ${f.name} in the archive folder"
        try {
            context.contentResolver.openOutputStream(part.uri)?.use { f.write(it) } ?: run { part.delete(); return "Could not open ${f.name} for writing" }
        } catch (e: Exception) {
            part.delete(); throw e
        }
        if (part.renameTo(f.name) && part.name == f.name) return null
        part.delete()
        val mime = if (f.name.endsWith(".json")) "application/json" else "image/jpeg"
        val doc = tree.createFile(mime, f.name) ?: return "Could not create ${f.name} in the archive folder"
        try {
            context.contentResolver.openOutputStream(doc.uri)?.use { f.write(it) } ?: run { doc.delete(); return "Could not open ${f.name} for writing" }
        } catch (e: Exception) {
            doc.delete(); throw e
        }
        return null
    }

    private companion object { const val PART = ".part" }
}

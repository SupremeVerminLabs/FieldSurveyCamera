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
            for (f in files) {
                if (tree.findFile(f.name) != null) continue
                val mime = if (f.name.endsWith(".json")) "application/json" else "image/jpeg"
                val doc = tree.createFile(mime, f.name) ?: return "Could not create ${f.name} in the archive folder"
                context.contentResolver.openOutputStream(doc.uri)?.use { f.write(it) }
                    ?: return "Could not open ${f.name} for writing"
            }
            null
        } catch (e: Exception) {
            e.message ?: e.javaClass.simpleName
        }
    }
}

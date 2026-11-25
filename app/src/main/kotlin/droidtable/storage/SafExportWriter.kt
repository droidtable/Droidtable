// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import droidtable.export.ConflictDecision
import droidtable.export.ConflictMode
import droidtable.export.ConflictResolver
import droidtable.export.ExportFormat
import droidtable.export.ExportOutcome
import droidtable.export.ExportTarget
import java.io.File
import java.io.IOException

/**
 * Stores an exported file in the granted photo folder the way darktable's "file on disk" storage does: creates the
 * subfolders of the expanded name, then applies the conflict mode against the files already there.
 * JVM-tested with Robolectric against the fake document provider.
 */
class SafExportWriter(private val resolver: ContentResolver, private val tree: Uri) : ExportTarget {
    /**
     * @param name the engine's expanded output name, relative to the RAW's folder (the granted tree).
     * @param changedAt when the image was last edited, for [ConflictMode.OVERWRITE_IF_CHANGED] (see [lastModified]).
     */
    @Throws(IOException::class)
    override fun write(staged: File, name: String, format: ExportFormat, mode: ConflictMode, changedAt: Long): ExportOutcome {
        val parts = name.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." || it.contains('\\') || it.contains(':') }) {
            throw IOException("Invalid export name: $name")
        }
        try {
            var folderId = DocumentsContract.getTreeDocumentId(tree)
            for (part in parts.dropLast(1)) folderId = subfolder(folderId, part)
            val existing = children(folderId)
            val prefix = parts.dropLast(1).joinToString("") { "$it/" }
            val decision = ConflictResolver.resolve(
                mode, parts.last(), format.extension, existing.mapValues { it.value.lastModified }, changedAt,
            )
            return when (decision) {
                is ConflictDecision.Skip -> ExportOutcome.Skipped(prefix + decision.fileName, decision.reason)
                is ConflictDecision.Write -> {
                    val replaced = existing[decision.fileName]?.takeIf { decision.replace }
                    val target = replaced?.uri ?: create(folderId, format.mimeType, decision.fileName)
                    copy(staged, target, created = replaced == null)
                    ExportOutcome.Written(prefix + (displayName(target) ?: decision.fileName), replaced != null)
                }
            }
        } catch (e: SecurityException) {
            throw IOException("No access to the folder: ${e.message}", e)
        }
    }

    /** The document's last-modified time (ms), or null if the provider does not report it or the document is gone. */
    fun lastModified(document: Uri): Long? = try {
        resolver.query(document, arrayOf(Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0).takeIf { it > 0 } else null
        }
    } catch (e: SecurityException) {
        null
    } catch (e: RuntimeException) {
        // a deleted document fails the query wrapped across the binder; that means "no time reported"
        if (e.hasFileNotFoundCause()) null else throw e
    }

    private class Child(val id: String, val uri: Uri, val isDirectory: Boolean, val lastModified: Long?)

    private fun children(folderId: String): Map<String, Child> {
        val columns = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_LAST_MODIFIED,
        )
        val out = mutableMapOf<String, Child>()
        resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, folderId), columns, null, null, null)
            ?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getString(0) ?: continue
                    val name = cursor.getString(1) ?: continue
                    out[name] = Child(
                        id,
                        DocumentsContract.buildDocumentUriUsingTree(tree, id),
                        cursor.getString(2) == Document.MIME_TYPE_DIR,
                        if (cursor.isNull(3)) null else cursor.getLong(3).takeIf { it > 0 },
                    )
                }
            } ?: throw IOException("The provider returned no listing")
        return out
    }

    private fun subfolder(parentId: String, name: String): String {
        val existing = children(parentId)[name]
        if (existing != null) {
            if (!existing.isDirectory) throw IOException("$name exists and is not a folder")
            return existing.id
        }
        return DocumentsContract.getDocumentId(create(parentId, Document.MIME_TYPE_DIR, name))
    }

    private fun create(parentId: String, mimeType: String, name: String): Uri =
        DocumentsContract.createDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(tree, parentId), mimeType, name)
            ?: throw IOException("Could not create $name")

    private fun copy(staged: File, target: Uri, created: Boolean) {
        try {
            val output = resolver.openOutputStream(target, "wt") ?: throw IOException("Could not open $target")
            output.use { out -> staged.inputStream().use { it.copyTo(out) } }
        } catch (e: IOException) {
            if (created) runCatching { DocumentsContract.deleteDocument(resolver, target) }
            throw e
        }
    }

    private fun displayName(document: Uri): String? = runCatching {
        resolver.query(document, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()
}

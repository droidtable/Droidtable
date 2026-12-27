// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import java.io.FileOutputStream
import java.io.IOException

/**
 * A photo folder granted through the Storage Access Framework (ACTION_OPEN_DOCUMENT_TREE). Lists the folder and hands
 * out the locations the store needs: the sidecar document, or the folder to create it in.
 * JVM-tested with Robolectric against the fake document provider.
 */
class SafPhotoFolder(private val resolver: ContentResolver, val tree: Uri) {
    /** The folder itself as a document, the parent for new files. */
    val folderDocument: Uri = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    @Throws(IOException::class)
    fun list(): List<FolderEntry> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        val out = mutableListOf<FolderEntry>()
        try {
            resolver.query(children, columns, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getString(0)
                    val name = cursor.getString(1) ?: continue
                    out += FolderEntry(
                        name = name,
                        uri = DocumentsContract.buildDocumentUriUsingTree(tree, id).toString(),
                        size = if (cursor.isNull(3)) null else cursor.getLong(3),
                        isDirectory = cursor.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR,
                        lastModified = if (cursor.isNull(4)) null else cursor.getLong(4),
                    )
                }
            } ?: throw IOException("The provider returned no listing")
        } catch (e: SecurityException) {
            throw IOException("No access to the folder: ${e.message}", e)
        }
        return out
    }

    /** The location of [photo]'s sidecar: the existing document, or a new one to be created in this folder. */
    fun sidecarLocation(photo: PhotoItem): SafSidecarLocation =
        SafSidecarLocation(resolver, photo.sidecar?.let { Uri.parse(it.uri) }, photo.sidecarName, folderDocument)

    /**
     * Creates the file [name] in the folder with [data] and verifies name and content afterwards. Providers rename
     * on a name conflict ("name (1)"); that is reported as [IOException] and the wrongly named document is removed,
     * so the caller can retry with the next name (see Duplicates). Returns the new document's URI.
     */
    @Throws(IOException::class)
    fun createFile(name: String, data: ByteArray): Uri {
        val created = try {
            DocumentsContract.createDocument(resolver, folderDocument, "application/octet-stream", name)
        } catch (e: RuntimeException) {
            null
        } ?: throw IOException("The provider refused to create $name")
        try {
            (resolver.openFileDescriptor(created, "wt") ?: throw IOException("Cannot open $name for writing")).use {
                FileOutputStream(it.fileDescriptor).use { out -> out.write(data); out.flush(); out.fd.sync() }
            }
            val actual = resolver.query(created, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
            if (actual != name) throw IOException("A file named $name already exists (the provider created '$actual')")
            val readBack = resolver.openInputStream(created)?.use { it.readBytes() }
            if (readBack == null || !readBack.contentEquals(data)) throw IOException("Read-back of $name differs from what was written")
        } catch (e: IOException) {
            runCatching { DocumentsContract.deleteDocument(resolver, created) }
            throw e
        }
        return created
    }
}
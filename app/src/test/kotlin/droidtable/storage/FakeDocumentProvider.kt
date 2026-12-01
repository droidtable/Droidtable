// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import java.io.File
import java.io.FileNotFoundException

/**
 * Minimal stand-in for a Storage Access Framework provider: documents are files in [root], addressed by
 * document id (the file name). Supports the calls SafSidecarLocation and SafRequests make.
 */
class FakeDocumentProvider : ContentProvider() {
    lateinit var root: File
    // the app under test calls the provider on Dispatchers.IO, so the flags must be visible across threads
    @Volatile var refuseCreate = false
    @Volatile var refuseDelete = false
    @Volatile var failOpenForWrite = false
    private var counter = 0

    override fun onCreate() = true

    fun uri(id: String): Uri = DocumentsContract.buildDocumentUri(AUTHORITY, id)

    fun add(id: String, bytes: ByteArray) = File(root, id).also { it.writeBytes(bytes) }

    fun bytes(id: String): ByteArray? = File(root, id).takeIf { it.isFile }?.readBytes()

    /**
     * Document ids are paths relative to [root]; [TREE_ROOT] is [root] itself. A leading `primary:` (the
     * ExternalStorageProvider storage prefix, which "Open with" derives from MediaStore/FileProvider uris)
     * is stripped, so `primary:DCIM` addresses the same file as `DCIM` — like the real provider's storage root.
     */
    private fun fileOf(id: String): File {
        val rel = id.removePrefix("primary:")
        return if (rel == TREE_ROOT || rel.isEmpty()) root else File(root, rel)
    }

    private fun childId(parent: String, name: String) = if (parent == TREE_ROOT) name else "$parent/$name"

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
        if (uri.pathSegments.lastOrNull() == "children") {
            // listing of a folder: the document id is the path below [root]
            val parent = DocumentsContract.getDocumentId(uri)
            val listing = MatrixCursor(projection ?: arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID))
            for (file in fileOf(parent).listFiles().orEmpty().sortedBy { it.name }) {
                listing.addRow((projection ?: arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID)).map {
                    when (it) {
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID -> childId(parent, file.name)
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME -> file.name
                        DocumentsContract.Document.COLUMN_LAST_MODIFIED -> file.lastModified()
                        DocumentsContract.Document.COLUMN_MIME_TYPE ->
                            if (file.isDirectory) DocumentsContract.Document.MIME_TYPE_DIR else "application/octet-stream"
                        DocumentsContract.Document.COLUMN_SIZE -> file.length()
                        else -> null
                    }
                })
            }
            return listing
        }
        val id = DocumentsContract.getDocumentId(uri)
        val file = fileOf(id)
        if (!file.exists()) {
            // Like the real ExternalStorageProvider, a missing document fails the query; across the binder that
            // arrives as an IllegalArgumentException whose message embeds the FileNotFoundException (the cause
            // is NOT set — DatabaseUtils.readExceptionFromParcel flattens to the message only).
            throw IllegalArgumentException(
                "Failed to determine if $id is child of tree: " +
                    "java.io.FileNotFoundException: Missing file for $id at ${file.absolutePath}",
            )
        }
        val columns = projection ?: arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        val cursor = MatrixCursor(columns)
        if (file.isFile) {
            cursor.addRow(columns.map {
                when (it) {
                    DocumentsContract.Document.COLUMN_SIZE, "_size" -> file.length()
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED -> file.lastModified()
                    else -> file.name
                }
            })
        }
        return cursor
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val file = fileOf(DocumentsContract.getDocumentId(uri))
        if (!file.isFile) throw FileNotFoundException(uri.toString())
        if (failOpenForWrite && mode.contains('w')) throw FileNotFoundException("read-only provider")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val target = extras?.getParcelable(EXTRA_URI, Uri::class.java) ?: return null
        return when (method) {
            "android:createDocument" -> {
                if (refuseCreate) return null
                val name = extras.getString(DocumentsContract.Document.COLUMN_DISPLAY_NAME) ?: return null
                val parent = DocumentsContract.getDocumentId(target).takeIf { fileOf(it).isDirectory } ?: TREE_ROOT
                // Like many providers, avoid clobbering: a taken name gets a suffix.
                val taken = File(fileOf(parent), name).exists()
                val id = childId(parent, if (taken) "$name (${++counter})" else name)
                if (extras.getString(DocumentsContract.Document.COLUMN_MIME_TYPE) == DocumentsContract.Document.MIME_TYPE_DIR) {
                    fileOf(id).mkdir()
                } else {
                    fileOf(id).writeBytes(ByteArray(0))
                }
                Bundle().apply { putParcelable(EXTRA_URI, uri(id)) }
            }
            "android:deleteDocument" -> {
                // deleteDocument returns true unless the call throws, so refusal must be an exception
                if (refuseDelete) throw SecurityException("delete refused")
                fileOf(DocumentsContract.getDocumentId(target)).delete()
                Bundle()
            }
            else -> null
        }
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    companion object {
        const val AUTHORITY = "droidtable.test.documents"
        /** The document id of the granted tree in tests. */
        const val TREE_ROOT = "folder"
        /** DocumentsContract.EXTRA_URI is hidden API. */
        const val EXTRA_URI = "uri"
    }
}
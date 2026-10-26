// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException

/**
 * [SidecarLocation] on a Storage Access Framework document. No atomic replace is assumed: publishing
 * is a truncating write through the descriptor, which the store verifies and can roll back.
 *
 * Siblings (the backup) can only be created when the user granted the parent folder ([parent]);
 * otherwise [createSibling] fails and the store falls back to app-private backups.
 * JVM-tested with Robolectric against a fake document provider; real providers are checked on the phone (Step 4e).
 */
class SafSidecarLocation(
    private val resolver: ContentResolver,
    private val document: Uri,
    override val name: String,
    private val parent: Uri? = null,
) : SidecarLocation {
    private val siblings = HashMap<String, Uri>()

    override fun stat(): SidecarStat? = try {
        resolver.query(
            document,
            arrayOf(DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED),
            null, null, null,
        )?.use {
            // No row means the document is gone; a row without size or time cannot be checked for conflicts.
            if (!it.moveToFirst()) return@use null
            if (it.isNull(0) || it.isNull(1)) throw IOException("Provider reports no size or time")
            SidecarStat(it.getLong(0), it.getLong(1))
        }
    } catch (e: FileNotFoundException) {
        null
    } catch (e: SecurityException) {
        throw IOException("No access to the sidecar: ${e.message}", e)
    }

    override fun read(): ByteArray =
        (resolver.openInputStream(document) ?: throw IOException("Cannot open the sidecar")).use { it.readBytes() }

    override fun overwrite(data: ByteArray) {
        val descriptor = resolver.openFileDescriptor(document, "wt") ?: throw IOException("Cannot open the sidecar for writing")
        descriptor.use {
            FileOutputStream(it.fileDescriptor).use { out ->
                out.write(data)
                out.flush()
                out.fd.sync()
            }
        }
    }

    override fun createSibling(siblingName: String, data: ByteArray) {
        val folder = parent ?: throw IOException("No folder access; cannot create files beside the sidecar")
        val created = try {
            DocumentsContract.createDocument(resolver, folder, "application/octet-stream", siblingName)
        } catch (e: RuntimeException) {
            // Providers signal refusal in many ways, including unchecked exceptions.
            null
        } ?: throw IOException("The provider refused to create $siblingName")
        try {
            (resolver.openFileDescriptor(created, "wt") ?: throw IOException("Cannot open $siblingName")).use {
                FileOutputStream(it.fileDescriptor).use { out -> out.write(data); out.fd.sync() }
            }
            // The provider may rename on conflict; verify what it stored.
            (resolver.openInputStream(created) ?: throw IOException("Cannot reopen $siblingName")).use {
                if (!it.readBytes().contentEquals(data)) throw IOException("Backup $siblingName did not verify")
            }
        } catch (e: IOException) {
            runCatching { DocumentsContract.deleteDocument(resolver, created) }
            throw e
        }
        siblings[siblingName] = created
    }

    override fun deleteSibling(siblingName: String): Boolean {
        val uri = siblings.remove(siblingName) ?: return false
        return try {
            DocumentsContract.deleteDocument(resolver, uri)
        } catch (e: Exception) {
            false
        }
    }
}
// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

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
    /** `null` while no sidecar exists; [create] then makes it in [parent] and remembers it. */
    private var document: Uri?,
    override val name: String,
    private val parent: Uri? = null,
) : SidecarLocation {
    private val siblings = HashMap<String, Uri>()

    private fun existing(): Uri = document ?: throw IOException("The sidecar does not exist")

    override fun stat(): SidecarStat? = try {
        val uri = document ?: return null
        resolver.query(
            uri,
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
    } catch (e: RuntimeException) {
        // Across the binder a missing document does not arrive as FileNotFoundException: the provider's
        // FileNotFoundException is flattened into an IllegalArgumentException's message by
        // ContentProviderProxy/DatabaseUtils.readExceptionFromParcel — seen in the logcat when a sidecar deleted
        // through Delete edit was queried again (2026-11-25). Any such wrapped missing file means "gone".
        if (e.hasFileNotFoundCause()) null else throw e
    }

    override fun read(): ByteArray =
        (resolver.openInputStream(existing()) ?: throw IOException("Cannot open the sidecar")).use { it.readBytes() }

    override fun overwrite(data: ByteArray) {
        val descriptor = resolver.openFileDescriptor(existing(), "wt") ?: throw IOException("Cannot open the sidecar for writing")
        descriptor.use {
            FileOutputStream(it.fileDescriptor).use { out ->
                out.write(data)
                out.flush()
                out.fd.sync()
            }
        }
    }

    override fun create(data: ByteArray) {
        if (document != null) throw IOException("$name already exists")
        val folder = parent ?: throw IOException("No folder access; cannot create the sidecar")
        val created = try {
            DocumentsContract.createDocument(resolver, folder, "application/octet-stream", name)
        } catch (e: RuntimeException) {
            null
        } ?: throw IOException("The provider refused to create $name")
        try {
            // A provider that finds the name taken renames the new document ("name (1)"); that means a sidecar exists.
            val actual = resolver.query(created, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
            if (actual != name) throw IOException("A sidecar named $name already exists (the provider created '$actual')")
            (resolver.openFileDescriptor(created, "wt") ?: throw IOException("Cannot open $name")).use {
                FileOutputStream(it.fileDescriptor).use { out -> out.write(data); out.flush(); out.fd.sync() }
            }
        } catch (e: IOException) {
            runCatching { DocumentsContract.deleteDocument(resolver, created) }
            throw e
        }
        document = created
    }

    override fun delete(): Boolean {
        val uri = document ?: return true
        return try {
            DocumentsContract.deleteDocument(resolver, uri).also { if (it) document = null }
        } catch (e: Exception) {
            false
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

/**
 * True when this throwable is or reports a [FileNotFoundException]. Across the binder exceptions are flattened
 * to the message only — DatabaseUtils.readExceptionFromParcel throws IllegalArgumentException(message) with no
 * cause — so the provider's FileNotFoundException for a missing document appears in the message text, not the
 * cause chain (seen in the phone logcat 2026-11-25 after Delete edit removed the sidecar).
 */
internal fun Throwable.hasFileNotFoundCause(): Boolean {
    var current: Throwable? = this
    while (current != null) {
        if (current is FileNotFoundException) return true
        if (current.message?.contains("FileNotFoundException") == true) return true
        current = current.cause
    }
    return false
}
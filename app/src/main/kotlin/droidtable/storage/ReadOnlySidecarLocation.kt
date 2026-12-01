// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import java.io.FileNotFoundException
import java.io.IOException

/**
 * A [SidecarLocation] for an "Open with" file that is not inside a granted folder (Step 5, design 2026-11-14):
 * the sidecar document next to the VIEW uri is read when the provider allows it, but nothing can be written —
 * [overwrite], [create] and [createSibling] throw, so the save flow reports that no sidecar can be written.
 * A sidecar the provider does not let us see counts as absent: the engine's default sidecar is used and the
 * first save then fails on [create] with a clear message. Robolectric-tested against [FakeDocumentProvider].
 */
class ReadOnlySidecarLocation(
    private val resolver: ContentResolver,
    /** The sidecar document uri, or null when the VIEW uri has no document id to derive one from. */
    private val document: Uri?,
    override val name: String,
) : SidecarLocation {

    override fun stat(): SidecarStat? = try {
        val uri = document ?: return null
        resolver.query(
            uri,
            arrayOf(DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED),
            null, null, null,
        )?.use {
            if (!it.moveToFirst()) return@use null
            if (it.isNull(0) || it.isNull(1)) throw IOException("Provider reports no size or time")
            SidecarStat(it.getLong(0), it.getLong(1))
        }
    } catch (e: FileNotFoundException) {
        null
    } catch (e: SecurityException) {
        // no access to the sibling: treat as absent, the engine default is the baseline and save fails on create
        null
    } catch (e: RuntimeException) {
        if (e.hasFileNotFoundCause()) null else throw e
    }

    override fun read(): ByteArray {
        val uri = document ?: throw IOException("The sidecar does not exist")
        return (resolver.openInputStream(uri) ?: throw IOException("Cannot open the sidecar")).use { it.readBytes() }
    }

    override fun overwrite(data: ByteArray): Unit =
        throw IOException("No write access to $name (the photo was opened read-only)")

    override fun create(data: ByteArray): Unit =
        throw IOException("No folder access; cannot create the sidecar $name")

    override fun delete(): Boolean = false

    override fun createSibling(siblingName: String, data: ByteArray): Unit =
        throw IOException("No folder access; cannot create $siblingName")

    override fun deleteSibling(siblingName: String): Boolean = false
}

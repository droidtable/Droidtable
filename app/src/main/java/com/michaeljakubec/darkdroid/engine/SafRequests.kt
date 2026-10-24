// SPDX-License-Identifier: GPL-3.0-or-later
package com.michaeljakubec.darkdroid.engine

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.FileNotFoundException
import java.util.UUID

/**
 * Builds a [RenderRequest] from user-selected content (Storage Access Framework) URIs in the UI process.
 *
 * The URI grants stay with the UI process: it opens the descriptors and the engine process only ever
 * sees file descriptors (read-only for RAW and XMP), so it cannot reach anything else the user owns.
 * To keep access across app restarts the UI must call `takePersistableUriPermission` when the user
 * picks a file; that is not the engine's business.
 */
object SafRequests {
    /** Opens the three descriptors. The caller closes them with [close] when the request is finished. */
    fun create(
        resolver: ContentResolver,
        raw: Uri,
        sidecar: Uri,
        output: Uri,
        maxDimension: Int,
    ): RenderRequest {
        val opened = mutableListOf<ParcelFileDescriptor>()
        try {
            fun open(uri: Uri, mode: String) =
                (resolver.openFileDescriptor(uri, mode) ?: throw FileNotFoundException("Cannot open $uri"))
                    .also { opened += it }
            return RenderRequest().apply {
                protocolVersion = EngineProtocol.VERSION
                requestId = UUID.randomUUID().toString().replace("-", "").take(32)
                rawExtension = extensionOf(displayName(resolver, raw))
                this.raw = open(raw, "r")
                this.sidecar = open(sidecar, "r")
                // "wt" truncates a document that already has content.
                this.output = open(output, "wt")
                this.maxDimension = maxDimension
            }
        } catch (t: Throwable) {
            opened.forEach { it.close() }
            throw t
        }
    }

    fun close(request: RenderRequest) {
        listOf(request.raw, request.sidecar, request.output).forEach { it?.close() }
    }

    /** The decoder is chosen by file name extension, so the engine needs it; invalid names become "raw". */
    internal fun extensionOf(displayName: String?): String {
        val extension = displayName?.substringAfterLast('.', "").orEmpty()
        return if (EngineProtocol.EXTENSION.matches(extension)) extension else "raw"
    }

    private fun displayName(resolver: ContentResolver, uri: Uri): String? =
        if (uri.scheme == "file") {
            uri.lastPathSegment
        } else {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }
}

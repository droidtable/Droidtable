// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.engine

import android.content.ContentResolver
import android.net.Uri
import darkdroid.storage.EngineReply
import darkdroid.storage.SidecarEdit
import darkdroid.storage.SidecarEngine
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Runs a sidecar write through the Binder client. The engine reads a private copy of the opened
 * bytes and writes the candidate into a private staging file; both are deleted afterwards, as are
 * the descriptors. Blocks: call it off the main thread. Not JVM-testable (Binder); the mapping of
 * its replies is covered by EngineSidecarStager tests and the Binder path by Step 4e.
 */
class AndroidSidecarEngine(
    private val client: EngineClient,
    private val resolver: ContentResolver,
    private val raw: Uri,
    private val workDirectory: File,
) : SidecarEngine {
    override fun writeSidecar(opened: ByteArray, edit: SidecarEdit): EngineReply {
        workDirectory.mkdirs()
        val openedCopy = File.createTempFile("opened-", ".xmp", workDirectory)
        val staging = File.createTempFile("staged-", ".xmp", workDirectory)
        try {
            openedCopy.writeBytes(opened)
            val request = SafRequests.createSidecarWrite(resolver, raw, openedCopy, staging, edit)
            try {
                val result = try {
                    client.writeSidecar(request).get(WAIT_MINUTES, TimeUnit.MINUTES)
                } catch (e: TimeoutException) {
                    client.cancel(request.requestId)
                    return EngineReply(EngineOutcome.TIMEOUT, "The engine did not answer", null)
                }
                val staged = if (result.outcome == EngineOutcome.SUCCESS) staging.readBytes() else null
                return EngineReply(result.outcome, result.message ?: "", staged)
            } finally {
                SafRequests.close(request)
            }
        } finally {
            openedCopy.delete()
            staging.delete()
        }
    }

    private companion object {
        // The client's own timeout ends the request earlier; this only bounds the blocking wait.
        const val WAIT_MINUTES = 6L
    }
}
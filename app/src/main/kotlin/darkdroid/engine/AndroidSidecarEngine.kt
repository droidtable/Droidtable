// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.engine

import android.content.ContentResolver
import android.net.Uri
import darkdroid.storage.DefaultSidecarSource
import darkdroid.storage.EngineReply
import darkdroid.storage.SidecarEdit
import darkdroid.storage.SidecarEngine
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Runs sidecar writes through the Binder client. The engine reads a private copy of the opened bytes and writes the
 * candidate into a private staging file; both are deleted afterwards, as are the descriptors. Also creates the
 * default sidecar of a RAW that has none ([create]), with darktable's [workflow] preference (EngineProtocol.WORKFLOWS). Blocks: call it off the main thread. Not JVM-testable (Binder);
 * the mapping of its replies is covered by EngineSidecarStager and SessionOpener tests and the Binder path by the
 * device checks.
 */
class AndroidSidecarEngine(
    private val client: EngineClient,
    private val resolver: ContentResolver,
    private val raw: Uri,
    private val workDirectory: File,
    private val workflow: String = EngineProtocol.DEFAULT_WORKFLOW,
) : SidecarEngine, DefaultSidecarSource {
    override fun writeSidecar(opened: ByteArray, edits: List<SidecarEdit>): EngineReply = run(opened, edits)

    override fun create(): EngineReply = run(null, emptyList())

    private fun run(opened: ByteArray?, edits: List<SidecarEdit>): EngineReply {
        workDirectory.mkdirs()
        val openedCopy = opened?.let { File.createTempFile("opened-", ".xmp", workDirectory).also { f -> f.writeBytes(it) } }
        val staging = File.createTempFile("staged-", ".xmp", workDirectory)
        try {
            val request = SafRequests.createSidecarWrite(resolver, raw, openedCopy, staging, edits, workflow)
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
            openedCopy?.delete()
            staging.delete()
        }
    }

    private companion object {
        // The client's own timeout ends the request earlier; this only bounds the blocking wait.
        const val WAIT_MINUTES = 6L
    }
}
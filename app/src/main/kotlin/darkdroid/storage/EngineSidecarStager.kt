// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import darkdroid.engine.EngineOutcome

/** What came back from the engine process for a sidecar write. */
class EngineReply(val outcome: String, val message: String, val staged: ByteArray?)

/** Runs one sidecar write in the engine process; the Android implementation owns descriptors and files. */
fun interface SidecarEngine {
    fun writeSidecar(opened: ByteArray, edits: List<SidecarEdit>): EngineReply
}

/** Maps engine replies to [StageResult]; an empty "success" is never trusted. */
class EngineSidecarStager(private val engine: SidecarEngine) : SidecarStager {
    override fun stage(opened: OpenedSidecar, edits: List<SidecarEdit>): StageResult {
        val reply = try {
            engine.writeSidecar(opened.bytes, edits)
        } catch (e: Exception) {
            return StageResult.Failed(EngineOutcome.IO_ERROR, e.message ?: e.javaClass.simpleName)
        }
        return when (reply.outcome) {
            EngineOutcome.SUCCESS -> {
                val bytes = reply.staged
                if (bytes == null || bytes.isEmpty()) {
                    StageResult.Failed(EngineOutcome.IO_ERROR, "The engine delivered an empty sidecar")
                } else {
                    StageResult.Staged(bytes)
                }
            }
            EngineOutcome.NO_CHANGES -> StageResult.NoChanges
            else -> StageResult.Failed(reply.outcome, reply.message)
        }
    }
}
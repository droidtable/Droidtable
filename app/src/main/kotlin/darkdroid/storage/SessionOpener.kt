// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import darkdroid.engine.EngineOutcome

/** Asks the engine for the default sidecar of the RAW (a sidecar write with no sidecar and no edit). */
fun interface DefaultSidecarSource {
    fun create(): EngineReply
}

sealed class SessionOpenResult {
    /** [createsSidecar] is `true` when the RAW had no sidecar: the first save creates it. */
    class Ready(val session: EditSession, val createsSidecar: Boolean) : SessionOpenResult()

    class Failed(val message: String) : SessionOpenResult()
}

/**
 * Opens an edit session for a RAW (Step 5): the sidecar next to it when there is one, otherwise the default sidecar
 * the engine creates for a fresh import (owner decision 2026-10-26). Nothing is written until the first save.
 */
class SessionOpener(
    private val store: SidecarStore,
    /** Whether the image is a RAW; a non-raw image gets non-raw module defaults (see [EditSession]). */
    private val raw: Boolean = true,
    private val defaults: DefaultSidecarSource,
) {
    fun open(location: SidecarLocation): SessionOpenResult = when (val opened = store.open(location)) {
        is OpenResult.Opened -> SessionOpenResult.Ready(EditSession(opened.sidecar, raw), createsSidecar = false)
        OpenResult.Missing -> fromDefault()
        is OpenResult.Malformed -> SessionOpenResult.Failed("This sidecar cannot be edited: ${opened.detail}")
        is OpenResult.Failed -> SessionOpenResult.Failed("Cannot read the sidecar: ${opened.detail}")
    }

    private fun fromDefault(): SessionOpenResult {
        val reply = try {
            defaults.create()
        } catch (e: Exception) {
            return SessionOpenResult.Failed("The engine could not prepare the image: ${e.message ?: e.javaClass.simpleName}")
        }
        val bytes = reply.staged
        if (reply.outcome != EngineOutcome.SUCCESS || bytes == null || bytes.isEmpty()) {
            return SessionOpenResult.Failed("The engine could not prepare the image (${reply.outcome}): ${reply.message}")
        }
        return when (val adopted = store.adoptDefault(bytes)) {
            is OpenResult.Opened -> SessionOpenResult.Ready(EditSession(adopted.sidecar, raw), createsSidecar = true)
            is OpenResult.Malformed -> SessionOpenResult.Failed("The engine's default sidecar is not usable: ${adopted.detail}")
            else -> SessionOpenResult.Failed("The engine's default sidecar is not usable")
        }
    }
}
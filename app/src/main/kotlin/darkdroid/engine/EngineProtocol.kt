// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.engine

object EngineProtocol {
    /**
     * 2 adds module edits to renders (RenderRequest.edits) and the sidecar write
     * (IEngineService.writeSidecar). Client and engine ship in one APK, so no negotiation is needed.
     */
    const val VERSION = 2
    const val MAX_DIMENSION = 32768

    /**
     * Edits per request: one per edited module instance (white balance, exposure, color calibration, local contrast,
     * sharpen of the darkroom), each appending one history item. The native writer and [SidecarValidator] are proven
     * for distinct instances in one save; two edits of the same instance are not allowed (darktable would merge them
     * into one item).
     */
    const val MAX_EDITS = 5
    const val MAX_PARAMS_BYTES = 4096
    val EDITABLE_OPERATIONS = setOf("exposure", "bilat", "sharpen", "temperature", "channelmixerrgb")
    val REQUEST_ID = Regex("[A-Za-z0-9_-]{1,64}")
    val EXTENSION = Regex("[A-Za-z0-9]{1,8}")
}

/** Values of EngineResult.outcome. */
object EngineOutcome {
    const val SUCCESS = "success"
    /** A sidecar write was requested but the edit equals the opened params; nothing was written. */
    const val NO_CHANGES = "no-changes"
    /** The engine rejected or failed the request (unsupported history, decoder error, ...). */
    const val NATIVE_ERROR = "native-error"
    /** The engine files are missing or damaged; the message says how to fix it. */
    const val STARTUP_ERROR = "startup-error"
    const val INVALID_REQUEST = "invalid-request"
    /** Staging the inputs or delivering the output failed. */
    const val IO_ERROR = "io-error"
    /** The engine could not initialize and is restarting; retry. */
    const val ENGINE_UNUSABLE = "engine-unusable"
    /** Client side only: the request exceeded its time limit; the engine process was ended. */
    const val TIMEOUT = "timeout"
    /** Client side only: the engine process died while the request was active. */
    const val WORKER_DIED = "worker-died"
    /** Client side only: the caller cancelled the request; the engine process was ended. */
    const val CANCELLED = "cancelled"
    /** Client side only: the engine service could not be bound. */
    const val UNAVAILABLE = "unavailable"
}

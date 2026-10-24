// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.engine

object EngineProtocol {
    const val VERSION = 1
    const val MAX_DIMENSION = 32768
    val REQUEST_ID = Regex("[A-Za-z0-9_-]{1,64}")
    val EXTENSION = Regex("[A-Za-z0-9]{1,8}")
}

/** Values of EngineResult.outcome. */
object EngineOutcome {
    const val SUCCESS = "success"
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

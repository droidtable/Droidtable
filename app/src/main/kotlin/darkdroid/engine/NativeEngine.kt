// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.engine

/**
 * Result of one JNI call. Constructed from native code; keep both constructor signatures in sync with darkdroid_jni.c.
 * [outputName] is set by `export` only: the expanded file name relative to the RAW's folder.
 */
class NativeResult(
    val status: Int,
    val stage: Int,
    val nativeCode: Int,
    val message: String,
    val handle: Long,
    val outputName: String,
) {
    constructor(status: Int, stage: Int, nativeCode: Int, message: String, handle: Long) :
        this(status, stage, nativeCode, message, handle, "")

    val ok: Boolean get() = status == 0
}

/** dd_status values the worker interprets; keep in sync with darkdroid_host.h. */
object NativeStatus {
    const val UNSUPPORTED_EDIT = 16
    /** The submitted params equal the opened ones; nothing was appended. */
    const val NO_CHANGES = 17
}

/** The native engine as the worker uses it; replaceable in tests. */
interface NativeBridge {
    fun initialize(config: String, cache: String, temporary: String, resources: String, modules: String): NativeResult
    /** [sidecar] `null` opens the RAW with the default history of a fresh import (dd_host_open with a NULL sidecar). */
    fun open(raw: String, sidecar: String?): NativeResult
    fun render(handle: Long, output: String, maxDimension: Int): NativeResult

    /** Interactive preview from the image's persistent pipe (dd_host_render_preview). */
    fun renderPreview(handle: Long, output: String, maxDimension: Int): NativeResult

    /** Appends a native history item with the module's complete params (dd_host_set_module_params). */
    fun setModuleParams(handle: Long, operation: String, priority: Int, params: ByteArray, enabled: Boolean): NativeResult

    /** Serializes the verified sidecar to a new file (dd_host_write_sidecar). */
    fun writeSidecar(handle: Long, stagingPath: String): NativeResult
    fun close(handle: Long): NativeResult
    fun shutdown(): NativeResult
}

/**
 * JNI entry points (darkdroid_jni.c registers them in JNI_OnLoad). Load this class only in the
 * `:engine` process: a native fatal exit must never take the UI with it.
 */
object NativeLibrary {
    init {
        System.loadLibrary("darkdroid_jni")
    }

    @JvmStatic external fun initialize(
        config: String, cache: String, temporary: String, resources: String, modules: String,
    ): NativeResult

    @JvmStatic external fun open(raw: String, sidecar: String?): NativeResult
    @JvmStatic external fun render(handle: Long, output: String, maxDimension: Int): NativeResult
    @JvmStatic external fun renderPreview(handle: Long, output: String, maxDimension: Int): NativeResult
    @JvmStatic external fun setModuleParams(handle: Long, operation: String, priority: Int, params: ByteArray, enabled: Boolean): NativeResult
    @JvmStatic external fun writeSidecar(handle: Long, stagingPath: String): NativeResult
    @JvmStatic external fun close(handle: Long): NativeResult
    @JvmStatic external fun shutdown(): NativeResult
}

object NativeEngine : NativeBridge {
    override fun initialize(config: String, cache: String, temporary: String, resources: String, modules: String) =
        NativeLibrary.initialize(config, cache, temporary, resources, modules)

    override fun open(raw: String, sidecar: String?) = NativeLibrary.open(raw, sidecar)
    override fun render(handle: Long, output: String, maxDimension: Int) = NativeLibrary.render(handle, output, maxDimension)
    override fun renderPreview(handle: Long, output: String, maxDimension: Int) =
        NativeLibrary.renderPreview(handle, output, maxDimension)
    override fun setModuleParams(handle: Long, operation: String, priority: Int, params: ByteArray, enabled: Boolean) =
        NativeLibrary.setModuleParams(handle, operation, priority, params, enabled)

    override fun writeSidecar(handle: Long, stagingPath: String) = NativeLibrary.writeSidecar(handle, stagingPath)
    override fun close(handle: Long) = NativeLibrary.close(handle)
    override fun shutdown() = NativeLibrary.shutdown()
}

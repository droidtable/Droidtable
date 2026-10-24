// SPDX-License-Identifier: GPL-3.0-or-later
package com.michaeljakubec.darkdroid.engine

/** Result of one JNI call. Constructed from native code; keep the constructor signature in sync with darkdroid_jni.c. */
class NativeResult(
    val status: Int,
    val stage: Int,
    val nativeCode: Int,
    val message: String,
    val handle: Long,
) {
    val ok: Boolean get() = status == 0
}

/** The native engine as the worker uses it; replaceable in tests. */
interface NativeBridge {
    fun initialize(config: String, cache: String, temporary: String, resources: String, modules: String): NativeResult
    fun open(raw: String, sidecar: String): NativeResult
    fun render(handle: Long, output: String, maxDimension: Int): NativeResult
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

    @JvmStatic external fun open(raw: String, sidecar: String): NativeResult
    @JvmStatic external fun render(handle: Long, output: String, maxDimension: Int): NativeResult
    @JvmStatic external fun close(handle: Long): NativeResult
    @JvmStatic external fun shutdown(): NativeResult
}

object NativeEngine : NativeBridge {
    override fun initialize(config: String, cache: String, temporary: String, resources: String, modules: String) =
        NativeLibrary.initialize(config, cache, temporary, resources, modules)

    override fun open(raw: String, sidecar: String) = NativeLibrary.open(raw, sidecar)
    override fun render(handle: Long, output: String, maxDimension: Int) = NativeLibrary.render(handle, output, maxDimension)
    override fun close(handle: Long) = NativeLibrary.close(handle)
    override fun shutdown() = NativeLibrary.shutdown()
}

// SPDX-License-Identifier: GPL-3.0-or-later
package com.michaeljakubec.darkdroid.engine

import android.app.Activity
import android.os.Bundle
import android.util.Log
import java.io.File

/**
 * Debug-only probe: prepares the engine files and loads native libraries through the module tree.
 * Result lines are tagged DARKDROID_SMOKE in logcat.
 */
class EngineSmokeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val lines = mutableListOf<String>()
        try {
            val started = System.nanoTime()
            val resources = EngineResources.forContext(this)
            val directories = resources.prepare()
            lines += "prepare ok in ${(System.nanoTime() - started) / 1_000_000} ms: $directories"
            val libs = File(applicationInfo.nativeLibraryDir)
            lines += "nativeLibraryDir=$libs files=${libs.list()?.size}"
            System.load(File(libs, "libdarkdroid_host.so").path)
            lines += "loaded libdarkdroid_host.so"
            for (relative in listOf("plugins/libexposure.so", "plugins/imageio/format/libpng.so")) {
                val link = File(directories.moduleDirectory, relative)
                System.load(link.path)
                lines += "loaded via link $link -> ${link.canonicalPath}"
            }
            lines += "RESULT PASS"
        } catch (e: EngineStartupException) {
            lines += "diagnostics: ${e.diagnostics}"
            lines += "RESULT FAIL"
        } catch (t: Throwable) {
            lines += "error: $t"
            lines += "RESULT FAIL"
        }
        lines.forEach { Log.i("DARKDROID_SMOKE", it) }
        finish()
    }
}

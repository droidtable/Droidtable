// SPDX-License-Identifier: GPL-3.0-or-later
package com.michaeljakubec.darkdroid.engine

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.util.Log
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Debug-only harness. Renders files from the app's external files directory through
 * [EngineClient], like the UI will with Storage Access Framework descriptors, and logs one
 * `DARKDROID_E2E` line per request.
 *
 * adb shell am start -n <pkg>/.engine.EngineDebugActivity --es raw NAME.CR2 --es xmp NAME.CR2.xmp
 *     --ei max 2048 --ei repeat 1
 * Output lands in `render-<n>.png` next to the inputs. The UI process stays alive whatever happens.
 */
class EngineDebugActivity : Activity() {
    private lateinit var client: EngineClient

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        client = EngineClient(this)
        val directory = getExternalFilesDir(null)!!
        val raw = File(directory, intent.getStringExtra("raw") ?: "")
        val xmp = File(directory, intent.getStringExtra("xmp") ?: "")
        val max = intent.getIntExtra("max", 2048)
        val repeat = intent.getIntExtra("repeat", 1)
        Thread {
            Log.i(TAG, "ui-process pid=${android.os.Process.myPid()} start")
            for (n in 1..repeat) run(directory, raw, xmp, max, n)
            Log.i(TAG, "ui-process pid=${android.os.Process.myPid()} still alive, done")
        }.start()
    }

    private fun run(directory: File, raw: File, xmp: File, max: Int, n: Int) {
        val output = File(directory, "render-$n.png").also { it.delete() }
        val rawHash = hash(raw)
        val started = System.nanoTime()
        // file:// URIs go through the same ContentResolver path as Storage Access Framework URIs.
        val request = SafRequests.create(
            contentResolver, Uri.fromFile(raw), Uri.fromFile(xmp), Uri.fromFile(output), max,
        )
        val result = try {
            client.render(request).get(10, TimeUnit.MINUTES)
        } catch (t: Throwable) {
            null
        } finally {
            SafRequests.close(request)
        }
        val ms = (System.nanoTime() - started) / 1_000_000
        Log.i(
            TAG,
            "#$n outcome=${result?.outcome} status=${result?.status} stage=${result?.stage} " +
                "native=${result?.nativeCode} ms=$ms outputBytes=${output.length()} " +
                "rawUnchanged=${hash(raw) == rawHash} message=${result?.message}",
        )
    }

    private fun hash(file: File): String =
        MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    override fun onDestroy() {
        client.close()
        super.onDestroy()
    }

    private companion object {
        const val TAG = "DARKDROID_E2E"
    }
}

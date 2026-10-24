// SPDX-License-Identifier: GPL-3.0-or-later
package com.michaeljakubec.darkdroid.engine

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Debug-only harness. Renders files from the app's external files directory through
 * [EngineClient], like the UI will with Storage Access Framework descriptors, and logs one
 * `DARKDROID_E2E` line per job. All jobs of one launch share one engine process.
 *
 * Single job:
 *   adb shell am start -n <pkg>/.engine.EngineDebugActivity --es raw NAME.CR2 --es xmp NAME.CR2.xmp
 *       --ei max 2048 --ei repeat 1
 * Several jobs, `;`-separated, each `label|raw|xmp|max[|options]`; options are comma-separated:
 * `ro` (the output descriptor is read-only), `timeout=MILLIS` (request time limit):
 *   --es jobs "good|a.CR2|a.xmp|1024;bad|a.CR2|broken.xmp|1024;readonly|a.CR2|a.xmp|1024|ro"
 * Output of job n lands in `render-n.png` next to the inputs. The UI process stays alive whatever happens.
 */
class EngineDebugActivity : Activity() {
    private lateinit var client: EngineClient

    private class Job(
        val label: String, val raw: String, val xmp: String, val max: Int,
        val readOnlyOutput: Boolean, val timeoutMillis: Long,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        client = EngineClient(this)
        val directory = getExternalFilesDir(null)!!
        val jobs = parseJobs()
        Thread {
            Log.i(TAG, "ui-process pid=${android.os.Process.myPid()} start")
            jobs.forEachIndexed { index, job -> run(directory, job, index + 1) }
            Log.i(TAG, "ui-process pid=${android.os.Process.myPid()} still alive, done")
        }.start()
    }

    private fun parseJobs(): List<Job> {
        intent.getStringExtra("jobs")?.let { text ->
            return text.split(';').filter { it.isNotBlank() }.map {
                val part = it.split('|')
                val options = part.getOrNull(4)?.split(',').orEmpty()
                Job(
                    part[0], part[1], part[2], part[3].toInt(), "ro" in options,
                    options.firstOrNull { it.startsWith("timeout=") }?.substringAfter('=')?.toLong()
                        ?: EngineClient.DEFAULT_TIMEOUT_MILLIS,
                )
            }
        }
        val raw = intent.getStringExtra("raw") ?: ""
        val xmp = intent.getStringExtra("xmp") ?: ""
        return List(intent.getIntExtra("repeat", 1)) {
            Job("job", raw, xmp, intent.getIntExtra("max", 2048), false, EngineClient.DEFAULT_TIMEOUT_MILLIS)
        }
    }

    private fun run(directory: File, job: Job, n: Int) {
        val raw = File(directory, job.raw)
        val xmp = File(directory, job.xmp)
        val output = File(directory, "render-$n.png").also { it.delete() }
        val rawHash = hash(raw)
        val started = System.nanoTime()
        // file:// URIs go through the same ContentResolver path as Storage Access Framework URIs.
        val request = SafRequests.create(
            contentResolver, Uri.fromFile(raw), Uri.fromFile(xmp), Uri.fromFile(output), job.max,
        )
        if (job.readOnlyOutput) {
            request.output.close()
            request.output = ParcelFileDescriptor.open(output, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        val result = try {
            client.render(request, job.timeoutMillis).get(10, TimeUnit.MINUTES)
        } catch (t: Throwable) {
            null
        } finally {
            SafRequests.close(request)
        }
        val ms = (System.nanoTime() - started) / 1_000_000
        Log.i(
            TAG,
            "#$n case=${job.label} outcome=${result?.outcome} status=${result?.status} stage=${result?.stage} " +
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

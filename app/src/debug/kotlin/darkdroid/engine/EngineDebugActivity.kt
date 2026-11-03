// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.engine

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.Log
import darkdroid.export.ExportFormat
import darkdroid.export.ExportSettings
import darkdroid.settings.Workflow
import darkdroid.storage.EditSession
import darkdroid.storage.EngineSidecarStager
import darkdroid.storage.FilePrivateBackups
import darkdroid.storage.FileSidecarLocation
import darkdroid.storage.SessionOpenResult
import darkdroid.storage.SessionOpener
import darkdroid.storage.SidecarLocation
import darkdroid.storage.SidecarSaveFlow
import darkdroid.storage.SidecarStore
import java.io.File
import java.io.IOException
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
 * Step 4d options: `exposure=DELTA` renders with the exposure of instance 0 changed by DELTA EV;
 * adding `save` writes that edit into the XMP through the safe save flow (engine stages, SidecarStore
 * validates, backs up, publishes, verifies) and logs the SaveReport instead of rendering.
 * Workflow options: `workflow=sigmoid|filmic|agx|display|none` sends darktable's workflow preference with the job's
 * requests (default: sigmoid); `defaults` asks the engine for the default sidecar of the RAW, writes it to
 * `default-n.xmp` and logs its history operations and module order version instead of rendering.
 * Output of job n lands in `render-n.png` next to the inputs. The UI process stays alive whatever happens.
 */
class EngineDebugActivity : Activity() {
    private lateinit var client: EngineClient

    private class Job(
        val label: String, val raw: String, val xmp: String, val max: Int,
        val readOnlyOutput: Boolean, val timeoutMillis: Long,
        val exposureDelta: Float? = null, val save: Boolean = false,
        /** Step 4e fault injection: `conflict` changes the XMP after it was opened, `failwrite` fails the publish half way. */
        val conflict: Boolean = false, val failWrite: Boolean = false,
        /** Step 5 export: `export=MODULE` exports with that format module, `max` as both size bounds. */
        val exportFormat: String? = null,
        val workflow: Workflow = Workflow.DEFAULT,
        val defaults: Boolean = false,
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
                    options.firstOrNull { it.startsWith("exposure=") }?.substringAfter('=')?.toFloat(),
                    "save" in options, "conflict" in options, "failwrite" in options,
                    options.firstOrNull { it.startsWith("export=") }?.substringAfter('='),
                    options.firstOrNull { it.startsWith("workflow=") }?.substringAfter('=')?.let {
                        Workflow.ofShortName(it) ?: error("unknown workflow $it")
                    } ?: Workflow.DEFAULT,
                    "defaults" in options,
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
        if (job.defaults) {
            writeDefaults(job, n, raw, directory, rawHash, started)
            return
        }
        if (job.exportFormat != null) {
            exportImage(job, n, raw, xmp, rawHash, started)
            return
        }
        val session = job.exposureDelta?.let { openSession(raw, xmp, it, job.workflow) }
        if (job.save) {
            saveEdit(job, n, raw, xmp, rawHash, session, started)
            return
        }
        // A RAW without sidecar renders from the engine's default; with an edit the engine's default sidecar is the
        // baseline, passed back as the opened sidecar (a private copy, nothing is written next to the RAW).
        val baselineFile = File(cacheDir, "baseline-$n.xmp")
        val sidecarUri = when {
            session != null && !session.opened.existsOnDisk -> {
                baselineFile.writeBytes(session.opened.bytes)
                Uri.fromFile(baselineFile)
            }
            !xmp.exists() -> null
            else -> Uri.fromFile(xmp)
        }
        // file:// URIs go through the same ContentResolver path as Storage Access Framework URIs.
        val request = SafRequests.create(
            contentResolver, Uri.fromFile(raw), sidecarUri, Uri.fromFile(output), job.max,
            session?.edits.orEmpty(), workflow = job.workflow.value,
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
            baselineFile.delete()
        }
        val ms = (System.nanoTime() - started) / 1_000_000
        Log.i(
            TAG,
            "#$n case=${job.label} outcome=${result?.outcome} status=${result?.status} stage=${result?.stage} " +
                "native=${result?.nativeCode} ms=$ms outputBytes=${output.length()} " +
                "rawUnchanged=${hash(raw) == rawHash} message=${result?.message}",
        )
    }

    /** Exports to `export-n.out` and logs the expanded name and the file's first bytes (its format signature). */
    private fun exportImage(job: Job, n: Int, raw: File, xmp: File, rawHash: String, started: Long) {
        val output = File(raw.parentFile, "export-$n.out").also { it.delete(); it.createNewFile() }
        val format = ExportFormat.ofModule(job.exportFormat) ?: error("unknown format ${job.exportFormat}")
        val options = ExportSettings(format = format, maxWidth = job.max, maxHeight = job.max).toOptions()
        val request = SafRequests.createExport(contentResolver, Uri.fromFile(raw), xmp.takeIf { it.exists() }?.let { Uri.fromFile(it) }, output, options, job.workflow.value)
        val result = try {
            client.exportImage(request, job.timeoutMillis).get(20, TimeUnit.MINUTES)
        } catch (t: Throwable) {
            null
        } finally {
            SafRequests.close(request)
        }
        val ms = (System.nanoTime() - started) / 1_000_000
        val magic = ByteArray(4).also { bytes -> output.inputStream().use { it.read(bytes) } }.joinToString("") { "%02x".format(it) }
        Log.i(
            TAG,
            "#$n case=${job.label} export=${format.module} outcome=${result?.outcome} name=${result?.outputName} ms=$ms " +
                "outputBytes=${output.length()} magic=$magic rawUnchanged=${hash(raw) == rawHash} message=${result?.message}",
        )
    }

    /** The engine's default sidecar of [raw] under the job's workflow; logs its history and module order version. */
    private fun writeDefaults(job: Job, n: Int, raw: File, directory: File, rawHash: String, started: Long) {
        val engine = AndroidSidecarEngine(client, contentResolver, Uri.fromFile(raw), File(cacheDir, "sidecar-save"), job.workflow.value)
        val reply = engine.create()
        val output = File(directory, "default-$n.xmp").also { it.delete() }
        reply.staged?.let(output::writeBytes)
        val text = reply.staged?.toString(Charsets.UTF_8).orEmpty()
        val operations = Regex("darktable:operation=\"([^\"]+)\"").findAll(text).map { it.groupValues[1] }.joinToString(",")
        val order = Regex("darktable:iop_order_version=\"(\\d+)\"").find(text)?.groupValues?.get(1)
        val ms = (System.nanoTime() - started) / 1_000_000
        Log.i(
            TAG,
            "#$n case=${job.label} defaults workflow=${job.workflow.shortName} outcome=${reply.outcome} ms=$ms " +
                "xmpBytes=${output.length()} iopOrderVersion=$order history=$operations rawUnchanged=${hash(raw) == rawHash} message=${reply.message}",
        )
    }

    /** Opens the sidecar, or for a RAW without one the engine's default sidecar (the first save creates the file). */
    private fun openSession(raw: File, xmp: File, delta: Float, workflow: Workflow): EditSession? {
        val store = SidecarStore(FilePrivateBackups(File(filesDir, "sidecar-backups")))
        val engine = AndroidSidecarEngine(client, contentResolver, Uri.fromFile(raw), File(cacheDir, "sidecar-save"), workflow.value)
        return when (val opened = SessionOpener(store, defaults = engine).open(FileSidecarLocation(xmp))) {
            is SessionOpenResult.Ready -> opened.session.also { it.adjustExposure(delta) }
            is SessionOpenResult.Failed -> {
                Log.i(TAG, "session open failed: ${opened.message}")
                null
            }
        }
    }

    private fun saveEdit(job: Job, n: Int, raw: File, xmp: File, rawHash: String, session: EditSession?, started: Long) {
        val xmpBefore = hash(xmp)
        val store = SidecarStore(FilePrivateBackups(File(filesDir, "sidecar-backups")))
        if (job.conflict) xmp.appendBytes(byteArrayOf('\n'.code.toByte()))
        val report = if (session == null) null else {
            val engine = AndroidSidecarEngine(client, contentResolver, Uri.fromFile(raw), File(cacheDir, "sidecar-save"), job.workflow.value)
            val file = FileSidecarLocation(xmp)
            SidecarSaveFlow(store, EngineSidecarStager(engine)).save(if (job.failWrite) FailingFirstWrite(file) else file, session, raw.name)
        }
        val ms = (System.nanoTime() - started) / 1_000_000
        val siblings = xmp.parentFile!!.list { _, name -> name.startsWith(xmp.name + ".darkdroid-bak-") }?.size
        Log.i(
            TAG,
            "#$n case=${job.label} save=${report?.kind} published=${report?.published} ms=$ms xmpExists=${xmp.exists()} xmpBytes=${xmp.length()} " +
                "xmpChanged=${hash(xmp) != xmpBefore} restored=${report?.restored} backupsLeft=$siblings rawUnchanged=${hash(raw) == rawHash} " +
                "message=${report?.message ?: "could not open the sidecar"}",
        )
    }

    /** Simulates a provider whose publish fails after truncating the document; later writes work (the restore). */
    private class FailingFirstWrite(private val delegate: SidecarLocation) : SidecarLocation by delegate {
        private var writes = 0

        override fun overwrite(data: ByteArray) {
            if (writes++ == 0) {
                delegate.overwrite(ByteArray(0))
                throw IOException("injected provider write failure")
            }
            delegate.overwrite(data)
        }
    }

    private fun hash(file: File): String = if (!file.exists()) "absent" else
        MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    override fun onDestroy() {
        client.close()
        super.onDestroy()
    }

    private companion object {
        const val TAG = "DARKDROID_E2E"
    }
}

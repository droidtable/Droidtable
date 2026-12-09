// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.engine

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.Log
import droidtable.export.ExportFormat
import droidtable.export.ExportSettings
import droidtable.settings.Workflow
import droidtable.storage.EditOutcome
import droidtable.storage.EditSession
import droidtable.storage.EngineSidecarStager
import droidtable.storage.Masks
import droidtable.storage.FilePrivateBackups
import droidtable.storage.FileSidecarLocation
import droidtable.storage.SessionOpenResult
import droidtable.storage.SessionOpener
import droidtable.storage.SidecarLocation
import droidtable.storage.SidecarSaveFlow
import droidtable.storage.SidecarStore
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Debug-only harness. Renders files from the app's external files directory through
 * [EngineClient], like the UI will with Storage Access Framework descriptors, and logs one
 * `DROIDTABLE_E2E` line per job. All jobs of one launch share one engine process.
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
 * Mask options (Roadmap_mask.md M3): `mask=NAME` applies the mask edit built by
 * `tools/prepare_mask_edit.py` — `NAME.blend.bin` and, for drawn edits, `NAME.forms.tlv` in the
 * external files directory — to instance `maskop=OPERATION` (default exposure), `maskprio=N`
 * (default 0) via `EditSession.setMask`, then renders with the edit or saves it; the outcome is
 * logged as `maskOutcome=`.
 * Module params options: `op=NAME` opens a session and applies `on` (switch instance 0 on via
 * `EditSession.setEnabled`) and/or `params=HEXBLOB` (replace its whole native params blob via
 * `EditSession.setParams`), then renders with the edit or saves it; the outcomes are logged as
 * `enableOutcome=`/`paramsOutcome=`.
 * History option: `compress` opens a session and applies `EditSession.compress` (darktable's
 * "compress history stack"): the outcome and the compressed saved-step count are logged as
 * `compressOutcome=`/`compressed=`/`savedSteps=`; with `save` the compressed stack is published
 * through the safe save flow.
 * Workflow options: `workflow=sigmoid|filmic|agx|display|none` sends darktable's workflow preference with the job's
 * requests (default: sigmoid); `defaults` asks the engine for the default sidecar of the RAW, writes it to
 * `default-n.xmp` and logs its history operations and module order version instead of rendering.
 * `geometry` asks the open preview session for the drawn-mask geometry (session info, dd_host_mask_geometry, grid 65,
 * with the job's edits) and writes it to `geometry-n.txt` in the probe's format (grid, then one float per line)
 * instead of rendering; `geomop=OPERATION:PRIORITY` asks for that module instance's own frame instead
 * (protocol 12, dd_host_module_geometry, same file format).
 * Focus option (protocol 18): `focus=OPERATION:PRIORITY` renders (or, with `geometry`, maps) with that module in focus,
 * desktop's dev->gui_module — retouch hides crop and framing; with `geometry` the focus frame lands in
 * `focus-frame-n.txt` (one float per line); `session` renders as an interactive preview (preview pipe) without a focus.
 * Zoomed view (protocol 19): `region=X0:Y0:X1:Y1:WIDTH` renders only that rectangle of the preview of `max` (fractions)
 * WIDTH pixels wide in the preview session (dd_host_render_region) to `render-n.png` and logs `region=` with the rendered
 * rectangle and the preview size the engine reports.
 * AgX option: `agxpick=X0:Y0:X1:Y1` asks the open preview session for AgX's picker statistics of that box at agx
 * instance 0 (protocol 14, dd_host_agx_pick: min, max, luminance) and the effective exposure (dd_host_effective_exposure)
 * and logs them as `agxpick min= max= luminance= exposure=` instead of rendering.
 * Filmic options (protocol 15): `filmic=X0:Y0:X1:Y1` logs filmic rgb's module defaults for the open image
 * (dd_host_module_defaults, hex) and the picker statistics of that box at its instance 0 (dd_host_pick_stats) as
 * `filmic defaults= stats=`, then renders its highlight reconstruction mask (dd_host_render_filmic_mask) to
 * `render-n.png` instead of the image.
 * Output of job n lands in `render-n.png` next to the inputs. The UI process stays alive whatever happens.
 */
class EngineDebugActivity : Activity() {
    private lateinit var client: EngineClient

    private class Job(
        val label: String, val raw: String, val xmp: String, val max: Int,
        val readOnlyOutput: Boolean, val timeoutMillis: Long,
        val exposureDelta: Float? = null, val save: Boolean = false,
        /** Mask edit prefix (`mask=NAME`): `NAME.blend.bin` + optional `NAME.forms.tlv` in the files dir. */
        val maskPrefix: String? = null, val maskOp: String = "exposure", val maskPrio: Int = 0,
        /** `maskdisplay=N`: with label `mask-channel`, the display bits of the mask render (protocol 16). */
        val maskDisplay: Int = 0,
        /** Module params edit (`op=NAME`): optional `on` and `params=HEX`, instance priority 0. */
        val op: String? = null, val opEnable: Boolean = false, val opParamsHex: String? = null,
        /** History compression (`compress`): `EditSession.compress`, pending until `save` publishes it. */
        val compress: Boolean = false,
        /** Step 4e fault injection: `conflict` changes the XMP after it was opened, `failwrite` fails the publish half way. */
        val conflict: Boolean = false, val failWrite: Boolean = false,
        /** Step 5 export: `export=MODULE` exports with that format module, `max` as both size bounds. */
        val exportFormat: String? = null,
        val workflow: Workflow = Workflow.DEFAULT,
        val defaults: Boolean = false,
        val geometry: Boolean = false,
        /** With [geometry]: `geomop=OPERATION:PRIORITY` asks for that instance's own frame (protocol 12, dd_host_module_geometry). */
        val geometryOp: String? = null,
        /** `agxpick=X0:Y0:X1:Y1`: AgX's picker statistics of that box and the effective exposure (protocol 14). */
        val agxPick: DoubleArray? = null,
        /** `filmic=X0:Y0:X1:Y1`: filmic rgb's defaults, pick statistics and highlight mask (protocol 15). */
        val filmic: DoubleArray? = null,
        /** `focus=OPERATION:PRIORITY`: the module in focus for the render or the geometry (protocol 18). */
        val focus: String? = null,
        /** `session`: render as an interactive preview (session key, the preview pipe) instead of the one-shot render. */
        val session: Boolean = false,
        /** `region=X0:Y0:X1:Y1:WIDTH`: the zoomed view of that rectangle at that width (protocol 19). */
        val region: FloatArray? = null,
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
                    "save" in options,
                    options.firstOrNull { it.startsWith("mask=") }?.substringAfter('='),
                    options.firstOrNull { it.startsWith("maskop=") }?.substringAfter('=') ?: "exposure",
                    options.firstOrNull { it.startsWith("maskprio=") }?.substringAfter('=')?.toInt() ?: 0,
                    options.firstOrNull { it.startsWith("maskdisplay=") }?.substringAfter('=')?.toIntOrNull() ?: 0,
                    options.firstOrNull { it.startsWith("op=") }?.substringAfter('='),
                    "on" in options,
                    options.firstOrNull { it.startsWith("params=") }?.substringAfter('='),
                    "compress" in options,
                    "conflict" in options, "failwrite" in options,
                    options.firstOrNull { it.startsWith("export=") }?.substringAfter('='),
                    options.firstOrNull { it.startsWith("workflow=") }?.substringAfter('=')?.let {
                        Workflow.ofShortName(it) ?: error("unknown workflow $it")
                    } ?: Workflow.DEFAULT,
                    "defaults" in options,
                    "geometry" in options,
                    options.firstOrNull { it.startsWith("geomop=") }?.substringAfter('='),
                    options.firstOrNull { it.startsWith("agxpick=") }?.substringAfter('=')?.split(':')?.map { it.toDouble() }?.toDoubleArray(),
                    options.firstOrNull { it.startsWith("filmic=") }?.substringAfter('=')?.split(':')?.map { it.toDouble() }?.toDoubleArray(),
                    options.firstOrNull { it.startsWith("focus=") }?.substringAfter('='),
                    "session" in options,
                    options.firstOrNull { it.startsWith("region=") }?.substringAfter('=')?.split(':')?.map { it.toFloat() }?.toFloatArray(),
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
        val session = if (job.exposureDelta != null || job.maskPrefix != null || job.op != null || job.compress) openSession(raw, xmp, job.workflow) else null
        session?.let { s ->
            if (job.compress) {
                val outcome = s.compress()
                Log.i(TAG, "#$n case=${job.label} compressOutcome=$outcome compressed=${s.isCompressed} " +
                    "savedSteps=${s.panelHistory().items.size} savedEnd=${s.panelHistory().end} openedEnd=${s.savedEnd}")
            }
            job.exposureDelta?.let { s.adjustExposure(it) }
            job.op?.let { op ->
                if (job.opEnable) {
                    val outcome = s.setEnabled(op, true)
                    Log.i(TAG, "#$n case=${job.label} enableOutcome=$outcome op=$op")
                }
                job.opParamsHex?.let { hex ->
                    val bytes = try {
                        hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
                    } catch (e: IllegalArgumentException) {
                        null
                    }
                    val outcome = if (bytes == null) null else s.setParams(op, 0, bytes)
                    Log.i(TAG, "#$n case=${job.label} paramsOutcome=${outcome ?: "INVALID_HEX"} op=$op bytes=${bytes?.size ?: -1}")
                    if (outcome != EditOutcome.APPLIED) s.reset()
                }
            }
            job.maskPrefix?.let { prefix ->
                val blend = File(directory, "$prefix.blend.bin").readBytes()
                val formsFile = File(directory, "$prefix.forms.tlv")
                val forms = if (formsFile.exists()) Masks.decodeForms(formsFile.readBytes()) else null
                val outcome = s.setMask(job.maskOp, job.maskPrio, blend, forms)
                Log.i(TAG, "#$n case=${job.label} maskOutcome=$outcome op=${job.maskOp} prio=${job.maskPrio} forms=${forms?.size ?: -1}")
                if (outcome != EditOutcome.APPLIED) s.reset()
            }
        }
        if (job.save) {
            saveEdit(job, n, raw, xmp, rawHash, session, started)
            return
        }
        job.filmic?.let { box ->
            logFilmic(job, n, raw, xmp, rawHash, box, output, started)
            return
        }
        job.agxPick?.let { box ->
            logAgxPick(job, n, raw, xmp, rawHash, box, started)
            return
        }
        if (job.geometry) {
            writeGeometry(job, n, raw, xmp, directory, rawHash, session, started)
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
        val isMaskChannel = job.label == "mask-channel"
        val request = SafRequests.create(
            contentResolver, Uri.fromFile(raw), sidecarUri, Uri.fromFile(output), job.max,
            session?.edits.orEmpty(),
            // a mask render is a preview render and needs a session key (EngineWorker validation), so does a focus
            sessionKey = Uri.fromFile(raw).toString().takeIf { isMaskChannel || job.focus != null || job.session || job.region != null } ?: "",
            workflow = job.workflow.value,
            // the `mask-channel` job renders the instance's channel view (protocol 16) instead of the image
            maskOperation = job.maskOp.takeIf { isMaskChannel },
            maskPriority = job.maskPrio, maskDisplay = job.maskDisplay,
            focusOperation = job.focus?.substringBefore(':'),
            focusPriority = job.focus?.substringAfter(':', "0")?.toInt() ?: 0,
            regionRect = job.region?.copyOfRange(0, 4), regionWidth = job.region?.getOrNull(4)?.toInt() ?: 0,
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
                "rawUnchanged=${hash(raw) == rawHash} message=${result?.message}" +
                (result?.regionRect?.let { " region=" + it.joinToString(",") } ?: ""),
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

    /** The drawn-mask geometry of the session for [raw] + [xmp] with the job's edits, as `geometry-n.txt`. */
    private fun writeGeometry(job: Job, n: Int, raw: File, xmp: File, directory: File, rawHash: String, session: EditSession?, started: Long) {
        val output = File(directory, "geometry-$n.txt").also { it.delete() }
        val request = SafRequests.createInfo(
            contentResolver, Uri.fromFile(raw), Uri.fromFile(xmp), sessionKey = Uri.fromFile(raw).toString(),
            workflow = job.workflow.value, maskGeometryGrid = EngineProtocol.MASK_GEOMETRY_GRID, edits = session?.edits.orEmpty(),
            geometryOperation = job.geometryOp?.substringBefore(':'),
            geometryPriority = job.geometryOp?.substringAfter(':', "0")?.toInt() ?: 0,
            focusOperation = job.focus?.substringBefore(':'),
            focusPriority = job.focus?.substringAfter(':', "0")?.toInt() ?: 0,
        )
        val result = try {
            client.sessionInfo(request, job.timeoutMillis).get(10, TimeUnit.MINUTES)
        } catch (t: Throwable) {
            null
        } finally {
            SafRequests.closeInfo(request)
        }
        val values = result?.maskGeometry
        if (values != null) {
            output.writeText(buildString {
                append(EngineProtocol.MASK_GEOMETRY_GRID).append('\n')
                values.forEach { append(it).append('\n') }
            })
        }
        // protocol 18: the normal preview's border inside the focused one, one float per line
        val frame = File(directory, "focus-frame-$n.txt").also { it.delete() }
        result?.focusFrame?.let { f -> frame.writeText(f.joinToString("\n", postfix = "\n")) }
        val ms = (System.nanoTime() - started) / 1_000_000
        Log.i(
            TAG,
            "#$n case=${job.label} geometry outcome=${result?.outcome} values=${values?.size} ms=$ms " +
                "rawUnchanged=${hash(raw) == rawHash} message=${result?.message}",
        )
    }

    /** Filmic rgb's protocol 15 calls through Binder + JNI: module defaults, pick statistics, the highlight mask render. */
    private fun logFilmic(job: Job, n: Int, raw: File, xmp: File, rawHash: String, box: DoubleArray, output: File, started: Long) {
        fun info(configure: (DoubleArray?) -> InfoRequest): EngineResult? {
            val request = configure(box)
            return try {
                client.sessionInfo(request, job.timeoutMillis).get(10, TimeUnit.MINUTES)
            } catch (t: Throwable) {
                null
            } finally {
                SafRequests.closeInfo(request)
            }
        }
        val key = Uri.fromFile(raw).toString()
        val defaults = info {
            SafRequests.createInfo(contentResolver, Uri.fromFile(raw), Uri.fromFile(xmp), sessionKey = key,
                workflow = job.workflow.value, defaultsOperation = "filmicrgb")
        }
        val stats = info { b ->
            SafRequests.createInfo(contentResolver, Uri.fromFile(raw), Uri.fromFile(xmp), sessionKey = key,
                workflow = job.workflow.value, pickBox = b, pickTarget = EngineProtocol.PICK_STATS, pickOperation = "filmicrgb")
        }
        val request = SafRequests.create(
            contentResolver, Uri.fromFile(raw), Uri.fromFile(xmp), Uri.fromFile(output), job.max, emptyList(),
            sessionKey = key, workflow = job.workflow.value, maskOperation = "filmicrgb", maskPriority = 0, highlightMask = true,
        )
        val mask = try {
            client.render(request, job.timeoutMillis).get(10, TimeUnit.MINUTES)
        } catch (t: Throwable) {
            null
        } finally {
            SafRequests.close(request)
        }
        val ms = (System.nanoTime() - started) / 1_000_000
        Log.i(
            TAG,
            "#$n case=${job.label} filmic defaults=${defaults?.moduleDefaults?.joinToString("") { "%02x".format(it) } ?: "FAILED(${defaults?.message})"} " +
                "stats=${stats?.pickStats?.joinToString(",") ?: "FAILED(${stats?.message})"} mask=${mask?.outcome} maskBytes=${output.length()} " +
                "ms=$ms rawUnchanged=${hash(raw) == rawHash}",
        )
    }

    /** AgX's three picker statistics of [box] at agx instance 0 and the effective exposure, one session info each. */
    private fun logAgxPick(job: Job, n: Int, raw: File, xmp: File, rawHash: String, box: DoubleArray, started: Long) {
        fun value(target: String, pickBox: DoubleArray?): String {
            val request = SafRequests.createInfo(
                contentResolver, Uri.fromFile(raw), Uri.fromFile(xmp), sessionKey = Uri.fromFile(raw).toString(),
                workflow = job.workflow.value, pickBox = pickBox, pickTarget = target,
            )
            val result = try {
                client.sessionInfo(request, job.timeoutMillis).get(10, TimeUnit.MINUTES)
            } catch (t: Throwable) {
                null
            } finally {
                SafRequests.closeInfo(request)
            }
            return if (result?.outcome == EngineOutcome.SUCCESS) result.autoValue.toString()
            else "FAILED(${result?.outcome}: ${result?.message})"
        }
        val min = value(EngineProtocol.PICK_AGX_MIN, box)
        val max = value(EngineProtocol.PICK_AGX_MAX, box)
        val luminance = value(EngineProtocol.PICK_AGX_LUMINANCE, box)
        val exposure = value(EngineProtocol.PICK_EFFECTIVE_EXPOSURE, null)
        val ms = (System.nanoTime() - started) / 1_000_000
        Log.i(
            TAG,
            "#$n case=${job.label} agxpick min=$min max=$max luminance=$luminance exposure=$exposure ms=$ms " +
                "rawUnchanged=${hash(raw) == rawHash}",
        )
    }

    /** Opens the sidecar, or for a RAW without one the engine's default sidecar (the first save creates the file). */
    private fun openSession(raw: File, xmp: File, workflow: Workflow): EditSession? {
        val store = SidecarStore(FilePrivateBackups(File(filesDir, "sidecar-backups")))
        val engine = AndroidSidecarEngine(client, contentResolver, Uri.fromFile(raw), File(cacheDir, "sidecar-save"), workflow.value)
        return when (val opened = SessionOpener(store, defaults = engine).open(FileSidecarLocation(xmp))) {
            is SessionOpenResult.Ready -> opened.session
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
        val siblings = xmp.parentFile!!.list { _, name -> name.startsWith(xmp.name + ".droidtable-bak-") }?.size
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
        const val TAG = "DROIDTABLE_E2E"
    }
}

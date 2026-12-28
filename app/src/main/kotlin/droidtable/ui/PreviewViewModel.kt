// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import droidtable.engine.EngineClient
import droidtable.engine.EngineOutcome
import droidtable.engine.EngineResult
import droidtable.engine.AndroidSidecarEngine
import droidtable.engine.SafRequests
import droidtable.settings.PreferencesAppSettingsStore
import droidtable.storage.EditOutcome
import droidtable.storage.EditSession
import droidtable.storage.EngineSidecarStager
import droidtable.storage.FilePrivateBackups
import droidtable.storage.OpenResult
import droidtable.storage.hasFileNotFoundCause
import droidtable.storage.SafSidecarLocation
import droidtable.storage.SidecarSaveFlow
import droidtable.storage.SidecarStore
import java.io.File
import java.util.concurrent.CompletableFuture
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** A file the user picked through the Storage Access Framework. */
data class PickedFile(val uri: Uri, val name: String)

sealed interface PreviewState {
    data object Idle : PreviewState
    data object Rendering : PreviewState
    class Ready(val bitmap: Bitmap, val millis: Long) : PreviewState
    class Failed(val outcome: String, val message: String) : PreviewState
}

/**
 * Owns the engine client and the preview render. The render runs on [Dispatchers.IO] and the result
 * is shown on the main thread. Ownership: the view model owns the client, the request's descriptors
 * and the preview file; descriptors are closed as soon as the request finishes, the preview file is
 * replaced by the next render and deleted in [onCleared]. Cancelling the render (or closing the app
 * screen) cancels the engine request, which ends the engine process (see [EngineClient.cancel]).
 */
class PreviewViewModel(application: Application) : AndroidViewModel(application) {
    private val client = EngineClient(application, memoryLimit = {
        PreferencesAppSettingsStore(application.getSharedPreferences("settings", Application.MODE_PRIVATE)).memoryLimit
    }).apply { onMemoryWarning = { text -> showMemoryWarning(application, text) } }
    private val previewFile = File(application.cacheDir, "preview.png")
    private var job: Job? = null

    var raw by mutableStateOf<PickedFile?>(null)
        private set
    var sidecar by mutableStateOf<PickedFile?>(null)
        private set
    var state by mutableStateOf<PreviewState>(PreviewState.Idle)
        private set

    /** Edits of the opened sidecar, replayed by every preview and save (Step 4d debug action). */
    private var session: EditSession? = null
    private val store = SidecarStore(FilePrivateBackups(File(application.filesDir, "sidecar-backups")))
    var exposureEv by mutableStateOf<Float?>(null)
        private set
    var saveMessage by mutableStateOf<String?>(null)
        private set
    var saving by mutableStateOf(false)
        private set
    var hasPendingEdit by mutableStateOf(false)
        private set

    val canRender: Boolean get() = raw != null && sidecar != null && state !is PreviewState.Rendering
    val canEdit: Boolean get() = session != null && !saving && state !is PreviewState.Rendering

    fun pickRaw(uri: Uri) {
        raw = accept(uri)
    }

    fun pickSidecar(uri: Uri) {
        val picked = accept(uri, write = true)
        sidecar = picked
        session = null
        exposureEv = null
        hasPendingEdit = false
        saveMessage = null
        viewModelScope.launch {
            val opened = withContext(Dispatchers.IO) { store.open(location(picked)) }
            when (opened) {
                is OpenResult.Opened -> {
                    session = EditSession(opened.sidecar).also { exposureEv = it.exposure() }
                }
                OpenResult.Missing -> saveMessage = "The sidecar does not exist; editing needs an existing XMP."
                is OpenResult.Malformed -> saveMessage = "This XMP cannot be edited: ${opened.detail}"
                is OpenResult.Failed -> saveMessage = "Cannot read the sidecar: ${opened.detail}"
            }
        }
    }

    /** Debug action: changes exposure of the first instance by [deltaEv]; shown by the next render and saved by [save]. */
    fun adjustExposure(deltaEv: Float) {
        val current = session ?: return
        saveMessage = when (current.adjustExposure(deltaEv)) {
            EditOutcome.APPLIED -> null
            EditOutcome.NO_SUCH_INSTANCE -> "This sidecar has no active exposure instance to edit."
            EditOutcome.UNSUPPORTED_MODULE_VERSION -> "This exposure instance uses a module version that cannot be edited."
            EditOutcome.TOO_MANY_EDITS -> "Too many modules changed for one save."
            EditOutcome.OUT_OF_RANGE -> "That value is out of range."
            EditOutcome.MALFORMED_SIDECAR -> "The sidecar cannot be edited."
            EditOutcome.NOT_MASKABLE -> "This module cannot carry a drawn mask."
            EditOutcome.MASK_SAVE_LIMIT -> "Only one drawn mask per save is supported."
        }
        exposureEv = current.exposure()
        hasPendingEdit = current.edit != null
    }

    fun resetEdits() {
        val current = session ?: return
        current.reset()
        exposureEv = current.exposure()
        hasPendingEdit = false
        saveMessage = null
    }

    /** Saves the pending edit through the engine and the safe SidecarStore protocol. */
    fun save() {
        val current = session ?: return
        val rawFile = raw ?: return
        val sidecarFile = sidecar ?: return
        if (saving) return
        saving = true
        viewModelScope.launch {
            val report = withContext(Dispatchers.IO) {
                val app = getApplication<Application>()
                val engine = AndroidSidecarEngine(client, app.contentResolver, rawFile.uri, File(app.cacheDir, "sidecar-save"))
                SidecarSaveFlow(store, EngineSidecarStager(engine)).save(location(sidecarFile), current, rawFile.name)
            }
            saveMessage = report.message
            exposureEv = current.exposure()
            hasPendingEdit = current.edit != null
            saving = false
        }
    }

    private fun location(file: PickedFile) =
        SafSidecarLocation(getApplication<Application>().contentResolver, file.uri, file.name)

    fun render(full: Boolean = false) {
        val rawFile = raw ?: return
        val sidecarFile = sidecar ?: return
        if (state is PreviewState.Rendering) return
        state = PreviewState.Rendering
        job = viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) { renderPreview(rawFile.uri, sidecarFile.uri, if (full) FULL_SIZE else PREVIEW_MAX_DIMENSION) }
            state = outcome
        }
    }

    fun cancel() {
        val running = job ?: return
        running.cancel()
        state = PreviewState.Failed(EngineOutcome.CANCELLED, "Cancelled")
    }

    private suspend fun renderPreview(rawUri: Uri, sidecarUri: Uri, maxDimension: Int): PreviewState {
        val resolver = getApplication<Application>().contentResolver
        val started = System.nanoTime()
        previewFile.delete()
        val request = try {
            SafRequests.create(
                resolver, rawUri, sidecarUri, Uri.fromFile(previewFile), maxDimension, session?.edits.orEmpty(),
            )
        } catch (e: Exception) {
            return PreviewState.Failed(EngineOutcome.IO_ERROR, "Cannot open the selected files: ${e.message}")
        }
        try {
            val result = await(client.render(request)) { client.cancel(request.requestId) }
            if (result.outcome != EngineOutcome.SUCCESS) {
                return PreviewState.Failed(result.outcome, result.message ?: "No message from the engine")
            }
            val bitmap = decodeForDisplay(previewFile)
                ?: return PreviewState.Failed(EngineOutcome.IO_ERROR, "The engine wrote no readable preview")
            return PreviewState.Ready(bitmap, (System.nanoTime() - started) / 1_000_000)
        } finally {
            // The engine process holds its own duplicates; ours must be closed on every path.
            SafRequests.close(request)
        }
    }

    /** A full-size render can exceed what is sensible to hold as a bitmap; the file keeps every pixel. */
    private fun decodeForDisplay(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > DISPLAY_MAX_DIMENSION) sample *= 2
        return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    /** Suspends until [future] completes; cancelling the coroutine calls [onCancel] (not the future). */
    private suspend fun await(future: CompletableFuture<EngineResult>, onCancel: () -> Unit): EngineResult =
        suspendCancellableCoroutine { continuation ->
            future.whenComplete { result, _ -> if (result != null) continuation.resume(result) }
            continuation.invokeOnCancellation { onCancel() }
        }

    /** Keeps read access to the file across app restarts when the provider allows it. */
    private fun accept(uri: Uri, write: Boolean = false): PickedFile {
        val resolver = getApplication<Application>().contentResolver
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or (if (write) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
        try {
            resolver.takePersistableUriPermission(uri, flags)
        } catch (_: SecurityException) {
            // The provider offers no persistable grant; the file stays usable until the app is closed.
        }
        val name = try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        } catch (e: RuntimeException) {
            // a document that vanished between pick and query fails the query wrapped across the binder
            if (e.hasFileNotFoundCause()) null else throw e
        }
        return PickedFile(uri, name ?: uri.lastPathSegment ?: "file")
    }

    override fun onCleared() {
        job?.cancel()
        client.close()
        previewFile.delete()
    }

    private companion object {
        const val PREVIEW_MAX_DIMENSION = 2048
        /** The engine renders at the full image size for 0. */
        const val FULL_SIZE = 0
        const val DISPLAY_MAX_DIMENSION = 4096
    }
}

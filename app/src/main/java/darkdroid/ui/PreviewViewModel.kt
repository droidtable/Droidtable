// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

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
import darkdroid.engine.EngineClient
import darkdroid.engine.EngineOutcome
import darkdroid.engine.EngineResult
import darkdroid.engine.SafRequests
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
    private val client = EngineClient(application)
    private val previewFile = File(application.cacheDir, "preview.png")
    private var job: Job? = null

    var raw by mutableStateOf<PickedFile?>(null)
        private set
    var sidecar by mutableStateOf<PickedFile?>(null)
        private set
    var state by mutableStateOf<PreviewState>(PreviewState.Idle)
        private set

    val canRender: Boolean get() = raw != null && sidecar != null && state !is PreviewState.Rendering

    fun pickRaw(uri: Uri) {
        raw = accept(uri)
    }

    fun pickSidecar(uri: Uri) {
        sidecar = accept(uri)
    }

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
            SafRequests.create(resolver, rawUri, sidecarUri, Uri.fromFile(previewFile), maxDimension)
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
    private fun accept(uri: Uri): PickedFile {
        val resolver = getApplication<Application>().contentResolver
        try {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            // The provider offers no persistable grant; the file stays usable until the app is closed.
        }
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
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

// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import darkdroid.engine.AndroidSidecarEngine
import darkdroid.engine.EngineClient
import darkdroid.engine.EngineOutcome
import darkdroid.engine.EngineResult
import darkdroid.engine.SafRequests
import darkdroid.storage.EditOutcome
import darkdroid.storage.EngineSidecarStager
import darkdroid.storage.FilePrivateBackups
import darkdroid.storage.FolderMemory
import darkdroid.storage.FolderStore
import darkdroid.storage.PhotoFolder
import darkdroid.storage.PhotoItem
import darkdroid.storage.PrefsFolderStore
import darkdroid.storage.SafPhotoFolder
import darkdroid.storage.SessionOpenResult
import darkdroid.storage.SessionOpener
import darkdroid.storage.SidecarSaveFlow
import darkdroid.storage.SidecarStore
import darkdroid.storage.ThumbnailLoader
import java.io.File
import java.util.concurrent.CompletableFuture
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

sealed interface DarkroomPreview {
    data object None : DarkroomPreview
    data object Rendering : DarkroomPreview
    class Ready(val bitmap: Bitmap, val millis: Long, val scopes: Scopes) : DarkroomPreview
    class Failed(val message: String) : DarkroomPreview
}

/**
 * Step 5 prototype: a photo folder (Lighttable) and one open photo (Darkroom). The sidecar is found next to the RAW; a
 * RAW without one opens with the engine's defaults and gets its first sidecar on the first save. The edit logic lives in
 * [DarkroomModel] and the storage classes (JVM-tested); this class only connects them to Android: folder access, the
 * engine process and Compose state. Not unit-tested for that reason; the pieces it calls are.
 */
class DarkroomViewModel(application: Application) : AndroidViewModel(application) {
    private val client = EngineClient(application)
    private val store = SidecarStore(FilePrivateBackups(File(application.filesDir, "sidecar-backups")))
    private val previewFile = File(application.cacheDir, "darkroom-preview.png")
    private var folder: SafPhotoFolder? = null
    private var renderJob: Job? = null
    private val thumbnails = ThumbnailLoader(application.contentResolver)
    private val folderStore: FolderStore = PrefsFolderStore(application)

    var folderName by mutableStateOf<String?>(null)
        private set
    var photos by mutableStateOf<List<PhotoItem>>(emptyList())
        private set
    var current by mutableStateOf<PhotoItem?>(null)
        private set
    var model by mutableStateOf<DarkroomModel?>(null)
        private set

    /** Snapshot of the module panels; replaced after every change so Compose notices. */
    var panels by mutableStateOf<List<ModulePanel>>(emptyList())
        private set
    var preview by mutableStateOf<DarkroomPreview>(DarkroomPreview.None)
        private set
    var previewStale by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var createsSidecar by mutableStateOf(false)
        private set

    /** Menubar switches; kept across photos. */
    var darkroomPanels by mutableStateOf(DarkroomPanels())
        private set

    fun toggleHistogram() {
        darkroomPanels = darkroomPanels.toggleHistogram()
    }

    fun toggleModules() {
        darkroomPanels = darkroomPanels.toggleModules()
    }

    /** Tap on the scope panel: histogram, waveform, vectorscope, histogram, ... */
    fun nextScope() {
        darkroomPanels = darkroomPanels.nextScope()
    }

    init {
        restoreFolder()
    }

    fun chooseFolder(tree: Uri) {
        try {
            getApplication<Application>().contentResolver.takePersistableUriPermission(
                tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        } catch (_: SecurityException) {
            // Usable for this session only.
        }
        folderStore.tree = tree.toString()
        useFolder(tree)
    }

    private fun useFolder(tree: Uri) {
        val chosen = SafPhotoFolder(getApplication<Application>().contentResolver, tree)
        folder = chosen
        folderName = tree.lastPathSegment?.substringAfterLast(':') ?: "folder"
        closePhoto()
        refresh()
    }

    /** Opens the folder of the last run again when the system still grants access to it. */
    private fun restoreFolder() {
        val resolver = getApplication<Application>().contentResolver
        val saved = folderStore.tree
        val restorable = FolderMemory.restorable(saved, FolderMemory.grantedTrees(resolver))
        if (restorable != null) useFolder(Uri.parse(restorable)) else if (saved != null) folderStore.tree = null
    }

    /** The Lighttable thumbnail of [photo], read from the RAW's embedded preview; `null` if it has none. */
    suspend fun thumbnail(photo: PhotoItem): Bitmap? = thumbnails.load(photo.raw.uri)

    fun refresh() {
        viewModelScope.launch { reloadListing() }
    }

    /** Lists the folder again; the open photo is replaced by its new entry (for example once its XMP exists). */
    private suspend fun reloadListing() {
        val chosen = folder ?: return
        val listed = withContext(Dispatchers.IO) { runCatching { PhotoFolder.items(chosen.list()) } }
        listed.onSuccess { items ->
            photos = items
            val openUri = current?.raw?.uri
            if (openUri != null) items.firstOrNull { it.raw.uri == openUri }?.let { current = it }
        }.onFailure { message = "Cannot read the folder: ${it.message}" }
    }

    fun closePhoto() {
        renderJob?.cancel()
        current = null
        model = null
        panels = emptyList()
        preview = DarkroomPreview.None
        previewStale = false
        createsSidecar = false
    }

    fun open(photo: PhotoItem) {
        val chosen = folder ?: return
        closePhoto()
        current = photo
        busy = true
        message = null
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { SessionOpener(store, engineFor(photo)).open(chosen.sidecarLocation(photo)) }
            busy = false
            when (result) {
                is SessionOpenResult.Ready -> {
                    model = DarkroomModel(result.session)
                    createsSidecar = result.createsSidecar
                    panels = model!!.panels()
                    renderPreview()
                }
                is SessionOpenResult.Failed -> {
                    message = result.message
                    current = null
                }
            }
        }
    }

    fun setSlider(fieldId: String, value: Float) {
        val m = model ?: return
        val outcome = m.set(fieldId, value)
        message = if (outcome == EditOutcome.APPLIED) null else "This control cannot be used for this photo ($outcome)."
        panels = m.panels()
        previewStale = true
    }

    fun setModuleOn(moduleId: String, on: Boolean) {
        val m = model ?: return
        val outcome = m.setModuleOn(moduleId, on)
        message = if (outcome == EditOutcome.APPLIED) null else "This module cannot be switched for this photo ($outcome)."
        panels = m.panels()
        previewStale = true
    }

    fun selectPage(moduleId: String, page: String) {
        val m = model ?: return
        m.selectPage(moduleId, page)
        panels = m.panels()
    }

    fun resetModule(moduleId: String) {
        val m = model ?: return
        m.resetModule(moduleId)
        panels = m.panels()
        previewStale = true
    }

    fun resetAll() {
        val m = model ?: return
        m.resetAll()
        panels = m.panels()
        previewStale = true
    }

    fun renderPreview() {
        val m = model ?: return
        val photo = current ?: return
        if (preview is DarkroomPreview.Rendering) return
        preview = DarkroomPreview.Rendering
        previewStale = false
        renderJob = viewModelScope.launch {
            preview = withContext(Dispatchers.IO) { render(photo, m) }
        }
    }

    fun save() {
        val m = model ?: return
        val photo = current ?: return
        val chosen = folder ?: return
        if (busy) return
        busy = true
        viewModelScope.launch {
            val report = withContext(Dispatchers.IO) {
                SidecarSaveFlow(store, EngineSidecarStager(engineFor(photo))).save(chosen.sidecarLocation(photo), m.session, photo.raw.name)
            }
            message = report.message
            if (report.published) createsSidecar = false
            panels = m.panels()
            // The first save creates the XMP: the open photo must point at it before the next save.
            if (report.published) reloadListing()
            busy = false
        }
    }

    private fun engineFor(photo: PhotoItem): AndroidSidecarEngine {
        val app = getApplication<Application>()
        return AndroidSidecarEngine(client, app.contentResolver, Uri.parse(photo.raw.uri), File(app.cacheDir, "sidecar-save"))
    }

    private suspend fun render(photo: PhotoItem, m: DarkroomModel): DarkroomPreview {
        val app = getApplication<Application>()
        val started = System.nanoTime()
        previewFile.delete()
        // A RAW without sidecar renders from the engine's default sidecar, passed as a private copy.
        val baseline = File(app.cacheDir, "darkroom-baseline.xmp")
        val sidecarUri = if (m.session.opened.existsOnDisk) Uri.parse(photo.sidecar?.uri) else {
            baseline.writeBytes(m.session.opened.bytes)
            Uri.fromFile(baseline)
        }
        val request = try {
            SafRequests.create(app.contentResolver, Uri.parse(photo.raw.uri), sidecarUri, Uri.fromFile(previewFile), PREVIEW_MAX_DIMENSION, m.session.edits)
        } catch (e: Exception) {
            baseline.delete()
            return DarkroomPreview.Failed("Cannot open the photo: ${e.message}")
        }
        try {
            val result = await(client.render(request)) { client.cancel(request.requestId) }
            if (result.outcome != EngineOutcome.SUCCESS) return DarkroomPreview.Failed("${result.outcome}: ${result.message}")
            val bitmap = BitmapFactory.decodeFile(previewFile.path) ?: return DarkroomPreview.Failed("The engine wrote no readable preview")
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            return DarkroomPreview.Ready(bitmap, (System.nanoTime() - started) / 1_000_000, Scopes.of(pixels, bitmap.width, bitmap.height))
        } finally {
            SafRequests.close(request)
            baseline.delete()
        }
    }

    private suspend fun await(future: CompletableFuture<EngineResult>, onCancel: () -> Unit): EngineResult =
        suspendCancellableCoroutine { continuation ->
            future.whenComplete { result, _ -> if (result != null) continuation.resume(result) }
            continuation.invokeOnCancellation { onCancel() }
        }

    override fun onCleared() {
        renderJob?.cancel()
        client.close()
        previewFile.delete()
    }

    private companion object {
        const val PREVIEW_MAX_DIMENSION = 1024
    }
}
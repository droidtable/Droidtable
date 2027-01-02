// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import android.app.Application
import android.content.ContentResolver
import android.content.Intent
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import droidtable.engine.AndroidSidecarEngine
import droidtable.engine.EngineClient
import droidtable.engine.MemoryLimit
import droidtable.engine.EngineOutcome
import droidtable.engine.EngineProtocol
import droidtable.engine.EngineResult
import droidtable.engine.SafRequests
import droidtable.export.EngineExport
import droidtable.export.ExportSettings
import droidtable.export.ExportSettingsStore
import droidtable.export.PhotoExporter
import droidtable.export.PreferencesExportSettingsStore
import droidtable.settings.AppSettingsStore
import droidtable.settings.BrushPressure
import droidtable.settings.BrushSmoothing
import droidtable.settings.DisplayBacklight
import droidtable.settings.DisplayFilter
import droidtable.settings.PreferencesAppSettingsStore
import droidtable.settings.SliderStyle
import droidtable.settings.Workflow
import droidtable.storage.ColorHarmonizerMath
import droidtable.storage.ColorLabel
import droidtable.storage.Duplicates
import droidtable.storage.EditOutcome
import droidtable.storage.EditState
import droidtable.storage.EditStateCache
import droidtable.storage.EnginePreview
import droidtable.storage.EngineSidecarStager
import droidtable.storage.ExternalOpen
import droidtable.storage.FilePrivateBackups
import droidtable.storage.FolderEntry
import droidtable.storage.FolderMemory
import droidtable.storage.FolderStore
import droidtable.storage.ImageOptions
import droidtable.storage.ImageOrientation
import droidtable.storage.OrientationAction
import droidtable.storage.PasteMode
import droidtable.storage.PhotoFolder
import droidtable.storage.PhotoItem
import droidtable.storage.PrefsFolderStore
import droidtable.storage.ReadOnlySidecarLocation
import droidtable.storage.SafExportWriter
import droidtable.storage.SaveKind
import droidtable.storage.SafPhotoFolder
import droidtable.storage.InstanceState
import droidtable.storage.Masks
import droidtable.storage.ModuleLayouts
import droidtable.diagnostics.Diagnostics
import droidtable.storage.OpenResult
import droidtable.storage.PhotoLabels
import droidtable.storage.SaveResult
import droidtable.storage.SessionOpenResult
import droidtable.storage.SessionOpener
import droidtable.storage.SidecarEdit
import droidtable.storage.SidecarLabels
import droidtable.storage.SidecarLocation
import droidtable.storage.SidecarModules
import droidtable.storage.SidecarSaveFlow
import droidtable.storage.SidecarStore
import droidtable.storage.ThumbnailLoader
import droidtable.storage.ThumbnailStore
import droidtable.storage.XmpCanonical
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.CompletableFuture
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

sealed interface DarkroomPreview {
    data object None : DarkroomPreview
    data object Rendering : DarkroomPreview
    /** [fullWidth]: the processed image's 1:1 width (protocol 20), infinite when the engine returned none. */
    class Ready(val bitmap: Bitmap, val millis: Long, val scopes: Scopes, val fullWidth: Float = Float.POSITIVE_INFINITY) : DarkroomPreview
    class Failed(val message: String) : DarkroomPreview
}

/**
 * The zoomed view on screen (protocol 19): [bitmap] shows [rendered]'s rectangle of the preview, rendered from
 * [edits] on [baseline] (the sidecar bytes the session renders from).
 */
class ZoomedView(
    val bitmap: Bitmap, val rendered: ZoomDetail.Rendered, val edits: List<SidecarEdit>, val baseline: ByteArray,
)

/**
 * What a full-screen editor's photo was rendered from: [edits] on [baseline] with the module in focus (protocol 18), so
 * its zoomed view renders exactly that pipe; [edits] null for an image the zoomed view cannot repeat (retouch's wavelet
 * scale display). [fullWidth] is the render's 1:1 width (the zoom limit and double-tap's 100 %), infinite when unknown.
 */
class EditorRender(
    val edits: List<SidecarEdit>?, val baseline: ByteArray, val focusOperation: String?, val focusPriority: Int,
    val fullWidth: Float,
)

/** A full-screen editor's zoomed view: [bitmap] shows [rendered]'s rectangle of the editor's photo [source]. */
class EditorZoomed(val source: Bitmap, val bitmap: Bitmap, val rendered: ZoomDetail.Rendered)

/** The open full-screen crop editor: its state and the whole image it is drawn on (`null` while that renders). */
class CropEditing(val editor: CropEditor, val image: Bitmap?)

/** The open full-screen straightening editor and the level image it is drawn on (`null` while that renders). */
class RotateEditing(val editor: RotateEditor, val image: Bitmap?)

/**
 * The open full-screen perspective editor: the structure [method] it opened with, ashift's input image (`null` while
 * it renders), the editor once the image is known, and [busy] while the automatic structure detection runs.
 */
class PerspectiveEditing(
    val method: PerspectiveEditor.Method,
    val image: Bitmap?,
    val editor: PerspectiveEditor?,
    val busy: Boolean = false,
)

/**
 * The open region-pick auto editor: the parameter and instance it measures and the preview bitmap it is drawn on.
 * An AgX picker ([agx] non-null, [fieldId] the card's panel id) measures the statistics [AgxPicks.targets] names and
 * applies them through [DarkroomModel.agxApplyPick]; [hint] replaces the field's hint text.
 */
class AutoPick(
    val fieldId: String, val bitmap: Bitmap, val instance: Int = 0,
    val agx: AgxMath.Picker? = null, val hint: String? = null,
    /** A filmic rgb picker ([fieldId] the card's panel id): dd_host_pick_stats applied by [DarkroomModel.filmicApplyPick]. */
    val filmic: FilmicMath.Picker? = null,
    /** An rgb curve / rgb levels picker ([fieldId] the card's panel id): dd_host_pick_stats applied by [RgbPicks.apply]. */
    val rgb: RgbPick? = null,
)

/** The open vignette overlay editor: the preview bitmap it is drawn on and the params at open time. */
class VignetteEditing(val bitmap: Bitmap, val initial: VignetteGeometry.Params)

/**
 * The open full-screen mask editor: the card's id, the editor state, the preview↔module coordinate
 * mapping, the preview bitmap it is drawn on and the raster-mask sources the instance can use
 * (blend_gui.c's raster combo, computed from the pipe order).
 */
class MaskEditing(
    val panelId: String, val editor: MaskEditor, val mapping: MaskMapping, val bitmap: Bitmap,
    val rasterSources: List<RasterSource> = emptyList(),
)

/**
 * The open full-screen retouch editor: the card's id, the editor state (forms + params/rt_forms), the
 * preview↔module coordinate mapping and the preview bitmap it is drawn on.
 */
/**
 * The open retouch editor. [bitmap] and [mapping] are the focused preview (protocol 18: retouch in focus, so crop,
 * framing and the other cropping/decoration modules after it are skipped like desktop's), [frame] the normal preview's
 * crop frame inside it, drawn as an outline; null when nothing is hidden.
 */
class RetouchEditing(
    val panelId: String, val editor: RetouchEditor, val mapping: MaskMapping, val bitmap: Bitmap,
    val frame: FocusFrame? = null,
)

/**
 * The open "Edit graduated density" view: the card's id, the line editor (in the module's own frame), the
 * preview↔module-frame mapping (dd_host_module_geometry) and the preview bitmap it is drawn on.
 */
class GraduatedndEditing(val panelId: String, val editor: GraduatedndEditor, val mapping: MaskMapping, val bitmap: Bitmap)

/**
 * The open full-screen "Edit denoise" wavelet curve editor: the card's id, the editor state (the instance's
 * whole params blob with the edited x/y curve arrays) and the current preview bitmap, shown above the graph
 * like the other full-screen editors. No engine call is needed — the check button applies the blob through
 * the normal edit path (DarkroomModel.acceptDenoiseEditor).
 */
class DenoiseEditing(val panelId: String, val editor: DenoiseEditor, val bitmap: Bitmap)

/**
 * The fields with the region-pick auto button (the pipette next to the value, like the exposure card's):
 * field id (one of EngineProtocol.PICK_TARGETS) to the region editor's hint text.
 */
val AUTO_PICK_HINTS: Map<String, String> = mapOf(
    EngineProtocol.PICK_EXPOSURE to "Drag a region to measure; it is set to middle grey (L 50)",
    EngineProtocol.PICK_CB_WHITE_FULCRUM to "Drag a region to measure; it is set as the white point",
    EngineProtocol.PICK_CB_GRAY_FULCRUM to "Drag a region to measure; it is set as the contrast grey point",
) + EngineProtocol.PICK_CH_HUE.associateWith { "Drag a region to measure; its mean hue is picked (RYB wheel degrees)" }

/**
 * The tone equalizer's mask compensation sliders with the auto-adjust (magic wand) button; the computation
 * itself lands with the histogram work after the UI is confirmed.
 */
val TONE_EQUAL_AUTO_HINT = "Auto adjust: compute from the image's histogram"

/**
 * Step 5 prototype: a photo folder (Lighttable) and one open photo (Darkroom). The sidecar is found next to the RAW; a
 * RAW without one opens with the engine's defaults and gets its first sidecar on the first save. The edit logic lives in
 * [DarkroomModel] and the storage classes (JVM-tested); this class only connects them to Android: folder access, the
 * engine process and Compose state. Not unit-tested for that reason; the pieces it calls are.
 */
class DarkroomViewModel(application: Application) : AndroidViewModel(application) {
    // the limit is read per request, so a change in the settings applies to the next one
    private val client = EngineClient(application, memoryLimit = { memoryLimit }).apply {
        onMemoryWarning = { text -> showMemoryWarning(application, text) }
    }
    private val store = SidecarStore(FilePrivateBackups(File(application.filesDir, "sidecar-backups")))
    private val previewDirectory = File(application.cacheDir, "darkroom-preview").apply { deleteRecursively(); mkdirs() }
    private var folder: SafPhotoFolder? = null
    private val scheduler = PreviewScheduler(viewModelScope) { renderLatest() }
    private val thumbnailStore = ThumbnailStore(File(application.filesDir, "thumbnails"))
    private val thumbnails = ThumbnailLoader(application.contentResolver, store = thumbnailStore, enginePreview = ::engineEmbeddedPreview)
    /** The Lighttable's edit state per photo (issue #5): which thumbnails need a render, and whether a render is stale. */
    private val editStates = EditStateCache(
        read = { sidecar ->
            try {
                application.contentResolver.openInputStream(Uri.parse(sidecar.uri))?.use { input ->
                    input.readNBytes(XmpCanonical.MAX_SIDECAR_BYTES + 1).takeIf { it.size <= XmpCanonical.MAX_SIDECAR_BYTES }
                }
            } catch (_: Exception) {
                null
            }
        },
        cameraRating = { raw -> thumbnails.cameraRating(Uri.parse(raw.uri)) },
    )
    private val folderStore: FolderStore = PrefsFolderStore(application)
    private val exportStore: ExportSettingsStore =
        PreferencesExportSettingsStore(application.getSharedPreferences("export", Application.MODE_PRIVATE))
    private val exportDirectory = File(application.cacheDir, "export").apply { deleteRecursively() }
    private val settingsStore: AppSettingsStore =
        PreferencesAppSettingsStore(application.getSharedPreferences("settings", Application.MODE_PRIVATE))

    var folderName by mutableStateOf<String?>(null)
        private set
    private var folderPhotos by mutableStateOf<List<PhotoItem>>(emptyList())
    /** Remembered across runs (issue #6), like darktable keeps its collection filters. */
    var lighttableFilter by mutableStateOf(LighttableFilter.decode(settingsStore.lighttableFilter))
        private set
    /** Rating and color labels per photo key (issue #6), read with the listing; missing ones count as darktable's defaults. */
    var photoLabels by mutableStateOf<Map<String, PhotoLabels>>(emptyMap())
        private set
    val photos: List<PhotoItem> get() = lighttableFilter.apply(folderPhotos, ::labelsOf)

    fun labelsOf(photo: PhotoItem): PhotoLabels = photoLabels[photo.key] ?: PhotoLabels.DEFAULT

    /** How many photos each rating choice of the filter would show, like darktable's rating filter counts. */
    val ratingCounts: Map<RatingFilter, Int> get() = lighttableFilter.ratingCounts(folderPhotos, ::labelsOf)

    fun updateLighttableFilter(filter: LighttableFilter) {
        lighttableFilter = filter
        settingsStore.lighttableFilter = filter.encode()
    }
    var current by mutableStateOf<PhotoItem?>(null)
        internal set // the unit tests open a photo without the engine to check the delete-edit close behavior
    var model by mutableStateOf<DarkroomModel?>(null)
        private set

    /** Snapshot of the module panels; replaced after every change so Compose notices. */
    var panels by mutableStateOf<List<ModulePanel>>(emptyList())
        private set
    /** Snapshot of the history panel's rows; replaced together with [panels]. */
    var historySteps by mutableStateOf<List<HistoryStep>>(emptyList())
        private set
    /** Whether the history panel's compress button has something to compress right now. */
    var canCompressHistory by mutableStateOf(false)
        private set
    /** Whether a history compression is pending (shown in the history panel, published by Save XMP). */
    var historyCompressed by mutableStateOf(false)
        private set
    /** Whether Save XMP would write something (pending edits, a rewound or a compressed history). */
    var canSave by mutableStateOf(false)
        private set
    /** The crop card's state; replaced together with [panels]. */
    var cropState by mutableStateOf<CropState?>(null)
        private set
    /** The open full-screen crop editor, or null. */
    var cropEditing by mutableStateOf<CropEditing?>(null)
        private set
    /** The open full-screen straightening editor, or null. */
    var rotateEditing by mutableStateOf<RotateEditing?>(null)
        private set
    /** The open full-screen perspective editor, or null. */
    var perspectiveEditing by mutableStateOf<PerspectiveEditing?>(null)
        private set
    /** The open region-pick auto editor, drawn on the current preview bitmap, or null. */
    var autoPick by mutableStateOf<AutoPick?>(null)
        private set

    /**
     * The rgb curve card ("rgbcurve" or "rgbcurve#N") whose "show color" measurement the graph draws, with its
     * dd_host_pick_stats values; `null` when the picker is off. Opening another photo clears it.
     */
    var rgbCurveShown by mutableStateOf<Pair<String, FloatArray>?>(null)
        private set
    /** The open vignette overlay editor, drawn on the current preview bitmap, or null. */
    var vignetteEditing by mutableStateOf<VignetteEditing?>(null)
        private set
    /** The open full-screen mask editor, drawn on the current preview bitmap, or null. */
    var maskEditing by mutableStateOf<MaskEditing?>(null)
    /** True while the mask editor waits for the engine's mask geometry. */
    private var maskOpening = false
        private set
    /** The open full-screen retouch editor, drawn on the current preview bitmap, or null. */
    var retouchEditing by mutableStateOf<RetouchEditing?>(null)
    /** The retouch editor's preview button result: the photo rendered with the forms as drawn then (not applied), or null. */
    var retouchPreview by mutableStateOf<Bitmap?>(null)
        private set
    /** True while the retouch editor's preview renders. */
    var retouchPreviewing by mutableStateOf(false)
        private set
    /** The open full-screen "Edit denoise" wavelet curve editor, or null. */
    var denoiseEditing by mutableStateOf<DenoiseEditing?>(null)
        private set
    /** The denoise editor's photo re-rendered with the curve as drawn now (not applied), or null. */
    var denoisePreview by mutableStateOf<Bitmap?>(null)
        private set
    /** True while the denoise editor's photo renders. */
    var denoisePreviewing by mutableStateOf(false)
        private set
    /** True while the retouch editor waits for the engine's mask geometry. */
    private var retouchOpening = false
        private set
    /** The open "Edit graduated density" view, drawn on the current preview bitmap, or null. */
    var graduatedndEditing by mutableStateOf<GraduatedndEditing?>(null)
        private set
    /** The view's preview button result: the photo rendered with the line as drawn then (not applied), or null. */
    var graduatedndPreview by mutableStateOf<Bitmap?>(null)
        private set
    /** True while the view's preview renders. */
    var graduatedndPreviewing by mutableStateOf(false)
        private set
    /** True while the graduated density view waits for the engine's module geometry. */
    private var graduatedndOpening = false
    /**
     * The mask editor's "show mask" overlay: the engine-rendered mask of the edited instance (dd_host_render_mask)
     * as a yellow bitmap, alpha = mask value, at the preview's size; null while hidden.
     */
    var maskOverlay by mutableStateOf<Bitmap?>(null)
    var preview by mutableStateOf<DarkroomPreview>(DarkroomPreview.None)
        private set
    /** True while a preview of the latest edits is being rendered; the previous image stays visible meanwhile. */
    var rendering by mutableStateOf(false)
        private set

    /**
     * The zoomed view (protocol 19, [ZoomDetail]): the visible rectangle rendered at screen resolution, drawn over the
     * scaled preview; null when there is none or it no longer matches what the preview shows.
     */
    var zoomedView by mutableStateOf<ZoomedView?>(null)
        private set
    /** The rectangle the screen currently wants ([zoomChanged]); null while not magnified. */
    private var zoomWanted: ZoomDetail.Request? = null
    private var zoomJob: Job? = null
    private var zoomBusy = false
    /**
     * True from a zoom or pan that needs a sharp render of the visible rectangle until that render is shown (or no
     * longer wanted); the status line under the photo then says "Updating..." like for a preview render.
     */
    var zoomUpdating by mutableStateOf(false)
        private set
    /**
     * The open photo's 1:1 width: from each normal preview render (protocol 20, EngineResult.fullSize), else learned
     * when a zoomed render came back capped there ([ZoomDetail.capped]). It limits the zoomed renders and the zoom
     * (desktop's 1600 %) and is double-tap's 100 %.
     */
    var zoomMaxResolution by mutableStateOf(Float.POSITIVE_INFINITY)
        private set

    /**
     * The visible rectangle changed (pinch, pan, resize, new preview size). After the view settles for
     * [ZOOM_SETTLE_MILLIS] and no preview render is queued or running, the engine renders the rectangle unless the
     * zoomed view already covers it; a request while a zoomed render runs is picked up when it ends.
     */
    fun zoomChanged(request: ZoomDetail.Request?) {
        if (request == zoomWanted) return
        zoomWanted = request
        if (request == null) {
            zoomUpdating = false
            return
        }
        // a running zoomed render picks the new rectangle up when it ends (the loop below), still "updating"
        if (zoomBusy) {
            zoomUpdating = true
            return
        }
        val pending = model?.let { zoomNeeded(it, it.session.edits) } != null
        // detach before cancelling: on Main.immediate the cancelled job's finally runs inside cancel(), and it must
        // not see itself as the current job and clear the status of this newer request (every pan frame lands here)
        val old = zoomJob
        zoomJob = null
        old?.cancel()
        zoomUpdating = pending
        if (!pending) return
        zoomJob = viewModelScope.launch {
            try {
                delay(ZOOM_SETTLE_MILLIS)
                while (true) {
                    while (scheduler.active || rendering) delay(ZOOM_POLL_MILLIS)
                    val m = model ?: return@launch
                    val photo = current ?: return@launch
                    val edits = m.session.edits.toList()
                    val want = zoomNeeded(m, edits) ?: return@launch
                    // after a zoom or pan, like desktop's full pipe: a little more than the visible area
                    if (!renderZoom(photo, m, edits, ZoomDetail.expanded(want))) return@launch
                }
            } finally {
                // a cancelled job finishes after its replacement started: only the current job ends the status
                if (zoomJob === coroutineContext[Job]) zoomUpdating = false
            }
        }
    }

    /** Whether [view] shows [edits] on the session's current baseline. */
    private fun zoomShows(view: ZoomedView, m: DarkroomModel, edits: List<SidecarEdit>): Boolean =
        view.baseline.contentEquals(m.session.baseline.bytes) && m.session.sameEditLists(view.edits, edits)

    /** The rectangle to render for [edits], or null when nothing is wanted or the zoomed view already shows it. */
    private fun zoomNeeded(m: DarkroomModel, edits: List<SidecarEdit>): ZoomDetail.Request? {
        val want = zoomWanted ?: return null
        if (filmicMaskPanel != null) return null
        val have = zoomedView
        if (have != null && zoomShows(have, m, edits) && ZoomDetail.covers(have.rendered, want)) return null
        return want
    }

    /** Renders [want] for [edits] and shows it; false when the engine failed (the view keeps the scaled preview). */
    private suspend fun renderZoom(photo: PhotoItem, m: DarkroomModel, edits: List<SidecarEdit>, want: ZoomDetail.Request): Boolean {
        zoomBusy = true
        try {
            val baseline = m.session.baseline.bytes
            val view = withContext(Dispatchers.IO) { renderRegion(photo, baseline, edits, want) } ?: return false
            if (model !== m) return false
            ZoomDetail.capped(want, view.rendered)?.let { zoomMaxResolution = minOf(zoomMaxResolution, it) }
            zoomedView = view
            return true
        } finally {
            zoomBusy = false
        }
    }

    /**
     * The renders behind the editors' photos, by bitmap identity (Bitmap keeps Object's equals), weak so a dropped
     * photo frees its entry; registered by every render an editor can show ([registerEditorRender]).
     */
    private val editorRenders: MutableMap<Bitmap, EditorRender> = Collections.synchronizedMap(WeakHashMap())

    private fun registerEditorRender(bitmap: Bitmap, render: EditorRender) {
        editorRenders[bitmap] = render
    }

    /** The 1:1 width of the render behind an editor's photo [bitmap]; null when it is not known. */
    fun editorFullWidth(bitmap: Bitmap): Float? = editorRenders[bitmap]?.fullWidth?.takeIf { it.isFinite() }

    /**
     * The full-screen editors' zoomed view (masks, retouch, graduated density, rotate, perspective): like the
     * darkroom's, the visible rectangle of the editor's photo rendered at screen resolution (at most 1:1) from the
     * same edits and focus, drawn over the scaled photo. Null when none or zoomed out.
     */
    var editorZoomed by mutableStateOf<EditorZoomed?>(null)
        private set
    /** The open editor's zoom in percent of its photo's pixels (desktop's zoom label); null when not known. */
    var editorZoomPercent by mutableStateOf<Float?>(null)
        private set

    /** An editor's canvas reports what it shows: [percent] for the menu bar, [request] for the zoomed render. */
    fun editorZoomView(source: Bitmap?, request: ZoomDetail.Request?, percent: Float?) {
        editorZoomPercent = percent
        editorZoomChanged(source, request)
    }
    private var editorZoomWanted: Pair<Bitmap, ZoomDetail.Request>? = null
    private var editorZoomJob: Job? = null

    /**
     * An editor shows [source] and wants [request] of it (null: not magnified, or the editor closed). After the view
     * settles for [ZOOM_SETTLE_MILLIS] and no darkroom preview runs, the engine renders 1.2x the visible rectangle
     * (anticipate_move) unless the zoomed view already covers it.
     */
    fun editorZoomChanged(source: Bitmap?, request: ZoomDetail.Request?) {
        val render = source?.let { editorRenders[it] }?.takeIf { it.edits != null }
        val wanted = if (source != null && request != null && render != null) source to request else null
        if (wanted == editorZoomWanted) return
        editorZoomWanted = wanted
        editorZoomJob?.cancel()
        editorZoomJob = null
        val have = editorZoomed
        if (have != null && (wanted == null || have.source !== source)) editorZoomed = null
        if (wanted == null || render == null) return
        if (have != null && have.source === source && ZoomDetail.covers(have.rendered, wanted.second)) return
        val photo = current ?: return
        val m = model ?: return
        editorZoomJob = viewModelScope.launch {
            delay(ZOOM_SETTLE_MILLIS)
            while (scheduler.active || rendering) delay(ZOOM_POLL_MILLIS)
            val view = withContext(Dispatchers.IO) {
                renderRegion(photo, render.baseline, render.edits!!, ZoomDetail.expanded(wanted.second), render.focusOperation, render.focusPriority)
            } ?: return@launch
            if (model === m && editorZoomWanted?.first === wanted.first) editorZoomed = EditorZoomed(wanted.first, view.bitmap, view.rendered)
        }
    }

    /** Clears the zoomed view of the closed photo. */
    private fun clearZoom() {
        editorZoomJob?.cancel()
        editorZoomJob = null
        editorZoomWanted = null
        editorZoomed = null
        zoomJob?.cancel()
        zoomJob = null
        zoomWanted = null
        zoomedView = null
        zoomUpdating = false
        zoomMaxResolution = Float.POSITIVE_INFINITY
    }

    /**
     * The open photo's snapshots (docs/snapshot-comparison.md), oldest first; at most [MAX_SNAPSHOTS].
     * Cleared together with their bitmaps when the photo changes ([closePhoto]).
     */
    var snapshots by mutableStateOf<List<SnapshotState>>(emptyList())
        private set

    /** The snapshot shown in the split comparison, or null for the normal preview (toggled from the snapshot menu). */
    var comparingId by mutableStateOf<Long?>(null)
        private set

    /** The snapshots' owned preview-bitmap copies, keyed by [SnapshotState.id]; recycled when removed. */
    private val snapshotBitmaps = HashMap<Long, Bitmap>()

    /** The owned bitmap copy of snapshot [id], or null when it has none. */
    fun snapshotBitmap(id: Long): Bitmap? = snapshotBitmaps[id]

    /** Clears all snapshots and recycles their bitmaps (photo change, [onCleared]). */
    private fun clearSnapshots() {
        snapshotBitmaps.values.forEach { it.recycle() }
        snapshotBitmaps.clear()
        snapshots = emptyList()
        comparingId = null
        pendingCapture = null
        lastRenderedEdits = emptyList()
    }

    /** A snapshot capture waiting for a render of the current edits (the stale-render guard, docs/snapshot-comparison.md S2). */
    private var pendingCapture: SnapshotCapture? = null

    /** The edits the visible ready preview was rendered from; set by [renderLatest] on success. */
    private var lastRenderedEdits: List<SidecarEdit> = emptyList()

    /** The next snapshot id. */
    private var nextSnapshotId = 1L

    /**
     * The snapshot menu's "Take snapshot" (docs/snapshot-comparison.md): freezes the current edit state
     * and stores a copy of the preview rendered from exactly those edits. While a newer edit is still
     * rendering or queued, the capture waits for that render ([pendingCapture]) instead of labelling the
     * older bitmap as the current state. Taking a snapshot never changes [comparingId].
     */
    fun takeSnapshot() {
        val m = model ?: return
        val photo = current ?: return
        if (busy) return
        if (editorOpen()) {
            message = "Close the open editor before taking a snapshot."
            return
        }
        val capture = SnapshotCapture.of(m.session, nextSnapshotId, photo.key, System.currentTimeMillis())
        nextSnapshotId++
        val ready = preview as? DarkroomPreview.Ready
        if (ready != null && !rendering && !scheduler.active && m.session.sameEditsAs(lastRenderedEdits)) {
            // the visible preview is a render of exactly the current edits: capture it now
            storeSnapshot(capture, ready.bitmap)
        } else {
            pendingCapture = capture
            scheduler.request()
            message = "Capturing snapshot…"
        }
    }

    /**
     * Stores [capture] with an independent copy of [bitmap] as a new snapshot — never the mutable preview
     * bitmap, which the next render may replace. Beyond [MAX_SNAPSHOTS] the oldest snapshot is replaced
     * (its bitmap recycled); a failed copy leaves the previous snapshots unchanged.
     */
    private fun storeSnapshot(capture: SnapshotCapture, bitmap: Bitmap) {
        val copy = bitmap.copy(Bitmap.Config.ARGB_8888, false)
        if (copy == null) {
            message = "The snapshot could not be captured: no readable preview."
            return
        }
        val state = capture.toState(copy.width, copy.height)
        var list = snapshots
        if (list.size >= MAX_SNAPSHOTS) {
            val oldest = list.first()
            snapshotBitmaps.remove(oldest.id)?.recycle()
            if (comparingId == oldest.id) comparingId = null
            list = list.drop(1)
        }
        snapshotBitmaps[state.id] = copy
        snapshots = list + state
        message = "Snapshot taken (${state.width} x ${state.height} px)."
    }

    /** True while a modal editor (crop, rotate, perspective, mask, ...) is open. */
    private fun editorOpen() = cropEditing != null || rotateEditing != null || perspectiveEditing != null ||
        autoPick != null || vignetteEditing != null || maskEditing != null || retouchEditing != null ||
        denoiseEditing != null || graduatedndEditing != null

    /** Whether the snapshot menu's "Take snapshot" is currently available. */
    val canTakeSnapshot: Boolean
        get() = model != null && current != null && !busy && !editorOpen() && preview is DarkroomPreview.Ready

    /**
     * A snapshot menu row's toggle (decided 2026-11-24): tapping the active snapshot deselects it and
     * stops the comparison, tapping another snapshot switches the comparison to it.
     */
    fun toggleCompare(id: Long) {
        comparingId = if (comparingId == id) null else id
    }

    /** Leaves the split comparison (the divider's ✕ handle or the back gesture). */
    fun exitCompare() {
        comparingId = null
    }

    /** Whether snapshot [id] can currently be rolled back to (its captured history is still the session's prefix). */
    fun canRollback(id: Long): Boolean {
        val m = model ?: return false
        val snap = snapshots.firstOrNull { it.id == id } ?: return false
        return SnapshotRollback.canRollback(m.session, snap)
    }

    /**
     * The down-arrow next to a snapshot row: rolls the edit state back to the snapshot's captured state —
     * full state (saved cursor + pending steps), the later edits permanently dropped
     * (docs/snapshot-comparison.md). The comparison, if it shows this snapshot, stays open. Publishes
     * nothing until Save XMP, like the history panel's rewind.
     */
    fun rollbackToSnapshot(id: Long) {
        val m = model ?: return
        if (busy) {
            message = "Wait for the save to finish before rolling back."
            return
        }
        if (editorOpen()) {
            message = "Close the open editor before rolling back."
            return
        }
        val snap = snapshots.firstOrNull { it.id == id } ?: return
        if (!SnapshotRollback.canRollback(m.session, snap)) {
            message = "The edits changed since this snapshot; rolling back is not possible."
            return
        }
        if (!m.session.rollbackTo(snap.savedCursor, snap.historyIndex)) return
        message = m.takeNotice()
        showPanels(m)
        scheduler.request()
    }

    var message by mutableStateOf<String?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var createsSidecar by mutableStateOf(false)
        private set

    /** The photo the export dialog is open for, or null. */
    var exportTarget by mutableStateOf<PhotoItem?>(null)
        private set
    /** The export dialog's settings, remembered between exports. */
    var exportSettings by mutableStateOf(exportStore.load())
        private set
    var exporting by mutableStateOf(false)
        private set

    /** darktable's workflow preference, sent with every engine request; chosen in the Lighttable's settings. */
    var workflow by mutableStateOf(settingsStore.workflow)
        private set
    var settingsOpen by mutableStateOf(false)
        private set
    /** True while the "Check display backlight" view is open (the Lighttable settings' button). */
    var backlightCheck by mutableStateOf(false)
        private set
    /** The view's slider draft while [backlightCheck] is open; applied live to the app window (see DroidtableApp). */
    var backlightDraft by mutableStateOf(DisplayBacklight.MAX)
        private set
    /** The calibrated app-window backlight, or null for the system default; chosen in the backlight view. */
    var displayBacklight by mutableStateOf(settingsStore.displayBacklight)
        private set
    /** darktable's brush mask preferences (pressure sensitivity, smoothing); chosen in the Lighttable's settings. */
    var brushPressure by mutableStateOf(settingsStore.brushPressure)
        private set
    var brushSmoothing by mutableStateOf(settingsStore.brushSmoothing)
        private set
    /** Settings > "Memory limit": refuse engine requests when memory is low, or only warn ([MemoryLimit]). */
    var memoryLimit by mutableStateOf(settingsStore.memoryLimit)
        private set
    /** Settings > "Slider style": the plain slider or the wheel scroller for the fields that support both ([SliderStyle]). */
    var sliderStyle by mutableStateOf(settingsStore.sliderStyle)
        private set
    /**
     * The Lighttable's warning while a display-level color shift is active (blue light filter / Night Light,
     * accessibility color correction or inversion, OEM variants — see [DisplayFilter]), or null; re-read by
     * [refreshDisplayFilter]. The dark theme is not checked: it does not change the display's colors.
     */
    var displayFilterWarning by mutableStateOf<String?>(null)
        private set
    /** The workflow the open photo was opened with; its renders and saves keep using it. */
    private var photoWorkflow = workflow
    /** Whether the engine was already asked for this photo's lens defaults (one search per photo). */
    private var lensSearched = false

    /**
     * The magic-wand button of a tone equalizer compensation slider: computes the value from the preview's
     * log-luminance histogram (selected by the luminance-estimator dropdown) and applies it through the
     * normal edit path (DarkroomModel.toneEqualAutoAdjust).
     */
    fun autoAdjustToneEqual(fieldId: String, instance: Int = 0) {
        if (fieldId !in ModuleLayouts.TONE_EQUAL_AUTO_FIELDS) return
        val m = model ?: return
        val ready = preview as? DarkroomPreview.Ready
            ?: run { message = "The auto adjust needs the preview first."; return }
        val method = panels.firstOrNull { it.id == DarkroomModel.TONE_EQUAL || it.id.startsWith(DarkroomModel.TONE_EQUAL + "#") }
            ?.sliders?.firstOrNull { it.field == ModuleLayouts.TE_METHOD }?.value?.toInt()?.coerceIn(0, 2) ?: 1
        val hist = ready.scopes.toneEqual[method]
        val outcome = m.toneEqualAutoAdjust(fieldId, hist, instance)
        message = if (outcome == EditOutcome.APPLIED) null else "The auto adjust could not be applied ($outcome)."
        showPanels(m)
        scheduler.request()
    }

    fun showSettings() {
        settingsOpen = true
    }

    fun dismissSettings() {
        settingsOpen = false
    }

    /** The settings' "Check display backlight" button: opens the calibration view with the current level as draft. */
    fun openBacklightCheck() {
        backlightDraft = displayBacklight ?: DisplayBacklight.MAX
        backlightCheck = true
    }

    /** The view's X button and the back gesture. */
    fun closeBacklightCheck() {
        backlightCheck = false
    }

    /** The About screen (versions, licenses, corresponding source), opened from the settings. */
    var aboutOpen by mutableStateOf(false)
        private set

    fun openAbout() {
        settingsOpen = false
        aboutOpen = true
    }

    fun closeAbout() {
        aboutOpen = false
    }

    /** The view's slider, live: the draft becomes the app window's backlight while the view is open. */
    fun updateBacklightDraft(brightness: Float) {
        backlightDraft = DisplayBacklight.clamp(brightness)
    }

    /** "Use for editing" / "System default": persists the calibrated backlight, applied to the window by DroidtableApp. */
    fun chooseDisplayBacklight(brightness: Float?) {
        settingsStore.displayBacklight = brightness
        displayBacklight = brightness
    }

    /** Re-reads the phone's display color-shift switches (blue light filter, color correction, ...) for the warning. */
    fun refreshDisplayFilter() {
        val app = getApplication<Application>()
        displayFilterWarning = DisplayFilter.warning(DisplayFilter.activeColorShift(app.contentResolver))
    }

    /**
     * Applies from the next photo opened: like darktable, the workflow only decides how a photo without history opens
     * (and the defaults of modules not in a history), so a photo that is open keeps its session.
     */
    fun chooseWorkflow(chosen: Workflow) {
        settingsStore.workflow = chosen
        workflow = chosen
    }

    fun chooseBrushPressure(chosen: BrushPressure) {
        settingsStore.brushPressure = chosen
        brushPressure = chosen
    }

    fun chooseBrushSmoothing(chosen: BrushSmoothing) {
        settingsStore.brushSmoothing = chosen
        brushSmoothing = chosen
    }

    fun chooseMemoryLimit(chosen: MemoryLimit) {
        settingsStore.memoryLimit = chosen
        memoryLimit = chosen
    }

    fun chooseSliderStyle(chosen: SliderStyle) {
        settingsStore.sliderStyle = chosen
        sliderStyle = chosen
    }

    /** Expanded module cards; every card starts collapsed, also for each newly opened photo. */
    var expanded by mutableStateOf(ExpandedModules())
        private set

    fun toggleModuleExpanded(moduleId: String) {
        expanded = expanded.toggle(moduleId)
    }

    /** Menubar switches; kept across photos. */
    var darkroomPanels by mutableStateOf(DarkroomPanels())
        private set

    /** The remembered module group's name (see [ModuleGroups]); kept across photos and app starts. */
    private var moduleGroup by mutableStateOf(settingsStore.moduleGroup)

    /**
     * The module search (the magnifier button of the group row): open state and query, in memory only. While open,
     * the panel shows the matching modules instead of the selected group's cards (see [searchPanels]). Selecting a
     * group closes the search again.
     */
    var moduleSearchOpen by mutableStateOf(false)
        private set
    var moduleSearchQuery by mutableStateOf("")

    /** All app modules matching the search query, alphabetical (see [ModuleGroups.search]). */
    val searchPanels: List<ModulePanel>
        get() = ModuleGroups.search(panels, moduleSearchQuery)

    fun toggleModuleSearch() {
        moduleSearchOpen = !moduleSearchOpen
        if (!moduleSearchOpen) moduleSearchQuery = ""
    }

    /** darktable's module groups for the chosen workflow that hold one of the app's modules. */
    val moduleGroups: List<ModuleGroup> get() = ModuleGroups.shown(workflow, panels.map { it.operation })

    val selectedGroup: ModuleGroup get() = ModuleGroups.resolve(moduleGroup, moduleGroups, workflow)

    /** The selected group's module cards, the last in the photo's pixelpipe on top. */
    val groupPanels: List<ModulePanel>
        get() {
            val m = model ?: return emptyList()
            return ModuleGroups.visible(panels, selectedGroup, m.pipelineOrder(photoWorkflow == Workflow.DISPLAY_REFERRED))
        }

    /** The selected group's modules the app cannot edit yet (scene-referred only), shown as name-only headers. */
    val missingModules: List<ModuleGroups.Missing>
        get() = if (model == null) emptyList() else ModuleGroups.missing(workflow, selectedGroup, panels.map { it.operation })

    /** The deprecated modules (IOP_FLAGS_DEPRECATED) the opened sidecar already uses: stop-sign headers, no buttons. */
    val deprecatedModules: List<ModuleGroups.Missing>
        get() = model?.deprecatedModules() ?: emptyList()

    /**
     * Protocol 11: the open image's blending-capable module operations (the engine's
     * IOP_FLAGS_SUPPORTS_BLENDING set); a module row shows its "Masks" button exactly when its
     * operation is in this set — for editable cards and missing-module headers alike.
     */
    val blendingOps: Set<String>
        get() = model?.blendingOps ?: Masks.BLENDING_OPERATIONS

    /** The first active instance priority of [operation] in the opened history (0 when it has none). */
    fun instancePriorityOf(operation: String): Int =
        model?.session?.instancePriorities(operation)?.firstOrNull() ?: 0

    /** A missing-module row's mask summary for its "Masks" button; `null` when the operation cannot be masked. */
    fun maskSummaryOf(operation: String, priority: Int): MaskSummary? = model?.maskSummary(operation, priority)

    fun selectGroup(group: ModuleGroup) {
        val next = ModuleGroups.tapped(selectedGroup, group)
        moduleGroup = next.name
        settingsStore.moduleGroup = next.name
        // picking a group leaves the search view
        moduleSearchOpen = false
        moduleSearchQuery = ""
    }

    fun toggleHistogram() {
        darkroomPanels = darkroomPanels.toggleHistogram()
    }

    fun toggleModules() {
        darkroomPanels = darkroomPanels.toggleModules()
    }

    /** Opens or closes the history panel; it replaces the module panel. */
    fun toggleHistory() {
        darkroomPanels = darkroomPanels.toggleHistory()
    }

    /**
     * Moves to history panel row [row] (0-based): a saved sidecar step rewinds the history to it (undoing the later
     * saved steps and the pending edits), a pending step undoes/redoes pending edits. The preview follows.
     */
    fun selectHistoryStep(row: Int) {
        val m = model ?: return
        if (!m.selectHistoryStep(row)) return
        message = m.takeNotice()
        showPanels(m)
        scheduler.request()
    }

    /**
     * The history panel's "compress history stack" button (darktable desktop): collapses the saved stack to
     * one item per module instance, pending until Save XMP; tapping again cancels a pending compression.
     * The rendered image does not change, so no preview re-render is scheduled.
     */
    fun compressHistory() {
        val m = model ?: return
        if (!m.compressHistory()) return
        message = m.takeNotice()
        showPanels(m)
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

    /**
     * Releases the persisted grant of the remembered photo folder before the system picker opens. The picker
     * refuses to grant a tree that overlaps an existing one — the current folder, its parent or its children
     * all answer "this folder can't be used, choose a different folder" — so without releasing, the folder the
     * app already uses could never be picked again. When the user cancels the picker, the grant is simply gone
     * and the next pick (any folder) works.
     */
    fun prepareFolderPick() {
        val saved = folderStore.tree ?: return
        try {
            getApplication<Application>().contentResolver.releasePersistableUriPermission(
                Uri.parse(saved), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        } catch (_: SecurityException) {
            // The grant was session-only; nothing persisted to release.
        }
        folderStore.tree = null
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

    /**
     * The Lighttable thumbnail of [photo], chosen like darktable (issue #5): the source image (embedded preview,
     * or the file itself for non-RAWs) while the photo is unaltered, a stored engine render of its current sidecar
     * once it is altered. When no current render exists yet the source image shows and a render is started; the
     * tiles key their load on [thumbnailRevision], so the render shows up without any other refresh.
     */
    suspend fun thumbnail(photo: PhotoItem): Bitmap? {
        val edit = withContext(Dispatchers.IO) { editStates.stateOf(photo, displayReferred()) }
        val loaded = thumbnails.load(photo.thumbnailKey, isRaw = PhotoFolder.isRaw(photo.raw.name), source = photo.raw.uri, edit = edit)
        if (loaded.needsRender) ensureThumbnail(photo, edit)
        return loaded.bitmap
    }

    private fun displayReferred() = workflow == Workflow.DISPLAY_REFERRED

    /** Bumped whenever a new thumbnail is stored; the Lighttable tiles key their load on it. */
    var thumbnailRevision by mutableStateOf(0)
        private set
    /** True when a save is waiting for its render to finish before the thumbnail is stored. */
    private var thumbnailSavePending = false
    /** Thumbnail key + sidecar version whose render the engine is currently running. */
    private val generatingThumbnails = HashSet<String>()
    /** Thumbnail key + sidecar version whose engine render failed; not retried in this run. */
    private val failedThumbnails = HashSet<String>()
    /** Lighttable renders run one at a time, so a folder of edited photos never floods the engine. */
    private val thumbnailRenders = Semaphore(1)

    /**
     * Renders [photo] through the engine with its sidecar (or the defaults) applied and stores the result as its
     * thumbnail for [edit]'s version, so the tile fills in when [thumbnailRevision] bumps. A render whose sidecar
     * changed while it ran is not stored (the next tile load asks again for the new version). One render at a time
     * per photo and version; a failed one is not retried in this run.
     */
    private fun ensureThumbnail(photo: PhotoItem, edit: EditState) {
        val key = photo.thumbnailKey
        val job = key + "\u0000" + edit.version
        synchronized(generatingThumbnails) {
            if (job in generatingThumbnails || job in failedThumbnails) return
            generatingThumbnails += job
        }
        viewModelScope.launch {
            try {
                val stored = withContext(Dispatchers.IO) {
                    val bitmap = thumbnailRenders.withPermit {
                        // the Darkroom's own renders come first: wait while a photo is open
                        while (current != null) delay(THUMBNAIL_RENDER_PAUSE_MS)
                        renderSmallThumbnail(photo)
                    } ?: return@withContext false
                    if (editStates.fresh(photo, displayReferred()).version != edit.version) return@withContext null
                    thumbnails.save(key, bitmap, edit.version)
                }
                when (stored) {
                    true -> thumbnailRevision++
                    false -> synchronized(generatingThumbnails) { failedThumbnails += job }
                    null -> Unit
                }
            } catch (_: Exception) {
                // the source image (or the placeholder) simply stays
                synchronized(generatingThumbnails) { failedThumbnails += job }
            } finally {
                synchronized(generatingThumbnails) { generatingThumbnails -= job }
            }
        }
    }

    /**
     * The engine's preview of the image file [raw] (protocol 22, dd_host_embedded_preview): exiv2's largest embedded
     * JPEG and the EXIF orientation, as darktable's lighttable reads them; for files the app's own reader cannot parse
     * (CR3, ...). Blocking: [ThumbnailLoader] calls it on its IO threads. `null` on any failure.
     */
    private fun engineEmbeddedPreview(raw: Uri): EnginePreview? {
        val output = try {
            File.createTempFile("embedded", ".jpg", previewDirectory)
        } catch (_: IOException) {
            return null
        }
        return try {
            val request = SafRequests.create(
                getApplication<Application>().contentResolver, raw, null, Uri.fromFile(output), 0, embeddedPreview = true,
            )
            try {
                val result = client.render(request, EMBEDDED_PREVIEW_TIMEOUT_MILLIS).get()
                if (result.outcome == EngineOutcome.SUCCESS) EnginePreview(output.readBytes(), result.autoValue.toInt()) else null
            } finally {
                SafRequests.close(request)
            }
        } catch (_: Exception) {
            null
        } finally {
            output.delete()
        }
    }

    /** A small engine render of [photo] with its sidecar (or the defaults) applied; `null` on any failure. */
    private suspend fun renderSmallThumbnail(photo: PhotoItem): Bitmap? {
        val chosen = folder ?: return null
        val app = getApplication<Application>()
        val opened = withContext(Dispatchers.IO) {
            SessionOpener(store, true, engineFor(photo, workflow)).open(chosen.sidecarLocation(photo))
        }
        val session = (opened as? SessionOpenResult.Ready)?.session ?: return null
        val previewFile = File.createTempFile("thumb", ".png", previewDirectory)
        val baselineFile = File.createTempFile("baseline", ".xmp", previewDirectory)
        baselineFile.writeBytes(session.baseline.bytes)
        val request = try {
            SafRequests.create(
                app.contentResolver, Uri.parse(photo.raw.uri), Uri.fromFile(baselineFile), Uri.fromFile(previewFile),
                THUMBNAIL_RENDER_MAX_DIMENSION, emptyList(), sessionKey = photo.key, workflow = workflow.value,
            )
        } catch (e: Exception) {
            baselineFile.delete()
            previewFile.delete()
            return null
        }
        try {
            val result = await(client.render(request))
            if (result.outcome != EngineOutcome.SUCCESS) return null
            return BitmapFactory.decodeFile(previewFile.path)
        } finally {
            SafRequests.close(request)
            baselineFile.delete()
            previewFile.delete()
        }
    }

    /**
     * Stores the current preview as the open photo's lighttable thumbnail. Called on save: when a render is still
     * queued or running ([PreviewScheduler.active]) the on-screen bitmap is one step behind, so the store waits for
     * that render ([renderLatest]) which carries exactly the saved edits.
     */
    private fun captureThumbnailAfterSave() {
        if (scheduler.active) thumbnailSavePending = true else storeThumbnail()
    }

    private fun storeThumbnail() {
        val photo = current ?: return
        val ready = preview as? DarkroomPreview.Ready ?: return
        viewModelScope.launch {
            // compressing and writing the JPEG must not run on the main thread; the version is the saved sidecar's
            val stored = withContext(Dispatchers.IO) {
                thumbnails.save(photo.thumbnailKey, ready.bitmap, editStates.fresh(photo, displayReferred()).version)
            }
            if (stored && model != null && current?.key == photo.key) thumbnailRevision++
        }
    }

    fun refresh() {
        viewModelScope.launch { reloadListing() }
    }

    /** Lists the folder again; the open photo is replaced by its new entry (for example once its XMP exists). */
    private suspend fun reloadListing() {
        val chosen = folder ?: return
        val listed = withContext(Dispatchers.IO) { runCatching { PhotoFolder.items(chosen.list(), includeNonRaw = true) } }
        val items = listed.getOrElse {
            message = "Cannot read the folder: ${it.message}"
            return
        }
        folderPhotos = items
        val openKey = current?.key
        if (openKey != null) items.firstOrNull { it.key == openKey }?.let { current = it }
        // tiles re-check their edit state: a sidecar changed outside the app gets a new thumbnail (issue #5)
        thumbnailRevision++
        // every photo's rating and labels, for the filter and its counts (issue #6); unchanged sidecars come from the cache
        val displayReferred = displayReferred()
        photoLabels = withContext(Dispatchers.IO) {
            items.associate { it.key to editStates.stateOf(it, displayReferred).labels }
        }
    }

    /**
     * The Lighttable long-press menu's duplicate entries, like darktable's duplicate manager: a new sidecar
     * `<name>_NN.<ext>.xmp` (next free index, the RAW is never copied) that appears as its own tile and is edited
     * independently. [IMAGE] copies the current sidecar's content; [ORIGINAL] writes the engine's default sidecar
     * (the content of a first open), so no edits are carried over. Both are disabled while the app is busy.
     */
    enum class DuplicateMode { IMAGE, ORIGINAL }

    fun duplicate(photo: PhotoItem, mode: DuplicateMode) {
        val chosen = folder ?: return
        if (busy) return
        busy = true
        message = null
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) { duplicateBlocking(chosen, photo, mode) }
            busy = false
            message = outcome.second
            val created = outcome.third
            if (created != null) {
                reloadListing()
                // a duplicate with the copied edits starts with their thumbnail; "original" shows the unedited image
                if (mode == DuplicateMode.IMAGE) {
                    folderPhotos.firstOrNull { it.raw.uri == photo.raw.uri && it.sidecar?.name == created }?.let { copy ->
                        if (withContext(Dispatchers.IO) { thumbnails.copy(photo.thumbnailKey, copy.thumbnailKey) }) thumbnailRevision++
                    }
                }
            }
        }
    }

    /** Creates the duplicate sidecar: (success, message, the created sidecar's name). */
    private fun duplicateBlocking(chosen: SafPhotoFolder, photo: PhotoItem, mode: DuplicateMode): Triple<Boolean, String, String?> {
        try {
        val bytes = when (mode) {
            DuplicateMode.IMAGE -> {
                val location = chosen.sidecarLocation(photo)
                if (location.stat() != null) location.read() else defaultSidecarBytes(photo)
            }
            DuplicateMode.ORIGINAL -> defaultSidecarBytes(photo)
        } ?: return Triple(false, "The engine could not create the default sidecar.", null)
        // A provider renames on a name conflict; then the name was taken and we retry with the next index.
        var lastError = ""
        for (attempt in 1..5) {
            val names = chosen.list().map { it.name }
            val name = Duplicates.sidecarName(photo.raw.name, Duplicates.nextIndex(photo.raw.name, names))
            try {
                chosen.createFile(name, bytes)
                return Triple(true, "Created $name" + if (mode == DuplicateMode.ORIGINAL) " (default history)" else "", name)
            } catch (e: IOException) {
                lastError = e.message ?: "create failed"
                if (!lastError.contains("already exists")) throw e
            }
        }
        return Triple(false, "Could not create a duplicate sidecar: $lastError", null)
        } catch (e: Exception) {
            return Triple(false, "Duplicate failed: ${e.message ?: e.javaClass.simpleName}", null)
        }
    }

    /** The default sidecar the engine creates for a fresh import of [photo] (same as a first open), or null. */
    private fun defaultSidecarBytes(photo: PhotoItem): ByteArray? {
        val reply = engineFor(photo, workflow).create()
        return if (reply.outcome == EngineOutcome.SUCCESS) reply.staged else null
    }

    /** The long-press menu's star tap, with darktable's toggle rules ([PhotoLabels.tapRating]). */
    fun tapRating(photo: PhotoItem, stars: Int) = setLabels(photo, labelsOf(photo).tapRating(stars))

    /** The long-press menu's color toggle, like darktable's F1..F5. */
    fun toggleColor(photo: PhotoItem, color: ColorLabel) = setLabels(photo, labelsOf(photo).toggleColor(color))

    /**
     * Writes [labels] into [photo]'s sidecar (issue #6) with the same safe save as an edit: only the rating and the
     * color labels change, the history stays byte-for-byte. A photo without a sidecar gets the engine's default
     * sidecar with the labels, exactly as darktable writes one on its first rating. The photo open in the Darkroom is
     * left alone: its session would lose track of the file it saves over.
     */
    fun setLabels(photo: PhotoItem, labels: PhotoLabels) {
        val chosen = folder ?: return
        if (busy || labels == labelsOf(photo)) return
        if (model != null && current?.key == photo.key) {
            message = "Close the photo before changing its rating or color labels."
            return
        }
        busy = true
        message = null
        viewModelScope.launch {
            val failure = try {
                withContext(Dispatchers.IO) { setLabelsBlocking(chosen, photo, labels) }
            } catch (e: Exception) {
                "Saving the rating failed: ${e.message ?: e.javaClass.simpleName}"
            }
            busy = false
            message = failure
            // the stored thumbnail stays valid: its version ignores the labels ([EditState.versionOf])
            reloadListing()
        }
    }

    /** Null on success, else the message to show. */
    private fun setLabelsBlocking(chosen: SafPhotoFolder, photo: PhotoItem, labels: PhotoLabels): String? {
        val location = chosen.sidecarLocation(photo)
        val opened = when (val result = store.open(location)) {
            is OpenResult.Opened -> result.sidecar
            OpenResult.Missing -> {
                val bytes = defaultSidecarBytes(photo) ?: return "The engine could not create the default sidecar."
                (store.adoptDefault(bytes) as? OpenResult.Opened)?.sidecar
                    ?: return "The engine's default sidecar is not valid XMP."
            }
            is OpenResult.Malformed -> return "${location.name} is not valid XMP: ${result.detail}"
            is OpenResult.Failed -> return "Cannot read ${location.name}: ${result.detail}"
        }
        val staged = SidecarLabels.write(opened.bytes, labels)
        return when (val saved = store.saveLabels(location, opened, staged, labels)) {
            is SaveResult.Published, SaveResult.NoChanges -> null
            is SaveResult.Rejected -> "The rating was not saved: ${saved.validation.detail}"
            is SaveResult.Conflict -> "${location.name} changed meanwhile; nothing was saved. Try again."
            is SaveResult.BackupFailed -> "No backup of ${location.name} was possible; nothing was saved."
            is SaveResult.PublishFailed -> "Writing ${location.name} failed: ${saved.detail}" +
                if (saved.restored) " (the original is back)" else " (the backup is kept)"
            is SaveResult.VerificationFailed -> "${location.name} did not read back as written: ${saved.detail}" +
                if (saved.restored) " (the original is back)" else " (the backup is kept)"
        }
    }

    /**
     * The Lighttable's "Delete edit" action: the photo whose sidecar the confirmation dialog asks about, or null.
     * Only photos with a sidecar get the menu entry; the dialog is the last step before the file is deleted.
     */
    var deleteEditTarget by mutableStateOf<PhotoItem?>(null)

    fun confirmDeleteEdit(photo: PhotoItem) {
        if (busy || photo.sidecar == null) return
        deleteEditTarget = photo
    }

    fun dismissDeleteEdit() {
        deleteEditTarget = null
    }

    /**
     * Deletes [photo]'s sidecar file (the "Delete edit" confirmation's yes): the edits are gone for good — no
     * backup is made. When the deleted photo is open in the Darkroom it is closed, because its pending edits belong
     * to the deleted sidecar. The stored thumbnail is dropped so the tile shows the unedited image again, and the
     * folder is listed again (the tile loses its XMP marker).
     */
    fun deleteEdit(photo: PhotoItem) {
        val chosen = folder ?: return
        if (busy || photo.sidecar == null) return
        busy = true
        message = null
        deleteEditTarget = null
        viewModelScope.launch {
            // a provider quirk must never crash the app (an uncaught coroutine exception would): report it instead
            val outcome = try {
                withContext(Dispatchers.IO) { deleteEditBlocking(chosen, photo) }
            } catch (e: Exception) {
                Pair(false, "Delete failed: ${e.message ?: e.javaClass.simpleName}")
            }
            busy = false
            message = outcome.second
            if (outcome.first) {
                if (current?.key == photo.key) closePhoto()
                thumbnails.invalidate(photo.thumbnailKey)
                thumbnailRevision++
                reloadListing()
            }
        }
    }

    private fun deleteEditBlocking(chosen: SafPhotoFolder, photo: PhotoItem): Pair<Boolean, String> {
        val location = chosen.sidecarLocation(photo)
        return try {
            if (location.stat() == null) Pair(false, "There is no sidecar to delete.")
            else if (!location.delete()) Pair(false, "The provider refused to delete ${location.name}.")
            // a fresh location still holds the document id, so this stat really queries the provider for the file
            else if (chosen.sidecarLocation(photo).stat() != null) Pair(false, "${location.name} is still there.")
            else Pair(true, "Deleted ${location.name}")
        } catch (e: Exception) {
            Pair(false, "Delete failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /**
     * The Lighttable's copy/paste clipboard (issue #7, one photo to one photo): the photo whose edit was copied
     * with [copyEdit], or null. The copied sidecar bytes live in [copiedEditBytes] and stay in memory only.
     */
    var copiedEditSource by mutableStateOf<PhotoItem?>(null)
        private set
    private var copiedEditBytes by mutableStateOf<ByteArray?>(null)
    val hasCopiedEdit: Boolean get() = copiedEditBytes != null
    val copiedEditSourceKey: String? get() = copiedEditSource?.key

    /**
     * Copies [photo]'s edit (its sidecar's history) into the in-memory clipboard, like darktable's copy. A photo
     * that is open in the Darkroom is refused — close it first, so no pending edits are lost.
     */
    fun copyEdit(photo: PhotoItem) {
        val chosen = folder ?: return
        if (busy || photo.sidecar == null) return
        if (current?.key == photo.key) {
            message = "Close the photo before copying its edit."
            return
        }
        busy = true
        message = null
        viewModelScope.launch {
            // a provider quirk must never crash the app (an uncaught coroutine exception would): report it instead
            val outcome = try {
                withContext(Dispatchers.IO) { copyEditBlocking(chosen, photo) }
            } catch (e: Exception) {
                Pair(null, "Copy failed: ${e.message ?: e.javaClass.simpleName}")
            }
            busy = false
            val bytes = outcome.first
            if (bytes != null) {
                copiedEditBytes = bytes
                copiedEditSource = photo
                message = "Edit copied from ${photo.displayName}"
            } else message = outcome.second
        }
    }

    private fun copyEditBlocking(chosen: SafPhotoFolder, photo: PhotoItem): Pair<ByteArray?, String?> {
        val location = chosen.sidecarLocation(photo)
        return when (val result = store.open(location)) {
            is OpenResult.Opened -> {
                val bytes = result.sidecar.bytes
                if (SidecarModules.history(bytes).items.isEmpty()) {
                    Pair(null, "${photo.displayName} has no history to copy.")
                } else Pair(bytes, null)
            }
            OpenResult.Missing -> Pair(null, "There is no edit to copy yet.")
            is OpenResult.Malformed -> Pair(null, "${location.name} is not valid XMP: ${result.detail}")
            is OpenResult.Failed -> Pair(null, "Cannot read ${location.name}: ${result.detail}")
        }
    }

    /**
     * The Lighttable's "Paste edit" confirmation: the photo the copied edit would be pasted onto, or null.
     * [pasteMode] is the dialog's OVERWRITE/APPEND choice.
     */
    var pasteEditTarget by mutableStateOf<PhotoItem?>(null)
    var pasteMode by mutableStateOf(PasteMode.OVERWRITE)

    fun confirmPasteEdit(photo: PhotoItem) {
        if (busy || copiedEditBytes == null || photo.key == copiedEditSourceKey) return
        pasteMode = PasteMode.OVERWRITE
        pasteEditTarget = photo
    }

    fun dismissPasteEdit() {
        pasteEditTarget = null
    }

    /**
     * Pastes the copied edit onto [photo] (the confirmation's Paste button): OVERWRITE replaces the photo's
     * history, APPEND merges it in. The sidecar is written through the same safe path as every other edit
     * (backup, publish, read-back verify), and the tile's thumbnail is refreshed.
     */
    fun pasteEdit(photo: PhotoItem, mode: PasteMode) {
        val chosen = folder ?: return
        val source = copiedEditBytes ?: return
        if (busy) return
        if (current?.key == photo.key) {
            message = "Close the photo before pasting an edit onto it."
            return
        }
        busy = true
        message = null
        pasteEditTarget = null
        viewModelScope.launch {
            val failure = try {
                withContext(Dispatchers.IO) { pasteEditBlocking(chosen, photo, source, mode) }
            } catch (e: Exception) {
                "Paste failed: ${e.message ?: e.javaClass.simpleName}"
            }
            busy = false
            message = failure ?: "Edit pasted onto ${photo.displayName}"
            if (failure == null) {
                thumbnails.invalidate(photo.thumbnailKey)
                thumbnailRevision++
                reloadListing()
            }
        }
    }

    private fun pasteEditBlocking(chosen: SafPhotoFolder, photo: PhotoItem, source: ByteArray, mode: PasteMode): String? {
        val location = chosen.sidecarLocation(photo)
        val opened = when (val result = store.open(location)) {
            is OpenResult.Opened -> result.sidecar
            OpenResult.Missing -> {
                val bytes = defaultSidecarBytes(photo) ?: return "The engine could not create the default sidecar."
                (store.adoptDefault(bytes) as? OpenResult.Opened)?.sidecar
                    ?: return "The engine's default sidecar is not valid XMP."
            }
            is OpenResult.Malformed -> return "${location.name} is not valid XMP: ${result.detail}"
            is OpenResult.Failed -> return "Cannot read ${location.name}: ${result.detail}"
        }
        val staged = SidecarModules.pasteHistory(source, opened.bytes, mode)
            ?: return "The copied edit has no history to paste."
        return when (val saved = store.savePaste(location, opened, staged, source, mode)) {
            is SaveResult.Published, SaveResult.NoChanges -> null
            is SaveResult.Rejected -> "The pasted edit was not saved: ${saved.validation.detail}"
            is SaveResult.Conflict -> "${location.name} changed meanwhile; nothing was saved. Try again."
            is SaveResult.BackupFailed -> "No backup of ${location.name} was possible; nothing was saved."
            is SaveResult.PublishFailed -> "Writing ${location.name} failed: ${saved.detail}" +
                if (saved.restored) " (the original is back)" else " (the backup is kept)"
            is SaveResult.VerificationFailed -> "${location.name} did not read back as written: ${saved.detail}" +
                if (saved.restored) " (the original is back)" else " (the backup is kept)"
        }
    }

    fun closePhoto() {
        scheduler.stop()
        expanded = ExpandedModules()
        rendering = false
        current = null
        model = null
        panels = emptyList()
        historySteps = emptyList()
        canCompressHistory = false
        historyCompressed = false
        canSave = false
        cropState = null
        cropEditing = null
        rotateEditing = null
        perspectiveEditing = null
        autoPick = null
        rgbCurveShown = null
        vignetteEditing = null
        maskEditing = null
        retouchEditing = null
        graduatedndEditing = null
        graduatedndPreview = null
        denoiseEditing = null
        denoisePreview = null
        preview = DarkroomPreview.None
        createsSidecar = false
        lensSearched = false
        thumbnailSavePending = false
        clearSnapshots()
        clearZoom()
    }

    fun open(photo: PhotoItem) {
        val chosen = folder ?: return
        openWith(photo, chosen.sidecarLocation(photo))
    }

    /**
     * A pending "Open with" file whose parent tree is not granted yet: the UI launches the folder picker
     * pre-seeded at [tree] (DocumentsContract.EXTRA_INITIAL_URI), so one confirmation makes the sidecar next
     * to [file] (and saving) work. [storageAuthority] is the ExternalStorageProvider authority (tests).
     */
    data class ExternalGrantRequest(
        val file: Uri,
        val tree: Uri,
        val name: String,
        val storageAuthority: String,
        val treeAuthority: String,
    )

    /** Set when an "Open with" file's parent tree cannot be listed: the UI shows the pre-seeded folder picker. */
    var pendingTreeGrant by mutableStateOf<ExternalGrantRequest?>(null)
        private set

    /**
     * The pre-seeded folder picker's result for [pendingTreeGrant]: granted → the tree is chosen and the file is
     * re-opened through it (the sidecar next to it is paired); cancelled → the read-only single-file fallback.
     */
    fun onTreeGrantResult(tree: Uri?) {
        val pending = pendingTreeGrant ?: return
        pendingTreeGrant = null
        if (tree != null) {
            chooseFolder(tree)
            openExternal(pending.file, pending.storageAuthority, pending.treeAuthority)
        } else {
            val resolver = getApplication<Application>().contentResolver
            viewModelScope.launch { openStandalone(resolver, pending.file, pending.name) }
        }
    }

    /**
     * "Open with" (Step 5, design 2026-11-14): an ACTION_VIEW [uri] handed over by MainActivity. An
     * ExternalStorage document uri (`primary:DCIM/IMG_1234.CR2`) is opened through its parent tree
     * (`primary:DCIM`) via the normal folder path — the VIEW grant is temporary, so takePersistableUriPermission
     * throws SecurityException (caught in [chooseFolder]) and access lasts for the session. File managers that
     * hand over a MediaStore uri (`content://media/external/images/media/<id>`) are resolved to their real
     * storage path by querying the granted row ([mediaStoreStoragePath]), so they reach the same parent-tree
     * flow. When an ancestor folder is already granted (a grant covers only its own tree uri, not deeper
     * tree uris), the file opens directly through that granted tree ([openThroughGrantedTree]). When the
     * parent tree is not granted at all, the pre-seeded folder picker is offered once
     * ([pendingTreeGrant]); anything else, or a cancelled picker, opens as a single read-only file
     * ([openStandalone]). [storageAuthority] is the ExternalStorageProvider authority and [treeAuthority] the
     * authority trees of foreign uris are addressed through — both parameterized for tests.
     */
    fun openExternal(
        uri: Uri,
        storageAuthority: String = ExternalOpen.EXTERNAL_STORAGE_AUTHORITY,
        treeAuthority: String = ExternalOpen.EXTERNAL_STORAGE_AUTHORITY,
    ) = requestLeave { openExternalNow(uri, storageAuthority, treeAuthority) }

    private fun openExternalNow(uri: Uri, storageAuthority: String, treeAuthority: String) {
        val resolver = getApplication<Application>().contentResolver
        // without a grant (e.g. an adb am start) the query throws SecurityException: fall back to the uri's name
        val name = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst() && !it.isNull(0)) it.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "image"
        if (!PhotoFolder.isImage(name)) {
            message = "Droidtable cannot open \"$name\": not a supported image file."
            return
        }
        // the document id of a document-style uri (ExternalStorageProvider, DownloadsProvider, a file manager's
        // FileProvider), or the real storage path embedded in the uri (FileProvider paths, DownloadsProvider
        // `raw:` ids, file://) or in its MediaStore row, mapped to a primary: id
        val docId = ExternalOpen.documentId(uri.pathSegments)
        val storagePath = resolveStoragePath(resolver, uri)
        val primaryId = when {
            uri.authority == storageAuthority && docId != null -> docId
            storagePath != null -> ExternalOpen.primaryId(storagePath)
            else -> null // e.g. `msf:` ids: no tree can be derived
        }
        val treeId = primaryId?.let { ExternalOpen.parentTreeId(it) }
        if (treeId != null) {
            // the tree is always addressed through ExternalStorageProvider, which serves the real files
            val treeAuth = if (uri.authority == storageAuthority) storageAuthority else treeAuthority
            // a persisted grant covers only its own tree uri, not deeper tree uris — when an ancestor folder
            // is already granted (primary:Documents for primary:Documents/test/IMG.CR2), open the file through
            // that granted tree directly instead of asking for the subfolder
            val covering = FolderMemory.grantedTrees(resolver)
                .mapNotNull { s -> runCatching { DocumentsContract.getTreeDocumentId(Uri.parse(s))?.let { s to it } }.getOrNull() }
                .filter { (_, treeDocId) -> ExternalOpen.isCoveredBy(primaryId!!, treeDocId) }
                .maxByOrNull { it.second.length }
                ?.first
            val coveringTree = covering?.let { Uri.parse(it) }
            val tree = coveringTree ?: Uri.parse(ExternalOpen.treeUriString(treeAuth, treeId))
            viewModelScope.launch {
                if (coveringTree != null) {
                    // the file lives below an already-granted tree: address its document under that tree
                    // directly (a grant on tree X covers tree X's document uris, not the deeper tree uri)
                    openThroughGrantedTree(resolver, coveringTree, primaryId!!, name)
                    return@launch
                }
                if (openViaParentTree(resolver, tree, primaryId!!)) return@launch
                // a file-only VIEW grant denies the tree: offer the pre-seeded folder picker once, unless the
                // tree is already granted (then listing failed for another reason — go read-only, no prompt loop)
                if (tree.toString() in FolderMemory.grantedTrees(resolver)) {
                    openStandalone(resolver, uri, name)
                } else {
                    pendingTreeGrant = ExternalGrantRequest(uri, tree, name, storageAuthority, treeAuth)
                }
            }
        } else {
            viewModelScope.launch { openStandalone(resolver, uri, name) }
        }
    }

    /**
     * The storage-relative path a VIEW [uri] points to: embedded in the uri path (FileProvider paths,
     * DownloadsProvider `raw:` ids, file://), or in its MediaStore row for `content://media/...` uris
     * ([mediaStoreStoragePath] — the VIEW grant makes the row queryable without storage permissions).
     */
    private fun resolveStoragePath(resolver: ContentResolver, uri: Uri): String? =
        ExternalOpen.storageRelativePath(uri.path) ?: mediaStoreStoragePath(resolver, uri)

    /**
     * Resolves a MediaStore uri to its storage-relative path by querying the granted row for `_data` /
     * `volume_name` / `relative_path` / `_display_name` ([ExternalOpen.mediaStoreStorageRelativePath]).
     * Null for non-MediaStore uris or when the row carries no usable path.
     */
    @Suppress("DEPRECATION") // MediaStore.MediaColumns.DATA
    private fun mediaStoreStoragePath(resolver: ContentResolver, uri: Uri): String? {
        if (uri.authority != ExternalOpen.MEDIA_STORE_AUTHORITY) return null
        val collectionExternal = uri.pathSegments.firstOrNull()?.contains("external", ignoreCase = true) == true
        val cursor = runCatching {
            resolver.query(
                uri,
                arrayOf(
                    MediaStore.MediaColumns.DATA,
                    MediaStore.MediaColumns.VOLUME_NAME,
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    OpenableColumns.DISPLAY_NAME,
                ),
                null, null, null,
            )
        }.getOrNull() ?: return null
        return cursor.use { c ->
            if (!c.moveToFirst()) {
                null
            } else {
                fun col(i: Int) = if (c.isNull(i)) null else c.getString(i)
                ExternalOpen.mediaStoreStorageRelativePath(col(0), col(1), col(2), col(3), collectionExternal)
            }
        }
    }

    /**
     * The sidecar document next to [uri] and whether it exists and is readable — a file-only VIEW grant denies
     * the sibling document, so the sidecar then counts as absent (the engine default is the baseline and the
     * first save reports read-only). The sibling is probed on the uri's own provider for document-style uris,
     * or through ExternalStorageProvider when the uri only encodes a storage path (FileProvider, file://,
     * MediaStore).
     */
    private fun hasReadableSidecar(resolver: ContentResolver, uri: Uri, name: String): Pair<Uri?, Boolean> {
        val docId = ExternalOpen.documentId(uri.pathSegments)
        val storagePath = resolveStoragePath(resolver, uri)
        val (authority, sidecarDoc) = when {
            storagePath != null -> ExternalOpen.EXTERNAL_STORAGE_AUTHORITY to
                ExternalOpen.sidecarDocumentId(ExternalOpen.primaryId(storagePath))
            docId != null -> uri.authority!! to ExternalOpen.sidecarDocumentId(docId)
            else -> return null to false
        }
        val sidecarUri = Uri.parse(ExternalOpen.documentUriString(authority, sidecarDoc))
        val present = runCatching { ReadOnlySidecarLocation(resolver, sidecarUri, "$name.xmp").stat() != null }.getOrDefault(false)
        return sidecarUri to present
    }

    /**
     * Opens [primaryId]'s photo through its parent tree [tree]: the folder is chosen (best-effort persistable
     * grant) and the listing's matching item is opened, so the sidecar next to the image is paired as usual.
     * False when the tree cannot be listed or holds no match — the caller falls back to the read-only single
     * file or the grant prompt.
     */
    private suspend fun openViaParentTree(resolver: ContentResolver, tree: Uri, primaryId: String): Boolean {
        val chosen = SafPhotoFolder(resolver, tree)
        val items = withContext(Dispatchers.IO) {
            runCatching { PhotoFolder.items(chosen.list(), includeNonRaw = true) }.getOrNull()
        } ?: return false
        val item = items.firstOrNull { ExternalOpen.documentId(Uri.parse(it.raw.uri).pathSegments) == primaryId } ?: return false
        chooseFolder(tree)
        open(item)
        return true
    }

    /**
     * Opens the file [primaryId] (e.g. `primary:Documents/test/IMG.CR2`) directly through the granted ancestor
     * tree [tree]: its document uri `tree/<tree>/document/<primaryId>` is covered by the grant, so no listing or
     * picker is needed. The sidecar document next to it is paired when it exists.
     */
    private suspend fun openThroughGrantedTree(resolver: ContentResolver, tree: Uri, primaryId: String, name: String) {
        val raw = DocumentsContract.buildDocumentUriUsingTree(tree, primaryId)
        val sidecarUri = DocumentsContract.buildDocumentUriUsingTree(tree, ExternalOpen.sidecarDocumentId(primaryId))
        val sidecarPresent = withContext(Dispatchers.IO) {
            runCatching {
                resolver.query(sidecarUri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)
                    ?.use { it.moveToFirst() } ?: false
            }.getOrDefault(false)
        }
        val photo = PhotoItem(
            FolderEntry(name, raw.toString(), null, false),
            if (sidecarPresent) FolderEntry("$name.xmp", sidecarUri.toString()) else null,
        )
        chooseFolder(tree)
        openWith(photo, SafPhotoFolder(resolver, tree).sidecarLocation(photo))
    }

    /**
     * Read-only fallback: opens the single VIEW [uri] without a folder. The sidecar next to it is used when the
     * provider lets us see it ([hasReadableSidecar]); otherwise the photo opens with the engine's default
     * sidecar. Writes always fail: the first save reports that no sidecar can be written.
     */
    private fun openStandalone(resolver: ContentResolver, uri: Uri, name: String) {
        val (sidecarUri, sidecarPresent) = hasReadableSidecar(resolver, uri, name)
        val photo = PhotoItem(
            FolderEntry(name, uri.toString(), null, false),
            if (sidecarPresent) sidecarUri?.let { FolderEntry("$name.xmp", it.toString()) } else null,
        )
        openWith(photo, ReadOnlySidecarLocation(resolver, sidecarUri, photo.sidecarName))
    }

    private fun openWith(photo: PhotoItem, location: SidecarLocation) {
        closePhoto()
        current = photo
        photoWorkflow = workflow
        busy = true
        message = null
        val raw = PhotoFolder.isRaw(photo.raw.name)
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { SessionOpener(store, raw, engineFor(photo)).open(location) }
            busy = false
            when (result) {
                is SessionOpenResult.Ready -> {
                    val opened = DarkroomModel(result.session)
                    // the default blend colorspace of RGB modules follows the photo's workflow (turn-on masks)
                    result.session.sceneReferred = photoWorkflow != Workflow.DISPLAY_REFERRED
                    opened.xTrans = DarkroomModel.isXTrans(photo.raw.name)
                    // a non-RAW image without a readable EXIF orientation (e.g. a messenger-stripped JPEG)
                    // resolves "auto" to ORIENTATION_NONE, like the engine; only an unparseable RAW keeps it unknown
                    opened.imageOrientation = withContext(Dispatchers.IO) { thumbnails.rawOrientation(Uri.parse(photo.raw.uri)) }
                        .let { ImageOrientation.fromExifTag(it, raw) }
                    // a RAW without a lens instance can still get one: the engine searches its Lensfun
                    // database when the module is switched on (dd_host_lens_defaults)
                    opened.lensSearchable = result.session.raw &&
                        SidecarModules.instanceState(result.session.parsedOf(result.session.opened.bytes), "lens", 0) is InstanceState.Absent
                    // filmic rgb's RAW defaults depend on the photo: asked from the engine when it is switched on
                    opened.filmicSearchable = result.session.raw &&
                        SidecarModules.instanceState(result.session.parsedOf(result.session.opened.bytes), "filmicrgb", 0) is InstanceState.Absent
                    filmicMaskPanel = null
                    model = opened
                    createsSidecar = result.createsSidecar
                    showPanels(model!!)
                    scheduler.request()
                }
                is SessionOpenResult.Failed -> {
                    message = result.message
                    current = null
                }
            }
        }
    }

    fun setSlider(fieldId: String, value: Float, instance: Int = 0) = setSliders(listOf(fieldId to value), instance)

    /**
     * Sets several fields of one instance as one UI action (the color equalizer's double-tap reset of all nodes):
     * the panels are rebuilt and a render requested once, not once per field — rebuilding the panels per field
     * froze the main thread into an ANR on the phone. Stops at the first field that cannot be set.
     */
    fun setSliders(values: List<Pair<String, Float>>, instance: Int = 0) {
        val m = model ?: return
        val outcome = m.setAll(values, instance)
        message = if (outcome == EditOutcome.APPLIED) m.takeNotice() else "This control cannot be used for this photo ($outcome)."
        showPanels(m)
        scheduler.request()
    }

    /** The AgX card's params for its graph and curve warnings (the panels are rebuilt after every edit). */
    fun agxParams(panelId: String): AgxParams? = model?.agxParams(panelId)

    /** The AgX primaries tab's "reset primaries" menu. */
    fun agxResetPrimaries(panelId: String, preset: AgxMath.PrimariesPreset) =
        agxEdit { it.agxResetPrimaries(panelId, preset) }

    /** A finished contrast equalizer graph gesture or preset (DarkroomModel.setAtrous). */
    fun setAtrous(panelId: String, params: AtrousParams) = agxEdit { it.setAtrous(panelId, params) }

    /** A finished rgb curve graph gesture (DarkroomModel.setRgbCurve). */
    fun setRgbCurve(panelId: String, params: RgbCurveParams) = agxEdit { it.setRgbCurve(panelId, params) }

    /** A finished rgb levels graph gesture (DarkroomModel.setRgbLevels). */
    fun setRgbLevels(panelId: String, params: RgbLevelsParams) = agxEdit { it.setRgbLevels(panelId, params) }

    /** One of desktop's presets on a generic card (DarkroomModel.applyPreset). */
    fun applyPreset(panelId: String, params: ByteArray) = agxEdit { it.applyPreset(panelId, params) }

    /** The AgX primaries tab's "set from above" button. */
    fun agxSetFromAbove(panelId: String) = agxEdit { it.agxSetFromAbove(panelId) }

    private fun agxEdit(edit: (DarkroomModel) -> EditOutcome) {
        val m = model ?: return
        val outcome = edit(m)
        message = if (outcome == EditOutcome.APPLIED) null else "This control cannot be used for this photo ($outcome)."
        showPanels(m)
        scheduler.request()
    }

    /** The orientation module's rotate and flip buttons, and "auto". */
    fun transform(action: OrientationAction?) {
        val m = model ?: return
        val outcome = if (action == null) m.autoOrientation() else m.transform(action)
        message = if (outcome == EditOutcome.APPLIED) null else "The orientation cannot be changed for this photo ($outcome)."
        showPanels(m)
        scheduler.request()
    }

    fun setModuleOn(moduleId: String, on: Boolean) {
        val m = model ?: return
        val outcome = m.setModuleOn(moduleId, on)
        if (outcome == EditOutcome.NO_SUCH_INSTANCE && moduleId == DarkroomModel.LENS && on && m.lensSearchable && !lensSearched) {
            // the sidecar has no lens settings: ask the engine for this photo's lens defaults
            // (EXIF + Lensfun database search); nothing found leaves the module disabled
            lensSearched = true
            searchLensDefaults(m)
            return
        }
        if (outcome == EditOutcome.NO_SUCH_INSTANCE && moduleId == DarkroomModel.FILMIC && on && m.filmicSearchable) {
            // a RAW without filmic rgb: its defaults (exposure-dependent black/white, hardness) come from the engine
            fetchFilmicDefaults(m)
            return
        }
        if (!on && moduleId.substringBefore('#') == DarkroomModel.FILMIC && filmicMaskPanel == moduleId) filmicMaskPanel = null
        message = if (outcome == EditOutcome.APPLIED) null else "This module cannot be switched for this photo ($outcome)."
        showPanels(m)
        scheduler.request()
    }

    /** One engine request per photo: the lens module's defaults for the open image (dd_host_lens_defaults). */
    private fun searchLensDefaults(m: DarkroomModel) {
        val photo = current ?: return
        val app = getApplication<Application>()
        viewModelScope.launch {
            val baselineFile = File.createTempFile("baseline", ".xmp", previewDirectory)
            baselineFile.writeBytes(m.session.baseline.bytes)
            val request = try {
                SafRequests.createInfo(
                    app.contentResolver, Uri.parse(photo.raw.uri), Uri.fromFile(baselineFile),
                    sessionKey = photo.key, workflow = photoWorkflow.value,
                )
            } catch (e: Exception) {
                baselineFile.delete()
                message = "The lens database could not be searched: ${e.message}"
                return@launch
            }
            try {
                val result = await(client.sessionInfo(request))
                if (model !== m) return@launch
                val lensParams = result.lensParams
                if (result.outcome == EngineOutcome.SUCCESS && result.lensFound && lensParams != null && lensParams.isNotEmpty()) {
                    m.session.absentDefaults = m.session.absentDefaults + ("lens" to lensParams!!)
                    m.setModuleOn(DarkroomModel.LENS, true)
                    message = null
                } else {
                    m.lensSearchable = false
                    message = "No lens correction was found for this camera and lens."
                }
                showPanels(m)
                scheduler.request()
            } finally {
                SafRequests.closeInfo(request)
                baselineFile.delete()
            }
        }
    }

    fun selectPage(moduleId: String, page: String) {
        val m = model ?: return
        // like desktop's gui_focus: leaving the reconstruct tab hides filmic's highlight mask
        if (filmicMaskPanel != null && page != ModuleLayouts.FILMIC_PAGE_RECONSTRUCT) { filmicMaskPanel = null; scheduler.request() }
        m.selectPage(moduleId, page)
        showPanels(m)
    }

    /** Color equalizer: whether the node sliders (and the options tab) are shown; read while composing the panels. */
    val colorEqualizerSliders: Boolean get() = model?.colorEqualizerSliders ?: false

    /** The color equalizer's channel (the last hue/saturation/brightness tab). */
    val colorEqualizerChannel: String get() = model?.colorEqualizerChannel ?: ColorEqualizerLayout.CHANNELS.first()

    /** Desktop's middle-click on the color equalizer graph (a long press here): shows or hides the node sliders. */
    fun toggleColorEqualizerSliders() {
        val m = model ?: return
        m.toggleColorEqualizerSliders()
        showPanels(m)
    }

    /** The add-instance button next to a card's on/off switch: the module gets another card of its own. */
    /**
     * The "+" menu's "New instance" ([copy] false) and "Duplicate instance" ([copy] true). A new instance starts from
     * darktable's defaults for this photo, which the engine computes for the new instance (dd_host_module_defaults with its
     * multi_priority, like desktop's new instance: exposure 0 EV, the +0.7 only belongs to the first); without an engine answer the
     * app's image-independent defaults are used where there are any.
     */
    fun addModuleInstance(panelId: String, copy: Boolean = true) {
        val m = model ?: return
        if (copy) {
            finishAddInstance(m, m.addModuleInstance(panelId, copy = true), copy = true)
            return
        }
        val operation = m.operationOf(panelId)
        viewModelScope.launch {
            // the defaults of the instance being added: desktop's reload_defaults sees a later, not-first instance
            val defaults = fetchModuleDefaults(m, operation, m.session.nextInstancePriority(operation) ?: 0)
            if (model !== m) return@launch
            finishAddInstance(m, m.addModuleInstance(panelId, copy = false, defaults = defaults), copy = false)
        }
    }

    private fun finishAddInstance(m: DarkroomModel, outcome: EditOutcome, copy: Boolean) {
        message = if (outcome == EditOutcome.APPLIED) m.takeNotice()
        else if (!copy && outcome == EditOutcome.NO_SUCH_INSTANCE) "The defaults of this module could not be determined; use Duplicate instance."
        else "Another instance cannot be added ($outcome)."
        showPanels(m)
        scheduler.request()
    }

    /**
     * The engine's default params of [operation]'s instance [priority] for the open photo (dd_host_module_defaults), or
     * null on any failure.
     */
    private suspend fun fetchModuleDefaults(m: DarkroomModel, operation: String, priority: Int = 0): ByteArray? {
        val photo = current ?: return null
        val app = getApplication<Application>()
        val baselineFile = File.createTempFile("baseline", ".xmp", previewDirectory)
        baselineFile.writeBytes(m.session.baseline.bytes)
        val request = try {
            SafRequests.createInfo(
                app.contentResolver, Uri.parse(photo.raw.uri), Uri.fromFile(baselineFile),
                sessionKey = photo.key, workflow = photoWorkflow.value, defaultsOperation = operation,
                defaultsPriority = priority,
            )
        } catch (e: Exception) {
            baselineFile.delete()
            return null
        }
        return try {
            val result = await(client.sessionInfo(request))
            result.moduleDefaults?.takeIf { result.outcome == EngineOutcome.SUCCESS && it.isNotEmpty() }
        } catch (e: Exception) {
            null
        } finally {
            SafRequests.closeInfo(request)
            baselineFile.delete()
        }
    }

    /**
     * Protocol 23: asks the engine what the GUIs of rawprepare, demosaic and colorin show for the open photo
     * (dd_host_image_options) and redraws the cards; on failure the cards keep their Bayer-RAW assumptions.
     */
    private suspend fun fetchImageOptions(m: DarkroomModel) {
        val photo = current ?: return
        val app = getApplication<Application>()
        val baselineFile = File.createTempFile("baseline", ".xmp", previewDirectory)
        baselineFile.writeBytes(m.session.baseline.bytes)
        val request = try {
            SafRequests.createInfo(
                app.contentResolver, Uri.parse(photo.raw.uri), Uri.fromFile(baselineFile),
                sessionKey = photo.key, workflow = photoWorkflow.value, imageOptions = true,
            )
        } catch (e: Exception) {
            baselineFile.delete()
            return
        }
        try {
            val result = await(client.sessionInfo(request))
            val options = ImageOptions.parse(result.imageOptions?.takeIf { result.outcome == EngineOutcome.SUCCESS })
            if (options != null && model === m) {
                m.imageOptions = options
                showPanels(m)
            }
        } catch (e: Exception) {
            // the cards keep working without the options
        } finally {
            SafRequests.closeInfo(request)
            baselineFile.delete()
        }
    }

    /** The "+" menu's "Delete instance". */
    fun deleteModuleInstance(panelId: String) {
        val m = model ?: return
        val outcome = m.deleteModuleInstance(panelId)
        message = if (outcome == EditOutcome.APPLIED) null else "The instance cannot be deleted ($outcome)."
        showPanels(m)
        scheduler.request()
    }

    /** The card id whose label the rename dialog edits (`null` while closed). */
    var labelEditorPanel by mutableStateOf<String?>(null)
        private set

    fun openLabelEditor(panelId: String) {
        labelEditorPanel = panelId
    }

    fun closeLabelEditor() {
        labelEditorPanel = null
    }

    /** The current label of one instance, for the rename dialog's initial text. */
    fun labelOf(operation: String, priority: Int): String = model?.session?.labelOf(operation, priority) ?: ""

    /** The rename dialog's check button: renames the instance, like darktable's rename action. */
    fun renameInstance(panelId: String, label: String) {
        val m = model ?: return
        labelEditorPanel = null
        val outcome = m.renameInstance(panelId, label)
        message = if (outcome == EditOutcome.APPLIED) null else "The label cannot be changed for this photo ($outcome)."
        showPanels(m)
        scheduler.request()
    }

    /** Recomposition trigger for collapsible section headers; read it where the headers are drawn. */
    var sectionRevision by mutableStateOf(0)
        private set

    fun isSectionCollapsed(moduleId: String, section: String): Boolean =
        model?.isSectionCollapsed(moduleId, section) ?: false

    /** Expands or collapses a dropdown section of a module card (purely visual, like the tabs). */
    fun toggleSection(moduleId: String, section: String) {
        model?.toggleSection(moduleId, section)
        sectionRevision++
    }

    fun resetModule(moduleId: String) {
        val m = model ?: return
        m.resetModule(moduleId)
        showPanels(m)
        scheduler.request()
    }

    fun resetAll() {
        val m = model ?: return
        m.resetAll()
        showPanels(m)
        scheduler.request()
    }

    private fun showPanels(m: DarkroomModel) {
        panels = m.panels()
        cropState = m.cropState()
        historySteps = m.historySteps()
        canCompressHistory = m.canCompress
        historyCompressed = m.session.isCompressed
        canSave = m.hasChanges
    }

    private fun cropOutcome(m: DarkroomModel, outcome: EditOutcome) {
        message = if (outcome == EditOutcome.APPLIED) null else "The crop cannot be changed for this photo ($outcome)."
        showPanels(m)
        scheduler.request()
    }

    /** The crop card's aspect dropdown. */
    fun setCropAspect(index: Int) {
        val m = model ?: return
        cropOutcome(m, m.setCropAspect(index))
    }

    fun toggleCropPortrait() {
        val m = model ?: return
        cropOutcome(m, m.toggleCropPortrait())
    }

    /** A crop margin slider, 0..1. */
    fun setCropMargin(edge: CropGeometry.Edge, margin: Float) {
        val m = model ?: return
        cropOutcome(m, m.setCropMargin(edge, margin))
    }

    /**
     * "Edit crop": opens the full-screen editor. It shows the whole image: the current preview when crop is off,
     * otherwise one render with crop switched off ([DarkroomModel.uncroppedEdits]).
     */
    fun openCropEditor() {
        val m = model ?: return
        val photo = current ?: return
        val editor = m.openCropEditor() ?: run { message = "The crop cannot be edited until the preview is shown."; return }
        val ready = preview as? DarkroomPreview.Ready
        if (m.renderedCropBox().full && ready != null) {
            cropEditing = CropEditing(editor, ready.bitmap)
            return
        }
        val editing = CropEditing(editor, null)
        cropEditing = editing
        val edits = m.uncroppedEdits()
        viewModelScope.launch {
            when (val result = withContext(Dispatchers.IO) { render(photo, m, edits) }) {
                is DarkroomPreview.Ready -> if (cropEditing === editing) cropEditing = CropEditing(editor, result.bitmap)
                is DarkroomPreview.Failed -> if (cropEditing === editing) {
                    cropEditing = null
                    message = "Cannot show the whole image: ${result.message}"
                }
                else -> Unit
            }
        }
    }

    /** The editor's check button. */
    fun acceptCropEditor() {
        val m = model ?: return
        val editing = cropEditing ?: return
        cropEditing = null
        cropOutcome(m, m.acceptCropEditor(editing.editor))
    }

    /** The editor's X button and the back gesture: nothing changes. */
    fun cancelCropEditor() {
        cropEditing = null
    }

    /**
     * "Edit" on the rotate and perspective card: opens the straightening editor on one render with crop off and
     * ashift's rotation at 0 ([DarkroomModel.rotateEditorEdits]).
     */
    fun openRotateEditor() {
        val m = model ?: return
        val photo = current ?: return
        val editor = m.openRotateEditor() ?: run { message = "Rotation cannot be edited until the preview is shown."; return }
        val editing = RotateEditing(editor, null)
        rotateEditing = editing
        val edits = m.rotateEditorEdits()
        val key = m.rotateEditorKey()
        viewModelScope.launch {
            when (val result = withContext(Dispatchers.IO) { render(photo, m, edits) }) {
                is DarkroomPreview.Ready -> {
                    if (model === m) m.cropRendered(key, result.bitmap.width, result.bitmap.height)
                    if (rotateEditing === editing) rotateEditing = RotateEditing(editor, result.bitmap)
                }
                is DarkroomPreview.Failed -> if (rotateEditing === editing) {
                    rotateEditing = null
                    message = "Cannot show the level image: ${result.message}"
                }
                else -> Unit
            }
        }
    }

    /**
     * The pipette button of a parameter with the region-pick auto computation ([fieldId], one of
     * [EngineProtocol.PICK_TARGETS], see [AUTO_PICK_HINTS]): opens the region editor on the current
     * preview, like desktop's spot picker. The check button ([acceptAutoPick]) asks the engine for the
     * value of the picked region (dd_host_exposure_auto / dd_host_color_balance_auto) and applies it
     * through the normal edit path.
     */
    fun openAutoPickEditor(fieldId: String, instance: Int = 0) {
        if (fieldId !in EngineProtocol.PICK_TARGETS) return
        val ready = preview as? DarkroomPreview.Ready
            ?: run { message = "The auto computation needs the preview first."; return }
        autoPick = AutoPick(fieldId, ready.bitmap, instance)
    }

    /** The region editor's X button and the back gesture: nothing changes. */
    fun cancelAutoPick() {
        autoPick = null
    }

    /** The region editor's check button with the picked region [box] (normalized to the displayed preview). */
    fun acceptAutoPick(box: DoubleArray) {
        val m = model ?: return
        val photo = current ?: return
        val pick = autoPick ?: return
        autoPick = null
        pick.agx?.let { which -> acceptAgxPick(m, photo, pick, which, box); return }
        pick.filmic?.let { which -> acceptFilmicPick(m, photo, pick, which, box); return }
        pick.rgb?.let { rgb -> measureRgb(m, photo, rgb, box); return }
        val app = getApplication<Application>()
        viewModelScope.launch {
            val baselineFile = File.createTempFile("baseline", ".xmp", previewDirectory)
            baselineFile.writeBytes(m.session.baseline.bytes)
            val request = try {
                SafRequests.createInfo(
                    app.contentResolver, Uri.parse(photo.raw.uri), Uri.fromFile(baselineFile),
                    sessionKey = photo.key, workflow = photoWorkflow.value, pickBox = box, pickTarget = pick.fieldId,
                )
            } catch (e: Exception) {
                baselineFile.delete()
                message = "Cannot pick the region: ${e.message}"
                return@launch
            }
            try {
                val result = await(client.sessionInfo(request))
                if (model !== m) return@launch
                if (result.outcome == EngineOutcome.SUCCESS && !result.autoValue.isNaN()) {
                    // the hue pick returns a UCS hue fraction; the color harmonizer's hue fields are RYB degrees
                    val value = if (pick.fieldId in EngineProtocol.PICK_CH_HUE)
                        ColorHarmonizerMath.ucsToRyb(result.autoValue.toFloat()) * 360f
                    else result.autoValue.toFloat()
                    val outcome = m.set(pick.fieldId, value, pick.instance)
                    message = if (outcome == EditOutcome.APPLIED) null else "The auto value could not be applied ($outcome)."
                } else {
                    message = "The auto computation failed: ${EngineOutcome.text(result.outcome, result.message)}"
                }
                showPanels(m)
                scheduler.request()
            } finally {
                SafRequests.closeInfo(request)
                baselineFile.delete()
            }
        }
    }

    /** An AgX card's picker button: opens the region editor; the check button measures and applies it ([acceptAutoPick]). */
    fun openAgxPick(panelId: String, which: AgxMath.Picker) {
        val m = model ?: return
        val ready = preview as? DarkroomPreview.Ready
            ?: run { message = "The picker needs the preview first."; return }
        autoPick = AutoPick(panelId, ready.bitmap, m.instanceOf(panelId), agx = which, hint = AgxPicks.hint(which))
    }

    /** The AgX picker's measurement: one dd_host_agx_pick request per statistic, then the params like color_picker_apply. */
    private fun acceptAgxPick(m: DarkroomModel, photo: PhotoItem, pick: AutoPick, which: AgxMath.Picker, box: DoubleArray) {
        viewModelScope.launch {
            val values = HashMap<String, Double>()
            for (target in AgxPicks.targets(which)) {
                val result = sessionInfoValue(m, photo, target, box, pick.instance) ?: return@launch
                if (model !== m) return@launch
                values[target] = result
            }
            val outcome = AgxPicks.apply(m, pick.fieldId, which, values)
            message = if (outcome == EditOutcome.APPLIED) null else "The picked value could not be applied ($outcome)."
            showPanels(m)
            scheduler.request()
        }
    }

    /** AgX's "read exposure" (camera button): the exposure module's effective EV sets the exposure range. */
    fun agxReadExposure(panelId: String) {
        val m = model ?: return
        val photo = current ?: return
        viewModelScope.launch {
            val ev = sessionInfoValue(m, photo, EngineProtocol.PICK_EFFECTIVE_EXPOSURE, null, 0) ?: return@launch
            if (model !== m) return@launch
            val outcome = m.agxReadExposure(panelId, ev.toFloat())
            message = if (outcome == EditOutcome.APPLIED) null else "The exposure could not be applied ($outcome)."
            showPanels(m)
            scheduler.request()
        }
    }

    // ---- rgb curve and rgb levels ----

    /** An rgb curve / rgb levels picker button: opens the region editor; its check button measures ([acceptAutoPick]). */
    fun openRgbPick(pick: RgbPick) {
        val m = model ?: return
        if (pick.action == RgbPick.Action.CURVE_SHOW && rgbCurveShown?.first == pick.panelId) {
            // desktop's "show color" picker is a toggle: the second press switches it off
            rgbCurveShown = null
            return
        }
        val ready = preview as? DarkroomPreview.Ready
            ?: run { message = "The picker needs the preview first."; return }
        autoPick = AutoPick(pick.panelId, ready.bitmap, m.instanceOf(pick.panelId), hint = pick.action.hint, rgb = pick)
    }

    /** rgb levels' "auto" button: the levels from the whole image (desktop's _auto_levels_callback without a region). */
    fun rgbLevelsAuto(panelId: String, channel: Int) {
        val m = model ?: return
        val photo = current ?: return
        measureRgb(m, photo, RgbPick(panelId, channel, RgbPick.Action.LEVELS_AUTO), RgbPicks.WHOLE_IMAGE)
    }

    /** One dd_host_pick_stats request at the rgb module's input, applied by [RgbPicks.apply] (or kept for "show color"). */
    private fun measureRgb(m: DarkroomModel, photo: PhotoItem, pick: RgbPick, box: DoubleArray) {
        val app = getApplication<Application>()
        viewModelScope.launch {
            val baselineFile = File.createTempFile("baseline", ".xmp", previewDirectory)
            baselineFile.writeBytes(m.session.baseline.bytes)
            val request = try {
                SafRequests.createInfo(
                    app.contentResolver, Uri.parse(photo.raw.uri), Uri.fromFile(baselineFile),
                    sessionKey = photo.key, workflow = photoWorkflow.value, pickBox = box,
                    pickTarget = EngineProtocol.PICK_STATS, pickPriority = m.instanceOf(pick.panelId),
                    pickOperation = pick.operation,
                )
            } catch (e: Exception) {
                baselineFile.delete()
                message = "Cannot measure the image: ${e.message}"
                return@launch
            }
            try {
                val result = await(client.sessionInfo(request))
                if (model !== m) return@launch
                val stats = result.pickStats
                if (result.outcome == EngineOutcome.SUCCESS && stats != null && stats.size == EngineProtocol.PICK_STATS_COUNT) {
                    val outcome = RgbPicks.apply(m, pick, stats)
                    if (outcome == null) rgbCurveShown = pick.panelId to stats
                    message = if (outcome == null || outcome == EditOutcome.APPLIED) RgbPicks.notice(m, pick)
                        else "The picked value could not be applied ($outcome)."
                } else {
                    message = "The measurement failed: ${EngineOutcome.text(result.outcome, result.message)}"
                }
                showPanels(m)
                scheduler.request()
            } finally {
                SafRequests.closeInfo(request)
                baselineFile.delete()
            }
        }
    }

    // ---- filmic rgb ----

    /** The filmic rgb card's params for its graph and dependent controls. */
    fun filmicParams(panelId: String): FilmicParams? = model?.filmicParams(panelId)

    /** The filmic graph's view (desktop's conf `graph_view`) and its axis labels toggle (`graph_show_labels`). */
    var filmicGraphView by mutableStateOf(FilmicMath.GraphView.LOOK)
    var filmicGraphLabels by mutableStateOf(true)

    /**
     * The filmic rgb card ("filmicrgb" or "filmicrgb#N") whose highlight reconstruction mask the preview shows
     * (desktop's "display highlight reconstruction mask"), or `null`. Leaving the reconstruct tab, switching the
     * module off, saving or opening another photo hides it, like desktop's gui_focus.
     */
    var filmicMaskPanel by mutableStateOf<String?>(null)
        private set

    fun toggleFilmicMask(panelId: String) {
        filmicMaskPanel = if (filmicMaskPanel == panelId) null else panelId
        scheduler.request()
    }

    /** A filmic picker button (gray, white, black, "auto tune levels"): opens the region editor on the preview. */
    fun openFilmicPick(panelId: String, which: FilmicMath.Picker) {
        val m = model ?: return
        val ready = preview as? DarkroomPreview.Ready
            ?: run { message = "The picker needs the preview first."; return }
        autoPick = AutoPick(panelId, ready.bitmap, m.instanceOf(panelId), filmic = which, hint = FilmicPanelLayout.pickHint(which))
    }

    private fun acceptFilmicPick(m: DarkroomModel, photo: PhotoItem, pick: AutoPick, which: FilmicMath.Picker, box: DoubleArray) {
        val app = getApplication<Application>()
        viewModelScope.launch {
            val baselineFile = File.createTempFile("baseline", ".xmp", previewDirectory)
            baselineFile.writeBytes(m.session.baseline.bytes)
            val request = try {
                SafRequests.createInfo(
                    app.contentResolver, Uri.parse(photo.raw.uri), Uri.fromFile(baselineFile),
                    sessionKey = photo.key, workflow = photoWorkflow.value, pickBox = box,
                    pickTarget = EngineProtocol.PICK_STATS, pickPriority = pick.instance, pickOperation = DarkroomModel.FILMIC,
                )
            } catch (e: Exception) {
                baselineFile.delete()
                message = "Cannot measure the image: ${e.message}"
                return@launch
            }
            try {
                val result = await(client.sessionInfo(request))
                if (model !== m) return@launch
                val stats = result.pickStats
                if (result.outcome == EngineOutcome.SUCCESS && stats != null && stats.size == EngineProtocol.PICK_STATS_COUNT) {
                    val outcome = m.filmicApplyPick(pick.fieldId, which, stats)
                    message = if (outcome == EditOutcome.APPLIED) null else "The picked value could not be applied ($outcome)."
                } else {
                    message = "The measurement failed: ${EngineOutcome.text(result.outcome, result.message)}"
                }
                showPanels(m)
                scheduler.request()
            } finally {
                SafRequests.closeInfo(request)
                baselineFile.delete()
            }
        }
    }

    /** Filmic rgb on a RAW that lacks it: the engine's defaults for this photo (dd_host_module_defaults), then switch on. */
    private fun fetchFilmicDefaults(m: DarkroomModel) {
        val photo = current ?: return
        val app = getApplication<Application>()
        viewModelScope.launch {
            val baselineFile = File.createTempFile("baseline", ".xmp", previewDirectory)
            baselineFile.writeBytes(m.session.baseline.bytes)
            val request = try {
                SafRequests.createInfo(
                    app.contentResolver, Uri.parse(photo.raw.uri), Uri.fromFile(baselineFile),
                    sessionKey = photo.key, workflow = photoWorkflow.value, defaultsOperation = DarkroomModel.FILMIC,
                )
            } catch (e: Exception) {
                baselineFile.delete()
                message = "The filmic rgb defaults cannot be requested: ${e.message}"
                return@launch
            }
            try {
                val result = await(client.sessionInfo(request))
                if (model !== m) return@launch
                val defaults = result.moduleDefaults
                if (result.outcome == EngineOutcome.SUCCESS && defaults != null && defaults.size == ModuleLayouts.FILMIC_SIZE) {
                    m.session.absentDefaults = m.session.absentDefaults + (DarkroomModel.FILMIC to defaults)
                    val outcome = m.setModuleOn(DarkroomModel.FILMIC, true)
                    message = if (outcome == EditOutcome.APPLIED) null else "Filmic rgb cannot be switched on for this photo ($outcome)."
                } else {
                    m.filmicSearchable = false
                    message = "The filmic rgb defaults failed: ${EngineOutcome.text(result.outcome, result.message)}"
                }
                showPanels(m)
                scheduler.request()
            } finally {
                SafRequests.closeInfo(request)
                baselineFile.delete()
            }
        }
    }

    /** One session-info value (EngineResult.autoValue) for [target]; `null` after reporting a failure in [message]. */
    private suspend fun sessionInfoValue(
        m: DarkroomModel, photo: PhotoItem, target: String, box: DoubleArray?, priority: Int,
    ): Double? {
        val app = getApplication<Application>()
        val baselineFile = File.createTempFile("baseline", ".xmp", previewDirectory)
        baselineFile.writeBytes(m.session.baseline.bytes)
        val request = try {
            SafRequests.createInfo(
                app.contentResolver, Uri.parse(photo.raw.uri), Uri.fromFile(baselineFile),
                sessionKey = photo.key, workflow = photoWorkflow.value, pickBox = box, pickTarget = target,
                pickPriority = priority,
            )
        } catch (e: Exception) {
            baselineFile.delete()
            message = "Cannot measure the image: ${e.message}"
            return null
        }
        try {
            val result = await(client.sessionInfo(request))
            if (result.outcome == EngineOutcome.SUCCESS && !result.autoValue.isNaN()) return result.autoValue
            message = "The measurement failed: ${EngineOutcome.text(result.outcome, result.message)}"
            return null
        } finally {
            SafRequests.closeInfo(request)
            baselineFile.delete()
        }
    }

    /**
     * "Edit vignette" on the vignette card: opens the overlay editor on the current preview, like desktop's
     * vignette overlay. The check button ([acceptVignetteEditor]) applies the dragged fall-off start, radius
     * and center through the normal edit path.
     */
    fun openVignetteEditor() {
        val m = model ?: return
        val params = m.vignetteParams()
            ?: run { message = "The vignette cannot be edited for this photo."; return }
        val ready = preview as? DarkroomPreview.Ready
            ?: run { message = "The vignette editor needs the preview first."; return }
        vignetteEditing = VignetteEditing(ready.bitmap, params)
    }

    /** The vignette editor's X button and the back gesture: nothing changes. */
    fun cancelVignetteEditor() {
        vignetteEditing = null
    }

    /** The vignette editor's check button with the dragged [params]. */
    fun acceptVignetteEditor(params: VignetteGeometry.Params) {
        val m = model ?: return
        vignetteEditing = null
        val outcome = m.acceptVignetteEditor(params)
        message = if (outcome == EditOutcome.APPLIED) m.takeNotice() else "The vignette could not be changed ($outcome)."
        showPanels(m)
        scheduler.request()
    }

    /**
     * The "Masks" button of a module card: asks the engine for the drawn-mask geometry of the current preview
     * (dd_host_mask_geometry, with the same edits the preview renders), then opens the full-screen mask editor on it,
     * like desktop's mask manager. The check button ([acceptMaskEditor]) applies the edited blend
     * and form list as one mask edit through the normal edit path (DarkroomModel.acceptMaskEditor).
     */
    /**
     * The "Masks" button of a missing-module header (a module the app cannot edit yet, which has no
     * [ModulePanel]): the same flow as [openMaskEditor], on the operation's first active instance.
     */
    fun openMaskEditorForOperation(operation: String) {
        openMaskEditor(operation + "#" + instancePriorityOf(operation))
    }

    fun openMaskEditor(panelId: String) {
        val m = model ?: return
        val photo = current ?: return
        if (maskOpening) return
        val editor = m.openMaskEditor(panelId)
            ?: run { message = "This module cannot carry a mask for this photo."; return }
        val ready = preview as? DarkroomPreview.Ready
            ?: run { message = "The mask editor needs the preview first."; return }
        val edits = m.session.edits.toList()
        val app = getApplication<Application>()
        maskOpening = true
        maskOverlay = null
        viewModelScope.launch {
            val baselineFile = File.createTempFile("baseline", ".xmp", previewDirectory)
            try {
                baselineFile.writeBytes(m.session.baseline.bytes)
                val request = try {
                    SafRequests.createInfo(
                        app.contentResolver, Uri.parse(photo.raw.uri), Uri.fromFile(baselineFile),
                        sessionKey = photo.key, workflow = photoWorkflow.value,
                        maskGeometryGrid = EngineProtocol.MASK_GEOMETRY_GRID, edits = edits,
                    )
                } catch (e: Exception) {
                    message = "The mask editor cannot be opened: ${e.message}"
                    return@launch
                }
                try {
                    val result = await(client.sessionInfo(request))
                    if (model !== m) return@launch
                    val mapping = result.maskGeometry?.takeIf { result.outcome == EngineOutcome.SUCCESS }
                        ?.let(MaskMapping::fromEngine)
                    if (mapping == null) {
                        message = "The mask editor cannot map this photo: ${EngineOutcome.text(result.outcome, result.message)}"
                        return@launch
                    }
                    editor.space = mapping.space
                    val sources = m.rasterSources(editor.operation, photoWorkflow == Workflow.DISPLAY_REFERRED)
                    maskEditing = MaskEditing(panelId, editor, mapping, ready.bitmap, sources)
                } finally {
                    SafRequests.closeInfo(request)
                }
            } finally {
                baselineFile.delete()
                maskOpening = false
            }
        }
    }

    /** The mask editor's check button. */
    fun acceptMaskEditor() {
        val m = model ?: return
        val editing = maskEditing ?: return
        maskEditing = null
        maskOverlay = null
        val outcome = m.acceptMaskEditor(editing.editor)
        message = when (outcome) {
            EditOutcome.APPLIED -> m.takeNotice()
            EditOutcome.MASK_SAVE_LIMIT -> "Only one drawn mask can be saved at a time; save first, then mask another module."
            EditOutcome.NOT_MASKABLE -> "This module does not support masks."
            else -> "The mask cannot be changed for this photo ($outcome)."
        }
        showPanels(m)
        scheduler.request()
    }

    /** The mask editor's X button and the back gesture: nothing changes. */
    fun cancelMaskEditor() {
        maskEditing = null
        maskOverlay = null
    }

    /**
     * The "Edit retouch" button of the retouch card: like [openMaskEditor] (engine mask geometry first), but the
     * editor also carries the instance's params blob for the `rt_forms` array. The check button
     * ([acceptRetouchEditor]) applies params + blend + form list as one edit (DarkroomModel.acceptRetouchEditor).
     */
    fun openRetouchEditor(panelId: String) {
        val m = model ?: return
        val photo = current ?: return
        if (retouchOpening) return
        // a switched-off retouch instance is turned on first, like desktop's: the editor needs an active
        // instance, and an absent one starts from the module's default params and default blend
        if (m.session.enabled(DarkroomModel.RETOUCH, m.instanceOf(panelId)) != true) {
            val outcome = m.setModuleOn(panelId, true)
            if (outcome != EditOutcome.APPLIED) {
                message = "The retouch module cannot be switched on for this photo ($outcome)."
                return
            }
            showPanels(m)
            scheduler.request()
        }
        val editor = m.openRetouchEditor(panelId)
            ?: run { message = "Retouch cannot be edited for this photo."; return }
        if (preview !is DarkroomPreview.Ready) {
            message = "The retouch editor needs the preview first."
            return
        }
        val edits = m.session.edits.toList()
        val app = getApplication<Application>()
        // protocol 18: retouch has the focus, like desktop's: its operation_tags_filter() hides crop, framing and the
        // other cropping/decoration modules after it, so the editor shows, maps and renders the whole image
        val focusOperation = m.operationOf(panelId)
        val focusPriority = m.instanceOf(panelId)
        retouchOpening = true
        retouchPreview = null
        viewModelScope.launch {
            val baselineFile = File.createTempFile("baseline", ".xmp", previewDirectory)
            try {
                baselineFile.writeBytes(m.session.baseline.bytes)
                val request = try {
                    SafRequests.createInfo(
                        app.contentResolver, Uri.parse(photo.raw.uri), Uri.fromFile(baselineFile),
                        sessionKey = photo.key, workflow = photoWorkflow.value,
                        maskGeometryGrid = EngineProtocol.MASK_GEOMETRY_GRID, edits = edits,
                        focusOperation = focusOperation, focusPriority = focusPriority,
                    )
                } catch (e: Exception) {
                    message = "The retouch editor cannot be opened: ${e.message}"
                    return@launch
                }
                val (mapping, frame) = try {
                    val result = await(client.sessionInfo(request))
                    if (model !== m) return@launch
                    val mapping = result.maskGeometry?.takeIf { result.outcome == EngineOutcome.SUCCESS }
                        ?.let(MaskMapping::fromEngine)
                    if (mapping == null) {
                        message = "The retouch editor cannot map this photo: ${EngineOutcome.text(result.outcome, result.message)}"
                        return@launch
                    }
                    mapping to FocusFrame.fromEngine(result.focusFrame)?.takeUnless { it.isWholeImage }
                } finally {
                    SafRequests.closeInfo(request)
                }
                // the whole image as the editor's photo: a preview render with the same edits and focus
                val bitmap = renderFocusedPreview(m, photo, edits, focusOperation, focusPriority) ?: return@launch
                if (model !== m) return@launch
                editor.mask.space = mapping.space
                retouchEditing = RetouchEditing(panelId, editor, mapping, bitmap, frame)
            } finally {
                baselineFile.delete()
                retouchOpening = false
            }
        }
    }

    /**
     * Renders the preview of [edits] with [focusOperation] in focus (protocol 18) and decodes it; null with [message]
     * set on failure.
     */
    private suspend fun renderFocusedPreview(
        m: DarkroomModel, photo: PhotoItem, edits: List<SidecarEdit>, focusOperation: String, focusPriority: Int,
    ): Bitmap? {
        val app = getApplication<Application>()
        val pngFile = File.createTempFile("focus", ".png", previewDirectory)
        val baselineFile = File.createTempFile("baseline", ".xmp", previewDirectory)
        try {
            baselineFile.writeBytes(m.session.baseline.bytes)
            val request = try {
                SafRequests.create(
                    app.contentResolver, Uri.parse(photo.raw.uri), Uri.fromFile(baselineFile), Uri.fromFile(pngFile),
                    PREVIEW_MAX_DIMENSION, edits, sessionKey = photo.key, workflow = photoWorkflow.value,
                    focusOperation = focusOperation, focusPriority = focusPriority,
                )
            } catch (e: Exception) {
                message = "The preview cannot be requested: ${e.message}"
                return null
            }
            try {
                val result = await(client.render(request))
                if (result.outcome != EngineOutcome.SUCCESS) {
                    message = "The preview failed: ${EngineOutcome.text(result.outcome, result.message)}"
                    return null
                }
                val bitmap = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(pngFile.path) } ?: return null
                registerEditorRender(bitmap, EditorRender(edits, m.session.baseline.bytes, focusOperation, focusPriority, fullWidthOf(result)))
                return bitmap
            } finally {
                SafRequests.close(request)
            }
        } finally {
            baselineFile.delete()
            pngFile.delete()
        }
    }

    /** The retouch editor's check button. */
    fun acceptRetouchEditor() {
        val m = model ?: return
        val editing = retouchEditing ?: return
        retouchEditing = null
        retouchPreview = null
        val outcome = m.acceptRetouchEditor(editing.editor)
        message = when (outcome) {
            EditOutcome.APPLIED -> m.takeNotice()
            EditOutcome.MASK_SAVE_LIMIT -> "Only one drawn mask can be saved at a time; save first, then retouch another module."
            EditOutcome.NOT_MASKABLE -> "This module does not support masks."
            else -> "The retouch cannot be changed for this photo ($outcome)."
        }
        showPanels(m)
        scheduler.request()
    }

    /** The retouch editor's X button and the back gesture: nothing changes. */
    fun cancelRetouchEditor() {
        retouchEditing = null
        retouchPreview = null
    }

    /**
     * The "Edit graduated density" button: asks the engine for the graduatednd instance's own frame (protocol 12,
     * dd_host_module_geometry, with the same edits the preview renders — the line lives after crop, like desktop's
     * _set_grad_from_points), then opens the line view on the current preview. The check button
     * ([acceptGraduatedndEditor]) applies rotation/offset/hardness through the normal edit path.
     */
    fun openGraduatedndEditor(panelId: String) {
        val m = model ?: return
        val photo = current ?: return
        if (graduatedndOpening) return
        val editor = m.openGraduatedndEditor(panelId)
            ?: run { message = "The graduated density cannot be edited for this photo."; return }
        val ready = preview as? DarkroomPreview.Ready
            ?: run { message = "The graduated density editor needs the preview first."; return }
        val edits = m.session.edits.toList()
        val app = getApplication<Application>()
        graduatedndOpening = true
        viewModelScope.launch {
            val baselineFile = File.createTempFile("baseline", ".xmp", previewDirectory)
            try {
                baselineFile.writeBytes(m.session.baseline.bytes)
                val request = try {
                    SafRequests.createInfo(
                        app.contentResolver, Uri.parse(photo.raw.uri), Uri.fromFile(baselineFile),
                        sessionKey = photo.key, workflow = photoWorkflow.value,
                        maskGeometryGrid = EngineProtocol.MASK_GEOMETRY_GRID, edits = edits,
                        geometryOperation = editor.operation, geometryPriority = editor.priority,
                    )
                } catch (e: Exception) {
                    message = "The graduated density editor cannot be opened: ${e.message}"
                    return@launch
                }
                try {
                    val result = await(client.sessionInfo(request))
                    if (model !== m) return@launch
                    val mapping = result.maskGeometry?.takeIf { result.outcome == EngineOutcome.SUCCESS }
                        ?.let(MaskMapping::fromEngine)
                    if (mapping == null) {
                        message = "The graduated density editor cannot map this photo: ${EngineOutcome.text(result.outcome, result.message)}"
                        return@launch
                    }
                    editor.space = mapping.space
                    editor.seed()
                    graduatedndPreview = null
                    graduatedndEditing = GraduatedndEditing(panelId, editor, mapping, ready.bitmap)
                } finally {
                    SafRequests.closeInfo(request)
                }
            } finally {
                baselineFile.delete()
                graduatedndOpening = false
            }
        }
    }

    /** The graduated density view's check button. */
    fun acceptGraduatedndEditor() {
        val m = model ?: return
        val editing = graduatedndEditing ?: return
        graduatedndEditing = null
        graduatedndPreview = null
        val outcome = m.acceptGraduatedndEditor(editing.editor)
        message = if (outcome == EditOutcome.APPLIED) m.takeNotice() else "The graduated density could not be changed ($outcome)."
        showPanels(m)
        scheduler.request()
    }

    /** The graduated density view's X button and the back gesture: nothing changes. */
    fun cancelGraduatedndEditor() {
        graduatedndEditing = null
        graduatedndPreview = null
    }

    /**
     * The view's preview toggle (menu bar, the mask preview's icon): while on, the screen calls this after each line
     * change (debounced, like the mask overlay); it renders the photo with the pending edits plus the line as drawn
     * now (DarkroomModel.graduatedndPreviewEdits) into [graduatedndPreview], shown under the line. Nothing is
     * applied; the check button still applies the line. Off clears the preview.
     */
    suspend fun refreshGraduatedndPreview(on: Boolean) {
        if (!on) {
            graduatedndPreview = null
            return
        }
        val m = model ?: return
        val photo = current ?: return
        val editing = graduatedndEditing ?: return
        val edits = m.graduatedndPreviewEdits(editing.editor)
        val app = getApplication<Application>()
        graduatedndPreviewing = true
        val pngFile = File.createTempFile("graduatednd", ".png", previewDirectory)
        val baselineFile = File.createTempFile("baseline", ".xmp", previewDirectory)
        try {
            baselineFile.writeBytes(m.session.baseline.bytes)
            val request = try {
                SafRequests.create(
                    app.contentResolver, Uri.parse(photo.raw.uri), Uri.fromFile(baselineFile), Uri.fromFile(pngFile),
                    PREVIEW_MAX_DIMENSION, edits, sessionKey = photo.key, workflow = photoWorkflow.value,
                )
            } catch (e: Exception) {
                message = "The preview cannot be requested: ${e.message}"
                return
            }
            try {
                val result = await(client.render(request))
                currentCoroutineContext().ensureActive() // toggled off or the line changed meanwhile
                if (graduatedndEditing !== editing) return
                if (result.outcome != EngineOutcome.SUCCESS) {
                    message = "The preview failed: ${EngineOutcome.text(result.outcome, result.message)}"
                    return
                }
                graduatedndPreview = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(pngFile.path) }?.also {
                    registerEditorRender(it, EditorRender(edits, m.session.baseline.bytes, null, 0, fullWidthOf(result)))
                }
            } finally {
                SafRequests.close(request)
            }
        } finally {
            baselineFile.delete()
            pngFile.delete()
            graduatedndPreviewing = false
        }
    }

    /**
     * The denoise editor's photo follows the curve being edited: after each change (finger up, debounced by the
     * caller) this renders the photo with the pending edits plus the denoise instance's params as drawn now
     * (DarkroomModel.denoisePreviewEdits) into [denoisePreview], shown instead of the plain preview. Nothing is
     * applied; the check button still applies the curve.
     */
    suspend fun refreshDenoisePreview() {
        val m = model ?: return
        val photo = current ?: return
        val editing = denoiseEditing ?: return
        val edits = m.denoisePreviewEdits(editing.editor)
        val app = getApplication<Application>()
        denoisePreviewing = true
        val pngFile = File.createTempFile("denoise", ".png", previewDirectory)
        val baselineFile = File.createTempFile("baseline", ".xmp", previewDirectory)
        try {
            baselineFile.writeBytes(m.session.baseline.bytes)
            val request = try {
                SafRequests.create(
                    app.contentResolver, Uri.parse(photo.raw.uri), Uri.fromFile(baselineFile), Uri.fromFile(pngFile),
                    PREVIEW_MAX_DIMENSION, edits, sessionKey = photo.key, workflow = photoWorkflow.value,
                )
            } catch (e: Exception) {
                message = "The preview cannot be requested: ${e.message}"
                return
            }
            try {
                val result = await(client.render(request))
                currentCoroutineContext().ensureActive() // the curve changed meanwhile
                if (denoiseEditing !== editing) return
                if (result.outcome != EngineOutcome.SUCCESS) {
                    message = "The preview failed: ${EngineOutcome.text(result.outcome, result.message)}"
                    return
                }
                denoisePreview = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(pngFile.path) }?.also {
                    registerEditorRender(it, EditorRender(edits, m.session.baseline.bytes, null, 0, fullWidthOf(result)))
                }
            } finally {
                SafRequests.close(request)
            }
        } finally {
            baselineFile.delete()
            pngFile.delete()
            denoisePreviewing = false
        }
    }

    /**
     * The retouch editor's preview toggle (menu bar, the mask preview's icon): while on, the screen calls this
     * after each change (debounced, like the graduated density view); it renders the photo with the pending edits
     * plus the retouch instance's forms and params as drawn now (DarkroomModel.retouchPreviewEdits) into
     * [retouchPreview], shown under the drawn shapes. Nothing is applied; the check button still applies the
     * retouch. Off clears the preview.
     *
     * [scale] 1/2 (protocol 20): instead, retouch's "display wavelet scale" — the instance's current scale with its
     * preview levels, 2 with desktop's auto levels, which are then stored into the editor's levels.
     */
    suspend fun refreshRetouchPreview(on: Boolean, scale: Int = 0) {
        if (!on) {
            retouchPreview = null
            return
        }
        val m = model ?: return
        val photo = current ?: return
        val editing = retouchEditing ?: return
        val edits = m.retouchPreviewEdits(editing.editor)
        val app = getApplication<Application>()
        retouchPreviewing = true
        val pngFile = File.createTempFile("retouch", ".png", previewDirectory)
        val baselineFile = File.createTempFile("baseline", ".xmp", previewDirectory)
        try {
            baselineFile.writeBytes(m.session.baseline.bytes)
            val request = try {
                SafRequests.create(
                    app.contentResolver, Uri.parse(photo.raw.uri), Uri.fromFile(baselineFile), Uri.fromFile(pngFile),
                    PREVIEW_MAX_DIMENSION, edits, sessionKey = photo.key, workflow = photoWorkflow.value,
                    // the editor's whole-image frame (protocol 18): the same focus as when it opened
                    focusOperation = m.operationOf(editing.panelId), focusPriority = m.instanceOf(editing.panelId),
                    maskOperation = if (scale != 0) m.operationOf(editing.panelId) else null,
                    maskPriority = m.instanceOf(editing.panelId), retouchScale = scale,
                )
            } catch (e: Exception) {
                message = "The preview cannot be requested: ${e.message}"
                return
            }
            try {
                val result = await(client.render(request))
                currentCoroutineContext().ensureActive() // toggled off or the forms changed meanwhile
                if (retouchEditing !== editing) return
                if (result.outcome != EngineOutcome.SUCCESS) {
                    message = "The preview failed: ${EngineOutcome.text(result.outcome, result.message)}"
                    return
                }
                retouchPreview = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(pngFile.path) }?.also {
                    // the wavelet scale display cannot be repeated for a rectangle: its zoom keeps the photo's 1:1 only
                    registerEditorRender(it, EditorRender(
                        edits.takeIf { scale == 0 }, m.session.baseline.bytes, m.operationOf(editing.panelId),
                        m.instanceOf(editing.panelId), editorFullWidth(editing.bitmap) ?: Float.POSITIVE_INFINITY,
                    ))
                }
                // desktop's auto levels land in the params, like its GUI stores them after the pipe finished
                if (scale == 2) result.retouchLevels?.takeIf { it.size == 3 }?.let { editing.editor.setPreviewLevels(it) }
            } finally {
                SafRequests.close(request)
            }
        } finally {
            baselineFile.delete()
            pngFile.delete()
            retouchPreviewing = false
        }
    }

    /**
     * The "Edit denoise" button of the denoise (profiled) card: opens the full-screen wavelet curve editor on the
     * card's instance (wavelet modes only, like desktop's box_wavelets), drawn on the current preview bitmap like
     * the other full-screen editors. The check button ([acceptDenoiseEditor]) applies the edited curve arrays as
     * one whole-params edit.
     */
    fun openDenoiseEditor(panelId: String) {
        val m = model ?: return
        val editor = m.openDenoiseEditor(panelId)
            ?: run { message = "The wavelet curves can be edited in a wavelet mode (wavelets / wavelets auto)."; return }
        val ready = preview as? DarkroomPreview.Ready
            ?: run { message = "The denoise editor needs the preview first."; return }
        denoisePreview = null
        denoiseEditing = DenoiseEditing(panelId, editor, ready.bitmap)
    }

    /** The denoise editor's check button. */
    fun acceptDenoiseEditor() {
        val m = model ?: return
        val editing = denoiseEditing ?: return
        denoiseEditing = null
        denoisePreview = null
        val outcome = m.acceptDenoiseEditor(editing.editor)
        message = if (outcome == EditOutcome.APPLIED) m.takeNotice() else "The denoise curves cannot be changed for this photo ($outcome)."
        showPanels(m)
        scheduler.request()
    }

    /** The denoise editor's X button and the back gesture: nothing changes. */
    fun cancelDenoiseEditor() {
        denoiseEditing = null
        denoisePreview = null
    }

    /**
     * "Pick raster file" on the external raster masks card: copies the picked PFM/PNG into the app's private
     * `raster-masks` storage (the in-process engine reads it from disk at process time) and stores its directory
     * and name in the instance's params (rasterfile v1 path/file) through the normal edit path
     * (DarkroomModel.setRasterFile).
     */
    fun pickRasterFile(panelId: String, uri: Uri) {
        val m = model ?: return
        val app = getApplication<Application>()
        viewModelScope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    val display = runCatching {
                        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                            if (c.moveToFirst()) c.getString(0) else null
                        }
                    }.getOrNull().orEmpty()
                    val safe = display.replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "raster-mask" }
                    val dir = File(app.filesDir, "raster-masks").apply { mkdirs() }
                    val target = File(dir, safe)
                    app.contentResolver.openInputStream(uri)?.use { input ->
                        target.outputStream().use { output -> input.copyTo(output) }
                    } ?: error("cannot open $uri")
                    target
                }
                val outcome = m.setRasterFile(panelId, file.parent ?: "", file.name)
                message = if (outcome == EditOutcome.APPLIED) "Raster mask file: ${file.name}" else "The raster file cannot be set ($outcome)."
                showPanels(m)
                scheduler.request()
            } catch (e: Exception) {
                message = "Cannot read the raster file: ${e.message}"
            }
        }
    }

    /**
     * Renders the mask of the mask editor's instance ([panelId] = "operation#priority") through the engine
     * (protocol 10, dd_host_render_mask — darktable's own "show mask" output, drawn + parametric + blur/feather)
     * with the editor's current in-progress forms applied. A plain mask render (protocol 17) is the mask as gray,
     * tinted here into a yellow overlay whose alpha is the mask ([MaskOverlay]); the canvas draws it over the
     * editor's preview, so only the overlay changes while the mask is edited. The engine keeps its preview pipe
     * and upstream cache for this. Null on failure; the message says why.
     * With [maskDisplay] != 0 (protocol 16) the engine renders
     * that display mode instead of the yellow mask — DISPLAY_CHANNEL|channel is blend_gui.c's 'c' channel view,
     * an opaque image drawn as-is.
     */
    suspend fun renderMaskOverlay(panelId: String, maskDisplay: Int = 0): Bitmap? {
        val m = model ?: return null
        val photo = current ?: return null
        val editing = maskEditing ?: return null
        if (!EngineProtocol.MASK_PREVIEW_SUPPORTED) return null
        // the card id is not always the operation name (colorBalanceRgb vs colorbalancergb): resolve it,
        // the engine's module lookup and the session both key on the darktable operation
        val operation = m.operationOf(panelId)
        val priority = panelId.substringAfter('#', "0").toIntOrNull() ?: 0
        // the editor's current forms, as the wire edit they would produce, plus the other pending edits
        val editor = editing.editor
        val preview = m.session.maskPreviewEdit(operation, priority, editor.blendBytes(), editor.forms())
        val edits = m.session.edits.filter { it.operation != operation || it.priority != priority } + listOfNotNull(preview)
        val app = getApplication<Application>()
        val maskFile = File.createTempFile("mask", ".png", previewDirectory)
        val baselineFile = File.createTempFile("baseline", ".xmp", previewDirectory)
        baselineFile.writeBytes(m.session.baseline.bytes)
        val request = try {
            SafRequests.create(
                app.contentResolver, Uri.parse(photo.raw.uri), Uri.fromFile(baselineFile), Uri.fromFile(maskFile),
                PREVIEW_MAX_DIMENSION, edits, sessionKey = photo.key, workflow = photoWorkflow.value,
                maskOperation = operation, maskPriority = priority, maskDisplay = maskDisplay,
            )
        } catch (e: Exception) {
            baselineFile.delete()
            maskFile.delete()
            message = "The mask preview cannot be requested: ${e.message}"
            return null
        }
        try {
            val result = await(client.render(request))
            if (result.outcome != EngineOutcome.SUCCESS) {
                message = "The mask preview failed: ${EngineOutcome.text(result.outcome, result.message)}"
                return null
            }
            // a plain mask render is the mask as gray: tint it into the yellow overlay (alpha = mask); the
            // channel view is gamma's false-color image, drawn as-is
            val decoded = BitmapFactory.decodeFile(maskFile.path) ?: return null
            if (maskDisplay != 0) return decoded
            val pixels = IntArray(decoded.width * decoded.height)
            decoded.getPixels(pixels, 0, decoded.width, 0, 0, decoded.width, decoded.height)
            return Bitmap.createBitmap(MaskOverlay.tint(pixels), decoded.width, decoded.height, Bitmap.Config.ARGB_8888)
        } finally {
            SafRequests.close(request)
            baselineFile.delete()
            maskFile.delete()
        }
    }

    /** The editor's check button; [widthPx] x [heightPx] is the image's size on screen. */
    fun acceptRotateEditor(widthPx: Float, heightPx: Float) {
        val m = model ?: return
        val editing = rotateEditing ?: return
        rotateEditing = null
        val outcome = m.acceptRotateEditor(editing.editor.result(widthPx, heightPx))
        message = if (outcome == EditOutcome.APPLIED) m.takeNotice() else "The rotation cannot be changed for this photo ($outcome)."
        showPanels(m)
        scheduler.request()
    }

    /** The editor's X button and the back gesture: nothing changes. */
    fun cancelRotateEditor() {
        rotateEditing = null
    }

    /**
     * A structure button of the rotate and perspective card (desktop's "structure" row): opens the perspective editor
     * on one render of ashift's input ([DarkroomModel.perspectiveEditorEdits]); [Method.AUTO] then detects lines with
     * desktop's [enhance] option (ctrl/shift-click there, a long press here).
     */
    fun openPerspectiveEditor(method: PerspectiveEditor.Method, enhance: Int = 0) {
        val m = model ?: return
        val photo = current ?: return
        if (!m.canEditPerspective()) {
            message = "Perspective cannot be edited until the preview is shown."
            return
        }
        val editing = PerspectiveEditing(method, null, null)
        perspectiveEditing = editing
        val edits = m.perspectiveEditorEdits()
        val key = m.perspectiveEditorKey()
        viewModelScope.launch {
            when (val result = withContext(Dispatchers.IO) { render(photo, m, edits) }) {
                is DarkroomPreview.Ready -> {
                    if (model === m) m.cropRendered(key, result.bitmap.width, result.bitmap.height)
                    if (perspectiveEditing !== editing) return@launch
                    val editor = m.openPerspectiveEditor(method, result.bitmap.width, result.bitmap.height)
                    if (editor == null) {
                        perspectiveEditing = null
                        message = "Perspective cannot be edited for this photo."
                        return@launch
                    }
                    perspectiveEditing = PerspectiveEditing(method, result.bitmap, editor)
                    if (method == PerspectiveEditor.Method.AUTO && editor.lines.isEmpty()) detectPerspectiveStructure(enhance)
                    else restorePerspectiveLines(m, perspectiveEditing!!)
                }
                is DarkroomPreview.Failed -> if (perspectiveEditing === editing) {
                    perspectiveEditing = null
                    message = "Cannot show the image: ${result.message}"
                }
                else -> Unit
            }
        }
    }

    /** The editor's structure buttons: another method drops the old structure; "auto" detects lines again. */
    fun selectPerspectiveMethod(method: PerspectiveEditor.Method, enhance: Int = 0) {
        val editing = perspectiveEditing ?: return
        val editor = editing.editor ?: return
        if (method == PerspectiveEditor.Method.AUTO) {
            detectPerspectiveStructure(enhance)
            return
        }
        editor.selectMethod(method)
        perspectiveEditing = PerspectiveEditing(method, editing.image, editor)
        model?.let { restorePerspectiveLines(it, perspectiveEditing!!) }
    }

    /**
     * `_do_get_structure_auto`: LSD line detection and outlier removal, off the main thread, on ashift's input as
     * desktop's preview pipe feeds it to the detection (linear, with the raw gamma for RAWs; dd_host_ashift_input). If
     * the engine cannot deliver it, the editor's display-referred image is used as before.
     */
    private fun detectPerspectiveStructure(enhance: Int) {
        val editing = perspectiveEditing ?: return
        val editor = editing.editor ?: return
        val bitmap = editing.image ?: return
        val m = model ?: return
        val busy = PerspectiveEditing(PerspectiveEditor.Method.AUTO, bitmap, editor, busy = true)
        perspectiveEditing = busy
        viewModelScope.launch {
            val input = fetchAshiftInput(m)
            val lines = withContext(Dispatchers.Default) {
                if (input != null) {
                    AshiftLineDetector.structure(input.rgba, input.width, input.height, enhance, m.session.raw, java.util.Random())
                        ?.lines?.let { PerspectiveStructure(PerspectiveEditor.Method.AUTO, it, input.width, input.height) }
                        ?.scaledTo(editor.inputWidth, editor.inputHeight)?.lines
                } else {
                    val w = bitmap.width
                    val h = bitmap.height
                    val argb = IntArray(w * h).also { bitmap.getPixels(it, 0, w, 0, 0, w, h) }
                    val rgba = AshiftLineDetector.rgbaOf(argb, w, h)
                    // the editor image is display-referred already, so no raw gamma (desktop's is_raw) is applied
                    AshiftLineDetector.structure(rgba, w, h, enhance, false, java.util.Random())
                        ?.lines?.map { editor.bitmapLineToInput(it, w, h) }
                }
            }
            if (perspectiveEditing !== busy) return@launch
            editor.setDetected(lines.orEmpty())
            if (lines.isNullOrEmpty()) message = DarkroomModel.NOTE_NO_STRUCTURE
            perspectiveEditing = PerspectiveEditing(PerspectiveEditor.Method.AUTO, bitmap, editor)
        }
    }

    /** Protocol 25: ashift's input as desktop's line detection sees it, for the perspective editor's edits; null on failure. */
    private suspend fun fetchAshiftInput(m: DarkroomModel): AshiftInputFile.Input? {
        val photo = current ?: return null
        val app = getApplication<Application>()
        val baselineFile = File.createTempFile("baseline", ".xmp", previewDirectory)
        val dataFile = File.createTempFile("ashift", ".bin", previewDirectory)
        try {
            baselineFile.writeBytes(m.session.baseline.bytes)
            val request = try {
                SafRequests.create(
                    app.contentResolver, Uri.parse(photo.raw.uri), Uri.fromFile(baselineFile), Uri.fromFile(dataFile), 0,
                    m.perspectiveEditorEdits(), sessionKey = photo.key, workflow = photoWorkflow.value, ashiftInput = true,
                )
            } catch (e: Exception) {
                return null
            }
            return try {
                val result = await(client.render(request))
                if (result.outcome != EngineOutcome.SUCCESS) null
                else withContext(Dispatchers.IO) { AshiftInputFile.parse(dataFile.readBytes()) }
            } catch (e: Exception) {
                null
            } finally {
                SafRequests.close(request)
            }
        } finally {
            baselineFile.delete()
            dataFile.delete()
        }
    }

    /**
     * Protocol 25: [points] mapped by dd_host_ashift_points in [direction] for the perspective editor's edits: the
     * mapped pairs (the leading input size dropped), or null on failure.
     */
    private suspend fun mapAshiftPoints(m: DarkroomModel, points: FloatArray, direction: Int): FloatArray? {
        val photo = current ?: return null
        val app = getApplication<Application>()
        val baselineFile = File.createTempFile("baseline", ".xmp", previewDirectory)
        try {
            baselineFile.writeBytes(m.session.baseline.bytes)
            val request = try {
                SafRequests.createInfo(
                    app.contentResolver, Uri.parse(photo.raw.uri), Uri.fromFile(baselineFile),
                    sessionKey = photo.key, workflow = photoWorkflow.value, edits = m.perspectiveEditorEdits(),
                    ashiftPoints = points, ashiftDirection = direction,
                )
            } catch (e: Exception) {
                return null
            }
            return try {
                val result = await(client.sessionInfo(request))
                result.ashiftPoints?.takeIf { result.outcome == EngineOutcome.SUCCESS && it.size == points.size + 2 }
                    ?.copyOfRange(2, points.size + 2)
            } catch (e: Exception) {
                null
            } finally {
                SafRequests.closeInfo(request)
            }
        } finally {
            baselineFile.delete()
        }
    }

    /**
     * `_draw_retrieve_lines_from_params`: when the editor's method has no structure yet, the lines saved in the params
     * (by desktop or an earlier accept) are mapped into the editor's input and shown.
     */
    private fun restorePerspectiveLines(m: DarkroomModel, editing: PerspectiveEditing) {
        val editor = editing.editor ?: return
        val method = editor.method
        if (method == PerspectiveEditor.Method.AUTO || editor.structureEdited) return
        if (m.perspectiveStructure?.method == method) return
        val stored = m.savedPerspectivePoints(method) ?: return
        viewModelScope.launch {
            val fractions = mapAshiftPoints(m, stored, EngineProtocol.ASHIFT_FROM_PARAMS) ?: return@launch
            if (perspectiveEditing?.editor !== editor || editor.method != method || editor.structureEdited) return@launch
            val restored = AshiftSavedLines.restore(method, fractions, editor.inputWidth, editor.inputHeight) ?: return@launch
            editor.restore(restored)
            m.restoredPerspective(restored)
            perspectiveEditing = PerspectiveEditing(method, editing.image, editor)
        }
    }

    /** A fit button inside the perspective editor; the corrected image follows at once. */
    fun fitPerspectiveEditor(dir: Int) {
        val editor = perspectiveEditing?.editor ?: return
        message = when (editor.fit(dir)) {
            is AshiftFit.Result.Success -> null
            AshiftFit.Result.NotEnoughLines -> DarkroomModel.NOTE_FIT_NOT_ENOUGH_LINES
            else -> DarkroomModel.NOTE_FIT_FAILED
        }
    }

    /**
     * The perspective editor's check button: the fitted parameters become one edit, the structure is remembered, and
     * edited drawn lines or quad are saved into the params like desktop (mapped to the stored reference by the engine).
     */
    fun acceptPerspectiveEditor() {
        val m = model ?: return
        val editor = perspectiveEditing?.editor
        perspectiveEditing = null
        if (editor == null) return
        val toSave = editor.structure()?.takeIf { editor.structureEdited }?.let(AshiftSavedLines::pointsToSave)
        if (toSave == null) {
            finishPerspectiveAccept(m, m.acceptPerspectiveEditor(editor))
            return
        }
        viewModelScope.launch {
            val mapped = mapAshiftPoints(m, toSave, EngineProtocol.ASHIFT_TO_PARAMS)
            if (model !== m) return@launch
            // without the engine's map the fit is still applied; only the lines stay unsaved
            finishPerspectiveAccept(m, m.acceptPerspectiveEditor(editor, mapped))
        }
    }

    private fun finishPerspectiveAccept(m: DarkroomModel, outcome: EditOutcome) {
        message = if (outcome == EditOutcome.APPLIED) m.takeNotice() else "The perspective cannot be changed for this photo ($outcome)."
        showPanels(m)
        scheduler.request()
    }

    /** The perspective editor's X button and the back gesture: nothing changes. */
    fun cancelPerspectiveEditor() {
        perspectiveEditing = null
    }

    /** A fit button of the card ([AshiftFit.VERTICALLY], ...) on the remembered structure. */
    fun fitPerspective(dir: Int) {
        val m = model ?: return
        val outcome = m.fitPerspective(dir)
        message = if (outcome == EditOutcome.APPLIED) m.takeNotice() else "The perspective cannot be changed for this photo ($outcome)."
        showPanels(m)
        scheduler.request()
    }

    /** Called by [scheduler] on the main thread; the edits are copied here so the render sees one consistent state. */
    private suspend fun renderLatest() {
        val m = model ?: return
        val photo = current ?: return
        val edits = m.session.edits.toList()
        val frameKey = m.cropFrameKey()
        // filmic's highlight reconstruction mask replaces the preview, like desktop's center view
        val maskPanel = filmicMaskPanel
        if (preview !is DarkroomPreview.Ready) preview = DarkroomPreview.Rendering
        rendering = true
        try {
            // zoomed in: the visible rectangle first (what the user looks at), then the whole-image preview
            if (maskPanel == null) zoomNeeded(m, edits)?.let { renderZoom(photo, m, edits, it) }
            val result = withContext(Dispatchers.IO) { render(photo, m, edits, maskPanel) }
            if (model === m) {
                preview = result
                if (result is DarkroomPreview.Ready) {
                    lastRenderedEdits = edits
                    if (maskPanel == null && result.fullWidth.isFinite()) zoomMaxResolution = result.fullWidth
                    // a zoomed view of other edits than the preview's and the session's would show a stale image
                    zoomedView?.let { z ->
                        if (!zoomShows(z, m, edits) && !zoomShows(z, m, m.session.edits)) zoomedView = null
                    }
                    m.cropRendered(frameKey, result.bitmap.width, result.bitmap.height)
                    showPanels(m)
                    // a mask preview is no thumbnail or snapshot: those wait for the next normal render
                    if (maskPanel != null) return
                    // a save happened while this render was queued: this bitmap carries the saved edits
                    if (thumbnailSavePending) {
                        thumbnailSavePending = false
                        storeThumbnail()
                    }
                    // a snapshot capture waiting for a render of the current edits takes this bitmap:
                    // the bitmap shows exactly the session's edits, so the capture is re-frozen from
                    // the session and stored (decided 2026-11-24: wait for the fresh render)
                    val pc = pendingCapture
                    if (pc != null && m.session.sameEditsAs(edits)) {
                        pendingCapture = null
                        storeSnapshot(SnapshotCapture.of(m.session, pc.id, pc.photoKey, pc.takenAtMillis), result.bitmap)
                    }
                } else {
                    thumbnailSavePending = false
                }
            }
        } finally {
            rendering = false
        }
    }

    fun save(after: (() -> Unit)? = null) {
        val m = model ?: return
        val photo = current ?: return
        val chosen = folder ?: return
        if (busy) return
        if (filmicMaskPanel != null) { filmicMaskPanel = null; scheduler.request() }
        busy = true
        viewModelScope.launch {
            val report = withContext(Dispatchers.IO) {
                SidecarSaveFlow(store, EngineSidecarStager(engineFor(photo))).save(chosen.sidecarLocation(photo), m.session, photo.raw.name)
            }
            message = report.message
            if (report.published) {
                createsSidecar = false
                // The first save creates the XMP: the open photo must point at it before the next save, and before
                // the thumbnail below records the version of the sidecar it shows.
                reloadListing()
                // the saved edits may change the image completely: store the rendered preview as the thumbnail
                captureThumbnailAfterSave()
            }
            showPanels(m)
            busy = false
            // a failed save keeps the photo open: the edits must not be lost
            if (report.published || report.kind == SaveKind.NO_CHANGES) after?.invoke()
        }
    }

    /** True while the leave dialog asks what to do with unsaved edits. */
    var leavePrompt by mutableStateOf(false)
        private set

    private val leaveGuard = LeaveGuard { model?.hasChanges == true }

    /** Runs [action], which would close the open photo, after asking when the photo has unsaved edits. */
    fun requestLeave(action: () -> Unit) {
        leavePrompt = !leaveGuard.leave(action)
    }

    /** The Darkroom's back action. */
    fun requestClose() = requestLeave(::closePhoto)

    fun leaveWithSaving() {
        if (busy) return
        leavePrompt = false
        val action = leaveGuard.takePending() ?: return
        save(action)
    }

    fun leaveWithoutSaving() {
        leavePrompt = false
        leaveGuard.discard()
    }

    fun stayInDarkroom() {
        leavePrompt = false
        leaveGuard.cancel()
    }

    fun showExport(photo: PhotoItem) {
        exportTarget = photo
    }

    fun dismissExport() {
        exportTarget = null
    }

    fun updateExportSettings(settings: ExportSettings) {
        exportSettings = settings
    }

    /**
     * Exports [exportTarget] with its saved sidecar into the photo folder, as darktable's lighttable export does.
     * "Overwrite if changed" compares with the sidecar's last-modified time (the RAW's when it has none), because
     * darktable's image change time lives in its library, not in the XMP.
     */
    fun export() {
        val photo = exportTarget ?: return
        val chosen = folder ?: return
        val settings = exportSettings
        settings.problem()?.let { message = it; return }
        if (exporting) return
        exportStore.save(settings)
        exportTarget = null
        exporting = true
        message = "Exporting ${photo.raw.name}…"
        val resolver = getApplication<Application>().contentResolver
        val raw = Uri.parse(photo.raw.uri)
        val sidecar = photo.sidecar?.let { Uri.parse(it.uri) }
        val writer = SafExportWriter(resolver, chosen.tree)
        val exporter = PhotoExporter(exportDirectory, { staging, options ->
            val request = SafRequests.createExport(resolver, raw, sidecar, staging, options, workflow.value)
            val result = try {
                await(client.exportImage(request, EXPORT_TIMEOUT_MILLIS))
            } finally {
                SafRequests.close(request)
            }
            if (result.outcome == EngineOutcome.SUCCESS) EngineExport.Done(result.outputName ?: "")
            else EngineExport.Failed(EngineOutcome.text(result.outcome, result.message))
        }, writer)
        viewModelScope.launch {
            val text = withContext(Dispatchers.IO) {
                try {
                    val changedAt = sidecar?.let(writer::lastModified) ?: writer.lastModified(raw) ?: 0L
                    exporter.export(settings, changedAt)
                } catch (e: Exception) {
                    "Export failed: ${e.message}"
                }
            }
            message = "${photo.raw.name}: $text"
            exporting = false
            reloadListing()
        }
    }

    private fun engineFor(photo: PhotoItem, chosen: Workflow = photoWorkflow): AndroidSidecarEngine {
        val app = getApplication<Application>()
        return AndroidSidecarEngine(client, app.contentResolver, Uri.parse(photo.raw.uri), File(app.cacheDir, "sidecar-save"), chosen.value)
    }

    /**
     * The photo's [PhotoItem.key] (RAW URI, or the sidecar URI for a duplicate) is the engine's session key: while
     * it and the sidecar stay the same, the engine keeps the photo open and reprocesses only from the first
     * changed module.
     */
    private suspend fun render(photo: PhotoItem, m: DarkroomModel, edits: List<SidecarEdit>, filmicMask: String? = null): DarkroomPreview {
        val app = getApplication<Application>()
        val started = System.nanoTime()
        // Own files per render: a render the UI stopped waiting for may still be writing its files.
        val previewFile = File.createTempFile("preview", ".png", previewDirectory)
        // Always render from the session's baseline bytes (a private copy): a selected older history step changes
        // them, and the engine's session reuse notices the new bytes and reopens the photo.
        val baselineFile = File.createTempFile("baseline", ".xmp", previewDirectory)
        baselineFile.writeBytes(m.session.baseline.bytes)
        val sidecarUri = Uri.fromFile(baselineFile)
        val request = try {
            SafRequests.create(
                app.contentResolver, Uri.parse(photo.raw.uri), sidecarUri, Uri.fromFile(previewFile), PREVIEW_MAX_DIMENSION, edits,
                sessionKey = photo.key, workflow = photoWorkflow.value,
                maskOperation = filmicMask?.let { DarkroomModel.FILMIC }, maskPriority = filmicMask?.let { m.instanceOf(it) } ?: 0,
                highlightMask = filmicMask != null,
            )
        } catch (e: Exception) {
            baselineFile.delete()
            previewFile.delete()
            return DarkroomPreview.Failed("Cannot open the photo: ${e.message}")
        }
        try {
            val result = await(client.render(request))
            if (result.outcome != EngineOutcome.SUCCESS) return DarkroomPreview.Failed(EngineOutcome.text(result.outcome, result.message))
            // protocol 11: adopt the engine's blending-capable operations (IOP_FLAGS_SUPPORTS_BLENDING),
            // which drive the mask buttons; null on an older engine keeps the hardcoded fallback
            result.blendingOperations?.let { ops ->
                m.blendingOps = ops.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            }
            // protocol 23: once per photo, what the raw modules' GUIs show (sensor, profiles); after this preview
            if (!m.imageOptionsRequested) {
                m.imageOptionsRequested = true
                viewModelScope.launch { fetchImageOptions(m) }
                // rotate and perspective absent from the history: its EXIF focal length and crop factor, like desktop
                if (m.wantsAshiftDefaults()) viewModelScope.launch {
                    val defaults = fetchModuleDefaults(m, "ashift")
                    val adopted = defaults != null && model === m && m.adoptAshiftDefaults(defaults)
                    Diagnostics.record("ashift-defaults", if (defaults == null) "no engine answer" else "adopted=$adopted " +
                        "f=${ModuleLayouts.read(ModuleLayouts.ASHIFT_F_LENGTH, defaults)} crop=${ModuleLayouts.read(ModuleLayouts.ASHIFT_CROP_FACTOR, defaults)}")
                    if (adopted) showPanels(m)
                }
            }
            val bitmap = BitmapFactory.decodeFile(previewFile.path) ?: return DarkroomPreview.Failed("The engine wrote no readable preview")
            // the 1:1 width of what this preview shows (a crop changes it); mask previews return none
            val fullWidth = fullWidthOf(result)
            // the darkroom preview is also the mask and graduated density editors' photo; the rotate and perspective
            // editors open on such renders of their own edits
            if (filmicMask == null) registerEditorRender(bitmap, EditorRender(edits, m.session.baseline.bytes, null, 0, fullWidth))
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            return DarkroomPreview.Ready(bitmap, (System.nanoTime() - started) / 1_000_000, Scopes.of(pixels, bitmap.width, bitmap.height), fullWidth)
        } finally {
            SafRequests.close(request)
            baselineFile.delete()
            previewFile.delete()
        }
    }

    /**
     * The zoomed view's render of [want] (protocol 19) in the same engine session as the preview, so only modules
     * from a changed one on are recomputed; null when it failed.
     */
    private suspend fun renderRegion(
        photo: PhotoItem, baseline: ByteArray, edits: List<SidecarEdit>, want: ZoomDetail.Request,
        focusOperation: String? = null, focusPriority: Int = 0,
    ): ZoomedView? {
        val app = getApplication<Application>()
        val regionFile = File.createTempFile("zoomed", ".png", previewDirectory)
        val baselineFile = File.createTempFile("baseline", ".xmp", previewDirectory)
        baselineFile.writeBytes(baseline)
        val request = try {
            SafRequests.create(
                app.contentResolver, Uri.parse(photo.raw.uri), Uri.fromFile(baselineFile), Uri.fromFile(regionFile),
                PREVIEW_MAX_DIMENSION, edits, sessionKey = photo.key, workflow = photoWorkflow.value,
                regionRect = want.rect, regionWidth = want.width,
                focusOperation = focusOperation, focusPriority = focusPriority,
            )
        } catch (e: Exception) {
            baselineFile.delete()
            regionFile.delete()
            return null
        }
        try {
            val result = await(client.render(request))
            if (result.outcome != EngineOutcome.SUCCESS) return null
            val bitmap = BitmapFactory.decodeFile(regionFile.path) ?: return null
            val rendered = ZoomDetail.Rendered.of(result.regionRect, bitmap.width, bitmap.height) ?: return null
            return ZoomedView(bitmap, rendered, edits, baseline)
        } finally {
            SafRequests.close(request)
            baselineFile.delete()
            regionFile.delete()
        }
    }

    /** A preview result's 1:1 width (protocol 20, EngineResult.fullSize); infinite when the engine returned none. */
    private fun fullWidthOf(result: EngineResult): Float =
        result.fullSize?.takeIf { it.size == 2 && it[0].isFinite() && it[0] > 0f }?.get(0) ?: Float.POSITIVE_INFINITY

    /**
     * Cancelling only stops waiting: the engine finishes the request (the client's timeout still applies), because
     * cancelling it would end the engine process and its open photo.
     */
    private suspend fun await(future: CompletableFuture<EngineResult>): EngineResult =
        suspendCancellableCoroutine { continuation ->
            future.whenComplete { result, _ -> if (result != null && continuation.isActive) continuation.resume(result) }
        }

    override fun onCleared() {
        scheduler.stop()
        client.close()
        clearSnapshots()
        previewDirectory.deleteRecursively()
        exportDirectory.deleteRecursively()
    }

    private companion object {
        const val PREVIEW_MAX_DIMENSION = 1024
        /** The zoomed view waits this long after the last pinch or pan before it renders (desktop: on gesture end). */
        const val ZOOM_SETTLE_MILLIS = 200L
        const val ZOOM_POLL_MILLIS = 50L
        /** Lighttable renders are stored at the tile size, so render no larger than that plus headroom. */
        const val THUMBNAIL_RENDER_MAX_DIMENSION = 512
        /** How often a waiting Lighttable render checks whether the Darkroom has closed. */
        const val THUMBNAIL_RENDER_PAUSE_MS = 300L
        /** An embedded preview only stages the file and reads its metadata. */
        const val EMBEDDED_PREVIEW_TIMEOUT_MILLIS = 60_000L
        /** Full-size exports with high quality resampling take far longer than previews. */
        const val EXPORT_TIMEOUT_MILLIS = 15 * 60 * 1000L
    }
}

/**
 * Shows the soft memory limit's warning ([MemoryLimit.SOFT]) as a long toast on the main thread. The Lighttable and
 * Darkroom message line is replaced by the next render's status, which would hide the warning at once.
 */
internal fun showMemoryWarning(app: Application, text: String) {
    android.os.Handler(android.os.Looper.getMainLooper()).post { android.widget.Toast.makeText(app, text, android.widget.Toast.LENGTH_LONG).show() }
}

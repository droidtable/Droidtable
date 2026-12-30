// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.IconToggleButtonColors
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.RadioButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import droidtable.R
import droidtable.settings.SliderStyle
import droidtable.storage.ColorHarmonizerMath
import droidtable.storage.ColorLabel
import droidtable.storage.ModuleLayouts
import droidtable.storage.ModulePresets
import droidtable.storage.OrientationAction
import droidtable.storage.PasteMode
import droidtable.storage.PhotoItem
import droidtable.storage.PhotoLabels
import droidtable.storage.PhotoFolder
import droidtable.diagnostics.Diagnostics

/**
 * Lighttable and Darkroom (Step 5.0). Lighttable and Darkroom are separate screens on every screen size; the window
 * width ([LayoutMode]) only changes the Darkroom's own layout. A tablet shows no side-by-side list (owner, 2026-12-21).
 */
@Composable
fun DroidtableApp(model: DarkroomViewModel) {
    val mode = LayoutMode.forWidth(LocalConfiguration.current.screenWidthDp)
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { it?.let(model::chooseFolder) }
    // the "Open with" folder grant: the picker opens pre-seeded at the photo's parent tree (EXTRA_INITIAL_URI)
    val grantTree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { model.onTreeGrantResult(it) }
    LaunchedEffect(model.pendingTreeGrant) {
        model.pendingTreeGrant?.let { grantTree.launch(it.tree) }
    }
    // the calibrated display backlight: the check view's draft while it is open, otherwise the persisted level
    ApplyWindowBacklight(if (model.backlightCheck) model.backlightDraft else model.displayBacklight)
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.safeDrawingPadding()) {
            when {
                model.backlightCheck -> BacklightCheckScreen(model)
                model.aboutOpen -> AboutScreen(model::closeAbout)
                model.cropEditing != null -> CropEditorScreen(model)
                model.rotateEditing != null -> RotateEditorScreen(model)
                model.perspectiveEditing != null -> PerspectiveEditorScreen(model)
                model.autoPick != null -> AutoPickEditorScreen(model)
                model.vignetteEditing != null -> VignetteEditorScreen(model)
                model.maskEditing != null -> MaskEditorScreen(model)
                model.retouchEditing != null -> RetouchEditorScreen(model)
                model.graduatedndEditing != null -> GraduatedndEditorScreen(model)
                model.denoiseEditing != null -> DenoiseEditorScreen(model)
                model.current != null -> {
                    BackHandler { model.requestClose() }
                    Darkroom(model, mode)
                    if (model.leavePrompt) LeaveDialog(
                        saving = model.busy, onSave = model::leaveWithSaving, onDiscard = model::leaveWithoutSaving,
                        onStay = model::stayInDarkroom,
                    )
                }
                else -> Lighttable(model, onChooseFolder = { model.prepareFolderPick(); pickFolder.launch(null) }, Modifier.fillMaxSize())
            }
        }
    }
}

@Composable
fun Lighttable(model: DarkroomViewModel, onChooseFolder: () -> Unit, modifier: Modifier = Modifier) {
    val appContext = LocalContext.current
    var filterOpen by remember { mutableStateOf(false) }
    // re-check the phone's blue light filter when the Lighttable is composed and when the app resumes; list the
    // folder again on resume too, so sidecars changed outside the app (desktop, sync) get fresh thumbnails
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                model.refreshDisplayFilter()
                model.refresh()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        model.refreshDisplayFilter()
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    Column(modifier) {
        LighttableMenuBar(model, onFilter = { filterOpen = true })
        model.displayFilterWarning?.let { warning ->
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    painterResource(R.drawable.ic_stop), "Warning",
                    tint = Color(0xFFFFB300), modifier = Modifier.size(18.dp).padding(end = 8.dp),
                )
                Text(warning, color = Color(0xFFFFB300), style = MaterialTheme.typography.bodySmall)
            }
        }
        HorizontalDivider()
        LighttableContent(model, onChooseFolder, Modifier.weight(1f).padding(16.dp))
    }
    model.exportTarget?.let { photo ->
        ExportDialog(
            photo.raw.name, model.exportSettings, onChange = model::updateExportSettings,
            onExport = model::export, onDismiss = model::dismissExport,
        )
    }
    if (model.settingsOpen) SettingsDialog(
        model.workflow, model::chooseWorkflow,
        onCheckBacklight = { model.dismissSettings(); model.openBacklightCheck() },
        onAbout = model::openAbout,
        onShareDiagnostics = { Diagnostics.share(appContext) },
        brushPressure = model.brushPressure, onBrushPressure = model::chooseBrushPressure,
        brushSmoothing = model.brushSmoothing, onBrushSmoothing = model::chooseBrushSmoothing,
        memoryLimit = model.memoryLimit, onMemoryLimit = model::chooseMemoryLimit,
        sliderStyle = model.sliderStyle, onSliderStyle = model::chooseSliderStyle,
        onDismiss = model::dismissSettings,
    )
    if (filterOpen) LighttableFilterDialog(model.lighttableFilter, model.ratingCounts, model::updateLighttableFilter) { filterOpen = false }
    model.deleteEditTarget?.let { photo ->
        AlertDialog(
            onDismissRequest = model::dismissDeleteEdit,
            title = { Text("Delete edit") },
            text = { Text("Delete ${photo.sidecarName}? The edits cannot be restored.") },
            confirmButton = {
                TextButton(onClick = { model.deleteEdit(photo) }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = model::dismissDeleteEdit) { Text("Cancel") }
            },
        )
    }
    model.pasteEditTarget?.let { photo ->
        AlertDialog(
            onDismissRequest = model::dismissPasteEdit,
            title = { Text("Paste edit") },
            text = {
                Column {
                    Text("Paste the edit copied from ${model.copiedEditSource?.displayName} onto ${photo.displayName}?")
                    Column(Modifier.selectableGroup()) {
                        PasteMode.entries.forEach { mode ->
                            Row(
                                Modifier.fillMaxWidth()
                                    .selectable(
                                        model.pasteMode == mode,
                                        role = Role.RadioButton,
                                        onClick = { model.pasteMode = mode },
                                    )
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(selected = model.pasteMode == mode, onClick = null)
                                Column(Modifier.padding(start = 12.dp)) {
                                    Text(
                                        if (mode == PasteMode.OVERWRITE) "Overwrite" else "Append",
                                        style = MaterialTheme.typography.bodyLarge,
                                    )
                                    Text(
                                        if (mode == PasteMode.OVERWRITE) "Replace ${photo.displayName}'s edit with the copied one"
                                        else "Merge the copied edit into ${photo.displayName}'s edit",
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { model.pasteEdit(photo, model.pasteMode) }) { Text("Paste") }
            },
            dismissButton = {
                TextButton(onClick = model::dismissPasteEdit) { Text("Cancel") }
            },
        )
    }
}

/** Asks what to do with unsaved edits when the Darkroom is about to close the photo. */
@Composable
private fun LeaveDialog(saving: Boolean, onSave: () -> Unit, onDiscard: () -> Unit, onStay: () -> Unit) {
    AlertDialog(
        onDismissRequest = onStay,
        title = { Text("Unsaved edits") },
        text = { Text("This photo has edits that are not saved to its sidecar yet.") },
        confirmButton = { TextButton(onClick = onSave, enabled = !saving) { Text("Save") } },
        dismissButton = {
            Row {
                TextButton(onClick = onDiscard) { Text("Discard") }
                TextButton(onClick = onStay) { Text("Cancel") }
            }
        },
    )
}

/** Top bar of the Lighttable, like the Darkroom's: the title on the left, the settings on the right. */
@Composable
private fun LighttableMenuBar(model: DarkroomViewModel, onFilter: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 2.dp, bottom = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Lighttable", style = MaterialTheme.typography.titleLarge)
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onFilter) { Text("Filter") }
            IconButton(model::showSettings) { Icon(painterResource(R.drawable.ic_settings), "Settings") }
        }
    }
}

@Composable
private fun LighttableContent(model: DarkroomViewModel, onChooseFolder: () -> Unit, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(onChooseFolder, Modifier.fillMaxWidth()) { Text(model.folderName?.let { "Folder: $it" } ?: "Choose photo folder") }
        model.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        if (model.exporting) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (model.folderName != null && model.photos.isEmpty()) {
            Text("No images match the current filter.", style = MaterialTheme.typography.bodyMedium)
        }
        LazyVerticalGrid(
            GridCells.Adaptive(112.dp), Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(model.photos, key = { it.key }) { photo ->
                PhotoTile(model, photo, selected = model.current?.key == photo.key) { model.open(photo) }
            }
        }
    }
}

/** Tap opens the photo; a long press opens its menu (darktable's lighttable actions). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PhotoTile(model: DarkroomViewModel, photo: PhotoItem, selected: Boolean, onClick: () -> Unit) {
    val thumbnail by produceState<Bitmap?>(null, photo.thumbnailKey, model.thumbnailRevision) {
        // the view model picks the source image or a render and starts the render a tile still needs (issue #5)
        value = model.thumbnail(photo)
    }
    val border = if (selected) BorderStroke(3.dp, MaterialTheme.colorScheme.primary) else null
    var menu by remember { mutableStateOf(false) }
    val labels = model.labelsOf(photo)
    Box {
        Card(Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = { menu = true }), border = border) {
            Box(Modifier.fillMaxWidth().aspectRatio(1f), contentAlignment = Alignment.Center) {
                thumbnail?.let { Image(it.asImageBitmap(), photo.raw.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                    ?: Text(if (PhotoFolder.isRaw(photo.raw.name)) "RAW" else photo.raw.name.substringAfterLast('.').uppercase(), style = MaterialTheme.typography.labelMedium)
                // rating and color labels over the image's bottom edge, like darktable's thumbnail overlays (issue #6)
                val badge = ratingBadge(labels.rating)
                if (badge.isNotEmpty() || labels.colors.isNotEmpty()) Row(
                    Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Color(0x99000000)).padding(horizontal = 4.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(badge, color = if (labels.rejected) Color(0xFFFF5252) else Color(0xFFFFD54F), style = MaterialTheme.typography.labelSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        ColorLabel.entries.filter { it in labels.colors }.forEach { ColorDot(it, 9.dp) }
                    }
                }
            }
            Row(Modifier.padding(horizontal = 6.dp, vertical = 4.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(photo.displayName, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall)
                Text(if (photo.sidecar != null) "XMP" else "", style = MaterialTheme.typography.labelSmall)
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            // rating and color labels stay in the open menu, so both can be set with one long press (issue #6)
            Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton({ model.tapRating(photo, PhotoLabels.REJECTED) }, enabled = !model.busy) {
                    Text("✕", color = if (labels.rejected) Color(0xFFFF5252) else LocalContentColor.current)
                }
                (1..5).forEach { stars ->
                    IconButton({ model.tapRating(photo, stars) }, Modifier.size(36.dp), enabled = !model.busy) {
                        Text(if (stars <= labels.rating) "★" else "☆", style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
            Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ColorLabel.entries.forEach { color ->
                    val on = color in labels.colors
                    Box(
                        Modifier.size(32.dp).clickable(enabled = !model.busy) { model.toggleColor(photo, color) },
                        contentAlignment = Alignment.Center,
                    ) {
                        ColorDot(color, if (on) 24.dp else 14.dp)
                        if (on) Text("✓", color = Color.Black, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text("Duplicate image") },
                enabled = !model.busy,
                onClick = {
                    menu = false
                    model.duplicate(photo, DarkroomViewModel.DuplicateMode.IMAGE)
                },
            )
            DropdownMenuItem(
                text = { Text("Duplicate original") },
                enabled = !model.busy,
                onClick = {
                    menu = false
                    model.duplicate(photo, DarkroomViewModel.DuplicateMode.ORIGINAL)
                },
            )
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text("Copy edit") },
                enabled = photo.sidecar != null && !model.busy,
                onClick = {
                    menu = false
                    model.copyEdit(photo)
                },
            )
            DropdownMenuItem(
                text = { Text("Paste edit") },
                enabled = model.hasCopiedEdit && photo.key != model.copiedEditSourceKey && !model.busy,
                onClick = {
                    menu = false
                    model.confirmPasteEdit(photo)
                },
            )
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text("Export…") },
                enabled = !model.exporting,
                onClick = {
                    menu = false
                    model.showExport(photo)
                },
            )
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text("Delete edit") },
                enabled = photo.sidecar != null && !model.busy,
                onClick = {
                    menu = false
                    model.confirmDeleteEdit(photo)
                },
            )
        }
    }
}

@Composable
fun Darkroom(model: DarkroomViewModel, mode: LayoutMode) {
    val sideBySide = mode != LayoutMode.COMPACT || LocalConfiguration.current.screenWidthDp > LocalConfiguration.current.screenHeightDp
    val panels = model.darkroomPanels
    val image: @Composable (Modifier) -> Unit = { modifier -> PreviewArea(model, modifier) }
    val controls: @Composable (Modifier) -> Unit = { modifier -> ControlPanel(model, modifier) }
    val historyPanel: @Composable (Modifier) -> Unit = { modifier -> HistoryPanel(model, modifier) }
    if (sideBySide) {
        // landscape: the menu bar is a vertical strip on the right edge; the scopes panel stays in the modules column
        Row(Modifier.fillMaxSize()) {
            Column(Modifier.weight(1f).fillMaxHeight()) {
                model.labelEditorPanel?.let { id ->
                    val panel = model.panels.firstOrNull { it.id == id }
                    if (panel != null) LabelDialog(
                        panel, model.labelOf(panel.operation, panel.instance),
                        onSet = { model.renameInstance(id, it) }, onDismiss = model::closeLabelEditor,
                    )
                }
                model.message?.let { Text(it, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), style = MaterialTheme.typography.bodyMedium) }
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    image(Modifier.weight(1f).fillMaxHeight())
                    if (panels.modules || panels.history || panels.histogram) {
                        Column(Modifier.width(LayoutMode.controlColumnWidthDp(mode).dp).fillMaxHeight()) {
                            if (panels.modules) controls(Modifier.weight(1f).fillMaxWidth())
                            else if (panels.history) historyPanel(Modifier.weight(1f).fillMaxWidth())
                            if (panels.histogram) {
                                if (panels.modules || panels.history) HorizontalDivider()
                                HistogramPanel(
                                    model, model.preview, panels.scope, model::nextScope,
                                    Modifier.fillMaxWidth().height(scopePanelHeightDp(sideBySide = true).dp),
                                )
                            }
                        }
                    }
                }
            }
            VerticalDivider()
            DarkroomSideMenuBar(model)
        }
    } else {
        Column(Modifier.fillMaxSize()) {
            DarkroomMenuBar(model)
            model.labelEditorPanel?.let { id ->
                val panel = model.panels.firstOrNull { it.id == id }
                if (panel != null) LabelDialog(
                    panel, model.labelOf(panel.operation, panel.instance),
                    onSet = { model.renameInstance(id, it) }, onDismiss = model::closeLabelEditor,
                )
            }
            HorizontalDivider()
            model.message?.let { Text(it, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), style = MaterialTheme.typography.bodyMedium) }
            Column(Modifier.weight(1f).fillMaxWidth()) {
                image(Modifier.weight(1f).fillMaxWidth())
                if (panels.modules || panels.history) {
                    HorizontalDivider()
                    if (panels.modules) controls(Modifier.weight(1.3f).fillMaxWidth())
                    else historyPanel(Modifier.weight(1.3f).fillMaxWidth())
                }
                if (panels.histogram) {
                    HorizontalDivider()
                    HistogramPanel(
                        model, model.preview, panels.scope, model::nextScope,
                        Modifier.fillMaxWidth().height(scopePanelHeightDp(sideBySide = false).dp),
                    )
                }
            }
        }
    }
}

/** Top bar of the Darkroom: the history switch on the left; save, the histogram and the module panel on the right. */
@Composable
private fun DarkroomMenuBar(model: DarkroomViewModel) {
    val panels = model.darkroomPanels
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MenuToggle(R.drawable.ic_history, "History", panels.history, model::toggleHistory)
            SnapshotMenuButton(model)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(model::save, enabled = !model.busy && model.canSave) {
                Icon(painterResource(R.drawable.ic_save), if (model.createsSidecar) "Create XMP" else "Save XMP")
            }
            MenuToggle(R.drawable.ic_histogram, "Histogram", panels.histogram, model::toggleHistogram)
            MenuToggle(R.drawable.ic_modules, "Modules", panels.modules, model::toggleModules)
        }
    }
}

/**
 * Right-side bar of the Darkroom in landscape: save, the histogram and the module panel on top, the history switch
 * at the bottom.
 */
@Composable
private fun DarkroomSideMenuBar(model: DarkroomViewModel) {
    val panels = model.darkroomPanels
    Column(
        Modifier.width(LayoutMode.MENU_BAR_DP.dp).fillMaxHeight().padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        IconButton(model::save, enabled = !model.busy && model.canSave) {
            Icon(painterResource(R.drawable.ic_save), if (model.createsSidecar) "Create XMP" else "Save XMP")
        }
        MenuToggle(R.drawable.ic_histogram, "Histogram", panels.histogram, model::toggleHistogram)
        MenuToggle(R.drawable.ic_modules, "Modules", panels.modules, model::toggleModules)
        Spacer(Modifier.weight(1f))
        SnapshotMenuButton(model)
        MenuToggle(R.drawable.ic_history, "History", panels.history, model::toggleHistory)
    }
}

/** Returns [this] with a transparent unchecked container, so only the selected (checked) state shows a background. */
internal fun IconToggleButtonColors.withTransparentUncheckedContainer(): IconToggleButtonColors =
    copy(containerColor = Color.Transparent)

/**
 * Colors of the menubar and module-group toggles: no background while unchecked, the default filled-tonal
 * background when checked.
 */
@Composable
private fun toggleButtonColors() =
    IconButtonDefaults.filledTonalIconToggleButtonColors().withTransparentUncheckedContainer()

@Composable
private fun MenuToggle(icon: Int, label: String, on: Boolean, onClick: () -> Unit) {
    FilledTonalIconToggleButton(
        checked = on, onCheckedChange = { onClick() },
        colors = toggleButtonColors(),
        modifier = Modifier.semantics { stateDescription = if (on) "shown" else "hidden" },
    ) { Icon(painterResource(icon), label) }
}

/**
 * The snapshot menu button, next to the histogram toggle in both menu bars (docs/snapshot-comparison.md,
 * decided 2026-11-24). Filled while a snapshot is active (compared). The menu lists "Take snapshot" and,
 * newest first, one toggle row per snapshot: tapping a row selects it for the split comparison (tapping
 * the active one deselects it), and the down-arrow at the row's right rolls the edits back to it.
 */
@Composable
private fun SnapshotMenuButton(model: DarkroomViewModel) {
    var menu by remember { mutableStateOf(false) }
    Box {
        if (model.comparingId != null) {
            FilledTonalIconButton(onClick = { menu = true }, enabled = model.current != null) {
                Icon(painterResource(R.drawable.ic_snapshot), "Snapshots")
            }
        } else {
            IconButton(onClick = { menu = true }, enabled = model.current != null) {
                Icon(painterResource(R.drawable.ic_snapshot), "Snapshots")
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(
                text = { Text("Take snapshot") },
                enabled = model.canTakeSnapshot,
                onClick = { menu = false; model.takeSnapshot() },
            )
            if (model.snapshots.isNotEmpty()) {
                HorizontalDivider()
                model.snapshots.asReversed().forEach { snap ->
                    val label = remember(snap.id, snap.takenAtMillis) {
                        "Snapshot ${snap.id}, " + java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
                            .format(java.util.Date(snap.takenAtMillis))
                    }
                    DropdownMenuItem(
                        text = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (model.comparingId == snap.id) Icon(painterResource(R.drawable.ic_check), "active", Modifier.size(18.dp))
                                else Spacer(Modifier.size(18.dp))
                                Text(label, Modifier.padding(start = 6.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                // this button's own clickable consumes its taps, so it rolls back instead of toggling the row
                                IconButton(
                                    onClick = { menu = false; model.rollbackToSnapshot(snap.id) },
                                    enabled = model.canRollback(snap.id),
                                    modifier = Modifier.size(32.dp),
                                ) { Icon(painterResource(R.drawable.ic_arrow_down), "Roll back to snapshot ${snap.id}") }
                            }
                        },
                        onClick = { menu = false; model.toggleCompare(snap.id) },
                    )
                }
            }
        }
    }
}

/** The scope panel; a tap cycles histogram, waveform and the two vectorscopes. */
@Composable
private fun HistogramPanel(model: DarkroomViewModel, preview: DarkroomPreview, scope: ScopeMode, onTap: () -> Unit, modifier: Modifier) {
    Box(
        modifier
            .clickable(onClickLabel = "show ${scope.next().label}", onClick = onTap)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (preview is DarkroomPreview.Ready) {
            val scopes = preview.scopes
            when (scope) {
                ScopeMode.HISTOGRAM -> HistogramView(scopes.histogram, Modifier.fillMaxSize())
                ScopeMode.WAVEFORM -> WaveformView(scopes.waveform, Modifier.fillMaxSize())
                ScopeMode.VECTORSCOPE -> VectorscopeView(scopes.vectorscope, Modifier.fillMaxSize())
                ScopeMode.VECTORSCOPE_RYB -> VectorscopeRybView(scopes.vectorscopeRyb, model, Modifier.fillMaxSize())
            }
            Text(
                scope.label, Modifier.align(Alignment.TopStart).padding(4.dp),
                color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.labelSmall,
            )
        } else Text("No ${scope.label.lowercase()} yet.", style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun rememberScopeBitmap(image: ScopeImage): ImageBitmap = remember(image) {
    Bitmap.createBitmap(image.argb, image.width, image.height, Bitmap.Config.ARGB_8888).asImageBitmap()
}

/** Stretched over the whole panel: x follows the image columns, y the value. */
@Composable
private fun WaveformView(image: ScopeImage, modifier: Modifier) {
    val bitmap = rememberScopeBitmap(image)
    Canvas(modifier.semantics { contentDescription = "RGB waveform of the preview" }) {
        drawImage(bitmap, dstSize = IntSize(size.width.toInt(), size.height.toInt()), filterQuality = FilterQuality.Low)
        val guide = Color.White.copy(alpha = 0.15f)
        for (i in 1..3) drawLine(guide, Offset(0f, size.height * i / 4), Offset(size.width, size.height * i / 4))
    }
}

/** A centred square with a crosshair and a ring at half the range; neutral colours sit in the centre. */
@Composable
private fun VectorscopeView(image: ScopeImage, modifier: Modifier) {
    val bitmap = rememberScopeBitmap(image)
    Canvas(modifier.semantics { contentDescription = "Vectorscope of the preview" }) {
        drawRect(Color.Black)
        val side = minOf(size.width, size.height)
        val left = (size.width - side) / 2
        val top = (size.height - side) / 2
        drawImage(
            bitmap, dstOffset = IntOffset(left.toInt(), top.toInt()), dstSize = IntSize(side.toInt(), side.toInt()),
            filterQuality = FilterQuality.Low,
        )
        val guide = Color.White.copy(alpha = 0.2f)
        val centre = Offset(left + side / 2, top + side / 2)
        drawLine(guide, Offset(left, centre.y), Offset(left + side, centre.y))
        drawLine(guide, Offset(centre.x, top), Offset(centre.x, top + side))
        drawCircle(guide, side / 4, centre, style = Stroke(1f))
    }
}

/**
 * The RYB vectorscope with the color harmonizer's harmony guide: node lines from the centre to the rim and node
 * dots on the rim, like desktop's vectorscope overlay. Dragging on the wheel sets the anchor hue (named rules) or
 * the nearest node's hue (custom rule), committed on release; the module card's sliders follow, like desktop's
 * two-way sync.
 */
@Composable
private fun VectorscopeRybView(image: ScopeImage, model: DarkroomViewModel, modifier: Modifier) {
    val bitmap = rememberScopeBitmap(image)
    val panel = model.panels.firstOrNull { it.operation == "colorharmonizer" && it.id == DarkroomModel.COLOR_HARMONIZER }
        ?: model.panels.firstOrNull { it.operation == "colorharmonizer" }
    val guide = remember(panel?.sliders?.map { it.value }, panel?.id) {
        panel?.let {
            val rule = Math.round(it.sliders.first { s -> s.field == ModuleLayouts.CH_RULE }.value)
            val anchor = it.sliders.first { s -> s.field == ModuleLayouts.CH_ANCHOR }.value
            val numNodes = Math.round(it.sliders.first { s -> s.field == ModuleLayouts.CH_NUM_NODES }.value)
            val custom = ModuleLayouts.CH_CUSTOM_HUE.map { f -> it.sliders.first { s -> s.field == f }.value }
            ColorHarmonizerGeometry.guideAngles(rule, anchor, custom, numNodes)
        }
    }
    var dragAngle by remember { mutableStateOf<Float?>(null) }
    Canvas(
        modifier.semantics { contentDescription = "RYB vectorscope of the preview" }.pointerInput(panel?.id) {
            detectDragGestures(onDragEnd = {
                val deg = dragAngle
                dragAngle = null
                val p = panel ?: return@detectDragGestures
                if (deg == null) return@detectDragGestures
                val rule = Math.round(p.sliders.first { s -> s.field == ModuleLayouts.CH_RULE }.value)
                val angles = guide ?: emptyList()
                val nearest = angles.withIndex().minByOrNull { (_, a) ->
                    val d = kotlin.math.abs(a - deg) % 360f
                    minOf(d, 360f - d)
                }
                if (rule == ColorHarmonizerMath.RULE_CUSTOM && nearest != null &&
                    minOf(kotlin.math.abs(nearest.value - deg) % 360f, 360f - kotlin.math.abs(nearest.value - deg) % 360f) < 15f
                ) {
                    model.setSlider(ModuleLayouts.CH_CUSTOM_HUE[nearest.index].id, deg, p.instance)
                } else if (rule != ColorHarmonizerMath.RULE_CUSTOM) {
                    model.setSlider(ModuleLayouts.CH_ANCHOR.id, deg, p.instance)
                }
            }) { change, _ ->
                change.consume()
                val cx = size.width / 2
                val cy = size.height / 2
                var ang = kotlin.math.atan2(-(change.position.y - cy), change.position.x - cx) / (2.0 * kotlin.math.PI) * 360.0
                if (ang < 0) ang += 360.0
                dragAngle = ang.toFloat()
            }
        },
    ) {
        drawRect(Color.Black)
        val side = minOf(size.width, size.height)
        val left = (size.width - side) / 2
        val top = (size.height - side) / 2
        drawImage(
            bitmap, dstOffset = IntOffset(left.toInt(), top.toInt()), dstSize = IntSize(side.toInt(), side.toInt()),
            filterQuality = FilterQuality.Low,
        )
        val guideColor = Color.White.copy(alpha = 0.55f)
        val centre = Offset(left + side / 2, top + side / 2)
        drawLine(guideColor, Offset(left, centre.y), Offset(left + side, centre.y))
        drawLine(guideColor, Offset(centre.x, top), Offset(centre.x, top + side))
        drawCircle(guideColor, side / 4, centre, style = Stroke(1f))
        // the harmony guide: a line and a dot per node (the dragged angle while dragging)
        val shown = dragAngle?.let { listOf(it) } ?: guide
        shown?.forEach { deg ->
            val a = deg / 360.0 * 2.0 * kotlin.math.PI
            val rim = Offset(centre.x + (side / 2 - 2) * kotlin.math.cos(a).toFloat(), centre.y - (side / 2 - 2) * kotlin.math.sin(a).toFloat())
            drawLine(guideColor, centre, rim, strokeWidth = 1.5f)
            drawCircle(Color.White, 4f, rim)
        }
    }
}

/** Red, green and blue as translucent filled curves; the heights come from [Histogram.heights]. */
@Composable
private fun HistogramView(histogram: Histogram, modifier: Modifier) {
    val channels = remember(histogram) {
        listOf(
            Color(0xFFE53935) to histogram.heights(Histogram.Channel.RED),
            Color(0xFF43A047) to histogram.heights(Histogram.Channel.GREEN),
            Color(0xFF1E88E5) to histogram.heights(Histogram.Channel.BLUE),
        )
    }
    Canvas(modifier.semantics { contentDescription = "RGB histogram of the preview" }) {
        // dark, so the additive channel blend reads as in darktable: overlaps turn grey/white
        drawRect(Color(0xFF202020))
        val step = size.width / (histogram.bins - 1).coerceAtLeast(1)
        channels.forEach { (color, heights) ->
            val path = Path().apply {
                moveTo(0f, size.height)
                heights.forEachIndexed { i, h -> lineTo(i * step, size.height * (1f - h)) }
                lineTo(size.width, size.height)
                close()
            }
            drawPath(path, color.copy(alpha = 0.45f), blendMode = BlendMode.Plus)
        }
    }
}

@Composable
private fun PreviewArea(model: DarkroomViewModel, modifier: Modifier) {
    Box(modifier.padding(8.dp), contentAlignment = Alignment.Center) {
        when (val p = model.preview) {
            DarkroomPreview.None -> Text(if (model.busy) "Opening ${model.current?.raw?.name}..." else "No preview yet.")
            DarkroomPreview.Rendering -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator()
                Text("Rendering preview...", Modifier.padding(top = 8.dp))
            }
            is DarkroomPreview.Ready -> {
                // zoom and pan belong to the open photo; a new preview of the same photo keeps them
                var transform by remember(model.current?.raw?.uri) { mutableStateOf(ViewTransform()) }
                // a selected snapshot shows the split comparison instead of the plain preview
                val compare = model.comparingId?.let { id -> model.snapshotBitmap(id)?.let { bmp -> id to bmp } }
                BackHandler(enabled = compare != null) { model.exitCompare() }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    var viewSize by remember { mutableStateOf(IntSize.Zero) }
                    if (compare != null) {
                        // entering/switching a comparison restarts the divider on the left at the middle
                        var side by remember(compare.first, model.current?.raw?.uri) { mutableStateOf(SnapshotSide.LEFT) }
                        var fraction by remember(compare.first, model.current?.raw?.uri) { mutableStateOf(0.5f) }
                        SplitComparisonView(
                            p.bitmap, compare.second, transform, { transform = it },
                            side, { side = it }, fraction, { fraction = it },
                            Modifier.weight(1f).fillMaxWidth().onSizeChanged { viewSize = it }, model.zoomMaxResolution,
                        )
                    } else {
                        ZoomableImage(
                            p.bitmap, transform, { transform = it }, Modifier.weight(1f).fillMaxWidth().onSizeChanged { viewSize = it },
                            // filmic's highlight mask replaces the image: no zoomed view of the photo over it
                            zoomed = model.zoomedView.takeIf { model.filmicMaskPanel == null },
                            maxResolution = model.zoomMaxResolution, onZoom = model::zoomChanged,
                        )
                    }
                    // the split comparison draws previews only: no zoomed view is wanted meanwhile
                    LaunchedEffect(compare != null) { if (compare != null) model.zoomChanged(null) }
                    // desktop's zoom label: percent of the image's pixels, measured against the fitted preview
                    val percent = ViewTransform.percent(
                        transform.scale, model.zoomMaxResolution,
                        ViewTransform.fit(viewSize.width.toFloat(), viewSize.height.toFloat(), p.bitmap.width, p.bitmap.height),
                    )
                    Text(
                        PreviewStatus.label(
                            model.rendering, model.zoomUpdating && compare == null, p.bitmap.width, p.bitmap.height,
                            p.millis, transform.zoomed, transform.panned, transform.scale, percent,
                        ),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
            is DarkroomPreview.Failed -> Text(p.message, color = MaterialTheme.colorScheme.error)
        }
    }
}

/**
 * The preview with pinch zoom, drag pan and double-tap; the math is in [ViewTransform]. While magnified it reports the
 * visible rectangle ([onZoom], [ZoomDetail.request]) and draws the [zoomed] render of it over the scaled preview, at
 * the place [ZoomDetail.placement] computes (desktop's full pipe over its preview). [maxResolution] is the image's 1:1
 * width: zooming stops at desktop's 1600 % of it and double-tap shows it at 100 % ([ViewTransform.maxScale]).
 */
@Composable
private fun ZoomableImage(
    bitmap: Bitmap, transform: ViewTransform, onTransform: (ViewTransform) -> Unit, modifier: Modifier,
    zoomed: ZoomedView? = null, maxResolution: Float = Float.POSITIVE_INFINITY,
    onZoom: (ZoomDetail.Request?) -> Unit = {},
) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    val current by rememberUpdatedState(transform)
    val zoom by rememberUpdatedState(onZoom)
    // the 1:1 width: the zoom limit (desktop's 1600 %) and double-tap's 100 % are measured against it
    val fullWidth by rememberUpdatedState(maxResolution)
    fun fit() = ViewTransform.fit(size.width.toFloat(), size.height.toFloat(), bitmap.width, bitmap.height)
    LaunchedEffect(transform, size, bitmap.width, bitmap.height, maxResolution) {
        zoom(ZoomDetail.request(transform, size.width.toFloat(), size.height.toFloat(), bitmap.width, bitmap.height, maxResolution))
    }
    Box(
        modifier
            .clipToBounds()
            .onSizeChanged { size = it }
            .pointerInput(bitmap.width, bitmap.height) {
                detectTransformGestures { centroid, pan, zoom, _ ->
                    val w = size.width.toFloat()
                    val h = size.height.toFloat()
                    val f = fit()
                    onTransform(current.zoomedBy(zoom, centroid.x, centroid.y, w, h, f, ViewTransform.maxScale(fullWidth, f)).pannedBy(pan.x, pan.y, w, h, f))
                }
            }
            .pointerInput(bitmap.width, bitmap.height) {
                detectTapGestures(onDoubleTap = { at ->
                    val f = fit()
                    onTransform(current.doubleTapped(at.x, at.y, size.width.toFloat(), size.height.toFloat(), f, ViewTransform.doubleTapScale(fullWidth, f)))
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        Image(
            bitmap.asImageBitmap(), "Preview",
            Modifier.fillMaxSize().graphicsLayer {
                scaleX = transform.scale
                scaleY = transform.scale
                translationX = transform.offsetX
                translationY = transform.offsetY
            },
            contentScale = ContentScale.Fit,
        )
        val place = zoomed?.let {
            ZoomDetail.placement(it.rendered, transform, size.width.toFloat(), size.height.toFloat(), bitmap.width, bitmap.height)
        }
        if (zoomed != null && place != null) {
            val image = remember(zoomed) { zoomed.bitmap.asImageBitmap() }
            Canvas(Modifier.fillMaxSize()) {
                translate(place[0], place[1]) {
                    scale(
                        (place[2] - place[0]) / image.width, (place[3] - place[1]) / image.height, pivot = Offset.Zero,
                    ) { drawImage(image) }
                }
            }
        }
    }
}

/**
 * The split comparison of the current preview [current] with a [snapshot]
 * (docs/snapshot-comparison.md, decided 2026-11-24): the snapshot is shown on [side] of the divider, the
 * current preview on the other side. Both images are drawn into ONE shared frame (the bounding box of
 * the two bitmaps, fitted into the view) with the SAME [transform], so pinch zoom, drag pan and
 * double-tap — the same gestures as [ZoomableImage] — move both sides simultaneously and aligned.
 * The divider is fixed in SCREEN space: zooming and panning move both images underneath it, and the
 * handle always stays on the visible line, so it can be dragged and tapped at any zoom level.
 * Dragging the divider handle moves it ([fraction] along its axis); tapping it rotates it 90°
 * ([SnapshotSide.next], cycling left → top → right → bottom → left). The comparison is left with the
 * back gesture or by deselecting the snapshot in the snapshot menu — there is no ✕ handle.
 */
@Composable
private fun SplitComparisonView(
    current: Bitmap, snapshot: Bitmap, transform: ViewTransform, onTransform: (ViewTransform) -> Unit,
    side: SnapshotSide, onSide: (SnapshotSide) -> Unit, fraction: Float, onFraction: (Float) -> Unit,
    modifier: Modifier, fullWidth: Float = Float.POSITIVE_INFINITY,
) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    val transformState by rememberUpdatedState(transform)
    val fullWidthState by rememberUpdatedState(fullWidth)
    val fractionState by rememberUpdatedState(fraction)
    val currentImage = remember(current) { current.asImageBitmap() }
    val snapshotImage = remember(snapshot) { snapshot.asImageBitmap() }
    val frameW = maxOf(current.width, snapshot.width)
    val frameH = maxOf(current.height, snapshot.height)
    fun fit() = ViewTransform.fit(size.width.toFloat(), size.height.toFloat(), frameW, frameH)
    // the frame in the current image's 1:1 pixels, so the limits match the Darkroom view's
    fun frameFullWidth() = fullWidthState * frameW / current.width
    Box(
        modifier
            .clipToBounds()
            .onSizeChanged { size = it }
            .pointerInput(frameW, frameH) {
                detectTransformGestures { centroid, pan, zoom, _ ->
                    val w = size.width.toFloat()
                    val h = size.height.toFloat()
                    val f = fit()
                    onTransform(transformState.zoomedBy(zoom, centroid.x, centroid.y, w, h, f, ViewTransform.maxScale(frameFullWidth(), f)).pannedBy(pan.x, pan.y, w, h, f))
                }
            }
            .pointerInput(frameW, frameH) {
                detectTapGestures(onDoubleTap = { at ->
                    val f = fit()
                    onTransform(transformState.doubleTapped(at.x, at.y, size.width.toFloat(), size.height.toFloat(), f, ViewTransform.doubleTapScale(frameFullWidth(), f)))
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val vw = size.width.toFloat()
            val vh = size.height.toFloat()
            if (vw <= 0f || vh <= 0f) return@Canvas
            val f = fit()
            val baseLeft = (vw - f.width) / 2
            val baseTop = (vh - f.height) / 2
            // The shared transform is applied MANUALLY (not via graphicsLayer) so that the divider,
            // its clipping and its touch handle stay fixed in SCREEN space at every zoom level: both
            // images move together under the line, and the line always sits on its handle.
            val cx = vw / 2
            val cy = vh / 2
            fun mapX(x: Float) = cx + (x - cx) * transform.scale + transform.offsetX
            fun mapY(y: Float) = cy + (y - cy) * transform.scale + transform.offsetY
            // each image keeps its aspect ratio inside the shared frame: never stretched
            fun drawFitted(image: ImageBitmap, clip: Rect) {
                val s = minOf(f.width / image.width, f.height / image.height)
                val dw = image.width * s
                val dh = image.height * s
                val l = baseLeft + (f.width - dw) / 2
                val t = baseTop + (f.height - dh) / 2
                val dst = Rect(mapX(l), mapY(t), mapX(l + dw), mapY(t + dh))
                clipRect(clip.left, clip.top, clip.right, clip.bottom) {
                    drawImage(
                        image,
                        dstOffset = IntOffset(dst.left.roundToInt(), dst.top.roundToInt()),
                        dstSize = IntSize(maxOf(1, (dst.right - dst.left).roundToInt()), maxOf(1, (dst.bottom - dst.top).roundToInt())),
                    )
                }
            }
            val split = if (side.verticalDivider) fraction * vw else fraction * vh
            val snapClip = when (side) {
                SnapshotSide.LEFT -> Rect(0f, 0f, split, vh)
                SnapshotSide.RIGHT -> Rect(split, 0f, vw, vh)
                SnapshotSide.TOP -> Rect(0f, 0f, vw, split)
                SnapshotSide.BOTTOM -> Rect(0f, split, vw, vh)
            }
            val curClip = when (side) {
                SnapshotSide.LEFT -> Rect(split, 0f, vw, vh)
                SnapshotSide.RIGHT -> Rect(0f, 0f, split, vh)
                SnapshotSide.TOP -> Rect(0f, split, vw, vh)
                SnapshotSide.BOTTOM -> Rect(0f, 0f, vw, split)
            }
            drawFitted(currentImage, curClip)
            drawFitted(snapshotImage, snapClip)
            if (side.verticalDivider) {
                drawLine(Color.Black, Offset(split, 0f), Offset(split, vh), 6f)
                drawLine(Color.White, Offset(split, 0f), Offset(split, vh), 2f)
            } else {
                drawLine(Color.Black, Offset(0f, split), Offset(vw, split), 6f)
                drawLine(Color.White, Offset(0f, split), Offset(vw, split), 2f)
            }
        }
        // side labels and the divider handle on top
        Box(Modifier.fillMaxSize()) {
            val density = LocalDensity.current
            val labelBg = Modifier.background(Color.Black.copy(alpha = 0.45f))
            Text(
                "snapshot",
                Modifier.align(when (side) {
                    SnapshotSide.LEFT, SnapshotSide.TOP -> Alignment.TopStart
                    SnapshotSide.RIGHT -> Alignment.TopEnd
                    SnapshotSide.BOTTOM -> Alignment.BottomStart
                }).then(labelBg).padding(4.dp),
                color = Color.White, style = MaterialTheme.typography.labelSmall,
            )
            Text(
                "current",
                Modifier.align(when (side) {
                    SnapshotSide.LEFT, SnapshotSide.TOP -> Alignment.TopEnd
                    SnapshotSide.RIGHT -> Alignment.TopStart
                    SnapshotSide.BOTTOM -> Alignment.BottomEnd
                }).then(labelBg).padding(4.dp),
                color = Color.White, style = MaterialTheme.typography.labelSmall,
            )
            if (side.verticalDivider) {
                Box(
                    Modifier.align(Alignment.CenterStart)
                        .offset { IntOffset((fractionState * size.width - with(density) { 14.dp.toPx() }).roundToInt(), 0) }
                        .width(28.dp).fillMaxHeight()
                        .pointerInput(side) {
                            detectDragGestures { change, drag ->
                                change.consume()
                                onFraction((fractionState + drag.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f))
                            }
                        }
                        .pointerInput(side) { detectTapGestures { onSide(side.next()) } },
                )
            } else {
                Box(
                    Modifier.align(Alignment.TopStart)
                        .offset { IntOffset(0, (fractionState * size.height - with(density) { 14.dp.toPx() }).roundToInt()) }
                        .fillMaxWidth().height(28.dp)
                        .pointerInput(side) {
                            detectDragGestures { change, drag ->
                                change.consume()
                                onFraction((fractionState + drag.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f))
                            }
                        }
                        .pointerInput(side) { detectTapGestures { onSide(side.next()) } },
                )
            }
        }
    }
}

@Composable
private fun ControlPanel(model: DarkroomViewModel, modifier: Modifier) {
    Column(modifier.verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (model.createsSidecar) Text("No XMP next to this photo yet; the first save creates it.", style = MaterialTheme.typography.labelMedium)
        ModuleGroupRow(model)
        if (model.moduleSearchOpen) {
            // the module search: the field below the group icons, the matching modules as ordinary cards below it
            ModuleSearchField(model)
            val results = model.searchPanels
            if (model.moduleSearchQuery.isBlank()) Text("Type to search all modules.", style = MaterialTheme.typography.labelMedium)
            else if (results.isEmpty()) Text("No module matches \"${model.moduleSearchQuery.trim()}\".", style = MaterialTheme.typography.labelMedium)
            results.forEach { panel -> ModuleCard(panel, model) }
        } else {
            val groupPanels = model.groupPanels
            if (groupPanels.isEmpty()) Text("No module is switched on.", style = MaterialTheme.typography.labelMedium)
            groupPanels.forEach { panel -> ModuleCard(panel, model) }
            model.missingModules.forEach { MissingModuleHeader(it, model) }
            model.deprecatedModules.forEach { MissingModuleHeader(it, model) }
        }
        OutlinedButton(model::resetAll, Modifier.fillMaxWidth(), enabled = model.panels.any { it.edited }) { Text("Reset all") }
    }
}

/**
 * The history panel, shown instead of the module panel: the saved steps read from the sidecar's history (the
 * compressed stack while a compression is pending), then the pending edit steps. Tapping a row moves to that
 * step and marks it current: the steps after it are undone, tapping a later row again redoes them. The
 * "Compress history" button at the bottom collapses the saved stack like darktable desktop's "compress history
 * stack"; the compression is pending until Save XMP publishes it.
 */
@Composable
private fun HistoryPanel(model: DarkroomViewModel, modifier: Modifier) {
    val steps = model.historySteps
    Column(modifier.verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("History", style = MaterialTheme.typography.titleMedium)
        Text("Tap an older step to undo the steps after it.", style = MaterialTheme.typography.labelMedium)
        if (steps.none { !it.saved }) Text("No edits yet.", style = MaterialTheme.typography.labelMedium)
        steps.forEachIndexed { index, step ->
            val colors = if (step.current) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
            else CardDefaults.cardColors()
            Card(
                colors = colors,
                modifier = Modifier.fillMaxWidth().clickable { model.selectHistoryStep(index) }.semantics {
                    contentDescription = "History step ${index + 1} of ${steps.size}: ${step.label}" + if (step.current) ", current" else ""
                },
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        step.label, Modifier.weight(1f),
                        style = if (step.current) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium,
                    )
                    if (step.current) Text("current", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        if (model.historyCompressed) {
            Text("History compressed; Save XMP keeps it.", style = MaterialTheme.typography.labelMedium)
        }
        OutlinedButton(
            onClick = { model.compressHistory() },
            modifier = Modifier.fillMaxWidth().semantics {
                contentDescription = if (model.historyCompressed) "Undo the pending history compression"
                else "Compress history stack: keep only the last step of each module"
            },
            enabled = model.canCompressHistory || model.historyCompressed,
        ) {
            Text(if (model.historyCompressed) "Undo compression" else "Compress history")
        }
    }
}

/** darktable's module-group buttons; tapping the selected group shows the active modules, like on desktop. */
@Composable
private fun ModuleGroupRow(model: DarkroomViewModel) {
    val selected = model.selectedGroup
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            model.moduleGroups.forEach { group ->
                // same filled-tonal button as the menubar's history/modules toggles: unchecked buttons are
                // transparent, the selected group's checked background shows which group is active
                FilledTonalIconToggleButton(
                    checked = ModuleGroups.isSelected(selected, group),
                    onCheckedChange = { model.selectGroup(group) },
                    colors = toggleButtonColors(),
                    modifier = Modifier.semantics { contentDescription = "Module group: ${group.name}" },
                ) {
                    ModuleGroupIconImage(group.icon, LocalContentColor.current, Modifier.size(26.dp))
                }
            }
            // the magnifier: toggles the module search field below the icon row
            FilledTonalIconToggleButton(
                checked = model.moduleSearchOpen,
                onCheckedChange = { model.toggleModuleSearch() },
                colors = toggleButtonColors(),
                modifier = Modifier.semantics { contentDescription = "Search modules" },
            ) {
                Icon(painterResource(R.drawable.ic_search), "Search modules", Modifier.size(26.dp))
            }
        }
        Text(if (model.moduleSearchOpen) "search" else selected.name, style = MaterialTheme.typography.labelMedium)
    }
}

/**
 * The module search field, shown while the magnifier toggle is on: it takes the focus (and shows the keyboard) as
 * soon as it appears; the matching modules are listed below it as ordinary cards (see ControlPanel).
 */
@Composable
private fun ModuleSearchField(model: DarkroomViewModel) {
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    OutlinedTextField(
        value = model.moduleSearchQuery,
        onValueChange = { model.moduleSearchQuery = it },
        singleLine = true,
        label = { Text("Search modules") },
        leadingIcon = { Icon(painterResource(R.drawable.ic_search), "Search modules") },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        modifier = Modifier.fillMaxWidth()
            .focusRequester(focusRequester)
            .semantics { contentDescription = "module search field" },
    )
    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
        keyboard?.show()
    }
}

/** The orientation module's buttons: the action (`null`: back to auto), its icon and its description. */
private class OrientationButton(val action: OrientationAction?, val icon: Int, val label: String)

private val ORIENTATION_BUTTONS = listOf(
    OrientationButton(OrientationAction.ROTATE_CCW, R.drawable.ic_orient_rotate_ccw, "Rotate 90° counter-clockwise"),
    OrientationButton(OrientationAction.ROTATE_CW, R.drawable.ic_orient_rotate_cw, "Rotate 90° clockwise"),
    OrientationButton(OrientationAction.FLIP_HORIZONTALLY, R.drawable.ic_orient_flip_h, "Flip horizontally"),
    OrientationButton(OrientationAction.FLIP_VERTICALLY, R.drawable.ic_orient_flip_v, "Flip vertically"),
    OrientationButton(null, R.drawable.ic_orient_auto, "Auto: follow the photo's own orientation"),
)

/**
 * A module the app cannot edit yet: its darktable name, in red, without controls (see [ModuleGroups.missing]).
 * When the engine says the module can carry a mask (protocol 11: the operation is in [DarkroomViewModel.blendingOps])
 * and it has an active instance, the header still gets the "Masks" button, like darktable's module list.
 * A deprecated module (darktable's IOP_FLAGS_DEPRECATED, desktop hides it from the module-adding UI) gets a stop
 * sign and no button at all: it renders and exports from the sidecar, but is not interactive in any way.
 */
@Composable
private fun MissingModuleHeader(missing: ModuleGroups.Missing, model: DarkroomViewModel) {
    val priority = model.instancePriorityOf(missing.operation)
    val mask = if (missing.deprecated) null else model.maskSummaryOf(missing.operation, priority)
    Card(Modifier.fillMaxWidth().semantics {
        contentDescription = "${missing.name}: " +
            if (missing.deprecated) "deprecated module, cannot be edited" else "not available in Droidtable yet"
    }) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
        ) {
            if (missing.deprecated) {
                Icon(
                    painterResource(R.drawable.ic_stop), "Deprecated module",
                    tint = Color.Red, modifier = Modifier.size(20.dp).padding(end = 8.dp),
                )
            }
            Text(
                missing.name.replaceFirstChar { it.uppercase() }, color = Color.Red,
                style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f),
            )
            if (missing.deprecated) {
                Text("deprecated", color = Color.Red, style = MaterialTheme.typography.labelSmall)
            }
            if (mask != null) {
                // an instance that carries a mask gets an identifiable background; without a mask the button stays plain
                val active = mask.active
                IconButton(
                    onClick = { model.openMaskEditorForOperation(missing.operation) }, modifier = Modifier.size(32.dp),
                    colors = if (active) IconButtonDefaults.iconButtonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ) else IconButtonDefaults.iconButtonColors(),
                ) {
                    Icon(
                        painterResource(R.drawable.ic_mask), "Masks of ${missing.name}" + if (active) " (active)" else "",
                        Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun ModuleCard(panel: ModulePanel, model: DarkroomViewModel) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                // the instance label or number in a quieter grey than the module's name, like desktop's header
                val suffix = panel.instanceSuffix
                val suffixColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                Text(
                    buildAnnotatedString {
                        append(if (suffix.isEmpty()) panel.title else panel.name)
                        if (suffix.isNotEmpty()) withStyle(SpanStyle(color = suffixColor)) { append(" $suffix") }
                        if (panel.edited) append(" *")
                    },
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f).clickable { model.toggleModuleExpanded(panel.id) }.padding(vertical = 8.dp)
                        .semantics { stateDescription = if (model.expanded.isOpen(panel.id)) "Expanded" else "Collapsed" },
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(0.dp)) {
                    if (panel.edited) IconButton(onClick = { model.resetModule(panel.id) }, modifier = Modifier.size(32.dp)) {
                        Icon(painterResource(R.drawable.ic_reset), "Reset ${panel.title}", Modifier.size(20.dp))
                    }
                    // darktable's multi-instance menu: new (defaults), duplicate (copy of this instance), delete
                    if (panel.switchable) Box {
                        var instanceMenu by remember(panel.id) { mutableStateOf(false) }
                        IconButton(onClick = { instanceMenu = true }, enabled = panel.available, modifier = Modifier.size(32.dp)) {
                            Icon(painterResource(R.drawable.ic_add_instance), "Instances of ${panel.title}", Modifier.size(20.dp))
                        }
                        DropdownMenu(expanded = instanceMenu, onDismissRequest = { instanceMenu = false }) {
                            DropdownMenuItem(
                                text = { Text("New instance") },
                                onClick = { instanceMenu = false; model.addModuleInstance(panel.id, copy = false) },
                            )
                            DropdownMenuItem(
                                text = { Text("Duplicate instance") },
                                onClick = { instanceMenu = false; model.addModuleInstance(panel.id, copy = true) },
                            )
                            DropdownMenuItem(
                                text = { Text("Delete instance") },
                                onClick = { instanceMenu = false; model.deleteModuleInstance(panel.id) },
                                enabled = panel.instanceCount > 1,
                            )
                        }
                    }
                    if (panel.switchable) IconButton(onClick = { model.openLabelEditor(panel.id) }, enabled = panel.available, modifier = Modifier.size(32.dp)) {
                        Icon(painterResource(R.drawable.ic_edit), "Rename ${panel.title}", Modifier.size(20.dp))
                    }
                    if (panel.mask != null) {
                        // an instance that carries a mask gets an identifiable background; without a mask the button stays plain
                        val active = panel.mask.active
                        IconButton(
                            onClick = { model.openMaskEditor(panel.id) }, enabled = panel.available, modifier = Modifier.size(32.dp),
                            colors = if (active) IconButtonDefaults.iconButtonColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ) else IconButtonDefaults.iconButtonColors(),
                        ) {
                            Icon(painterResource(R.drawable.ic_mask), "Masks of ${panel.title}" + if (active) " (active)" else "", Modifier.size(20.dp))
                        }
                    }
                    // darktable's power button: on = highlighted like an active mask, off = the plain, dimmed icon
                    if (panel.switchable) IconToggleButton(
                        checked = panel.on, onCheckedChange = { model.setModuleOn(panel.id, it) }, enabled = panel.available,
                        modifier = Modifier.size(32.dp).semantics { stateDescription = if (panel.on) "On" else "Off" },
                        colors = IconButtonDefaults.iconToggleButtonColors(
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                            checkedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            checkedContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ),
                    ) {
                        Icon(painterResource(R.drawable.ic_power), "Switch ${panel.title} on or off", Modifier.size(20.dp))
                    }
                }
            }
            // Collapsing is visual only: the on/off button above and the pending edits are untouched.
            if (!model.expanded.isOpen(panel.id)) return@Column
            EditModuleButton(panel, model)
            if (!panel.available) Text("Not available for this photo.", style = MaterialTheme.typography.labelMedium)
            panel.notes.forEach { Text(it, style = MaterialTheme.typography.labelMedium) }
            // desktop's built-in presets of the module (its preset menu), applied as one batch of edits
            val presets = ModulePresets.of(panel.operation)
            if (presets.isNotEmpty()) {
                var presetsOpen by remember(panel.id) { mutableStateOf(false) }
                Box {
                    OutlinedButton({ presetsOpen = true }, enabled = panel.available) { Text("presets \u25BE") }
                    DropdownMenu(expanded = presetsOpen, onDismissRequest = { presetsOpen = false }) {
                        presets.forEach { p ->
                            DropdownMenuItem(
                                text = { Text(p.name) },
                                onClick = { presetsOpen = false; model.applyPreset(panel.id, p.params) },
                            )
                        }
                    }
                }
            }
            if (panel.id == DarkroomModel.CROP) CropControls(model)
            // filmic rgb: desktop's graph sits above its notebook
            if (panel.operation == DarkroomModel.FILMIC) FilmicGraph(panel, model, Modifier.fillMaxWidth().bleedHorizontally(12.dp))
            if (panel.pages.isNotEmpty()) {
                val isColorEqualizer = panel.operation == "colorequal"
                // the color equalizer's options tab only exists while its node sliders are shown, like desktop
                val pages = if (isColorEqualizer) ColorEqualizerLayout.tabs(model.colorEqualizerSliders) else panel.pages
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    pages.forEach { p ->
                        FilterChip(selected = p == panel.page, onClick = { model.selectPage(panel.id, p) }, label = { Text(p) })
                    }
                }
                HorizontalDivider()
            }
            if (panel.operation == "colorequal") {
                // full-bleed like the tone equalizer's graph page; draws its own graph and darktable-style sliders
                ColorEqualizerPanel(panel, model, Modifier.fillMaxWidth().bleedHorizontally(12.dp))
                return@Column
            }
            if (panel.operation == "colorharmonizer") {
                // draws its own rule combobox, hue sliders with rainbow tracks, swatches and saturation section
                ColorHarmonizerPanel(panel, model, Modifier.fillMaxWidth().bleedHorizontally(12.dp))
                return@Column
            }
            if (panel.operation == DarkroomModel.FILMIC) {
                FilmicPanel(panel, model, Modifier.fillMaxWidth().bleedHorizontally(12.dp))
                return@Column
            }
            if (panel.operation == DarkroomModel.AGX) {
                // desktop's AgX notebook pages: pickers, buttons, the curve graph and colored primaries tracks
                AgxPanel(panel, model, Modifier.fillMaxWidth().bleedHorizontally(12.dp))
                return@Column
            }
            if (panel.operation == DarkroomModel.ATROUS) {
                // desktop's luma/chroma/edges tabs over the wavelet graph, and the mix slider
                AtrousPanel(panel, model, Modifier.fillMaxWidth().bleedHorizontally(12.dp))
                return@Column
            }
            if (panel.operation == DarkroomModel.RGB_CURVE) {
                // desktop's mode, R/G/B tabs and pickers over the curve graph, interpolation and color options
                RgbCurvePanel(panel, model, Modifier.fillMaxWidth().bleedHorizontally(12.dp))
                return@Column
            }
            if (panel.operation == DarkroomModel.RGB_LEVELS) {
                // desktop's mode, R/G/B tabs, the levels graph, its pickers and auto buttons
                RgbLevelsPanel(panel, model, Modifier.fillMaxWidth().bleedHorizontally(12.dp))
                return@Column
            }
            if ((panel.id == DarkroomModel.TONE_EQUAL || panel.id.startsWith(DarkroomModel.TONE_EQUAL + "#")) && panel.page == "advanced") {
                // full-bleed: counteract the card's 12.dp padding so the page spans the whole module area; it draws
                // the graph and its own darktable-style sliders, so the generic slider list below is skipped
                ToneEqualAdvancedPage(panel, model, Modifier.fillMaxWidth().bleedHorizontally(12.dp))
                return@Column
            }
            val visibleSliders = panel.sliders.filter { it.visible }
            visibleSliders.forEachIndexed { index, s ->
                val section = s.field.section
                if (section != null && (index == 0 || visibleSliders[index - 1].field.section != section)) {
                    HorizontalDivider()
                    val revision = model.sectionRevision // subscribe to section toggles
                    val collapsed = model.isSectionCollapsed(panel.id, section)
                    Row(
                        Modifier.fillMaxWidth().clickable { model.toggleSection(panel.id, section) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(if (collapsed) "\u25B8" else "\u25BE", Modifier.padding(end = 6.dp))
                        Text(section, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    }
                }
                if (section != null && model.isSectionCollapsed(panel.id, section)) return@forEachIndexed
                val choices = s.field.choices
                if (choices != null && s.field.iconChoices) {
                    Text(s.field.label, style = MaterialTheme.typography.bodyMedium)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        ORIENTATION_BUTTONS.forEach { button ->
                            FilledTonalIconButton(
                                onClick = { model.transform(button.action) },
                                enabled = s.enabled && (button.action == null || panel.canTransform),
                            ) { Icon(painterResource(button.icon), button.label) }
                        }
                    }
                    Text(
                        choices.getOrNull(choices.indices.firstOrNull { s.field.choiceValue(it) == Math.round(s.value) } ?: -1) ?: "unknown",
                        style = MaterialTheme.typography.labelMedium,
                    )
                } else if (choices != null) {
                    val floatC = s.field.floatChoices
                    Text(s.field.label, style = MaterialTheme.typography.bodyMedium)
                    var open by remember(s.field.id) { mutableStateOf(false) }
                    // a float-valued combobox (framing's aspect ratio): darktable matches its presets within
                    // 0.01, anything else is a custom value from the slider
                    val current = if (floatC != null) {
                        choices.indices.firstOrNull { Math.abs(floatC[it] - s.value) < 0.01f }
                    } else {
                        choices.indices.firstOrNull { s.field.choiceValue(it) == Math.round(s.value) }
                    }
                    Box {
                        OutlinedButton({ open = true }, Modifier.fillMaxWidth(), enabled = s.enabled) {
                            Text(
                                if (floatC != null && current == null) "custom" else current?.let { choices[it] } ?: "unknown",
                                Modifier.weight(1f),
                            )
                            Text("\u25BE")
                        }
                        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                            choices.forEachIndexed { i, label ->
                                if (floatC != null) {
                                    DropdownMenuItem(
                                        text = { Text(label) },
                                        onClick = { open = false; model.setSlider(s.field.id, floatC[i], s.instance) },
                                    )
                                } else {
                                    val v = s.field.choiceValue(i)
                                    if (v in s.hiddenChoices) return@forEachIndexed
                                    DropdownMenuItem(
                                        text = { Text(label) }, enabled = v !in s.field.unselectable,
                                        onClick = { open = false; model.setSlider(s.field.id, v.toFloat(), s.instance) },
                                    )
                                }
                            }
                        }
                    }
                } else if (s.field.toggle) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(s.field.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Switch(checked = s.value >= 0.5f, onCheckedChange = { model.setSlider(s.field.id, if (it) 1f else 0f, s.instance) }, enabled = s.enabled)
                    }
                } else {
                    var enteringValue by remember(s.field.id) { mutableStateOf(false) }
                    // a drag on a commit-on-release slider: its value until the finger lifts, then one edit
                    var dragValue by remember(s.field.id, s.instance) { mutableStateOf<Float?>(null) }
                    val shown = dragValue?.let { s.showing(it) } ?: s
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            shown.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f)
                                // tap the value for precise numeric entry, also beyond the soft range
                                .clickable(enabled = s.enabled) { enteringValue = true },
                        )
                        if (s.field.id in AUTO_PICK_HINTS) {
                            IconButton(onClick = { model.openAutoPickEditor(s.field.id, s.instance) }, enabled = s.enabled) {
                                Icon(painterResource(R.drawable.ic_pipette), "Auto ${s.field.label}: pick a region")
                            }
                        }
                        if (s.field.id in ModuleLayouts.TONE_EQUAL_AUTO_FIELDS) {
                            IconButton(onClick = { model.autoAdjustToneEqual(s.field.id, s.instance) }, enabled = s.enabled) {
                                Icon(painterResource(R.drawable.ic_wand), TONE_EQUAL_AUTO_HINT)
                            }
                        }
                    }
                    if (enteringValue) ModuleValueDialog(
                        s, onSet = { model.setSlider(s.field.id, it, s.instance); enteringValue = false },
                        onDismiss = { enteringValue = false },
                    )
                    if (model.sliderStyle == SliderStyle.SCROLLER && s.field.id !in SCROLLER_EXCLUDED_FIELD_IDS) {
                        // the wheel scroller (Saulala-style, Settings > "Slider style") for every module-card
                        // slider except the documented exclusions: the value stays at the center marker, the
                        // scale scrolls under it; like every slider, a drag only shows its value and commits
                        // on release
                        Scroller(
                            value = shown.value,
                            // the same range the slider shows (the soft range widened to the committed value,
                            // inside the hard range) — stable while the drag's draft moves within it
                            range = s.range,
                            step = ScrollerGeometry.step(s.range.start, s.range.endInclusive, s.field.decimals, s.field.displayScale),
                            decimals = s.field.decimals,
                            displayScale = s.field.displayScale,
                            displayOffset = s.field.displayOffset,
                            centerText = ScrollerGeometry.format(
                                shown.value, s.field.decimals, s.field.displayScale, s.field.displayOffset, s.field.min, s.field.max,
                            ),
                            enabled = s.enabled,
                            onValueChange = { model.setSlider(s.field.id, it, s.instance) },
                            onValueDrag = { dragValue = it },
                            onDragEnd = {
                                dragValue?.let { model.setSlider(s.field.id, it, s.instance) }
                                dragValue = null
                            },
                            onDoubleTap = { model.setSlider(s.field.id, s.field.neutral, s.instance) },
                            // the primaries sliders' color tracks ride on the wheel's edge
                            gradient = primariesTrack(panel, shown),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else Slider(
                        value = shown.value,
                        onValueChange = { dragValue = it },
                        onValueChangeFinished = {
                            dragValue?.let { model.setSlider(s.field.id, it, s.instance) }
                            dragValue = null
                        },
                        valueRange = shown.range, enabled = s.enabled,
                        // the rgb primaries' hue/purity sliders show the colors they modify as the track gradient
                        track = { state ->
                            val range = state.valueRange
                            val fraction = ((state.value - range.start) / (range.endInclusive - range.start)).coerceIn(0f, 1f)
                            GradientSliderTrack(primariesTrack(panel, shown), fraction)
                        },
                        // the tone equalizer's sliders span the full module area width, like its graph
                        modifier = if (panel.id == DarkroomModel.TONE_EQUAL || panel.id.startsWith(DarkroomModel.TONE_EQUAL + "#")) {
                            Modifier.fillMaxWidth().bleedHorizontally(12.dp)
                        } else Modifier,
                    )
                }
            }
            if (panel.id == DarkroomModel.ASHIFT) PerspectiveCardControls(panel, model)
        }
    }
}

/**
 * The module's full-screen editor button ("Edit ..."), the first element of the card's settings, above the notes and
 * sliders. Crop's button needs [DarkroomViewModel.cropState] (the card body renders nothing without it); the other
 * modules key off the panel alone.
 */
@Composable
private fun EditModuleButton(panel: ModulePanel, model: DarkroomViewModel) {
    // every graduated density instance gets the button; the editor works on the card's instance
    if (panel.operation == DarkroomModel.GRADUATEDND) {
        FilledTonalButton({ model.openGraduatedndEditor(panel.id) }, Modifier.fillMaxWidth(), enabled = panel.available) { Text("Edit graduated density") }
        return
    }
    when (panel.id) {
        DarkroomModel.ASHIFT ->
            FilledTonalButton(model::openRotateEditor, Modifier.fillMaxWidth(), enabled = panel.canStraighten) { Text("Edit rotation") }
        DarkroomModel.VIGNETTE ->
            FilledTonalButton(model::openVignetteEditor, Modifier.fillMaxWidth(), enabled = panel.available) { Text("Edit vignette") }
        DarkroomModel.RETOUCH ->
            FilledTonalButton({ model.openRetouchEditor(panel.id) }, Modifier.fillMaxWidth(), enabled = panel.available) { Text("Edit retouch") }
        DarkroomModel.DENOISEPROFILE ->
            FilledTonalButton({ model.openDenoiseEditor(panel.id) }, Modifier.fillMaxWidth(), enabled = panel.canEditWaveletCurves) { Text("Edit denoise") }
        DarkroomModel.RASTERFILE -> {
            // the PFM/PNG is copied into the app's private storage by the view model; the engine reads it from there
            val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                uri?.let { model.pickRasterFile(panel.id, it) }
            }
            FilledTonalButton(
                { pick.launch(arrayOf("image/png", "application/octet-stream", "*/*")) },
                Modifier.fillMaxWidth(), enabled = panel.available,
            ) { Text("Pick raster file\u2026") }
        }
        DarkroomModel.CROP -> {
            val state = model.cropState ?: return
            FilledTonalButton(model::openCropEditor, Modifier.fillMaxWidth(), enabled = state.editable) { Text("Edit crop") }
            if (!state.editable) Text("Available once the preview is shown.", style = MaterialTheme.typography.labelMedium)
        }
    }
}

/**
 * The track stops of a primaries slider, as darktable paints them (see [PrimariesGradient]): a hue slider shows its
 * primary rotated across the visible range, a purity slider white to the primary at the current hue. `null` for
 * every other slider.
 */
private fun primariesTrack(panel: ModulePanel, s: SliderModel): List<Pair<Float, Color>>? {
    // graduated density: the hue rainbow and the grey-to-hue saturation track of graduatednd.c (both span 0..1)
    if (s.field == ModuleLayouts.GD_HUE) return GraduatedndTracks.HUE_STOPS.map { (pos, rgb) -> pos to Color(rgb[0], rgb[1], rgb[2]) }
    if (s.field == ModuleLayouts.GD_SATURATION) {
        val hue = panel.sliders.firstOrNull { it.field == ModuleLayouts.GD_HUE }?.value ?: 0f
        return GraduatedndTracks.saturationStops(hue).map { (pos, rgb) -> pos to Color(rgb[0], rgb[1], rgb[2]) }
    }
    val stops = ModuleLayouts.PRIM_HUE_FIELDS[s.field.id]?.let {
        PrimariesGradient.hueStops(it, s.field.min, s.field.max, s.range)
    } ?: run {
        val hueId = ModuleLayouts.PRIM_PURITY_FIELDS[s.field.id] ?: return null
        val hue = panel.sliders.firstOrNull { it.field.id == hueId }?.value ?: 0f
        PrimariesGradient.purityStops(
            ModuleLayouts.PRIM_HUE_FIELDS.getValue(hueId), hue, ModuleLayouts.primPuritySaturation(s.field.id),
            s.field.min, s.field.max, s.range,
        )
    }
    return stops.map { (pos, rgb) -> pos to Color(rgb[0], rgb[1], rgb[2]) }
}

/** The slider track: the color gradient for primaries sliders, otherwise the standard two-tone track. */
@Composable
private fun GradientSliderTrack(stops: List<Pair<Float, Color>>?, fraction: Float) {
    val active = MaterialTheme.colorScheme.primary
    val inactive = MaterialTheme.colorScheme.surfaceVariant
    Canvas(Modifier.fillMaxWidth().height(6.dp)) {
        if (stops != null) {
            drawRoundRect(
                brush = Brush.horizontalGradient(*stops.toTypedArray()),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(3.dp.toPx()),
            )
        } else {
            drawRoundRect(inactive, cornerRadius = androidx.compose.ui.geometry.CornerRadius(3.dp.toPx()))
            drawRoundRect(
                active, cornerRadius = androidx.compose.ui.geometry.CornerRadius(3.dp.toPx()),
                size = androidx.compose.ui.geometry.Size(size.width * fraction, size.height),
            )
        }
    }
}
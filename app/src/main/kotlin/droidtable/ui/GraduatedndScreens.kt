// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import droidtable.R
import droidtable.storage.MaskType
import kotlinx.coroutines.delay

/*
 * The "Edit graduated density" view: the module's line drawn on the current preview as a straight gradient form, in
 * the module's own frame (dd_host_module_geometry). It reuses the mask editor's canvas (MaskCanvas): drag the anchor
 * or the line to move it, the arrow handle to rotate it (the arrow points to the dense side), a dashed ramp edge to
 * set the hardness, and with "New line" draw a new line by dragging. The menu bar's preview toggle (the mask preview's
 * icon) shows the photo rendered with the line as drawn, re-rendered after each change (nothing is applied). X and the back gesture cancel; the check button
 * applies rotation, offset and hardness. Compose UI cannot run as a JVM test, so the logic sits in
 * GraduatedndEditor/GraduatedndGeometry/MaskEditor (GraduatedndTest, MaskEditorTest); what remains here is drawing
 * and wiring, checked on the phone.
 */

@Composable
fun GraduatedndEditorScreen(model: DarkroomViewModel) {
    val editing = model.graduatedndEditing ?: return
    val editor = editing.editor
    var revision by remember(editor) { mutableIntStateOf(0) }
    var shapeTool by remember(editor) { mutableStateOf<Int?>(null) }
    var transform by remember(editor) { mutableStateOf(ViewTransform()) }
    // the preview toggle: while on, the photo is re-rendered with the line as drawn after each change (debounced)
    var showPreview by remember(editor) { mutableStateOf(false) }
    LaunchedEffect(editor, showPreview, revision) {
        if (showPreview) delay(400) // debounce drags: the effect restarts on every revision change
        model.refreshGraduatedndPreview(showPreview)
    }
    BackHandler { model.cancelGraduatedndEditor() }
    val onChanged: () -> Unit = { editor.normalize(); revision += 1 }
    val mode = LayoutMode.forWidth(LocalConfiguration.current.screenWidthDp)
    val landscape = mode != LayoutMode.COMPACT ||
        LocalConfiguration.current.screenWidthDp > LocalConfiguration.current.screenHeightDp
    val canvas: @Composable (Modifier) -> Unit = { modifier ->
        // clipped: a zoomed photo must not paint over the menu bar or the controls
        Box(modifier.clipToBounds(), contentAlignment = Alignment.Center) {
            val shown = model.graduatedndPreview ?: editing.bitmap
            MaskCanvas(
                editor.mask, editing.mapping, shown, transform, { transform = it }, null,
                shapeTool, { shapeTool = it }, revision, onChanged,
                fullWidth = (model.editorFullWidth(shown) ?: model.editorFullWidth(editing.bitmap)) ?: Float.POSITIVE_INFINITY,
                zoomed = model.editorZoomed, onZoomView = { r, p -> model.editorZoomView(shown, r, p) },
            )
            EditorZoomDisposal(model)
        }
    }
    val controls: @Composable (Modifier) -> Unit = { modifier ->
        GraduatedndControls(editor, shapeTool, { shapeTool = it }, revision, modifier)
    }
    if (landscape) {
        Row(Modifier.fillMaxSize().background(Color.Black)) {
            canvas(Modifier.weight(1f).fillMaxHeight())
            controls(Modifier.width(LayoutMode.controlColumnWidthDp(mode).dp).fillMaxHeight())
            VerticalDivider()
            GraduatedndSideMenuBar(model, showPreview, { showPreview = it }, transform) { transform = it }
        }
    } else {
        // portrait: the controls take at most half of the screen height (they scroll internally), the image the rest
        val maxControls = LayoutMode.portraitControlsMaxDp(LocalConfiguration.current.screenHeightDp).dp
        Column(Modifier.fillMaxSize().background(Color.Black)) {
            GraduatedndMenuBar(model, showPreview, { showPreview = it }, transform) { transform = it }
            canvas(Modifier.weight(1f).fillMaxWidth())
            controls(Modifier.fillMaxWidth().heightIn(max = maxControls))
        }
    }
}

/** The preview toggle: the mask preview's icon, highlighted while on, a small spinner while it renders. */
@Composable
private fun PreviewToggle(model: DarkroomViewModel, on: Boolean, onToggle: (Boolean) -> Unit) {
    IconButton(
        onClick = { onToggle(!on) },
        colors = if (on) IconButtonDefaults.iconButtonColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ) else IconButtonDefaults.iconButtonColors(),
    ) {
        if (on && model.graduatedndPreviewing) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        else Icon(painterResource(R.drawable.ic_mask_show), if (on) "Hide the preview" else "Show the preview", Modifier.size(20.dp))
    }
}

/** Portrait menu bar: X cancels, the title, the preview toggle, zoom reset and the check button accepts. */
@Composable
private fun GraduatedndMenuBar(
    model: DarkroomViewModel, showPreview: Boolean, onShowPreview: (Boolean) -> Unit,
    transform: ViewTransform, onResetTransform: (ViewTransform) -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(model::cancelGraduatedndEditor) { Text("\u2715", color = Color.White, fontSize = 22.sp) }
        Text("Graduated density", Modifier.weight(1f), color = Color.White, style = MaterialTheme.typography.titleMedium)
        PreviewToggle(model, showPreview, onShowPreview)
        if (transform.zoomed) {
            Text(PreviewStatus.zoomLabel(transform.scale, model.editorZoomPercent), color = Color.White, style = MaterialTheme.typography.labelMedium)
            IconButton({ onResetTransform(ViewTransform()) }) { Text("Fit", color = Color.White, fontSize = 14.sp) }
        }
        IconButton(model::acceptGraduatedndEditor) { Text("\u2713", color = Color.White, fontSize = 24.sp) }
    }
}

/** Right-side bar in landscape, like the mask editor's: accept, cancel, the preview toggle, the zoom reset at the bottom. */
@Composable
private fun GraduatedndSideMenuBar(
    model: DarkroomViewModel, showPreview: Boolean, onShowPreview: (Boolean) -> Unit,
    transform: ViewTransform, onResetTransform: (ViewTransform) -> Unit,
) {
    Column(
        Modifier.width(LayoutMode.MENU_BAR_DP.dp).fillMaxHeight().background(Color.Black).padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        IconButton(model::acceptGraduatedndEditor) { Text("\u2713", color = Color.White, fontSize = 24.sp) }
        IconButton(model::cancelGraduatedndEditor) { Text("\u2715", color = Color.White, fontSize = 22.sp) }
        PreviewToggle(model, showPreview, onShowPreview)
        Spacer(Modifier.weight(1f))
        if (transform.zoomed) {
            IconButton({ onResetTransform(ViewTransform()) }) { Text("Fit", color = Color.White, fontSize = 14.sp) }
        }
    }
}

/** The "New line" tool and the line's values as the module's sliders show them (rotation negated like desktop). */
@Composable
private fun GraduatedndControls(
    editor: GraduatedndEditor, shapeTool: Int?, onShapeTool: (Int?) -> Unit, revision: Int, modifier: Modifier = Modifier,
) {
    Column(
        modifier.background(Color.Black.copy(alpha = 0.55f)).verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        check(revision >= 0)
        val p = editor.params()
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = shapeTool == MaskType.GRADIENT,
                onClick = { onShapeTool(if (shapeTool == MaskType.GRADIENT) null else MaskType.GRADIENT) },
                label = {
                    Icon(painterResource(R.drawable.ic_shape_gradient), null, Modifier.size(20.dp))
                    Text(" New line")
                },
            )
            Text(
                "Rotation %.1f\u00B0 \u00B7 hardness %.0f %%".format(-p.rotation, p.hardness),
                color = Color.White, style = MaterialTheme.typography.bodyMedium,
            )
        }
        Text(
            "Drag the line to move it, the arrow to rotate it (it points to the dense side) and a dashed edge to set the hardness. The eye in the menu bar previews the photo with the line as drawn.",
            color = Color.White, style = MaterialTheme.typography.bodySmall,
        )
    }
}

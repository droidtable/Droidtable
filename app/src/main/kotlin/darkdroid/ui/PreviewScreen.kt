// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp

/** Pick a RAW and its XMP sidecar, render a preview with the native engine and show it. */
@Composable
fun PreviewScreen(model: PreviewViewModel) {
    val pickRaw = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(model::pickRaw) }
    val pickSidecar = rememberLauncherForActivityResult(OpenEditableDocument()) { it?.let(model::pickSidecar) }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.safeDrawingPadding().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ pickRaw.launch(arrayOf("*/*")) }, Modifier.weight(1f)) { Text("Choose RAW") }
                OutlinedButton({ pickSidecar.launch(arrayOf("*/*")) }, Modifier.weight(1f)) { Text("Choose XMP") }
            }
            Text("RAW: ${model.raw?.name ?: "none"}", style = MaterialTheme.typography.bodyMedium)
            Text("XMP: ${model.sidecar?.name ?: "none"}", style = MaterialTheme.typography.bodyMedium)
            Text(
                "Exposure: ${model.exposureEv?.let { "%+.2f EV".format(it) } ?: "not editable"}" +
                    if (model.hasPendingEdit) " (unsaved)" else "",
                style = MaterialTheme.typography.bodyMedium,
            )
            // Debug action of Step 4d: one exposure edit, replayed by Render and written by Save XMP.
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ model.adjustExposure(-0.5f) }, Modifier.weight(1f), enabled = model.canEdit) { Text("Exposure -0.5") }
                OutlinedButton({ model.adjustExposure(0.5f) }, Modifier.weight(1f), enabled = model.canEdit) { Text("Exposure +0.5") }
                OutlinedButton(model::resetEdits, Modifier.weight(1f), enabled = model.canEdit) { Text("Reset") }
            }
            Button(model::save, Modifier.fillMaxWidth(), enabled = model.canEdit) {
                Text(if (model.saving) "Saving..." else "Save XMP")
            }
            model.saveMessage?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            if (model.state is PreviewState.Rendering) {
                Button(model::cancel, Modifier.fillMaxWidth()) { Text("Cancel") }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ model.render() }, Modifier.weight(1f), enabled = model.canRender) { Text("Render preview") }
                    Button({ model.render(full = true) }, Modifier.weight(1f), enabled = model.canRender) { Text("Render full") }
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                when (val state = model.state) {
                    PreviewState.Idle -> Text("Choose a RAW file and its XMP sidecar.")
                    PreviewState.Rendering -> CircularProgressIndicator()
                    is PreviewState.Ready -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Image(
                            state.bitmap.asImageBitmap(), "Rendered preview",
                            Modifier.weight(1f).fillMaxWidth(), contentScale = ContentScale.Fit,
                        )
                        Text("${state.bitmap.width} × ${state.bitmap.height} px, ${state.millis} ms")
                    }
                    is PreviewState.Failed -> Text(
                        "${state.outcome}: ${state.message}", color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}

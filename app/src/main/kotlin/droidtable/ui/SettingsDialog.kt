// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import droidtable.R
import droidtable.engine.MemoryLimit
import droidtable.settings.BrushPressure
import droidtable.settings.BrushSmoothing
import droidtable.settings.SliderStyle
import droidtable.settings.Workflow

/**
 * The Lighttable's settings. darktable's "auto-apply pixel workflow defaults" (preferences > processing) decides the
 * default module order and the modules applied to a photo that has no history yet. The choices and their texts are
 * [Workflow]'s, which is JVM-tested together with its store; this Compose layer only shows them. The "Check display
 * backlight" button opens the calibration view (droidtable.ui.BacklightScreens) that sets the app window's backlight
 * so editing can be judged accurately. The "Slider style" section chooses the plain slider or the wheel scroller
 * for the darkroom sliders that support both styles ([SliderStyle], JVM-tested with the store). The brush mask
 * section holds darktable's pressure sensitivity and brush smoothing preferences ([BrushPressure], [BrushSmoothing],
 * JVM-tested with the store).
 */
@Composable
fun SettingsDialog(
    workflow: Workflow,
    onWorkflow: (Workflow) -> Unit,
    onCheckBacklight: () -> Unit,
    onDismiss: () -> Unit,
    brushPressure: BrushPressure = BrushPressure.DEFAULT,
    onBrushPressure: (BrushPressure) -> Unit = {},
    brushSmoothing: BrushSmoothing = BrushSmoothing.DEFAULT,
    onBrushSmoothing: (BrushSmoothing) -> Unit = {},
    memoryLimit: MemoryLimit = MemoryLimit.DEFAULT,
    onMemoryLimit: (MemoryLimit) -> Unit = {},
    sliderStyle: SliderStyle = SliderStyle.DEFAULT,
    onSliderStyle: (SliderStyle) -> Unit = {},
    onAbout: () -> Unit = {},
    onShareDiagnostics: () -> Unit = {},
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Settings") },
        confirmButton = { TextButton(onDismiss) { Text("Close") } },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Auto-apply pixel workflow defaults", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Default module order and modules for photos opened without an XMP sidecar. " +
                        "Photos with a sidecar keep their history.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Column(Modifier.selectableGroup()) {
                    Workflow.entries.forEach { option ->
                        Row(
                            Modifier.fillMaxWidth()
                                .selectable(option == workflow, role = Role.RadioButton, onClick = { onWorkflow(option) })
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = option == workflow, onClick = null)
                            Column(Modifier.padding(start = 12.dp)) {
                                Text(option.value, style = MaterialTheme.typography.bodyLarge)
                                Text(option.description, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                Text("Display", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Calibrate the display backlight so shadow detail stays visible while editing. " +
                        "The chosen level is applied to the app while you edit.",
                    style = MaterialTheme.typography.bodySmall,
                )
                FilledTonalButton(onCheckBacklight, Modifier.fillMaxWidth()) {
                    Icon(painterResource(R.drawable.ic_backlight), "Display backlight", Modifier.size(20.dp).padding(end = 8.dp))
                    Text("Check display backlight")
                }
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                Text("Slider style", style = MaterialTheme.typography.titleSmall)
                Text(
                    "How the darkroom draws the sliders of the modules that support both styles (exposure, " +
                        "vignette, astrophoto denoise, rgb primaries): a slider, or a wheel scroller with the value at its center.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Column(Modifier.selectableGroup()) {
                    SliderStyle.entries.forEach { option ->
                        Row(
                            Modifier.fillMaxWidth()
                                .selectable(option == sliderStyle, role = Role.RadioButton, onClick = { onSliderStyle(option) })
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = option == sliderStyle, onClick = null)
                            Column(Modifier.padding(start = 12.dp)) {
                                Text(option.label, style = MaterialTheme.typography.bodyLarge)
                                Text(option.description, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                Text("Brush masks", style = MaterialTheme.typography.titleSmall)
                Text("Pen pressure sensitivity: what a stylus' pressure changes while painting.", style = MaterialTheme.typography.bodySmall)
                Column(Modifier.selectableGroup()) {
                    BrushPressure.entries.forEach { option ->
                        SettingsRadio(option.value, option == brushPressure) { onBrushPressure(option) }
                    }
                }
                Text("Smoothing of brush strokes: how strongly a painted stroke is simplified.", style = MaterialTheme.typography.bodySmall)
                Column(Modifier.selectableGroup()) {
                    BrushSmoothing.entries.forEach { option ->
                        SettingsRadio(option.value, option == brushSmoothing) { onBrushSmoothing(option) }
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                Text("Memory limit", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Processing a photo can need up to 2.5 GB of free memory. What happens when less is free:",
                    style = MaterialTheme.typography.bodySmall,
                )
                Column(Modifier.selectableGroup()) {
                    MemoryLimit.entries.forEach { option ->
                        Row(
                            Modifier.fillMaxWidth()
                                .selectable(option == memoryLimit, role = Role.RadioButton, onClick = { onMemoryLimit(option) })
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = option == memoryLimit, onClick = null)
                            Column(Modifier.padding(start = 12.dp)) {
                                Text(option.label, style = MaterialTheme.typography.bodyLarge)
                                Text(option.description, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                Text("Diagnostics", style = MaterialTheme.typography.titleSmall)
                Text(
                    "The app keeps a short log of failed engine requests and crashes on this phone. Share it " +
                        "with a bug report. Photo names and paths are removed; nothing is sent unless you choose where.",
                    style = MaterialTheme.typography.bodySmall,
                )
                FilledTonalButton(onShareDiagnostics, Modifier.fillMaxWidth()) { Text("Share diagnostics") }
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                FilledTonalButton(onAbout, Modifier.fillMaxWidth()) { Text("About Droidtable and licenses") }
            }
        },
    )
}

@Composable
private fun SettingsRadio(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = onClick).padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(label, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyMedium)
    }
}
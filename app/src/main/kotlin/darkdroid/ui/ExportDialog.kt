// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import darkdroid.export.ConflictMode
import darkdroid.export.ExportFormat
import darkdroid.export.ExportIntent
import darkdroid.export.ExportProfile
import darkdroid.export.ExportSettings
import darkdroid.export.FormatSetting
import darkdroid.export.SizeMode

/**
 * darktable's lighttable export module as a dialog: storage "file on disk" (pattern and conflict handling), format and
 * its options, size, and the global options. The logic (defaults, validation, option derivation) is in
 * [ExportSettings] and [ExportFormat], which are JVM-tested; this Compose layer only shows and edits them.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExportDialog(
    photoName: String,
    settings: ExportSettings,
    onChange: (ExportSettings) -> Unit,
    onExport: () -> Unit,
    onDismiss: () -> Unit,
) {
    val problem = settings.problem()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Export $photoName") },
        confirmButton = { TextButton(onExport, enabled = problem == null) { Text("Export") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Section("Storage: file on disk")
                OutlinedTextField(
                    settings.pattern, { onChange(settings.copy(pattern = it)) }, Modifier.fillMaxWidth(),
                    label = { Text("Filename pattern") }, isError = settings.pattern.isBlank(),
                    supportingText = { Text("Variables as in darktable, e.g. \$(FILE_FOLDER), \$(FILE_NAME), \$(SEQUENCE)") },
                )
                Picker("On conflict", settings.conflict.label, ConflictMode.entries.map { it to it.label }) {
                    onChange(settings.copy(conflict = it))
                }

                Section("Format")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ExportFormat.entries.forEach { format ->
                        FilterChip(settings.format == format, { onChange(settings.copy(format = format)) }, { Text(format.label) })
                    }
                }
                val values = settings.values()
                settings.format.settings.filter { settings.format.isVisible(it, values) }.forEach { setting ->
                    FormatSettingEditor(setting, values[setting.key] ?: setting.default) { onChange(settings.withValue(setting.key, it)) }
                }

                Section("Size")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SizeMode.entries.forEach { mode ->
                        FilterChip(settings.sizeMode == mode, { onChange(settings.copy(sizeMode = mode)) }, { Text(mode.label) })
                    }
                }
                if (settings.sizeMode == SizeMode.PIXELS) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        DimensionField("Max width", settings.maxWidth, Modifier.weight(1f)) { onChange(settings.copy(maxWidth = it)) }
                        Text("×")
                        DimensionField("Max height", settings.maxHeight, Modifier.weight(1f)) { onChange(settings.copy(maxHeight = it)) }
                    }
                    Text("0 means no limit", style = MaterialTheme.typography.bodySmall)
                } else {
                    OutlinedTextField(
                        settings.scale, { if (it.length <= FormatSetting.MAX_TEXT) onChange(settings.copy(scale = it)) },
                        Modifier.fillMaxWidth(), label = { Text("Scale") }, singleLine = true,
                        supportingText = { Text("For example 0.5, 1/2 or 2") },
                    )
                }
                Toggle("Allow upscaling", settings.upscale) { onChange(settings.copy(upscale = it)) }
                Toggle("High quality resampling", settings.highQuality) { onChange(settings.copy(highQuality = it)) }

                Section("Global options")
                Picker("Profile", settings.profile.label, ExportProfile.entries.map { it to it.label }) {
                    onChange(settings.copy(profile = it))
                }
                Picker("Intent", settings.intent.label, ExportIntent.entries.map { it to it.label }) {
                    onChange(settings.copy(intent = it))
                }
                problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}

@Composable
private fun Section(title: String) {
    HorizontalDivider()
    Text(title, style = MaterialTheme.typography.titleSmall)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FormatSettingEditor(setting: FormatSetting, value: String, onChange: (String) -> Unit) {
    when (setting) {
        is FormatSetting.Choice -> Picker(setting.label, setting.options.firstOrNull { it.first == value }?.second ?: value, setting.options, onChange)
        is FormatSetting.Toggle -> Toggle(setting.label, value == FormatSetting.TRUE) {
            onChange(if (it) FormatSetting.TRUE else FormatSetting.FALSE)
        }
        is FormatSetting.Number -> OutlinedTextField(
            value, { text -> if (text.length <= 6 && text.all(Char::isDigit)) onChange(text) }, Modifier.fillMaxWidth(),
            label = { Text(setting.label) }, singleLine = true, isError = !setting.accepts(value),
            supportingText = { Text("${setting.range.first} to ${setting.range.last}") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        is FormatSetting.Text -> OutlinedTextField(
            value, { if (it.length <= FormatSetting.MAX_TEXT) onChange(it) }, Modifier.fillMaxWidth(),
            label = { Text(setting.label) }, singleLine = true, isError = !setting.accepts(value),
            placeholder = if (setting.hint.isEmpty()) null else ({ Text(setting.hint) }),
        )
    }
}

@Composable
private fun DimensionField(label: String, value: Int, modifier: Modifier, onChange: (Int) -> Unit) {
    OutlinedTextField(
        if (value == 0) "" else value.toString(),
        { text -> if (text.length <= 5 && text.all(Char::isDigit)) onChange(text.toIntOrNull() ?: 0) },
        modifier, label = { Text(label) }, placeholder = { Text("0") }, singleLine = true,
        isError = value > ExportSettings.MAX_DIMENSION,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
}

@Composable
private fun Toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked, onChange)
    }
}

@Composable
private fun <T> Picker(label: String, current: String, options: List<Pair<T, String>>, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Box {
            OutlinedButton({ open = true }) { Text(current) }
            DropdownMenu(open, { open = false }) {
                options.forEach { (value, text) ->
                    DropdownMenuItem({ Text(text) }, {
                        open = false
                        onPick(value)
                    })
                }
            }
        }
    }
}

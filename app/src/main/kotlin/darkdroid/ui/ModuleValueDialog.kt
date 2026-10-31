// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

@Composable
fun ModuleValueDialog(slider: SliderModel, onSet: (Float) -> Unit, onDismiss: () -> Unit) {
    var text by remember(slider.field.id) { mutableStateOf(slider.valueText) }
    val value = slider.parseValue(text)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(slider.field.label) },
        text = {
            OutlinedTextField(
                value = text, onValueChange = { text = it }, singleLine = true, isError = value == null,
                supportingText = {
                    Text("Range: ${slider.field.min * slider.field.displayScale} to ${slider.field.max * slider.field.displayScale}")
                },
            )
        },
        confirmButton = {
            TextButton(onClick = { value?.let(onSet) }, enabled = value != null) { Text("Apply") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

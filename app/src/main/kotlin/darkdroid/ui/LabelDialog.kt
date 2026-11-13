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

/** The pencil button's dialog: edits the instance label (multi_name) of a module card, like darktable's rename. */
@Composable
fun LabelDialog(panel: ModulePanel, currentLabel: String, onSet: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember(panel.id) { mutableStateOf(currentLabel) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename ${panel.title.substringBefore(" (")}") },
        text = {
            OutlinedTextField(
                value = text, onValueChange = { text = it.take(127) }, singleLine = true,
                label = { Text("Instance label") },
                supportingText = { Text("Empty clears the label.") },
            )
        },
        confirmButton = {
            TextButton(onClick = { onSet(text.trim()) }) { Text("Apply") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/** Thin Compose binding; the choices and combined filtering are JVM-tested in LighttableFilterTest. */
@Composable
fun LighttableFilterDialog(filter: LighttableFilter, onChange: (LighttableFilter) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Filter") },
        confirmButton = { TextButton(onDismiss) { Text("Close") } },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    Modifier.fillMaxWidth()
                        .toggleable(filter.showNonRaw, role = Role.Checkbox, onValueChange = { onChange(filter.copy(showNonRaw = it)) })
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = filter.showNonRaw, onCheckedChange = null)
                    Text("Show non-Raw images", Modifier.padding(start = 12.dp))
                }
                Text("Sidecar files", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Processing status is based only on whether an image has a matching XMP sidecar.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Column(Modifier.selectableGroup()) {
                    SidecarFilter.entries.forEach { option ->
                        Row(
                            Modifier.fillMaxWidth()
                                .selectable(option == filter.sidecars, role = Role.RadioButton, onClick = { onChange(filter.copy(sidecars = option)) })
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = option == filter.sidecars, onClick = null)
                            Text(option.label, Modifier.padding(start = 12.dp))
                        }
                    }
                }
            }
        },
    )
}

// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import droidtable.storage.ColorLabel

/** Thin Compose binding; the choices, counts and combined filtering are JVM-tested in LighttableFilterTest. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LighttableFilterDialog(
    filter: LighttableFilter,
    ratingCounts: Map<RatingFilter, Int>,
    onChange: (LighttableFilter) -> Unit,
    onDismiss: () -> Unit,
) {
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
                Text("Rating", style = MaterialTheme.typography.titleSmall)
                Column(Modifier.selectableGroup()) {
                    RatingFilter.entries.forEach { option ->
                        Row(
                            Modifier.fillMaxWidth()
                                .selectable(option == filter.rating, role = Role.RadioButton, onClick = { onChange(filter.copy(rating = option)) })
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = option == filter.rating, onClick = null)
                            Text(option.label, Modifier.weight(1f).padding(start = 12.dp))
                            Text("${ratingCounts[option] ?: 0}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Text("Color labels", style = MaterialTheme.typography.titleSmall)
                Text("Tap a color to require it, again to exclude it, a third time to ignore it.", style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ColorLabel.entries.forEach { color ->
                        val rule = filter.colors.ruleOf(color)
                        FilterChip(
                            selected = rule != ColorFilter.Rule.OFF,
                            onClick = { onChange(filter.copy(colors = filter.colors.cycled(color))) },
                            label = { Text(colorChipText(color, rule)) },
                            leadingIcon = { ColorDot(color, 12.dp) },
                        )
                    }
                }
                Row(
                    Modifier.fillMaxWidth()
                        .toggleable(filter.colors.all, role = Role.Switch, onValueChange = { onChange(filter.copy(colors = filter.colors.copy(all = it))) })
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Photo must have all required colors", Modifier.weight(1f))
                    Switch(checked = filter.colors.all, onCheckedChange = null)
                }
            }
        },
    )
}

/** darktable's label colors (`data/themes/darktable.css`, `colorlabel_*`), as a small filled circle. */
@Composable
fun ColorDot(color: ColorLabel, size: Dp, modifier: Modifier = Modifier) {
    Box(modifier.size(size).clip(CircleShape).background(labelColor(color)).border(1.dp, Color(0x99000000), CircleShape))
}

fun labelColor(color: ColorLabel): Color = when (color) {
    ColorLabel.RED -> Color(230, 0, 0)
    ColorLabel.YELLOW -> Color(255, 180, 0)
    ColorLabel.GREEN -> Color(0, 230, 0)
    ColorLabel.BLUE -> Color(40, 140, 255)
    ColorLabel.PURPLE -> Color(230, 0, 230)
}

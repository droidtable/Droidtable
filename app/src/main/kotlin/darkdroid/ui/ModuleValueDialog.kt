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

/** The math of numeric slider entry (JVM-tested in ValueEntryTest). */
object ValueEntry {
    /**
     * [text] in display units (the value times [scale] plus [offset], e.g. 100 for percent) to the native value, or
     * `null` when it is not a number or outside the hard range [min]..[max]. Accepts a decimal comma.
     */
    fun parse(text: String, min: Float, max: Float, scale: Float = 1f, offset: Float = 0f): Float? {
        val value = text.trim().replace(',', '.').toFloatOrNull()?.let { (it - offset) / scale } ?: return null
        return value.takeIf { it.isFinite() && it >= min && it <= max }
    }

    fun rangeText(min: Float, max: Float, scale: Float = 1f, offset: Float = 0f): String =
        "Range: ${min * scale + offset} to ${max * scale + offset}"
}

/** Numeric entry of a slider value: [initial] text in display units, applied through [ValueEntry.parse]. */
@Composable
fun ValueEntryDialog(
    title: String, initial: String, min: Float, max: Float, scale: Float, onSet: (Float) -> Unit, onDismiss: () -> Unit,
    offset: Float = 0f,
) {
    var text by remember(title) { mutableStateOf(initial) }
    val value = ValueEntry.parse(text, min, max, scale, offset)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text, onValueChange = { text = it }, singleLine = true, isError = value == null,
                supportingText = { Text(ValueEntry.rangeText(min, max, scale, offset)) },
            )
        },
        confirmButton = {
            TextButton(onClick = { value?.let(onSet) }, enabled = value != null) { Text("Apply") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun ModuleValueDialog(slider: SliderModel, onSet: (Float) -> Unit, onDismiss: () -> Unit) = ValueEntryDialog(
    slider.field.label, slider.valueText, slider.field.min, slider.field.max, slider.field.displayScale, onSet, onDismiss,
    slider.field.displayOffset,
)

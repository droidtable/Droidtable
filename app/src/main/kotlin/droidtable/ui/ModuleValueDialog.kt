// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType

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

    /** Whether [text] can be typed: digits, a minus sign and a decimal point or comma only (the field is numeric). */
    fun typeable(text: String): Boolean = text.all { it.isDigit() || it == '-' || it == '.' || it == ',' }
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
                // a numeric field: other characters are not taken, the keyboard is the number pad
                value = text, onValueChange = { if (ValueEntry.typeable(it)) text = it }, singleLine = true,
                isError = value == null,
                supportingText = { Text(ValueEntry.rangeText(min, max, scale, offset)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { value?.let(onSet) }),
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
    slider.label, slider.valueText, slider.field.min, slider.field.max, slider.field.displayScale, onSet, onDismiss,
    slider.field.displayOffset,
)

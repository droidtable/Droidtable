// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import droidtable.settings.DisplayBacklight

/*
 * The "Check display backlight" view (the Lighttable settings' button) and the app-window backlight it calibrates.
 * Compose UI cannot run as a JVM test, so the test pattern and the slider mapping sit in the tested
 * droidtable.settings.DisplayBacklight; what remains here is drawing and wiring, checked on the phone.
 */

/**
 * Applies [brightness] to the app window (WindowManager.LayoutParams.screenBrightness, `null` = the system default)
 * while the effect is active, and restores the previous value on dispose. Called once from [DroidtableApp] with the
 * check view's draft while it is open, otherwise with the persisted [DarkroomViewModel.displayBacklight].
 */
@Composable
fun ApplyWindowBacklight(brightness: Float?) {
    val view = LocalView.current
    DisposableEffect(view, brightness) {
        val window = (view.context as? ComponentActivity)?.window
        if (window == null) return@DisposableEffect onDispose { }
        val previous = window.attributes.screenBrightness
        window.attributes = window.attributes.apply {
            screenBrightness = brightness ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
        onDispose { window.attributes = window.attributes.apply { screenBrightness = previous } }
    }
}

/**
 * The full-screen calibration view: the black-point test strip on black and a slider that live-sets the app window's
 * backlight, so the user can pick the level where the darkest patches are just barely distinguishable. "Use for
 * editing" persists the draft ([DarkroomViewModel.chooseDisplayBacklight]); "System default" clears it. X and the back
 * gesture close the view without changing anything.
 */
@Composable
fun BacklightCheckScreen(model: DarkroomViewModel) {
    BackHandler { model.closeBacklightCheck() }
    val draft = model.backlightDraft
    Column(Modifier.fillMaxSize().background(Color.Black).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(model::closeBacklightCheck) { Text("\u2715", color = Color.White, fontSize = 22.sp) }
            Text("Check display backlight", Modifier.weight(1f), color = Color.White, style = MaterialTheme.typography.titleMedium)
        }
        Text(
            "Drag the slider until the darkest grey patches on the left are just barely distinguishable from the black " +
                "background. A lower backlight can hide shadow detail; the app window cannot go brighter than the system backlight.",
            color = Color.White.copy(alpha = 0.8f), style = MaterialTheme.typography.bodyMedium,
        )
        Canvas(Modifier.fillMaxWidth().weight(1f)) {
            val patches = DisplayBacklight.BLACK_POINT_PATCHES
            val patchWidth = size.width / patches.size
            val stripHeight = size.height * 0.3f
            val top = (size.height - stripHeight) / 2
            patches.forEachIndexed { i, level ->
                // +1 px so neighbouring patches do not show a seam
                drawRect(Color(level, level, level), Offset(i * patchWidth, top), Size(patchWidth + 1f, stripHeight))
            }
            drawRect(Color.White.copy(alpha = 0.6f), Offset(0f, top), Size(size.width, stripHeight), style = Stroke(1.dp.toPx()))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("black point", color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.labelSmall)
            Text("white", color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.labelSmall)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("dimmer", color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.labelSmall)
            Text(
                "%.0f %%".format(DisplayBacklight.brightnessToSlider(draft) * 100),
                color = Color.White, style = MaterialTheme.typography.labelMedium,
            )
            Text("full", color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.labelSmall)
        }
        Slider(
            value = DisplayBacklight.brightnessToSlider(draft),
            onValueChange = { model.updateBacklightDraft(DisplayBacklight.sliderToBrightness(it)) },
            valueRange = 0f..1f,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton({ model.chooseDisplayBacklight(draft) }, Modifier.weight(1f)) { Text("Use for editing") }
            OutlinedButton({ model.chooseDisplayBacklight(null) }, Modifier.weight(1f)) { Text("System default") }
        }
        val persisted = model.displayBacklight
        Text(
            if (persisted == null) "Editing uses the system backlight."
            else "Editing uses %.0f %% of the backlight.".format(persisted * 100),
            color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.labelMedium,
        )
    }
}

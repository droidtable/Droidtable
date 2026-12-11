// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sqrt

/*
 * darktable's mask mode icons (dtgtk/paint.c: dtgtk_cairo_paint_cancel, _masks_uniform, _masks_drawn,
 * _masks_parametric, _masks_drawn_and_parametric, _masks_raster), ported line by line from cairo to a Compose
 * Canvas: PREAMBLE's square of side min(w, h) * scaling centred in the box, its offset, round caps and the line
 * width of 1.618 / hypot(xx, yy) device pixels (here scaled by the density), and _gradient_arc's 16 grey steps.
 * Drawing only; checked on the phone.
 */

private fun DrawScope.preamble(scaling: Float, xOffset: Float, yOffset: Float, block: DrawScope.(s: Float, lw: Float) -> Unit) {
    val s = min(size.width, size.height) * scaling
    val left = size.width / 2 - s / 2 + xOffset * s
    val top = size.height / 2 - s / 2 + yOffset * s
    // cairo's line width 1.618 / hypot(s, s) in user units is 1.618 / sqrt(2) device pixels; scaled for the screen
    val lw = 1.618f / sqrt(2f) * density
    drawContext.transform.translate(left, top)
    block(s, lw)
    drawContext.transform.translate(-left, -top)
}

private fun DrawScope.polyline(s: Float, color: Color, lw: Float, vararg xy: Float, close: Boolean = false) {
    val p = Path()
    p.moveTo(xy[0] * s, xy[1] * s)
    for (i in 2 until xy.size step 2) p.lineTo(xy[i] * s, xy[i + 1] * s)
    if (close) p.close()
    drawPath(p, color, style = Stroke(lw, cap = StrokeCap.Round))
}

private fun DrawScope.triangle(s: Float, color: Color, vararg xy: Float) {
    val p = Path()
    p.moveTo(xy[0] * s, xy[1] * s)
    p.lineTo(xy[2] * s, xy[3] * s)
    p.lineTo(xy[4] * s, xy[5] * s)
    p.close()
    drawPath(p, color)
}

/** _gradient_arc: 16 arc pieces from [from] to [to] (cairo angles, +π) shaded from grey [start] to the tint's grey. */
private fun DrawScope.gradientArc(s: Float, tint: Color, cx: Float, cy: Float, r: Float, from: Double, to: Double, start: Float) {
    val steps = 16
    val a0 = from + PI
    val a1 = to + PI
    val step = (a1 - a0) / steps
    val end = tint.red
    for (i in 0 until steps) {
        val grey = start + i * (end - start) / steps
        val sweep = Math.toDegrees(step).toFloat()
        drawArc(
            Color(grey, grey, grey, tint.alpha), Math.toDegrees(a0 + i * step).toFloat(), sweep, false,
            topLeft = Offset((cx - r) * s, (cy - r) * s), size = Size(2 * r * s, 2 * r * s),
            style = Stroke(0.125f * s),
        )
    }
}

private fun DrawScope.pencil(s: Float, tint: Color, lw: Float, lineStart: Float) {
    polyline(s, tint, lw, 1.0f, 1.0f, 0.9f, 0.7f, 0.2f, 0.0f, 0.0f, 0.2f, 0.7f, 0.9f, 1.0f, 1.0f)
    polyline(s, tint, lw, 0.8f, 0.8f, lineStart, lineStart)
    polyline(s, tint, lw, 0.9f, 0.7f, 0.7f, 0.9f)
    polyline(s, tint, lw, 1.05f, 1.05f, 0.95f, 0.95f)
}

/** The icon of one mask mode button, in [tint] (darktable draws its icons in the widget's foreground colour). */
@Composable
fun MaskModeIcon(mode: MaskEditor.Mode, tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.semantics { contentDescription = mode.label }) {
        when (mode) {
            MaskEditor.Mode.OFF -> preamble(1f, 0f, 0f) { s, lw ->
                polyline(s, tint, lw, 0.85f, 0.15f, 0.15f, 0.85f)
                polyline(s, tint, lw, 0.15f, 0.15f, 0.85f, 0.85f)
            }
            MaskEditor.Mode.UNIFORM -> preamble(0.95f, 0f, 0f) { s, lw ->
                drawCircle(tint, 0.5f * s, Offset(0.5f * s, 0.5f * s), style = Stroke(lw))
            }
            MaskEditor.Mode.DRAWN -> preamble(0.9f, 0f, 0f) { s, lw -> pencil(s, tint, lw, 0.15f) }
            MaskEditor.Mode.PARAMETRIC -> preamble(0.95f, 0f, 0f) { s, _ ->
                gradientArc(s, tint, 0.5f, 0.5f, 0.5f, -PI / 3, PI + PI / 3, tint.red / 4)
                triangle(s, tint, 1f, 0.2f, 1.2f, 0.2f, 1.1f, 0f)
                triangle(s, tint, 1.1f, 0.6f, 1.325f, 0.55f, 1.275f, 0.75f)
            }
            MaskEditor.Mode.BOTH -> preamble(1.05f, -0.1f, -0.05f) { s, lw ->
                gradientArc(s, tint, 0.75f, 0.6f, 0.4f, -PI / 3, PI + PI / 3, tint.red / 4)
                triangle(s, tint, 1.2f, 0.35f, 1.35f, 0.35f, 1.275f, 0.15f)
                triangle(s, tint, 1.25f, 0.7f, 1.4f, 0.6f, 1.4f, 0.8f)
                // cairo_scale(0.8) then translate(0.05, -0.05): the pencil in a smaller frame
                val k = 0.8f
                drawContext.transform.translate(0.05f * k * s, -0.05f * k * s)
                pencil(s * k, tint, lw, 0.25f)
                drawContext.transform.translate(-0.05f * k * s, 0.05f * k * s)
            }
            MaskEditor.Mode.RASTER -> preamble(1f, 0f, 0f) { s, _ ->
                val circle = Path().apply { addOval(Rect(0f, 0f, s, s)) }
                clipPath(circle) {
                    for (i in 0 until 4) for (j in 0 until 4) {
                        if ((i + j) % 2 == 1) drawRect(tint, Offset(i * s / 4, j * s / 4), Size(s / 4, s / 4))
                    }
                }
            }
        }
    }
}

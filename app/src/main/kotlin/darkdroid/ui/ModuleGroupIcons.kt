// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke

/**
 * darktable's module-group icons, drawn like dtgtk/paint.c `dtgtk_cairo_paint_modulegroup_*`: the unit square scaled
 * by 1.1 (`PREAMBLE(1.1, ...)`) and centred, round line caps. Drawn on a Canvas because the color icon's gradient
 * would be lost to an Icon's tint. Compose drawing; not unit-tested (the coordinates are darktable's).
 */
@Composable
fun ModuleGroupIconImage(icon: ModuleGroupIcon, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val s = size.minDimension * 1.1f
        val ox = (size.width - s) / 2
        val oy = (size.height - s) / 2
        fun p(x: Double, y: Double) = Offset(ox + (x * s).toFloat(), oy + (y * s).toFloat())
        val stroke = Stroke(width = size.minDimension * 0.065f, cap = StrokeCap.Round)
        fun circle(cx: Double, start: Float, sweep: Float) {
            val r = (0.40 * s).toFloat()
            val c = p(cx, 0.5)
            drawArc(color, start, sweep, false, Offset(c.x - r, c.y - r), Size(2 * r, 2 * r), style = stroke)
        }
        when (icon) {
            ModuleGroupIcon.ACTIVE -> {
                circle(0.5, -50f, 280f)
                drawLine(color, p(0.5, 0.05), p(0.5, 0.40), stroke.width, StrokeCap.Round)
            }
            ModuleGroupIcon.BASIC -> circle(0.5, 0f, 360f)
            ModuleGroupIcon.COLOR -> {
                circle(0.5, 0f, 360f)
                val a = 0.6f
                drawCircle(
                    Brush.horizontalGradient(
                        0f to Color(1f, 0f, 0f, a), 0.1f to Color(1f, 0f, 0f, a), 0.5f to Color(0f, 1f, 0f, a),
                        0.9f to Color(0f, 0f, 1f, a), 1f to Color(0f, 0f, 1f, a),
                        startX = p(0.0, 0.0).x, endX = p(1.0, 0.0).x,
                    ),
                    (0.40 * s).toFloat(), p(0.5, 0.5),
                )
            }
            ModuleGroupIcon.CORRECT -> {
                circle(0.42, 0f, 180f)
                circle(0.58, 180f, 180f)
            }
            ModuleGroupIcon.EFFECT -> {
                circle(0.5, 0f, 360f)
                sparkles(::p, color, stroke)
            }
        }
    }
}

private fun DrawScope.sparkles(p: (Double, Double) -> Offset, color: Color, stroke: Stroke) {
    val path = Path()
    fun poly(points: DoubleArray, close: Boolean) {
        p(points[0], points[1]).let { path.moveTo(it.x, it.y) }
        for (i in 2 until points.size step 2) p(points[i], points[i + 1]).let { path.lineTo(it.x, it.y) }
        if (close) path.close()
    }
    poly(doubleArrayOf(
        0.378, 0.502, 0.522, 0.549, 0.564, 0.693, 0.653, 0.569, 0.802, 0.573,
        0.712, 0.449, 0.762, 0.308, 0.618, 0.356, 0.500, 0.264, 0.500, 0.417,
    ), close = true)
    // darktable leaves this one open
    poly(doubleArrayOf(
        0.269, 0.717, 0.322, 0.735, 0.337, 0.787, 0.370, 0.742, 0.424, 0.743,
        0.391, 0.698, 0.409, 0.646, 0.357, 0.664, 0.314, 0.630, 0.314, 0.686,
    ), close = false)
    poly(doubleArrayOf(
        0.217, 0.366, 0.271, 0.384, 0.286, 0.437, 0.319, 0.391, 0.374, 0.393,
        0.341, 0.347, 0.360, 0.295, 0.306, 0.312, 0.263, 0.279, 0.263, 0.335,
    ), close = true)
    drawPath(path, color, style = stroke)
}

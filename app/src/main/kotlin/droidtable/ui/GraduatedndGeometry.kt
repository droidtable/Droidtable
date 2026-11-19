// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.GradientPoint
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Conversion between the graduated density module's line parameters and a gradient mask form, in darktable's
 * stored mask coordinates (fractions of the pixelpipe input, see [MaskSpace]).
 *
 * Desktop stores the line in the module params: `rotation` (degrees, [-180, 180]) and `offset` (percent). In
 * graduatednd.c's process(), with v = deg2rad(-rotation), the mid-density line (length = 0) in per-axis input
 * fractions (u, w) is
 *
 *     sin(rotation) * u + cos(rotation) * w = (sin(rotation) + cos(rotation) - 1 + 2*offset/100) / 2
 *
 * (derived from length = sin(v)*(2u-1) - cos(v)*2w + cos(v) - 1 + 2*offset/100; the same line desktop's
 * _set_grad_from_points/_set_points_from_grad produce). A gradient form's line (masks/gradient.c, curvature 0) in
 * input pixels is  sin(rg)*X + cos(rg)*Y = sin(rg)*ax*W + cos(rg)*ay*H  with the form's `rotation` rg in isotropic
 * pixel space. Matching both lines (parallel normals in pixel space, (sin rp / W, cos rp / H) ~ (sin rg, cos rg))
 * gives the conversions below. With W = H they reduce to the identity rg = rp, as desktop's square drag does.
 *
 * The app positions the line with the mask views: the mask editor shows the line as one gradient form (built by
 * [paramsToLine]) and, on accept, [lineToParams] turns the drawn/edited gradient back into the params pair.
 *
 * Pure JVM logic; JVM-tested in GraduatedndTest.
 */
object GraduatedndGeometry {

    /** Wraps an angle in degrees to (-180, 180]. */
    fun wrapDegrees(deg: Float): Float {
        var d = deg % 360f
        if (d <= -180f) d += 360f
        if (d > 180f) d -= 360f
        return d
    }

    /**
     * The gradient form (anchor + rotation; compression/steepness/curvature left at display defaults) that
     * visualizes the line of the given params. The anchor is the line's point closest to the image center.
     */
    fun paramsToLine(rotation: Float, offset: Float, space: MaskSpace): GradientPoint {
        val rp = Math.toRadians(rotation.toDouble())
        val sinRp = sin(rp).toFloat()
        val cosRp = cos(rp).toFloat()
        // gradient form rotation: isotropic-pixel angle of the same line (see class doc)
        val rg = wrapDegrees(Math.toDegrees(atan2((space.height * sinRp).toDouble(), (space.width * cosRp).toDouble())).toFloat())
        // line: sin(rp)*u + cos(rp)*w = C; project the image center (0.5, 0.5) onto it
        val c = (sinRp + cosRp - 1f + 2f * offset / 100f) / 2f
        val nDotCenter = 0.5f * sinRp + 0.5f * cosRp
        val ax = (0.5f + sinRp * (c - nDotCenter)).coerceIn(0f, 1f)
        val ay = (0.5f + cosRp * (c - nDotCenter)).coerceIn(0f, 1f)
        return GradientPoint(ax, ay, rg, 0.5f, 0f, 0f, 1)
    }

    /**
     * The params pair (rotation degrees, offset percent) of the line through the gradient form's anchor with the
     * form's rotation — the inverse of [paramsToLine] (see class doc for the derivation; matches desktop's
     * _set_grad_from_points offset formula). [offset] is clamped to [offsetMin]..[offsetMax].
     */
    fun lineToParams(anchorX: Float, anchorY: Float, gradientRotation: Float, space: MaskSpace,
                     offsetMin: Float = -100f, offsetMax: Float = 200f): Pair<Float, Float> {
        val rg = Math.toRadians(gradientRotation.toDouble())
        val rp = wrapDegrees(Math.toDegrees(atan2((space.width * sin(rg)), (space.height * cos(rg)))).toFloat())
        val sinRp = sin(Math.toRadians(rp.toDouble())).toFloat()
        val cosRp = cos(Math.toRadians(rp.toDouble())).toFloat()
        val offset = (50f * (2f * sinRp * anchorX + 2f * cosRp * anchorY - sinRp - cosRp + 1f))
            .coerceIn(offsetMin, offsetMax)
        return rp to offset
    }
}

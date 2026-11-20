// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.GradientPoint
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Conversion between the graduated density module's params (rotation, offset, hardness) and the gradient form the
 * "Edit graduated density" view shows, in the module's OWN frame: fractions of the graduatednd instance's buffer
 * ([MaskSpace] of dd_host_module_geometry: its piece->buf_out, right after crop in the pipe — not the pipe input of
 * the drawn masks). Desktop maps its line the same way (_set_grad_from_points: distort_backtransform DIR_FORW_EXCL,
 * then / piece->buf_out).
 *
 * graduatednd.c process(), with v = deg2rad(-rotation), in per-axis buffer fractions (u, w):
 *
 *     L = sin(v)*(2u-1) - 2*cos(v)*w + cos(v) - 1 + 2*offset/100,   density = 2^(D * clip(0.5 + L * fh))
 *     fh = (1/R) / (1 - (0.5 + hardness/100 * 0.9/2)) * 0.5,  R = hypot(W, H) / H
 *
 * so the mid-density line is L = 0 — sin(rotation) * u + cos(rotation) * w = (sin(rotation) + cos(rotation) - 1 +
 * 2*offset/100) / 2 — and the density ramp runs between the parallel lines L = -+0.5/fh = -+R*(0.5 - 0.45*hardness/100).
 * A gradient form's line (masks/gradient.c, curvature 0) in buffer pixels is sin(rg)*X + cos(rg)*Y = const with its
 * `rotation` rg in isotropic pixel space; matching the normals, (sin rp / W, cos rp / H) ~ (sin rg, cos rg), gives the
 * rotation conversion (with W = H the identity, as desktop's square drag). The ramp edges become the form's border
 * lines: its compression (input diagonals from the line, [MaskOutlines.gradientBorders]) is the ramp half-width in
 * pixels, 0.5/fh / |grad L|, |grad L| = 2*sqrt(sin^2(rp)/W^2 + cos^2(rp)/H^2), over hypot(W, H). The rising side of
 * the form ((-sin rg, -cos rg)) is the side L grows towards: the dense side.
 *
 * Pure JVM logic; JVM-tested in GraduatedndTest.
 */
object GraduatedndGeometry {

    /** The module's line params. */
    data class Params(val rotation: Float, val offset: Float, val hardness: Float)

    /** Wraps an angle in degrees to (-180, 180]. */
    fun wrapDegrees(deg: Float): Float {
        var d = deg % 360f
        if (d <= -180f) d += 360f
        if (d > 180f) d -= 360f
        return d
    }

    /** graduatednd.c's R = hypot(hw, hh) / hh of the buffer. */
    private fun radius(space: MaskSpace) = hypot(space.width, space.height) / space.height

    /** |grad L| in 1 / buffer pixels for the params rotation [rotation] (degrees). */
    private fun gradient(rotation: Float, space: MaskSpace): Float {
        val r = Math.toRadians(rotation.toDouble())
        val sx = sin(r) / space.width
        val cy = cos(r) / space.height
        return (2.0 * sqrt(sx * sx + cy * cy)).toFloat()
    }

    /** The ramp half-width in input diagonals (the gradient form's compression) for [hardness] percent. */
    fun hardnessToCompression(hardness: Float, rotation: Float, space: MaskSpace): Float {
        val halfL = radius(space) * (0.5f - 0.45f * hardness.coerceIn(0f, 100f) / 100f)
        return halfL / (gradient(rotation, space) * hypot(space.width, space.height))
    }

    /** The inverse of [hardnessToCompression], clamped to the module's 0..100 % (the ramp cannot get wider/narrower). */
    fun compressionToHardness(compression: Float, rotation: Float, space: MaskSpace): Float {
        val halfL = compression * gradient(rotation, space) * hypot(space.width, space.height)
        return ((0.5f - halfL / radius(space)) / 0.45f * 100f).coerceIn(0f, 100f)
    }

    /**
     * The straight gradient form (anchor, rotation, compression = ramp half-width) of the given params. The anchor is
     * the line's point nearest to the buffer center (it may lie outside the image for an offset line).
     */
    fun paramsToLine(rotation: Float, offset: Float, hardness: Float, space: MaskSpace): GradientPoint {
        val rp = Math.toRadians(rotation.toDouble())
        val sinRp = sin(rp).toFloat()
        val cosRp = cos(rp).toFloat()
        val rg = wrapDegrees(Math.toDegrees(atan2((space.height * sinRp).toDouble(), (space.width * cosRp).toDouble())).toFloat())
        // line: sin(rp)*u + cos(rp)*w = C, normal (sin rp, cos rp) in fractions; project the center (0.5, 0.5) onto it
        // along the pixel-space normal (sin rp / W^2, cos rp / H^2) in fractions, so the anchor is the nearest point
        val c = (sinRp + cosRp - 1f + 2f * offset / 100f) / 2f
        val nDotCenter = 0.5f * sinRp + 0.5f * cosRp
        val dx = sinRp / (space.width * space.width)
        val dy = cosRp / (space.height * space.height)
        val t = (c - nDotCenter) / (sinRp * dx + cosRp * dy)
        val ax = 0.5f + t * dx
        val ay = 0.5f + t * dy
        return GradientPoint(ax, ay, rg, hardnessToCompression(hardness, rotation, space), 0f, 0f, 1)
    }

    /**
     * The params of the line through the form's anchor with the form's rotation and ramp half-width — the inverse of
     * [paramsToLine] (the offset matches desktop's _set_grad_from_points). [Params.offset] is clamped to
     * [offsetMin]..[offsetMax], [Params.hardness] to 0..100.
     */
    fun lineToParams(p: GradientPoint, space: MaskSpace, offsetMin: Float = -100f, offsetMax: Float = 200f): Params {
        val rg = Math.toRadians(p.rotation.toDouble())
        val rp = wrapDegrees(Math.toDegrees(atan2(space.width * sin(rg), space.height * cos(rg))).toFloat())
        val sinRp = sin(Math.toRadians(rp.toDouble())).toFloat()
        val cosRp = cos(Math.toRadians(rp.toDouble())).toFloat()
        val offset = (50f * (2f * sinRp * p.anchorX + 2f * cosRp * p.anchorY - sinRp - cosRp + 1f))
            .coerceIn(offsetMin, offsetMax)
        return Params(rp, offset, compressionToHardness(p.compression, rp, space))
    }
}

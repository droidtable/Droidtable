// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import darkdroid.storage.ColorHarmonizerMath
import darkdroid.storage.ModuleLayouts

/**
 * The drawing math of the color harmonizer card, ported from darktable 5.6.2's colorharmonizer.c
 * (`_paint_hue_slider`, `_paint_sat_slider`, `_swatch_draw_callback`, `get_harmony_nodes`): the hue sliders' RYB
 * rainbow tracks, the per-node gray→color saturation tracks, the node swatch colors and the harmony node angles
 * for the RYB vectorscope guide. JVM-tested in ColorHarmonizerGeometryTest; the composables only draw and wire.
 */
object ColorHarmonizerGeometry {
    /** darktable's `DT_BAUHAUS_SLIDER_MAX_STOPS`. */
    const val STOPS = 20

    /**
     * `_paint_hue_slider`: the track of a hue slider (degrees 0..360 = RYB wheel fractions 0..1) is the RYB
     * rainbow. Stops are fractions of the slider's hard range [hardMin]..[hardMax], mapped into [visible].
     */
    fun hueStops(hardMin: Float = 0f, hardMax: Float = 360f, visible: ClosedFloatingPointRange<Float>): List<Pair<Float, FloatArray>> =
        PrimariesGradient.window(
            (0 until STOPS).map { i ->
                val stop = i / (STOPS - 1f)
                // slider positions are RYB fractions; convert to UCS for the color (colorharmonizer.c comment)
                stop to ColorHarmonizerMath.hueToSrgb(ColorHarmonizerMath.rybToUcs(stop))
            },
            hardMin, hardMax, visible,
        )

    /**
     * `_paint_sat_slider`: the track of a node's saturation slider (0..2, neutral 1 = the swatch chroma at the
     * half stop): gray to full color at the node's hue [nodeUcs], mapped into [visible].
     */
    fun satStops(nodeUcs: Float, hardMin: Float = 0f, hardMax: Float = 2f, visible: ClosedFloatingPointRange<Float>): List<Pair<Float, FloatArray>> {
        val cLo = ColorHarmonizerMath.findMaxChroma(nodeUcs)
        val cSwatch = cLo * 0.85f
        return PrimariesGradient.window(
            (0 until STOPS).map { i ->
                val stop = i / (STOPS - 1f)
                val c = if (stop <= 0.5f) stop * 2f * cSwatch else cSwatch + (stop - 0.5f) * 2f * (cLo - cSwatch)
                stop to ColorHarmonizerMath.ucsJchToSrgb(0.65f, c, nodeUcs)
            },
            hardMin, hardMax, visible,
        )
    }

    /** `_swatch_draw_callback`: the color of a harmony node swatch. */
    fun swatchColor(nodeUcs: Float): FloatArray = ColorHarmonizerMath.hueToSrgb(nodeUcs)

    /**
     * The harmony nodes of the module's current values as UCS hue fractions (`get_harmony_nodes`): the custom
     * rule takes the first [numNodes] custom hues; a named rule places its nodes around the anchor.
     */
    fun harmonyNodesUcs(rule: Int, anchorDeg: Float, customDegs: List<Float>, numNodes: Int): FloatArray {
        if (rule == ColorHarmonizerMath.RULE_CUSTOM) {
            val n = numNodes.coerceIn(1, ColorHarmonizerMath.MAX_NODES)
            return FloatArray(n) { i -> ColorHarmonizerMath.rybToUcs((customDegs.getOrElse(i) { 0f }) / 360f) }
        }
        return ColorHarmonizerMath.harmonyNodes(rule, ColorHarmonizerMath.rybToUcs(anchorDeg / 360f))
    }

    /** The harmony node angles in RYB wheel degrees, for the vectorscope guide overlay. */
    fun guideAngles(rule: Int, anchorDeg: Float, customDegs: List<Float>, numNodes: Int): List<Float> =
        harmonyNodesUcs(rule, anchorDeg, customDegs, numNodes).map { ColorHarmonizerMath.ucsToRyb(it) * 360f }

    /** The node UCS hues of a panel's current slider values (for the swatch row and saturation tracks). */
    fun panelNodes(panel: ModulePanel): FloatArray {
        val rule = Math.round(panel.sliders.first { it.field == ModuleLayouts.CH_RULE }.value)
        val anchor = panel.sliders.first { it.field == ModuleLayouts.CH_ANCHOR }.value
        val numNodes = Math.round(panel.sliders.first { it.field == ModuleLayouts.CH_NUM_NODES }.value)
        val custom = ModuleLayouts.CH_CUSTOM_HUE.map { f -> panel.sliders.first { it.field == f }.value }
        return harmonyNodesUcs(rule, anchor, custom, numNodes)
    }
}

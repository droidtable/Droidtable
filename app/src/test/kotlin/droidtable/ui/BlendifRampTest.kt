// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.BlendParams
import droidtable.storage.ModuleLayouts
import droidtable.storage.XmpCanonical
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The 4-marker blendif ramp of darktable's gradient slider (dtgtk/gradientslider.c's clamp/hit test,
 * blend.c's `_blendif_compute_factor` curve) behind the MaskScreens ramp slider.
 */
class BlendifRampTest {
    private fun ramp(vararg p: Float) = floatArrayOf(*p)

    @Test
    fun positionsReadTheBlendParams() {
        val blend = BlendParams.parse(XmpCanonical.decodeBlob(ModuleLayouts.DEFAULT_BLEND_HEX))
        // the default ramp of every channel is 0,0,1,1 (Blendif.DEFAULT_RAMP)
        assertArrayEquals(ramp(0f, 0f, 1f, 1f), BlendifRamp.positions(blend, 0), 0f)
        blend.setBlendifParam(3, 2, 0.5f)
        assertArrayEquals(ramp(0f, 0f, 0.5f, 1f), BlendifRamp.positions(blend, 3), 0f)
    }

    @Test
    fun moveMarkerClampsToNeighboursLikeGradientslider() {
        val p = ramp(0.2f, 0.4f, 0.6f, 0.8f)
        // marker k stays within [p[k-1], p[k+1]] (gradientslider.c `_clamp_marker`), ends within 0..1
        assertArrayEquals(ramp(0.2f, 0.6f, 0.6f, 0.8f), BlendifRamp.moveMarker(p, 1, 0.9f), 0f)
        assertArrayEquals(ramp(0.2f, 0.2f, 0.6f, 0.8f), BlendifRamp.moveMarker(p, 1, 0.05f), 0f)
        assertArrayEquals(ramp(0f, 0.4f, 0.6f, 0.8f), BlendifRamp.moveMarker(p, 0, -1f), 0f)
        assertArrayEquals(ramp(0.2f, 0.4f, 0.6f, 1f), BlendifRamp.moveMarker(p, 3, 2f), 0f)
        // the source array is untouched
        assertArrayEquals(ramp(0.2f, 0.4f, 0.6f, 0.8f), p, 0f)
    }

    @Test
    fun markerAtPrefersTheTouchedSide() {
        val p = ramp(0.2f, 0.4f, 0.6f, 0.8f)
        // markers 1,2 live above the track, 0,3 below it (blend_gui.c's marker styles): a touch
        // only grabs the markers of its own side
        assertEquals(2, BlendifRamp.markerAt(p, 0.61f, up = true, tol = 0.06f))
        assertEquals(-1, BlendifRamp.markerAt(p, 0.61f, up = false, tol = 0.06f))
        assertEquals(3, BlendifRamp.markerAt(p, 0.79f, up = false, tol = 0.06f))
        assertEquals(1, BlendifRamp.markerAt(p, 0.39f, up = true, tol = 0.06f))
        assertEquals(0, BlendifRamp.markerAt(p, 0.21f, up = false, tol = 0.06f))
        // nothing close enough on that side
        assertEquals(-1, BlendifRamp.markerAt(p, 0.19f, up = true, tol = 0.06f))
        assertEquals(-1, BlendifRamp.markerAt(p, 0.95f, up = true, tol = 0.06f))
        // two markers at the same x: the first of the side wins
        assertEquals(1, BlendifRamp.markerAt(ramp(0.3f, 0.5f, 0.5f, 0.7f), 0.5f, up = true, tol = 0.06f))
        // the UI grabs with tol 0.08 of the track width (MaskScreens.kt)
        assertEquals(2, BlendifRamp.markerAt(p, 0.53f, up = true, tol = 0.08f))
        assertEquals(-1, BlendifRamp.markerAt(p, 0.53f, up = true, tol = 0.06f))
    }

    @Test
    fun factorAtIsBlendifComputeFactor() {
        val def = ramp(0f, 0f, 1f, 1f)
        // the default ramp passes everything but exactly 0
        assertEquals(0f, BlendifRamp.factorAt(def, 0f, invert = false), 1e-6f)
        assertEquals(1f, BlendifRamp.factorAt(def, 0.5f, invert = false), 1e-6f)
        assertEquals(1f, BlendifRamp.factorAt(def, 1f, invert = false), 1e-6f)
        assertEquals(0f, BlendifRamp.factorAt(def, 0.5f, invert = true), 1e-6f)
        val p = ramp(0.2f, 0.4f, 0.6f, 0.8f)
        assertEquals(0f, BlendifRamp.factorAt(p, 0.1f, invert = false), 1e-6f)
        assertEquals(0f, BlendifRamp.factorAt(p, 0.2f, invert = false), 1e-6f)
        assertEquals(0.5f, BlendifRamp.factorAt(p, 0.3f, invert = false), 1e-6f)
        assertEquals(1f, BlendifRamp.factorAt(p, 0.4f, invert = false), 1e-6f)
        assertEquals(1f, BlendifRamp.factorAt(p, 0.5f, invert = false), 1e-6f)
        assertEquals(1f, BlendifRamp.factorAt(p, 0.6f, invert = false), 1e-6f)
        assertEquals(0.5f, BlendifRamp.factorAt(p, 0.7f, invert = false), 1e-6f)
        assertEquals(0f, BlendifRamp.factorAt(p, 0.8f, invert = false), 1e-6f)
        assertEquals(0f, BlendifRamp.factorAt(p, 0.9f, invert = false), 1e-6f)
        // inverted polarity flips the curve
        assertEquals(0.5f, BlendifRamp.factorAt(p, 0.3f, invert = true), 1e-6f)
        assertEquals(0f, BlendifRamp.factorAt(p, 0.5f, invert = true), 1e-6f)
        assertEquals(1f, BlendifRamp.factorAt(p, 0.1f, invert = true), 1e-6f)
    }
}

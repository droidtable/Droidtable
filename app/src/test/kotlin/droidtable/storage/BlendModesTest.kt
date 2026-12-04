// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [BlendModes]: blend.h's values and blend_gui.c's per-colorspace combo sections and fulcrum rule. */
class BlendModesTest {

    private fun labels(cst: Int) = BlendModes.sectionsFor(cst).map { s -> s.title to s.modes.map(BlendModes::label) }

    @Test
    fun valuesMatchBlendH() {
        assertEquals(0x18, BlendModes.NORMAL2)
        assertEquals(BlendModes.NORMAL2, BlendModes.DEFAULT)
        assertEquals(0x04, BlendModes.MULTIPLY)
        assertEquals(0x29, BlendModes.HARMONIC_MEAN)
        assertEquals(0x80000000.toInt(), BlendModes.REVERSE)
    }

    @Test
    fun labAndDisplaySectionsFollowBlendGui() {
        assertEquals(
            listOf(
                "normal & difference" to listOf("normal", "average", "difference", "normal bounded"),
                "lighten" to listOf("lighten", "addition", "screen"),
                "darken" to listOf("darken", "subtract", "multiply"),
                "contrast enhancing" to listOf("overlay", "softlight", "hardlight", "vividlight", "linearlight", "pinlight"),
                "color channel" to listOf("Lab lightness", "Lab a-channel", "Lab b-channel", "Lab color", "hue", "color", "coloradjustment"),
                "chromaticity & lightness" to listOf("lightness", "chromaticity"),
            ),
            labels(BlendColorspace.LAB),
        )
        val display = labels(BlendColorspace.RGB_DISPLAY)
        assertEquals(
            listOf("RGB red channel", "RGB green channel", "RGB blue channel", "HSV value", "HSV color", "hue", "color", "coloradjustment"),
            display.first { it.first == "color channel" }.second,
        )
    }

    @Test
    fun rawHasNoColorChannelSections() {
        assertEquals(
            listOf("normal & difference", "lighten", "darken", "contrast enhancing"),
            labels(BlendColorspace.RAW).map { it.first },
        )
    }

    @Test
    fun sceneSectionsFollowBlendGui() {
        assertEquals(
            listOf(
                "normal & arithmetic" to listOf(
                    "normal", "average", "difference",
                    "multiply", "divide", "addition", "subtract", "geometric mean", "harmonic mean",
                ),
                "color channel" to listOf("RGB red channel", "RGB green channel", "RGB blue channel"),
                "chromaticity & lightness" to listOf("lightness", "chromaticity"),
            ),
            labels(BlendColorspace.RGB_SCENE),
        )
    }

    @Test
    fun noColorspaceHasNoCombo() {
        assertTrue(BlendModes.sectionsFor(BlendColorspace.NONE).isEmpty())
    }

    @Test
    fun aModeNotOfferedIsListedAsDeprecated() {
        // overlay is not offered in scene-referred RGB; a sidecar may still carry it
        val sections = BlendModes.sectionsFor(BlendColorspace.RGB_SCENE, BlendModes.OVERLAY or BlendModes.REVERSE)
        assertEquals(BlendModes.Section("deprecated", listOf(BlendModes.OVERLAY)), sections.last())
        // an offered mode adds nothing
        assertEquals(3, BlendModes.sectionsFor(BlendColorspace.RGB_SCENE, BlendModes.MULTIPLY).size)
        assertEquals("subtract inverse (deprecated)", BlendModes.label(BlendModes.SUBTRACT_INVERSE))
        assertEquals("unknown (99)", BlendModes.label(99))
    }

    @Test
    fun fulcrumOnlyForSceneArithmeticAndChannelModes() {
        val scene = BlendColorspace.RGB_SCENE
        for (m in listOf(BlendModes.ADD, BlendModes.MULTIPLY, BlendModes.SUBTRACT, BlendModes.DIVIDE, BlendModes.RGB_R, BlendModes.RGB_B)) {
            assertTrue(BlendModes.fulcrumEnabled(scene, m))
            assertTrue(BlendModes.fulcrumEnabled(scene, m or BlendModes.REVERSE))
        }
        assertFalse(BlendModes.fulcrumEnabled(scene, BlendModes.NORMAL2))
        assertFalse(BlendModes.fulcrumEnabled(scene, BlendModes.GEOMETRIC_MEAN))
        assertFalse(BlendModes.fulcrumEnabled(BlendColorspace.LAB, BlendModes.MULTIPLY))
        assertFalse(BlendModes.fulcrumEnabled(BlendColorspace.RGB_DISPLAY, BlendModes.ADD))
    }
}

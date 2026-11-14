// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import darkdroid.engine.EngineProtocol
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorHarmonizerTest {

    @Test
    fun layoutMatchesTheV1Struct() {
        // darktable 5.6.2 colorharmonizer.c dt_iop_colorharmonizer_params_t (v1, 60 bytes): rule enum, anchor hue,
        // pull strength, neutral protection, pull width, 4 custom node hues, node count, 4 node saturations,
        // smoothing.
        val fields = ModuleLayouts.COLOR_HARMONIZER
        assertEquals(60, fields.first().size)
        assertEquals(1, fields.first().modversion)
        assertEquals("colorharmonizer", fields.first().operation)
        assertEquals(0, ModuleLayouts.CH_RULE.offset)
        assertEquals(4, ModuleLayouts.CH_ANCHOR.offset)
        assertEquals(8, ModuleLayouts.CH_PULL_STRENGTH.offset)
        assertEquals(12, ModuleLayouts.CH_NEUTRAL_PROTECTION.offset)
        assertEquals(16, ModuleLayouts.CH_PULL_WIDTH.offset)
        assertEquals(listOf(20, 24, 28, 32), ModuleLayouts.CH_CUSTOM_HUE.map { it.offset })
        assertEquals(36, ModuleLayouts.CH_NUM_NODES.offset)
        assertEquals(listOf(40, 44, 48, 52), ModuleLayouts.CH_SATURATION.map { it.offset })
        assertEquals(56, ModuleLayouts.CH_SMOOTHING.offset)
        assertEquals(ColorHarmonizerMath.RULE_CHOICES, ModuleLayouts.CH_RULE.choices)
        assertEquals(3f, ModuleLayouts.CH_RULE.neutral, 0f) // complementary
        // hue fields are edited in RYB degrees but stored as UCS fractions
        assertTrue(ModuleLayouts.CH_ANCHOR.ucsHue)
        assertEquals(0f, ModuleLayouts.CH_ANCHOR.min, 0f)
        assertEquals(360f, ModuleLayouts.CH_ANCHOR.max, 0f)
        // default anchor 0.1 UCS reads back as its RYB degree value on the 0..360 display scale
        assertEquals(ColorHarmonizerMath.ucsToRyb(0.1f) * 360f, ModuleLayouts.CH_ANCHOR.neutral, 0.5f)
        assertTrue(ModuleLayouts.CH_CUSTOM_HUE.all { it.ucsHue })
        // plain fields round-trip through the bytes
        val original = ByteArray(60) { 0x55 }
        listOf(ModuleLayouts.CH_PULL_STRENGTH, ModuleLayouts.CH_PULL_WIDTH, ModuleLayouts.CH_NEUTRAL_PROTECTION, ModuleLayouts.CH_SMOOTHING)
            .forEach { f ->
                val changed = ModuleLayouts.write(f, original, 0.75f)
                assertEquals(0.75f, ModuleLayouts.read(f, changed), 0f)
                assertTrue(changed.withIndex().all { (i, b) -> b == original[i] || (i >= f.offset && i < f.offset + 4) })
            }
    }

    @Test
    fun hueFieldsConvertBetweenRybDegreesAndUcsFractions() {
        val params = ModuleLayouts.defaultParams("colorharmonizer")!!
        // writing 90 RYB degrees stores rybToUcs(0.25) as the float, reading it back gives 90
        val written = ModuleLayouts.write(ModuleLayouts.CH_ANCHOR, params, 90f)
        val stored = ByteBuffer.wrap(written).order(ByteOrder.LITTLE_ENDIAN).getFloat(4)
        assertEquals(ColorHarmonizerMath.rybToUcs(0.25f), stored, 1e-6f)
        assertEquals(90f, ModuleLayouts.read(ModuleLayouts.CH_ANCHOR, written), 0.5f)
        // the default anchor 0.1 UCS reads back as its RYB degree value
        val d = ModuleLayouts.read(ModuleLayouts.CH_ANCHOR, params)
        assertEquals(ColorHarmonizerMath.ucsToRyb(0.1f) * 360f, d, 0.5f)
        // rule and node count are 32-bit ints
        val withRule = ModuleLayouts.write(ModuleLayouts.CH_RULE, params, 9f)
        assertEquals(9, ByteBuffer.wrap(withRule).order(ByteOrder.LITTLE_ENDIAN).getInt(0))
        assertEquals(9f, ModuleLayouts.read(ModuleLayouts.CH_RULE, withRule), 0f)
    }

    @Test
    fun defaultsAreComplementaryAnchor01Width1Protection05FourNodesSaturation1() {
        val d = ModuleLayouts.defaultParams("colorharmonizer")!!
        assertEquals(60, d.size)
        val buf = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(3, buf.getInt(0))       // rule: complementary
        assertEquals(0.1f, buf.getFloat(4), 0f)   // anchor hue (UCS)
        assertEquals(0f, buf.getFloat(8), 0f)     // pull strength
        assertEquals(0.5f, buf.getFloat(12), 0f)  // neutral protection
        assertEquals(1f, buf.getFloat(16), 0f)    // pull width
        assertEquals(4, buf.getInt(36))           // num custom nodes
        for (off in listOf(40, 44, 48, 52)) assertEquals(1f, buf.getFloat(off), 0f) // node saturation
        assertEquals(0f, buf.getFloat(56), 0f)    // smoothing
        assertArrayEquals(d, ModuleLayouts.defaultParams("colorharmonizer", raw = false))
        assertTrue(ModuleLayouts.canAddAbsent("colorharmonizer"))
        assertTrue("colorharmonizer" in EngineProtocol.EDITABLE_OPERATIONS)
        // RGB module with blending: scene (4) / display (3) RGB blend colorspace by workflow
        fun colorspace(hex: String) = ByteBuffer.wrap(XmpCanonical.decodeBlob(hex)).order(ByteOrder.LITTLE_ENDIAN).getInt(4)
        assertEquals(4, colorspace(ModuleLayouts.defaultBlendHex("colorharmonizer")))
        assertEquals(3, colorspace(ModuleLayouts.defaultBlendHex("colorharmonizer", sceneReferred = false)))
    }
}

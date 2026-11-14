// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import darkdroid.engine.EngineProtocol
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GrainTest {

    @Test
    fun layoutMatchesTheV2Struct() {
        // darktable 5.6.2 grain.c dt_iop_grain_params_t (v2, 16 bytes): channel enum, scale (coarseness),
        // strength, midtones bias. The desktop shows the scale as film ISO (x 213.2).
        val fields = ModuleLayouts.GRAIN
        assertEquals(4, fields.size)
        assertEquals(listOf(0, 4, 8, 12), fields.map { it.offset })
        assertEquals(16, fields.first().size)
        assertEquals(2, fields.first().modversion)
        assertEquals(listOf("grChannel", "grScale", "grStrength", "grMidtones"), fields.map { it.id })
        assertEquals(listOf("hue", "saturation", "lightness", "RGB"), ModuleLayouts.GR_CHANNEL.choices)
        assertEquals(2f, ModuleLayouts.GR_CHANNEL.neutral, 0f) // default: lightness
        // scale range 20..6400 in ISO units, stored divided by 213.2
        assertEquals(20f, ModuleLayouts.GR_SCALE.min * ModuleLayouts.GRAIN_SCALE_FACTOR, 0.01f)
        assertEquals(6400f, ModuleLayouts.GR_SCALE.max * ModuleLayouts.GRAIN_SCALE_FACTOR, 0.01f)
        assertEquals(1600f, ModuleLayouts.GR_SCALE.neutral * ModuleLayouts.GRAIN_SCALE_FACTOR, 0.01f)
        assertEquals(ModuleLayouts.GRAIN_SCALE_FACTOR, ModuleLayouts.GR_SCALE.displayScale, 0f)
        assertEquals(25f, ModuleLayouts.GR_STRENGTH.neutral, 0f)
        assertEquals(100f, ModuleLayouts.GR_MIDTONES.neutral, 0f)
        val original = ByteArray(16) { 0x55 }
        fields.forEach { f ->
            val v = if (f.choices != null) 3f else 3.5f
            val changed = ModuleLayouts.write(f, original, v)
            assertEquals(v, ModuleLayouts.read(f, changed), 0f)
            assertTrue(changed.withIndex().all { (i, b) -> b == original[i] || (i >= f.offset && i < f.offset + 4) })
        }
    }

    @Test
    fun defaultsAreLightnessIso1600Strength25Midtones100() {
        val d = ModuleLayouts.defaultParams("grain")!!
        assertEquals(16, d.size)
        val buf = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(2, buf.getInt(0))
        assertEquals(1600f / ModuleLayouts.GRAIN_SCALE_FACTOR, buf.getFloat(4), 0f)
        assertEquals(25f, buf.getFloat(8), 0f)
        assertEquals(100f, buf.getFloat(12), 0f)
        assertArrayEquals(d, ModuleLayouts.defaultParams("grain", raw = false))
        assertTrue(ModuleLayouts.canAddAbsent("grain"))
        assertTrue("grain" in EngineProtocol.EDITABLE_OPERATIONS)
        // Lab module with blending: the default blend colorspace is Lab (2) in both workflows
        assertEquals(2, ByteBuffer.wrap(XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("grain")))
            .order(ByteOrder.LITTLE_ENDIAN).getInt(4))
        assertEquals(2, ByteBuffer.wrap(XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("grain", sceneReferred = false)))
            .order(ByteOrder.LITTLE_ENDIAN).getInt(4))
    }
}

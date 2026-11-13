// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import darkdroid.engine.EngineProtocol
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CacorrectRgbTest {
    @Test
    fun layoutMatchesTheV1Struct() {
        // darktable 5.6.2 cacorrectrgb.c dt_iop_cacorrectrgb_params_t (v1, 20 bytes): guide channel enum, radius,
        // strength, mode enum, refine toggle. cacorrectrgb is "chromatic aberrations" (RGB after demosaic);
        // cacorrect is "raw chromatic aberrations".
        val fields = ModuleLayouts.CACORRECT_RGB
        assertEquals(5, fields.size)
        assertEquals(listOf(0, 4, 8, 12, 16), fields.map { it.offset })
        assertEquals(20, fields.first().size)
        assertEquals(1, fields.first().modversion)
        assertEquals(listOf("crGuide", "crRadius", "crStrength", "crMode", "crRefine"), fields.map { it.id })
        // the desktop's widget order: guide combobox, radius and strength sliders, then "advanced parameters"
        assertEquals(listOf("red", "green", "blue"), ModuleLayouts.CR_GUIDE.choices)
        assertEquals(listOf("standard", "darken only", "brighten only"), ModuleLayouts.CR_MODE.choices)
        assertEquals(ModuleLayouts.CR_ADVANCED_SECTION, ModuleLayouts.CR_MODE.section)
        assertEquals(ModuleLayouts.CR_ADVANCED_SECTION, ModuleLayouts.CR_REFINE.section)
        assertTrue(ModuleLayouts.CR_REFINE.toggle)
        assertEquals(20f, ModuleLayouts.CR_RADIUS.softMax, 0f) // reload_defaults sets the soft range 1..20
        assertEquals(500f, ModuleLayouts.CR_RADIUS.max, 0f)
        val original = ByteArray(20) { 0x55 }
        fields.forEach { f ->
            val v = if (f.toggle) 1f else if (f.choices != null) 2f else 3.5f
            val changed = ModuleLayouts.write(f, original, v)
            assertEquals(v, ModuleLayouts.read(f, changed), 0f)
            assertTrue(changed.withIndex().all { (i, b) -> b == original[i] || (i >= f.offset && i < f.offset + 4) })
        }
    }

    @Test
    fun defaultsAreGuideGreenRadius5Strength05StandardNoRefine() {
        val d = ModuleLayouts.defaultParams("cacorrectrgb")!!
        assertEquals(20, d.size)
        val buf = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(1, buf.getInt(0))
        assertEquals(5f, buf.getFloat(4), 0f)
        assertEquals(0.5f, buf.getFloat(8), 0f)
        assertEquals(0, buf.getInt(12))
        assertEquals(0, buf.getInt(16))
        // reload_defaults sets the defaults unconditionally, so they also apply to a non-raw image
        assertArrayEquals(d, ModuleLayouts.defaultParams("cacorrectrgb", raw = false))
        assertTrue(ModuleLayouts.canAddAbsent("cacorrectrgb"))
        assertTrue("cacorrectrgb" in EngineProtocol.EDITABLE_OPERATIONS)
        // RGB module with blending: the default blend colorspace follows the workflow (scene 4 / display 3)
        assertTrue(ModuleLayouts.RGB_BLEND_OPERATIONS.contains("cacorrectrgb"))
        assertEquals(4, ByteBuffer.wrap(XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("cacorrectrgb")))
            .order(ByteOrder.LITTLE_ENDIAN).getInt(4))
        assertEquals(3, ByteBuffer.wrap(XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("cacorrectrgb", sceneReferred = false)))
            .order(ByteOrder.LITTLE_ENDIAN).getInt(4))
    }
}

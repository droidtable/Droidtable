// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import darkdroid.engine.EngineProtocol
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HotpixelsTest {
    @Test
    fun layoutMatchesTheV1Struct() {
        // darktable 5.6.2 hotpixels.c dt_iop_hotpixels_params_t (v1, 16 bytes): strength, threshold, markfixed, permissive.
        val fields = ModuleLayouts.HOTPIXELS
        assertEquals(4, fields.size)
        assertEquals(listOf(4, 0, 12, 8), fields.map { it.offset })
        assertEquals(16, fields.first().size)
        assertEquals(1, fields.first().modversion)
        assertEquals(listOf("hpThreshold", "hpStrength", "hpPermissive", "hpMarkfixed"), fields.map { it.id })
        // the desktop's widget order: threshold and strength sliders (4 digits), then the two toggles
        assertEquals(4, ModuleLayouts.HP_THRESHOLD.decimals)
        assertEquals(4, ModuleLayouts.HP_STRENGTH.decimals)
        assertTrue(ModuleLayouts.HP_PERMISSIVE.toggle)
        assertTrue(ModuleLayouts.HP_MARKFIXED.toggle)
        val original = ByteArray(16) { 0x55 }
        fields.forEach { f ->
            val v = if (f.toggle) 1f else 0.375f
            val changed = ModuleLayouts.write(f, original, v)
            assertEquals(v, ModuleLayouts.read(f, changed), 0f)
            assertTrue(changed.withIndex().all { (i, b) -> b == original[i] || (i >= f.offset && i < f.offset + 4) })
        }
    }

    @Test
    fun defaultsAreStrength025Threshold005BothTogglesOff() {
        val d = ModuleLayouts.defaultParams("hotpixels")!!
        assertEquals(16, d.size)
        val buf = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0.25f, buf.getFloat(0), 0f)
        assertEquals(0.05f, buf.getFloat(4), 0f)
        assertEquals(0, buf.getInt(8))
        assertEquals(0, buf.getInt(12))
        // the defaults are image-independent, so the module can also be switched on for a non-raw image
        assertArrayEquals(d, ModuleLayouts.defaultParams("hotpixels", raw = false))
        assertTrue(ModuleLayouts.canAddAbsent("hotpixels"))
        assertTrue("hotpixels" in EngineProtocol.EDITABLE_OPERATIONS)
        // hotpixels works on raw pixels (default_colorspace IOP_CS_RAW), so its blend colorspace is raw (1)
        assertFalse(ModuleLayouts.RGB_BLEND_OPERATIONS.contains("hotpixels"))
        assertTrue(ModuleLayouts.RAW_BLEND_OPERATIONS.contains("hotpixels"))
        assertEquals(1, ByteBuffer.wrap(XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("hotpixels")))
            .order(ByteOrder.LITTLE_ENDIAN).getInt(4))
        assertEquals(1, ByteBuffer.wrap(XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("hotpixels", sceneReferred = false)))
            .order(ByteOrder.LITTLE_ENDIAN).getInt(4))
    }
}

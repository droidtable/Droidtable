// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import darkdroid.engine.EngineProtocol
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NlmeansTest {
    @Test
    fun layoutMatchesTheV2Struct() {
        // darktable 5.6.2 nlmeans.c dt_iop_nlmeans_params_t (v2, 16 bytes): radius, strength, luma, chroma.
        val fields = ModuleLayouts.NLMEANS
        assertEquals(4, fields.size)
        assertEquals(listOf(0, 4, 8, 12), fields.map { it.offset })
        assertEquals(16, fields.first().size)
        assertEquals(2, fields.first().modversion)
        assertEquals(listOf("nlRadius", "nlStrength", "nlLuma", "nlChroma"), fields.map { it.id })
        // darktable shows the strength as a percentage (soft max 100, value as-is) and luma/chroma 0..1 as %
        assertEquals(100f, ModuleLayouts.NL_STRENGTH.softMax, 0f)
        assertEquals(100000f, ModuleLayouts.NL_STRENGTH.max, 0f)
        assertEquals(1f, ModuleLayouts.NL_STRENGTH.displayScale, 0f)
        assertEquals(100f, ModuleLayouts.NL_LUMA.displayScale, 0f)
        assertEquals(100f, ModuleLayouts.NL_CHROMA.displayScale, 0f)
        assertEquals(4f, ModuleLayouts.NL_RADIUS.softMax, 0f)
        val original = ByteArray(16) { 0x55 }
        fields.forEach { f ->
            val changed = ModuleLayouts.write(f, original, 0.375f)
            assertEquals(0.375f, ModuleLayouts.read(f, changed), 0f)
            assertTrue(changed.withIndex().all { (i, b) -> b == original[i] || (i >= f.offset && i < f.offset + 4) })
        }
    }

    @Test
    fun defaultsArePatchSize2Strength50LumaHalfChroma1() {
        val d = ModuleLayouts.defaultParams("nlmeans")!!
        assertEquals(16, d.size)
        val buf = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(2f, buf.getFloat(0), 0f)
        assertEquals(50f, buf.getFloat(4), 0f)
        assertEquals(0.5f, buf.getFloat(8), 0f)
        assertEquals(1f, buf.getFloat(12), 0f)
        assertTrue(ModuleLayouts.canAddAbsent("nlmeans"))
        assertTrue("nlmeans" in EngineProtocol.EDITABLE_OPERATIONS)
        // nlmeans works in Lab, so its default blend colorspace is Lab (2), not RGB (3/4)
        assertFalse(ModuleLayouts.RGB_BLEND_OPERATIONS.contains("nlmeans"))
        assertEquals(2, ByteBuffer.wrap(XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("nlmeans")))
            .order(ByteOrder.LITTLE_ENDIAN).getInt(4))
    }
}

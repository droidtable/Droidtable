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

class CacorrectTest {
    @Test
    fun layoutMatchesTheV2Struct() {
        // darktable 5.6.2 cacorrect.c dt_iop_cacorrect_params_t (v2, 8 bytes): avoidshift toggle, iterations enum.
        // cacorrect is "raw chromatic aberrations"; cacorrectrgb ("chromatic aberrations") is a different module.
        val fields = ModuleLayouts.CACORRECT
        assertEquals(2, fields.size)
        assertEquals(listOf(4, 0), fields.map { it.offset })
        assertEquals(8, fields.first().size)
        assertEquals(2, fields.first().modversion)
        assertEquals(listOf("caIterations", "caAvoidshift"), fields.map { it.id })
        // the desktop's widget order: the iterations combobox, then the avoidshift toggle
        assertEquals(listOf(1, 2, 3, 4, 5), ModuleLayouts.CA_ITERATIONS.values)
        assertEquals(2, ModuleLayouts.CA_ITERATIONS.coerceChoice(2.4f))
        assertEquals(5, ModuleLayouts.CA_ITERATIONS.coerceChoice(99f))
        assertTrue(ModuleLayouts.CA_AVOIDSHIFT.toggle)
        val original = ByteArray(8) { 0x55 }
        fields.forEach { f ->
            val v = if (f.toggle) 1f else 4f
            val changed = ModuleLayouts.write(f, original, v)
            assertEquals(v, ModuleLayouts.read(f, changed), 0f)
            assertTrue(changed.withIndex().all { (i, b) -> b == original[i] || (i >= f.offset && i < f.offset + 4) })
        }
    }

    @Test
    fun defaultsAreAvoidshiftOffAndIterationsTwice() {
        val d = ModuleLayouts.defaultParams("cacorrect")!!
        assertEquals(8, d.size)
        val buf = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0, buf.getInt(0))
        assertEquals(2, buf.getInt(4))
        // the defaults are image-independent, so the module can also be switched on for a non-raw image
        assertArrayEquals(d, ModuleLayouts.defaultParams("cacorrect", raw = false))
        assertTrue(ModuleLayouts.canAddAbsent("cacorrect"))
        assertTrue("cacorrect" in EngineProtocol.EDITABLE_OPERATIONS)
        // cacorrect has no IOP_FLAGS_SUPPORTS_BLENDING, so its default blend colorspace is none (0)
        assertTrue(ModuleLayouts.NO_BLEND_OPERATIONS.contains("cacorrect"))
        assertFalse(ModuleLayouts.RAW_BLEND_OPERATIONS.contains("cacorrect"))
        assertEquals(0, ByteBuffer.wrap(XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("cacorrect")))
            .order(ByteOrder.LITTLE_ENDIAN).getInt(4))
        assertEquals(0, ByteBuffer.wrap(XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("cacorrect", sceneReferred = false)))
            .order(ByteOrder.LITTLE_ENDIAN).getInt(4))
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import darkdroid.engine.EngineProtocol
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EnlargeCanvasTest {

    @Test
    fun layoutMatchesTheV1Struct() {
        // darktable 5.6.2 enlargecanvas.c dt_iop_enlargecanvas_params_t (v1, 20 bytes): percent left/right/top/
        // bottom and the border color enum — the desktop's widget order.
        val fields = ModuleLayouts.ENLARGE_CANVAS
        assertEquals(5, fields.size)
        assertEquals(listOf(0, 4, 8, 12, 16), fields.map { it.offset })
        assertEquals(20, fields.first().size)
        assertEquals(1, fields.first().modversion)
        assertEquals(listOf("ecLeft", "ecRight", "ecTop", "ecBottom", "ecColor"), fields.map { it.id })
        assertEquals(listOf("green", "red", "blue", "black", "white"), ModuleLayouts.EC_COLOR.choices)
        assertEquals(100f, ModuleLayouts.EC_LEFT.max, 0f)
        val original = ByteArray(20) { 0x55 }
        fields.forEach { f ->
            val v = if (f.choices != null) 4f else 3.5f
            val changed = ModuleLayouts.write(f, original, v)
            assertEquals(v, ModuleLayouts.read(f, changed), 0f)
            assertTrue(changed.withIndex().all { (i, b) -> b == original[i] || (i >= f.offset && i < f.offset + 4) })
        }
    }

    @Test
    fun defaultsAreNoEnlargementGreenBorder() {
        val d = ModuleLayouts.defaultParams("enlargecanvas")!!
        assertEquals(20, d.size)
        assertTrue(d.all { it == 0.toByte() })
        assertArrayEquals(d, ModuleLayouts.defaultParams("enlargecanvas", raw = false))
        assertTrue(ModuleLayouts.canAddAbsent("enlargecanvas"))
        assertTrue("enlargecanvas" in EngineProtocol.EDITABLE_OPERATIONS)
        // no IOP_FLAGS_SUPPORTS_BLENDING: blend colorspace none (0) in both workflows
        assertTrue(ModuleLayouts.NO_BLEND_OPERATIONS.contains("enlargecanvas"))
        assertEquals(0, ByteBuffer.wrap(XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("enlargecanvas")))
            .order(ByteOrder.LITTLE_ENDIAN).getInt(4))
        assertEquals(0, ByteBuffer.wrap(XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("enlargecanvas", sceneReferred = false)))
            .order(ByteOrder.LITTLE_ENDIAN).getInt(4))
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import darkdroid.engine.EngineProtocol
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CensorizeTest {

    @Test
    fun layoutMatchesTheV1Struct() {
        // darktable 5.6.2 censorize.c dt_iop_censorize_params_t (v1, 16 bytes): input blur radius, pixelization
        // radius, output blur radius, noise level — the desktop's widget order.
        val fields = ModuleLayouts.CENSORIZE
        assertEquals(4, fields.size)
        assertEquals(listOf(0, 4, 8, 12), fields.map { it.offset })
        assertEquals(16, fields.first().size)
        assertEquals(1, fields.first().modversion)
        assertEquals(listOf("czRadius1", "czPixelate", "czRadius2", "czNoise"), fields.map { it.id })
        assertEquals(500f, ModuleLayouts.CZ_RADIUS_1.max, 0f)
        assertEquals(1f, ModuleLayouts.CZ_NOISE.max, 0f)
        val original = ByteArray(16) { 0x55 }
        fields.forEach { f ->
            val changed = ModuleLayouts.write(f, original, 3.5f)
            assertEquals(3.5f, ModuleLayouts.read(f, changed), 0f)
            assertTrue(changed.withIndex().all { (i, b) -> b == original[i] || (i >= f.offset && i < f.offset + 4) })
        }
    }

    @Test
    fun defaultsAreAllZero() {
        val d = ModuleLayouts.defaultParams("censorize")!!
        assertEquals(16, d.size)
        assertTrue(d.all { it == 0.toByte() })
        assertArrayEquals(d, ModuleLayouts.defaultParams("censorize", raw = false))
        assertTrue(ModuleLayouts.canAddAbsent("censorize"))
        assertTrue("censorize" in EngineProtocol.EDITABLE_OPERATIONS)
        // RGB module with blending: the default blend colorspace follows the workflow (scene 4 / display 3)
        assertTrue(ModuleLayouts.RGB_BLEND_OPERATIONS.contains("censorize"))
        assertEquals(4, ByteBuffer.wrap(XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("censorize")))
            .order(ByteOrder.LITTLE_ENDIAN).getInt(4))
        assertEquals(3, ByteBuffer.wrap(XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("censorize", sceneReferred = false)))
            .order(ByteOrder.LITTLE_ENDIAN).getInt(4))
    }
}

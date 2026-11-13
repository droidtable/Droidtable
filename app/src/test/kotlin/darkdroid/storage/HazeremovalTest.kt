// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import darkdroid.engine.EngineProtocol
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HazeremovalTest {
    @Test
    fun layoutMatchesTheV3Struct() {
        // darktable 5.6.2 hazeremoval.c dt_iop_hazeremoval_params_t (v3, 16 bytes): strength, distance, 2 toggles.
        val fields = ModuleLayouts.HAZEREMOVAL
        assertEquals(4, fields.size)
        assertEquals(listOf(0, 4, 8, 12), fields.map { it.offset })
        assertEquals(16, fields.first().size)
        assertEquals(3, fields.first().modversion)
        assertEquals(listOf("hzStrength", "hzDistance", "hzCompatibility", "hzAdaptive"), fields.map { it.id })
        assertTrue(ModuleLayouts.HZ_COMPATIBILITY.toggle)
        assertTrue(ModuleLayouts.HZ_ADAPTIVE.toggle)
        val original = ByteArray(16) { 0x55 }
        fields.forEach { f ->
            val v = if (f.toggle) 1f else 0.375f
            val changed = ModuleLayouts.write(f, original, v)
            assertEquals(v, ModuleLayouts.read(f, changed), 0f)
            assertTrue(changed.withIndex().all { (i, b) -> b == original[i] || (i >= f.offset && i < f.offset + 4) })
        }
    }

    @Test
    fun defaultsAreStrengthAndDistance02AdaptiveOn() {
        val d = ModuleLayouts.defaultParams("hazeremoval")!!
        assertEquals(16, d.size)
        val buf = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0.2f, buf.getFloat(0), 0f)
        assertEquals(0.2f, buf.getFloat(4), 0f)
        assertEquals(0, buf.getInt(8))
        assertEquals(1, buf.getInt(12))
        assertTrue(ModuleLayouts.canAddAbsent("hazeremoval"))
        assertTrue("hazeremoval" in EngineProtocol.EDITABLE_OPERATIONS)
        assertTrue(ModuleLayouts.RGB_BLEND_OPERATIONS.contains("hazeremoval"))
        assertEquals(4, ByteBuffer.wrap(XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("hazeremoval")))
            .order(ByteOrder.LITTLE_ENDIAN).getInt(4)) // RGB blend in the scene-referred workflow
    }
}

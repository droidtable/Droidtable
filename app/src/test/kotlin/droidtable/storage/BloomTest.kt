// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import droidtable.engine.EngineProtocol
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BloomTest {
    @Test
    fun layoutMatchesTheV1Struct() {
        // darktable 5.6.2 bloom.c dt_iop_bloom_params_t (v1, 12 bytes): size, threshold, strength — floats 0..100.
        val fields = ModuleLayouts.BLOOM
        assertEquals(3, fields.size)
        assertEquals(listOf(0, 4, 8), fields.map { it.offset })
        assertEquals(12, fields.first().size)
        assertEquals(1, fields.first().modversion)
        assertEquals("bloom", fields.first().operation)
        assertEquals(listOf("bloomSize", "bloomThreshold", "bloomStrength"), fields.map { it.id })
        assertEquals(listOf(0f, 0f, 0f), fields.map { it.min })
        assertEquals(listOf(100f, 100f, 100f), fields.map { it.max })
        assertEquals(listOf(20f, 90f, 25f), fields.map { it.neutral })
        assertTrue(fields.none { it.toggle || it.choices != null })
        val original = ByteArray(12) { 0x55 }
        fields.forEach { f ->
            val changed = ModuleLayouts.write(f, original, 42.5f)
            assertEquals(42.5f, ModuleLayouts.read(f, changed), 0f)
            assertTrue(changed.withIndex().all { (i, b) -> b == original[i] || (i >= f.offset && i < f.offset + 4) })
        }
    }

    @Test
    fun defaultsAreSize20Threshold90Strength25() {
        val d = ModuleLayouts.defaultParams("bloom")!!
        assertEquals(12, d.size)
        val buf = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(20f, buf.getFloat(0), 0f)
        assertEquals(90f, buf.getFloat(4), 0f)
        assertEquals(25f, buf.getFloat(8), 0f)
        assertTrue(ModuleLayouts.canAddAbsent("bloom"))
        assertTrue("bloom" in EngineProtocol.EDITABLE_OPERATIONS)
        assertTrue("bloom" in Masks.BLENDING_OPERATIONS)
        assertFalse("bloom" in ModuleLayouts.RGB_BLEND_OPERATIONS)
        // a Lab module: the default blend colorspace is Lab (2) in both workflows
        assertEquals(2, ByteBuffer.wrap(XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("bloom")))
            .order(ByteOrder.LITTLE_ENDIAN).getInt(4))
        assertEquals(2, ByteBuffer.wrap(XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("bloom", sceneReferred = false)))
            .order(ByteOrder.LITTLE_ENDIAN).getInt(4))
    }

    @Test
    fun bloomSitsInTheEffectGroupBetweenBilatAndGrainInV50() {
        val v50 = PipelineOrder.positions(PipelineOrder.V50, null, true)
        assertTrue(v50.getValue("bilat") < v50.getValue("bloom"))
        assertTrue(v50.getValue("bloom") < v50.getValue("grain"))
        val legacy = PipelineOrder.positions(PipelineOrder.LEGACY, null, true)
        assertTrue(legacy.getValue("colorbalancergb") < legacy.getValue("bloom"))
        assertTrue(legacy.getValue("bloom") < legacy.getValue("nlmeans"))
    }
}

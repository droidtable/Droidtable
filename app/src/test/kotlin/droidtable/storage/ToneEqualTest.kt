// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import droidtable.engine.EngineProtocol
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class ToneEqualTest {
    @Test
    fun layoutMatchesTheV2Struct() {
        // darktable 5.6.2 toneequal.c dt_iop_toneequalizer_params_t (v2, 72 bytes): noise, the nine band
        // floats, blending, smoothing, feathering, quantization, contrast/exposure boost, then the three ints.
        val fields = ModuleLayouts.TONE_EQUAL
        assertEquals(18, fields.size)
        assertEquals((0..17).map { it * 4 }, fields.map { it.offset }.sorted())
        assertEquals(72, fields.first().size)
        assertEquals(
            listOf(
                "teNoise", "teUltraDeepBlacks", "teDeepBlacks", "teBlacks", "teShadows", "teMidtones", "teHighlights",
                "teWhites", "teSpeculars", "teBlending", "teSmoothing", "teFeathering", "teQuantization",
                "teContrastBoost", "teExposureBoost", "teDetails", "teMethod", "teIterations",
            ),
            fields.sortedBy { it.offset }.map { it.id },
        )
        val original = ByteArray(72) { 0x55 }
        fields.forEach { f ->
            val value = if (f.choices != null || f.integer) 1f else 0.375f
            val changed = ModuleLayouts.write(f, original, value)
            assertEquals(value, ModuleLayouts.read(f, changed), 0f)
            assertArrayEquals(original.copyOfRange(0, f.offset), changed.copyOfRange(0, f.offset))
            assertArrayEquals(original.copyOfRange(f.offset + 4, 72), changed.copyOfRange(f.offset + 4, 72))
            assertTrue(ModuleLayouts.supports(f, ModuleInstance("toneequal", 0, 2, changed)))
        }
    }

    @Test
    fun defaultsMatchDarktableIntrospection() {
        val p = ModuleLayouts.defaultParams("toneequal")!!
        assertEquals(72, p.size)
        ModuleLayouts.TONE_EQUAL.forEach { assertEquals(it.neutral, ModuleLayouts.read(it, p), 0f) }
        assertEquals(5f, ModuleLayouts.read(ModuleLayouts.TE_BLENDING, p), 0f)
        assertEquals(1.414213562f, ModuleLayouts.read(ModuleLayouts.TE_SMOOTHING, p), 0.0001f)
        assertEquals(4f, ModuleLayouts.read(ModuleLayouts.TE_DETAILS, p), 0f) // EIGF
        assertEquals(1f, ModuleLayouts.read(ModuleLayouts.TE_METHOD, p), 0f) // RGB euclidean norm
        assertEquals(1f, ModuleLayouts.read(ModuleLayouts.TE_ITERATIONS, p), 0f)
        assertArrayEquals(p, ModuleLayouts.defaultParams("toneequal", raw = false))
        assertTrue(ModuleLayouts.canAddAbsent("toneequal"))
        assertTrue("toneequal" in EngineProtocol.EDITABLE_OPERATIONS)
        assertEquals(setOf("teContrastBoost", "teExposureBoost"), ModuleLayouts.TONE_EQUAL_AUTO_FIELDS)
        // toneequal works in RGB, so the default blend follows the workflow like exposure/vignette
        fun colorspace(hex: String) = ByteBuffer.wrap(XmpCanonical.decodeBlob(hex)).order(ByteOrder.LITTLE_ENDIAN).getInt(4)
        assertEquals(4, colorspace(ModuleLayouts.defaultBlendHex("toneequal")))
        assertEquals(3, colorspace(ModuleLayouts.defaultBlendHex("toneequal", sceneReferred = false)))
    }
}

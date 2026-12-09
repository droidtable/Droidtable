// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import droidtable.engine.EngineProtocol
import droidtable.ui.AtrousEditor
import droidtable.ui.AtrousParams
import droidtable.ui.DarkroomModel
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AtrousParamsTest {
    @Test
    fun layoutMatchesTheV2Struct() {
        // darktable 5.6.2 atrous.c dt_iop_atrous_params_t (v2, 248 bytes): octaves, x[5][6], y[5][6], mix
        val fields = ModuleLayouts.ATROUS
        assertEquals(62, fields.size)
        assertEquals((0 until 62).map { it * 4 }, fields.map { it.offset }.sorted())
        assertTrue(fields.all { it.operation == "atrous" && it.modversion == 2 && it.size == 248 })
        assertEquals(4, ModuleLayouts.AT_X[0][0].offset)
        assertEquals(4 + (3 * 6 + 2) * 4, ModuleLayouts.AT_X[3][2].offset)
        assertEquals(124, ModuleLayouts.AT_Y[0][0].offset)
        assertEquals(240, ModuleLayouts.AT_Y[4][5].offset)
        assertEquals(244, ModuleLayouts.AT_MIX.offset)
        assertEquals(-2f, ModuleLayouts.AT_MIX.min, 0f)
        assertEquals(2f, ModuleLayouts.AT_MIX.max, 0f)
        assertTrue(ModuleLayouts.AT_OCTAVES.integer)
        val original = ByteArray(248) { 0x33 }
        fields.forEach { f ->
            val changed = ModuleLayouts.write(f, original, if (f.integer) 5f else 0.75f)
            assertEquals(if (f.integer) 5f else 0.75f, ModuleLayouts.read(f, changed), 0f)
            assertTrue(changed.withIndex().all { (i, b) -> b == original[i] || (i >= f.offset && i < f.offset + 4) })
        }
    }

    @Test
    fun defaultsAreDarktables() {
        val d = ModuleLayouts.defaultParams("atrous")!!
        assertEquals(248, d.size)
        val b = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(3, b.getInt(0))
        for (c in 0 until 5) for (k in 0 until 6) {
            assertEquals(k / 5f, b.getFloat(4 + (c * 6 + k) * 4), 0f)
            assertEquals(if (c >= 3) 0f else 0.5f, b.getFloat(124 + (c * 6 + k) * 4), 0f)
        }
        assertEquals(1f, b.getFloat(244), 0f)
        assertTrue(ModuleLayouts.canAddAbsent("atrous"))
        assertTrue("atrous" in EngineProtocol.EDITABLE_OPERATIONS)
        assertTrue("atrous" in Masks.BLENDING_OPERATIONS)
        assertFalse("atrous" in ModuleLayouts.RGB_BLEND_OPERATIONS)
        // default_colorspace Lab
        assertEquals(2, ByteBuffer.wrap(XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("atrous")))
            .order(ByteOrder.LITTLE_ENDIAN).getInt(4))
        // iop_order.c: after astrophoto denoise, before sharpen (v3.0/v5.0) and local contrast (legacy)
        val v50 = PipelineOrder.positions(PipelineOrder.V50, null, false)
        assertTrue(v50.getValue("nlmeans") < v50.getValue("atrous") && v50.getValue("atrous") < v50.getValue("sharpen"))
        val legacy = PipelineOrder.positions(PipelineOrder.LEGACY, null, true)
        assertTrue(legacy.getValue("nlmeans") < legacy.getValue("atrous") && legacy.getValue("atrous") < legacy.getValue("bilat"))
    }

    @Test
    fun theCardEditsTheWholeCurveSetAtOnce() {
        val m = DarkroomModel(EditSession(openedOf(TestXmp.build(items = listOf(TestXmp.exposureItem(0f))))))
        val panel = { m.panels().first { it.operation == "atrous" } }
        assertEquals("Contrast equalizer", panel().title)
        assertTrue(panel().available)
        assertFalse(panel().on)
        assertEquals(listOf(ModuleLayouts.AT_MIX), panel().sliders.filter { it.visible }.map { it.field })
        assertEquals(AtrousParams.defaults(), m.atrousParams(DarkroomModel.ATROUS))
        // a tap that changes nothing adds no edit
        assertEquals(EditOutcome.APPLIED, m.setAtrous(DarkroomModel.ATROUS, AtrousParams.defaults()))
        assertFalse(panel().on)
        assertFalse(panel().edited)
        // a preset: every changed knot in one call; the first edit switches the module on
        val clarity = AtrousEditor.PRESETS.first { it.first == "clarity" }.second
        assertEquals(EditOutcome.APPLIED, m.setAtrous(DarkroomModel.ATROUS, clarity))
        assertTrue(panel().on)
        assertTrue(panel().edited)
        assertEquals(clarity, m.atrousParams(DarkroomModel.ATROUS))
        assertEquals(0.6f, panel().sliders.first { it.field == ModuleLayouts.AT_Y[0][2] }.value, 0f)
        assertEquals(EditOutcome.APPLIED, m.set(ModuleLayouts.AT_MIX.id, 0.5f))
        assertEquals(0.5f, m.atrousParams(DarkroomModel.ATROUS).mix, 0f)
    }
}

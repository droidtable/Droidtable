// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import darkdroid.engine.EngineProtocol
import darkdroid.ui.DarkroomModel
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class SigmoidTest {
    @Test
    fun layoutMatchesTheV3Struct() {
        // darktable 5.6.2 sigmoid.c dt_iop_sigmoid_params_t (v3, 56 bytes): 13 floats then the two enums.
        val fields = ModuleLayouts.SIGMOID
        assertEquals(14, fields.size)
        assertEquals((0..13).map { it * 4 }, fields.map { it.offset }.sorted())
        assertEquals(56, fields.first().size)
        assertEquals(
            listOf(
                "sgContrast", "sgSkew", "sgWhiteTarget", "sgBlackTarget", "sgColorProcessing", "sgHue",
                "sgRedInset", "sgRedRotation", "sgGreenInset", "sgGreenRotation", "sgBlueInset", "sgBlueRotation",
                "sgPurity", "sgPrimaries",
            ),
            fields.sortedBy { it.offset }.map { it.id },
        )
        val original = ByteArray(56) { 0x55 }
        fields.forEach { f ->
            val value = if (f.choices != null) 1f else 0.375f
            val changed = ModuleLayouts.write(f, original, value)
            assertEquals(value, ModuleLayouts.read(f, changed), 0f)
            assertArrayEquals(original.copyOfRange(0, f.offset), changed.copyOfRange(0, f.offset))
            assertArrayEquals(original.copyOfRange(f.offset + 4, 56), changed.copyOfRange(f.offset + 4, 56))
            assertTrue(ModuleLayouts.supports(f, ModuleInstance("sigmoid", 0, 3, changed)))
        }
    }

    @Test
    fun defaultsMatchDarktableIntrospectionAndSigmoidIsEditableWithRgbBlend() {
        val p = ModuleLayouts.defaultParams("sigmoid")!!
        assertEquals(56, p.size)
        ModuleLayouts.SIGMOID.forEach { assertEquals(it.neutral, ModuleLayouts.read(it, p), 0f) }
        assertEquals(1.5f, ModuleLayouts.read(ModuleLayouts.SG_CONTRAST, p), 0f)
        assertEquals(100f, ModuleLayouts.read(ModuleLayouts.SG_WHITE_TARGET, p), 0f)
        assertEquals(100f, ModuleLayouts.read(ModuleLayouts.SG_HUE, p), 0f)
        assertArrayEquals(p, ModuleLayouts.defaultParams("sigmoid", raw = false))
        assertTrue(ModuleLayouts.canAddAbsent("sigmoid"))
        assertTrue("sigmoid" in EngineProtocol.EDITABLE_OPERATIONS)
        // sigmoid.c default_colorspace is IOP_CS_RGB -> workflow-dependent default blend
        fun colorspace(hex: String) = ByteBuffer.wrap(XmpCanonical.decodeBlob(hex)).order(ByteOrder.LITTLE_ENDIAN).getInt(4)
        assertEquals(4, colorspace(ModuleLayouts.defaultBlendHex("sigmoid")))
        assertEquals(3, colorspace(ModuleLayouts.defaultBlendHex("sigmoid", sceneReferred = false)))
    }

    @Test
    fun theCardEditsCoalesceAndThePipelinePutsItAfterColorBalanceBeforeLocalContrast() {
        val m = DarkroomModel(EditSession(openedOf(TestXmp.build(items = listOf(TestXmp.exposureItem(0f))))))
        val panel = m.panels().first { it.id == DarkroomModel.SIGMOID }
        assertFalse(panel.on)
        assertTrue(panel.available)
        assertEquals(EditOutcome.APPLIED, m.set("sgContrast", 2.2f))
        assertEquals(EditOutcome.APPLIED, m.set("sgPrimaries", 2f))
        assertEquals(listOf("sigmoid"), m.session.edits.map { it.operation })
        assertTrue(m.panels().first { it.id == DarkroomModel.SIGMOID }.on)
        val edit = m.session.edits.single()
        assertEquals(2.2f, ModuleLayouts.read(ModuleLayouts.SG_CONTRAST, edit.params), 0f)
        assertEquals(2, ByteBuffer.wrap(edit.params).order(ByteOrder.LITTLE_ENDIAN).getInt(52))
        // v5.0 pipeline: sigmoid sits after colorbalancergb (53) and before bilat (69)
        val order = m.pipelineOrder(displayReferred = false)
        assertTrue(order.getValue("colorbalancergb") < order.getValue("sigmoid"))
        assertTrue(order.getValue("sigmoid") < order.getValue("bilat"))
        assertTrue(order.getValue("crop") < order.getValue("sigmoid"))
    }

    @Test
    fun theTwoDropdownPanelsHoldTheRightFieldsAndStartCollapsed() {
        val bySection = ModuleLayouts.SIGMOID.filter { it.section != null }.groupBy { it.section }
        assertEquals(listOf("sgWhiteTarget", "sgBlackTarget"), bySection["display luminance"]!!.map { it.id })
        assertEquals(
            listOf(
                "sgRedInset", "sgRedRotation", "sgGreenInset", "sgGreenRotation", "sgBlueInset", "sgBlueRotation",
                "sgPurity", "sgPrimaries",
            ),
            bySection["primaries"]!!.map { it.id },
        )
        // top-level controls stay outside any section, in display order
        assertEquals(
            listOf("sgContrast", "sgSkew", "sgColorProcessing", "sgHue"),
            ModuleLayouts.SIGMOID.filter { it.section == null }.map { it.id },
        )
        val m = DarkroomModel(EditSession(openedOf(TestXmp.build(items = listOf(TestXmp.exposureItem(0f))))))
        assertTrue(m.isSectionCollapsed(DarkroomModel.SIGMOID, "display luminance"))
        assertTrue(m.isSectionCollapsed(DarkroomModel.SIGMOID, "primaries"))
        assertFalse(m.isSectionCollapsed(DarkroomModel.SIGMOID, "anything else"))
        m.toggleSection(DarkroomModel.SIGMOID, "primaries")
        assertFalse(m.isSectionCollapsed(DarkroomModel.SIGMOID, "primaries"))
        assertTrue(m.isSectionCollapsed(DarkroomModel.SIGMOID, "display luminance"))
        m.toggleSection(DarkroomModel.SIGMOID, "primaries")
        assertTrue(m.isSectionCollapsed(DarkroomModel.SIGMOID, "primaries"))
        // other modules' sections (color balance rgb) default to expanded
        assertFalse(m.isSectionCollapsed(DarkroomModel.COLOR_BALANCE_RGB, "Threshold"))
    }
}

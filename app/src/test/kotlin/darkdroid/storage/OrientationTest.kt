// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import darkdroid.engine.EngineProtocol
import darkdroid.ui.DarkroomModel
import org.junit.Assert.*
import org.junit.Test

class OrientationTest {
    private fun model(vararg items: TestXmp.Item) =
        DarkroomModel(EditSession(openedOf(TestXmp.build(items = listOf(TestXmp.exposureItem(0f)) + items))))
    private fun panel(m: DarkroomModel) = m.panels().first { it.id == DarkroomModel.ORIENTATION }

    @Test
    fun theLayoutMatchesDarktablesFlipStructAndOrientationFlags() {
        val f = ModuleLayouts.ORIENTATION
        assertEquals(listOf("flip", 2, 4, 0), listOf(f.operation, f.modversion, f.size, f.offset))
        assertEquals(listOf(-1, 0, 1, 2, 3, 4, 5, 6, 7), (0 until f.choices!!.size).map { f.choiceValue(it) })
        assertTrue(f.iconChoices)
        assertTrue("flip" in EngineProtocol.EDITABLE_OPERATIONS)
        assertNull(ModuleLayouts.defaultParams("flip"))
        val minusOne = ModuleLayouts.write(f, ByteArray(4), -1f)
        assertArrayEquals(byteArrayOf(-1, -1, -1, -1), minusOne)
        assertEquals(-1f, ModuleLayouts.read(f, minusOne), 0f)
        assertEquals(5f, ModuleLayouts.read(f, ModuleLayouts.write(f, ByteArray(4), 5f)), 0f)
        assertEquals(6, f.coerceChoice(6.4f))
        assertEquals(-1, f.coerceChoice(-9f))
    }

    @Test
    fun theButtonsSetTheDesktopPresetValuesAndOnlyOneIsSelected() {
        val m = model(TestXmp.flipItem())
        assertEquals(-1f, panel(m).sliders.single().value, 0f)
        assertFalse(m.hasPendingEdits)
        listOf(0, 1, 2, 3, 5, 6, -1).forEach { v ->
            assertEquals(EditOutcome.APPLIED, m.set("orientation", v.toFloat()))
            assertEquals(v.toFloat(), panel(m).sliders.single().value, 0f)
        }
        // the last button press returns to the opened value: no pending change remains
        assertFalse(m.hasPendingEdits)
        assertEquals(EditOutcome.APPLIED, m.set("orientation", 5f))
        assertEquals(5f, ModuleLayouts.read(ModuleLayouts.ORIENTATION, m.session.edits.single().params), 0f)
        assertTrue(panel(m).edited)
        m.resetModule(DarkroomModel.ORIENTATION)
        assertEquals(-1f, panel(m).sliders.single().value, 0f)
    }

    @Test
    fun anExistingOrientationOtherThanTheButtonsIsShownAndCanBeReplaced() {
        val m = model(TestXmp.flipItem(orientation = 7))
        assertEquals(7f, panel(m).sliders.single().value, 0f)
        assertEquals("Transverse", ModuleLayouts.ORIENTATION.choices!![8])
        assertEquals(EditOutcome.APPLIED, m.set("orientation", 3f))
    }

    @Test
    fun withoutAFlipItemTheModuleIsNotAvailableAndRefusesEdits() {
        val m = model()
        assertFalse(panel(m).available)
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, m.set("orientation", 5f))
        val other = DarkroomModel(EditSession(openedOf(TestXmp.build(items = listOf(
            TestXmp.exposureItem(0f), TestXmp.Item("flip", 0, "ffffffff", modversion = 1),
        )))))
        assertFalse(panel(other).available)
    }

    @Test
    fun switchingTheModuleOffIsAnEditAndTheValidatorAcceptsTheAppendedItem() {
        val flip = TestXmp.flipItem()
        val opened = TestXmp.build(items = listOf(TestXmp.exposureItem(0f), flip))
        val m = model(flip)
        m.set("orientation", 6f)
        val edit = m.session.edits.single()
        val candidate = TestXmp.build(
            items = listOf(TestXmp.exposureItem(0f), flip, TestXmp.Item(
                "flip", 0, edit.params.joinToString("") { "%02x".format(it) }, modversion = 2,
            )),
            currentHash = TestXmp.HASH_B,
        )
        assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(opened, candidate, m.session.edits))
        assertEquals(EditOutcome.APPLIED, m.setModuleOn(DarkroomModel.ORIENTATION, false))
        assertFalse(panel(m).on)
    }
}

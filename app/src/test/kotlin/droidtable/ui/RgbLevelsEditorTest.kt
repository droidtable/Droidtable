// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.engine.EngineProtocol
import droidtable.storage.EditOutcome
import droidtable.storage.EditSession
import droidtable.storage.Masks
import droidtable.storage.ModuleLayouts
import droidtable.storage.TestXmp
import droidtable.storage.openedOf
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RgbLevelsEditorTest {
    private fun model() = DarkroomModel(EditSession(openedOf(TestXmp.build(items = listOf(TestXmp.exposureItem(0f))))))

    private fun levels(l0: Float, l1: Float, l2: Float, mode: Int = ModuleLayouts.RC_LINKED, preserve: Int = 1) =
        RgbLevelsParams(mode, preserve, Array(3) { floatArrayOf(l0, l1, l2) })

    @Test
    fun layoutAndDefaultsAreTheV1Struct() {
        val fields = ModuleLayouts.RGB_LEVELS
        assertEquals(11, fields.size)
        assertTrue(fields.all { it.operation == "rgblevels" && it.modversion == 1 && it.size == 44 })
        assertEquals((0 until 11).map { it * 4 }, fields.map { it.offset }.sorted())
        val d = ModuleLayouts.defaultParams("rgblevels")!!
        val b = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0, b.getInt(0))
        assertEquals(1, b.getInt(4))
        for (c in 0 until 3) assertArrayEquals(floatArrayOf(0f, 0.5f, 1f), FloatArray(3) { b.getFloat(8 + (c * 3 + it) * 4) }, 0f)
        assertEquals(RgbLevelsParams.defaults(), RgbLevelsParams.read { ModuleLayouts.read(it, d) })
        assertTrue(ModuleLayouts.canAddAbsent("rgblevels"))
        assertTrue("rgblevels" in EngineProtocol.EDITABLE_OPERATIONS)
        assertTrue("rgblevels" in Masks.BLENDING_OPERATIONS)
        assertTrue("rgblevels" in ModuleLayouts.RGB_BLEND_OPERATIONS)
    }

    /** _rgblevels_move_handle compiled from darktable 5.6.2 (gcc), handle / new position / levels / start percentage. */
    @Test
    fun handleLimitsAreDesktops() {
        data class Case(val h: Int, val pos: Float, val l: FloatArray, val dsp: Float, val expected: FloatArray)
        val cases = listOf(
            Case(0, 0.3f, floatArrayOf(0f, 0.5f, 1f), 0.5f, floatArrayOf(0.300000012f, 0.649999976f, 1f)),
            Case(0, 0.99f, floatArrayOf(0f, 0.5f, 1f), 0.5f, floatArrayOf(0.899999976f, 0.949999988f, 1f)),
            Case(1, 0.02f, floatArrayOf(0.1f, 0.4f, 0.9f), 0.6f, floatArrayOf(0.100000001f, 0.150000006f, 0.899999976f)),
            Case(1, 0.95f, floatArrayOf(0.1f, 0.4f, 0.9f), 0.6f, floatArrayOf(0.100000001f, 0.849999964f, 0.899999976f)),
            Case(2, 0.0f, floatArrayOf(0.2f, 0.3f, 0.8f), 0.2f, floatArrayOf(0.200000003f, 0.25f, 0.449999988f)),
            Case(2, 0.6f, floatArrayOf(0.2f, 0.62f, 0.8f), 0.7f, floatArrayOf(0.200000003f, 0.480000019f, 0.600000024f)),
            Case(0, 0.7f, floatArrayOf(0.1f, 0.15f, 0.8f), 0.0714285746f, floatArrayOf(0.100000046f, 0.150000051f, 0.800000012f)),
        )
        for (c in cases) {
            val l = c.l.copyOf()
            RgbLevelsEditor.moveHandle(c.h, c.pos, l, c.dsp)
            assertArrayEquals("handle ${c.h} to ${c.pos}", c.expected, l, 0f)
        }
    }

    @Test
    fun touchingPicksTheNearestHandleAndADragMovesIt() {
        val e = RgbLevelsEditor(RgbLevelsParams.defaults())
        e.press(0.8f)
        assertEquals(RgbLevelsEditor.WHITE, e.handle)
        e.drag(0.6f)
        // the gray point keeps its relative position between black and white
        assertArrayEquals(floatArrayOf(0f, 0.3f, 0.6f), e.levels(), 1e-6f)
        e.release()
        assertEquals(-1, e.handle)
        e.press(0.31f)
        assertEquals(RgbLevelsEditor.GRAY, e.handle)
        e.drag(0.59f)
        // gray stays 0.05 away from white
        assertEquals(0.55f, e.levels()[1], 1e-6f)
        e.release()
        e.doubleTap()
        assertArrayEquals(floatArrayOf(0f, 0.5f, 1f), e.levels(), 0f)
    }

    @Test
    fun independentChannelsEditTheirTabAndAModeChangeReturnsToR() {
        val e = RgbLevelsEditor(levels(0f, 0.5f, 1f, mode = ModuleLayouts.RC_INDEPENDENT))
        assertTrue(e.showsTabs)
        e.selectChannel(2)
        e.press(0.05f)
        e.drag(0.2f)
        assertEquals(0.2f, e.params.levels[2][0], 0f)
        assertEquals(0f, e.params.levels[0][0], 0f)
        e.release()
        e.sync(levels(0f, 0.5f, 1f))
        assertFalse(e.showsTabs)
        assertEquals(0, e.channel)
    }

    @Test
    fun thePickersFollowColorPickerApply() {
        val p = levels(0.1f, 0.5f, 0.9f)
        assertTrue(RgbLevelsEditor.applyPick(p, 0, RgbLevelsEditor.BLACK, 0.2f))
        assertEquals(0.2f, p.levels[0][0], 0f)
        // black above gray lands just below gray; white below gray just above it
        assertTrue(RgbLevelsEditor.applyPick(p, 0, RgbLevelsEditor.BLACK, 0.7f))
        assertEquals(0.5f - 1.1920929e-07f, p.levels[0][0], 0f)
        assertTrue(RgbLevelsEditor.applyPick(p, 0, RgbLevelsEditor.WHITE, 0.3f))
        assertEquals(0.5f + 1.1920929e-07f, p.levels[0][2], 0f)
        // a gray outside black..white is ignored
        assertFalse(RgbLevelsEditor.applyPick(levels(0.1f, 0.5f, 0.9f), 0, RgbLevelsEditor.GRAY, 0.95f))
        val g = levels(0.1f, 0.5f, 0.9f)
        assertTrue(RgbLevelsEditor.applyPick(g, 1, RgbLevelsEditor.GRAY, 0.4f))
        assertEquals(0.4f, g.levels[1][1], 0f)
        assertEquals(0.5f, g.levels[0][1], 0f)
    }

    private fun stats(): FloatArray = FloatArray(EngineProtocol.PICK_STATS_COUNT).also { s ->
        // channel minima 12..14 and maxima 15..17, then the norms' min/max pairs from 18
        floatArrayOf(0.05f, 0.02f, 0.08f, 0.9f, 1.4f, 0.7f).copyInto(s, 12)
        for (n in 0 until 6) {
            s[18 + 2 * n] = 0.1f + 0.01f * n
            s[19 + 2 * n] = 0.6f + 0.01f * n
        }
    }

    @Test
    fun autoLevelsReadTheModesExtremes() {
        val none = levels(0f, 0.5f, 1f, preserve = 0)
        RgbLevelsEditor.autoLevels(none, 2, stats())
        // linked, preserve colors "none": all channels; white clamped to 1; channel 0 only
        assertArrayEquals(floatArrayOf(0.02f, 0.51f, 1f), none.levels[0], 1e-6f)
        assertArrayEquals(floatArrayOf(0f, 0.5f, 1f), none.levels[2], 0f)
        val norm = levels(0f, 0.5f, 1f, preserve = 3)
        RgbLevelsEditor.autoLevels(norm, 0, stats())
        assertArrayEquals(floatArrayOf(0.12f, 0.37f, 0.62f), norm.levels[0], 1e-6f)
        val independent = levels(0f, 0.5f, 1f, mode = ModuleLayouts.RC_INDEPENDENT)
        RgbLevelsEditor.autoLevels(independent, 2, stats())
        assertArrayEquals(floatArrayOf(0.08f, 0.39f, 0.7f), independent.levels[2], 1e-6f)
        // no pixel qualified: FLT_MAX / -FLT_MAX clamp to black 1, white 0 like desktop
        val empty = FloatArray(EngineProtocol.PICK_STATS_COUNT) { if (it >= 12 && (it - 12) % 6 < 3 || it >= 18 && it % 2 == 0) Float.MAX_VALUE else -Float.MAX_VALUE }
        val e = levels(0f, 0.5f, 1f, mode = ModuleLayouts.RC_INDEPENDENT)
        RgbLevelsEditor.autoLevels(e, 0, empty)
        assertArrayEquals(floatArrayOf(1f, 0.5f, 0f), e.levels[0], 0f)
    }

    @Test
    fun theCardEditsAsOneBatchAndAutoSwitchesTheModuleOn() {
        val m = model()
        val id = DarkroomModel.RGB_LEVELS
        val panel = { m.panels().first { it.id == id } }
        assertEquals("RGB levels", panel().title)
        assertFalse(panel().on)
        assertTrue(panel().sliders.first { it.field == ModuleLayouts.RL_PRESERVE }.visible)
        assertEquals(EditOutcome.APPLIED, m.setRgbLevels(id, m.rgbLevelsParams(id)))
        assertFalse(panel().edited)
        val outcome = RgbPicks.apply(m, RgbPick(id, 0, RgbPick.Action.LEVELS_AUTO), stats())
        assertEquals(EditOutcome.APPLIED, outcome)
        assertTrue(panel().on)
        assertArrayEquals(floatArrayOf(0.1f, 0.35f, 0.6f), m.rgbLevelsParams(id).levels[0], 1e-6f)
        val picked = stats().also { it[0] = 0.3f }
        assertEquals(EditOutcome.APPLIED, RgbPicks.apply(m, RgbPick(id, 0, RgbPick.Action.LEVELS_GRAY), picked))
        assertEquals(0.3f, m.rgbLevelsParams(id).levels[0][1], 0f)
        assertEquals(1, m.session.edits.size)
        assertEquals(EditOutcome.APPLIED, m.set(ModuleLayouts.RL_AUTOSCALE.id, 1f))
        assertFalse(panel().sliders.first { it.field == ModuleLayouts.RL_PRESERVE }.visible)
        assertEquals(DarkroomModel.RGB_LEVELS, RgbPick(id, 0, RgbPick.Action.LEVELS_BLACK).operation)
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.ModuleLayouts
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AshiftSavedLinesTest {
    private val params = ModuleLayouts.defaultParams("ashift", true)!!

    private fun line(x1: Float, y1: Float, x2: Float, y2: Float, type: Int = AshiftLine.VERTICAL_SELECTED) =
        AshiftLine(x1, y1, x2, y2, type)

    @Test
    fun drawnLinesSaveTheSelectedOnesAsFractions() {
        val s = PerspectiveStructure(PerspectiveEditor.Method.LINES, listOf(
            line(100f, 50f, 200f, 450f),
            line(0f, 0f, 500f, 10f, AshiftLine.HORIZONTAL_NOT_SELECTED), // deselected: dropped like desktop
            line(500f, 250f, 900f, 300f, AshiftLine.HORIZONTAL_SELECTED),
        ), 1000, 500)
        assertArrayEquals(floatArrayOf(0.1f, 0.1f, 0.2f, 0.9f, 0.5f, 0.5f, 0.9f, 0.6f), AshiftSavedLines.pointsToSave(s), 1e-6f)
        // at most MAX_SAVED_LINES, automatic lines and an empty drawing save nothing
        val many = s.copy(lines = List(60) { line(it.toFloat(), 0f, it.toFloat(), 100f) })
        assertEquals(4 * AshiftSavedLines.MAX_SAVED_LINES, AshiftSavedLines.pointsToSave(many)!!.size)
        assertNull(AshiftSavedLines.pointsToSave(s.copy(method = PerspectiveEditor.Method.AUTO)))
        assertNull(AshiftSavedLines.pointsToSave(s.copy(lines = listOf(s.lines[1]))))
    }

    @Test
    fun theQuadSavesItsTwoVerticalLines() {
        val quad = PerspectiveEditor(0, 1000, 500, AshiftGeometry.Params(0f), 0, PerspectiveEditor.Method.QUAD).structure()!!
        assertArrayEquals(floatArrayOf(0.2f, 0.2f, 0.2f, 0.8f, 0.8f, 0.2f, 0.8f, 0.8f), AshiftSavedLines.pointsToSave(quad), 1e-5f)
    }

    @Test
    fun theParamsLayoutMatchesDesktopsStruct() {
        // dt_iop_ashift_params_t: last_drawn_lines at byte 56, its count at 856, last_quad_lines at 860
        val drawn = AshiftSavedLines.write(params, PerspectiveEditor.Method.LINES, floatArrayOf(1f, 2f, 3f, 4f))
        val b = ByteBuffer.wrap(drawn).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(1f, b.getFloat(56), 0f)
        assertEquals(4f, b.getFloat(68), 0f)
        assertEquals(1, b.getInt(856))
        // the fields before are untouched
        assertTrue(params.copyOfRange(0, 56).contentEquals(drawn.copyOfRange(0, 56)))
        val quad = AshiftSavedLines.write(drawn, PerspectiveEditor.Method.QUAD, FloatArray(8) { it + 10f })
        val q = ByteBuffer.wrap(quad).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(10f, q.getFloat(860), 0f)
        assertEquals(17f, q.getFloat(888), 0f)
        // both read back for their method
        assertArrayEquals(floatArrayOf(1f, 2f, 3f, 4f), AshiftSavedLines.stored(quad, PerspectiveEditor.Method.LINES), 0f)
        assertArrayEquals(FloatArray(8) { it + 10f }, AshiftSavedLines.stored(quad, PerspectiveEditor.Method.QUAD), 0f)
    }

    @Test
    fun onlyWhatDesktopWouldRetrieveIsRead() {
        // the defaults store nothing; a quad needs its first two points positive, drawn lines a count of 1..50
        assertNull(AshiftSavedLines.stored(params, PerspectiveEditor.Method.QUAD))
        assertNull(AshiftSavedLines.stored(params, PerspectiveEditor.Method.LINES))
        val quad = AshiftSavedLines.write(params, PerspectiveEditor.Method.QUAD, floatArrayOf(5f, 0f, 5f, 9f, 8f, 1f, 8f, 9f))
        assertNull(AshiftSavedLines.stored(quad, PerspectiveEditor.Method.QUAD))
        val bad = params.copyOf().also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(856, 51) }
        assertNull(AshiftSavedLines.stored(bad, PerspectiveEditor.Method.LINES))
        assertNull(AshiftSavedLines.stored(ByteArray(12), PerspectiveEditor.Method.LINES))
    }

    @Test
    fun restoredLinesAreRebuiltLikeDesktop() {
        val quad = AshiftSavedLines.restore(PerspectiveEditor.Method.QUAD, floatArrayOf(0.2f, 0.2f, 0.2f, 0.8f, 0.8f, 0.2f, 0.8f, 0.8f), 1000, 500)!!
        assertEquals(listOf(AshiftLine.VERTICAL_SELECTED, AshiftLine.VERTICAL_SELECTED, AshiftLine.HORIZONTAL_SELECTED,
            AshiftLine.HORIZONTAL_SELECTED), quad.lines.map { it.type })
        assertEquals(line(200f, 100f, 800f, 100f, AshiftLine.HORIZONTAL_SELECTED), quad.lines[2])
        assertEquals(line(200f, 400f, 800f, 400f, AshiftLine.HORIZONTAL_SELECTED), quad.lines[3])
        val drawn = AshiftSavedLines.restore(PerspectiveEditor.Method.LINES, floatArrayOf(0.1f, 0.1f, 0.2f, 0.9f, 0.1f, 0.5f, 0.9f, 0.6f), 1000, 500)!!
        assertEquals(listOf(AshiftLine.VERTICAL_SELECTED, AshiftLine.HORIZONTAL_SELECTED), drawn.lines.map { it.type })
        assertNull(AshiftSavedLines.restore(PerspectiveEditor.Method.AUTO, FloatArray(4), 1000, 500))
        assertNull(AshiftSavedLines.restore(PerspectiveEditor.Method.QUAD, FloatArray(4), 1000, 500))
    }

    @Test
    fun anEditorTakesRestoredLinesAndTellsWhetherTheyWereEdited() {
        val e = PerspectiveEditor(0, 1000, 500, AshiftGeometry.Params(0f), 0, PerspectiveEditor.Method.LINES)
        assertFalse(e.structureEdited)
        val saved = AshiftSavedLines.restore(PerspectiveEditor.Method.LINES, floatArrayOf(0.1f, 0.1f, 0.2f, 0.9f), 1000, 500)!!
        e.restore(saved.copy(method = PerspectiveEditor.Method.QUAD)) // another method: ignored
        assertTrue(e.lines.isEmpty())
        e.restore(saved)
        assertEquals(saved.lines, e.lines)
        assertFalse(e.structureEdited)
        e.longPress(PerspectiveEditor.Point(0.15f, 0.5f), 1000f, 500f, 20f)
        assertTrue(e.lines.isEmpty())
        assertFalse(e.structureEdited) // nothing left to save
        // the default quad is not an edit until moved
        val q = PerspectiveEditor(0, 1000, 500, AshiftGeometry.Params(0f), 0, PerspectiveEditor.Method.QUAD)
        assertFalse(q.structureEdited)
        q.press(PerspectiveEditor.Point(0.2f, 0.2f), 1000f, 500f, 20f)
        q.drag(PerspectiveEditor.Point(0.3f, 0.2f), 1000f, 500f, 20f)
        q.release()
        assertTrue(q.structureEdited)
    }

    @Test
    fun theEnginesInputFileIsParsed() {
        val w = 3
        val h = 2
        val b = ByteBuffer.allocate(16 + 4 * 4 * w * h).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(AshiftInputFile.MAGIC).putInt(1).putInt(w).putInt(h)
        repeat(4 * w * h) { b.putFloat(it / 10f) }
        val input = AshiftInputFile.parse(b.array())!!
        assertEquals(3, input.width)
        assertEquals(2, input.height)
        assertEquals(2.3f, input.rgba[23], 1e-6f)
        assertNull(AshiftInputFile.parse(b.array().copyOf(50))) // truncated
        val wrong = b.array().copyOf().also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(4, 2) }
        assertNull(AshiftInputFile.parse(wrong)) // another version
        assertNull(AshiftInputFile.parse(ByteArray(8)))
        // the magic is "DDAI" in the file
        assertEquals("DDAI", String(b.array().copyOfRange(0, 4), Charsets.US_ASCII))
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.ModuleLayouts
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The structure lines rotate and perspective keeps in its params, like desktop darktable 5.6.2 (ashift.c
 * `_draw_save_lines_to_params` / `_draw_retrieve_lines_from_params`): the selected drawn lines (at most [MAX_SAVED_LINES])
 * in `last_drawn_lines` with their count, and the quad's two vertical lines in `last_quad_lines`. The stored values
 * are in desktop's "original image" reference (its preview pipe before the modules ahead of ashift); the engine maps
 * between that and fractions of ashift's input (dd_host_ashift_points). This class only picks, packs and unpacks the
 * points, as fractions of the input. Pure JVM logic.
 */
object AshiftSavedLines {
    /** ashift.c `MAX_SAVED_LINES`. */
    const val MAX_SAVED_LINES = 50

    // dt_iop_ashift_params_t (v5, 892 bytes): 14 four-byte fields, then the saved lines
    private const val DRAWN_LINES_OFFSET = 56
    private const val DRAWN_COUNT_OFFSET = DRAWN_LINES_OFFSET + 4 * 4 * MAX_SAVED_LINES
    private const val QUAD_OFFSET = DRAWN_COUNT_OFFSET + 4

    init {
        check(QUAD_OFFSET + 32 == ModuleLayouts.ASHIFT_SIZE)
    }

    /**
     * The points desktop saves for [structure], as (x, y) fractions of its input: the quad's first two (vertical)
     * lines' ends, or the ends of every selected drawn line (the first [MAX_SAVED_LINES]). Null when the method saves
     * nothing (automatic detection) or there is nothing to save.
     */
    fun pointsToSave(structure: PerspectiveStructure): FloatArray? {
        val lines = when (structure.method) {
            PerspectiveEditor.Method.QUAD -> if (structure.lines.size >= 4) structure.lines.take(2) else return null
            PerspectiveEditor.Method.LINES -> structure.lines.filter { it.selected }.take(MAX_SAVED_LINES)
            PerspectiveEditor.Method.AUTO -> return null
        }
        if (structure.method == PerspectiveEditor.Method.LINES && lines.isEmpty()) return null
        val w = structure.width.toFloat()
        val h = structure.height.toFloat()
        return lines.flatMap { listOf(it.x1 / w, it.y1 / h, it.x2 / w, it.y2 / h) }.toFloatArray()
    }

    /**
     * [params] with the stored-reference [mapped] points of [method] written like `_draw_save_lines_to_params`: the quad
     * fills `last_quad_lines`; drawn lines fill the start of `last_drawn_lines` and set its count (the rest of the array
     * keeps its old values, as on desktop).
     */
    fun write(params: ByteArray, method: PerspectiveEditor.Method, mapped: FloatArray): ByteArray {
        require(params.size == ModuleLayouts.ASHIFT_SIZE) { "unexpected ashift parameter size" }
        val out = params.copyOf()
        val b = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        when (method) {
            PerspectiveEditor.Method.QUAD -> {
                require(mapped.size == 8) { "a quad saves two lines" }
                mapped.forEachIndexed { i, v -> b.putFloat(QUAD_OFFSET + 4 * i, v) }
            }
            PerspectiveEditor.Method.LINES -> {
                require(mapped.size % 4 == 0 && mapped.size <= 4 * MAX_SAVED_LINES) { "drawn lines save four values each" }
                mapped.forEachIndexed { i, v -> b.putFloat(DRAWN_LINES_OFFSET + 4 * i, v) }
                b.putInt(DRAWN_COUNT_OFFSET, mapped.size / 4)
            }
            PerspectiveEditor.Method.AUTO -> error("automatic structure is not saved")
        }
        return out
    }

    /**
     * The stored points of [method] in [params], to map back to the input: the quad's when its first two points are
     * positive (desktop's test), the drawn lines' when their count is positive. Null when nothing is stored.
     */
    fun stored(params: ByteArray, method: PerspectiveEditor.Method): FloatArray? {
        if (params.size != ModuleLayouts.ASHIFT_SIZE) return null
        val b = ByteBuffer.wrap(params).order(ByteOrder.LITTLE_ENDIAN)
        return when (method) {
            PerspectiveEditor.Method.QUAD -> {
                val quad = FloatArray(8) { b.getFloat(QUAD_OFFSET + 4 * it) }
                if ((0 until 4).all { quad[it] > 0f }) quad else null
            }
            PerspectiveEditor.Method.LINES -> {
                val count = b.getInt(DRAWN_COUNT_OFFSET)
                if (count <= 0 || count > MAX_SAVED_LINES) null else FloatArray(4 * count) { b.getFloat(DRAWN_LINES_OFFSET + 4 * it) }
            }
            PerspectiveEditor.Method.AUTO -> null
        }
    }

    /**
     * The structure `_draw_retrieve_lines_from_params` rebuilds from [fractions] (the stored points mapped to input
     * fractions) on a [width] x [height] input: the quad's two vertical lines plus the two horizontal ones joining their
     * ends; drawn lines each vertical or horizontal by their longer extent. All selected, width and weight 1.
     */
    fun restore(method: PerspectiveEditor.Method, fractions: FloatArray, width: Int, height: Int): PerspectiveStructure? {
        val pts = fractions.mapIndexed { i, v -> if (i % 2 == 0) v * width else v * height }
        val lines = when (method) {
            PerspectiveEditor.Method.QUAD -> {
                if (pts.size != 8) return null
                listOf(
                    AshiftLine.drawn(pts[0], pts[1], pts[2], pts[3], AshiftLine.VERTICAL_SELECTED),
                    AshiftLine.drawn(pts[4], pts[5], pts[6], pts[7], AshiftLine.VERTICAL_SELECTED),
                    AshiftLine.drawn(pts[0], pts[1], pts[4], pts[5], AshiftLine.HORIZONTAL_SELECTED),
                    AshiftLine.drawn(pts[2], pts[3], pts[6], pts[7], AshiftLine.HORIZONTAL_SELECTED),
                )
            }
            PerspectiveEditor.Method.LINES -> {
                if (pts.isEmpty() || pts.size % 4 != 0) return null
                pts.chunked(4).map { (x1, y1, x2, y2) ->
                    val type = if (kotlin.math.abs(x1 - x2) > kotlin.math.abs(y1 - y2)) AshiftLine.HORIZONTAL_SELECTED
                    else AshiftLine.VERTICAL_SELECTED
                    AshiftLine.drawn(x1, y1, x2, y2, type)
                }
            }
            PerspectiveEditor.Method.AUTO -> return null
        }
        return PerspectiveStructure(method, lines, width, height)
    }
}

/**
 * The engine's "DDAI" file of ashift's input as desktop's line detection sees it (dd_host_ashift_input, protocol 25):
 * magic, version, width and height as little-endian u32, then width * height RGBA floats. Pure JVM logic.
 */
object AshiftInputFile {
    const val MAGIC = 0x49414444
    const val VERSION = 1
    private const val HEADER = 16

    class Input(val width: Int, val height: Int, val rgba: FloatArray)

    /** The parsed buffer, or null when [bytes] is not a complete version-1 file. */
    fun parse(bytes: ByteArray): Input? {
        if (bytes.size < HEADER) return null
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (b.getInt(0) != MAGIC || b.getInt(4) != VERSION) return null
        val width = b.getInt(8)
        val height = b.getInt(12)
        if (width <= 0 || height <= 0) return null
        val values = 4L * width * height
        if (bytes.size.toLong() != HEADER + 4 * values) return null
        val rgba = FloatArray(values.toInt())
        b.position(HEADER)
        b.asFloatBuffer().get(rgba)
        return Input(width, height, rgba)
    }
}

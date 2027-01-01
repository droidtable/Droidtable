// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.ImageOrientation
import kotlin.math.abs
import kotlin.math.hypot

/**
 * The structure of the perspective fit, kept by the darkroom between editor sessions (desktop keeps `g->lines` while
 * the module has focus): the method that made it and its lines in ashift's input pixels of a [width] x [height] image.
 */
data class PerspectiveStructure(
    val method: PerspectiveEditor.Method,
    val lines: List<AshiftLine>,
    val width: Int,
    val height: Int,
) {
    /** The same structure for a [w] x [h] input (another render size of the same photo). */
    fun scaledTo(w: Int, h: Int): PerspectiveStructure {
        if (w == width && h == height) return this
        val sx = w.toFloat() / width
        val sy = h.toFloat() / height
        return copy(lines = lines.map { it.copy(x1 = it.x1 * sx, y1 = it.y1 * sy, x2 = it.x2 * sx, y2 = it.y2 * sy, width = it.width * sx) }, width = w, height = h)
    }
}

/**
 * The full-screen perspective editor of the rotate and perspective card, desktop's on-canvas structure tools
 * (ashift.c `button_pressed`, `mouse_moved`, `button_released`). The editor image is ashift's input (the module off,
 * crop off) after orientation [orientation]; it is shown corrected by the current parameters, like desktop shows the
 * module's output while it has focus. Structure lines live in ashift's input pixels of an [inputWidth] x
 * [inputHeight] image and are drawn through the same mapping, so they stay on the image features while fits change
 * the parameters. Touches come as fractions 0..1 of the displayed (corrected) image. Pure JVM logic.
 *
 * - [Method.LINES]: drag on empty space draws a line, an end dot or a line can be dragged, a long press removes a line
 *   (desktop's right click).
 * - [Method.QUAD]: the four sides of a rectangle; its corners and sides can be dragged.
 * - [Method.AUTO]: the detected lines ([setDetected]); a tap or a sweep over lines selects or deselects them (the
 *   first line touched decides), a long press deselects (desktop's right click).
 */
class PerspectiveEditor(
    val orientation: Int,
    val inputWidth: Int,
    val inputHeight: Int,
    /** The pending parameters with `commit_params`' lens model. */
    val initial: AshiftGeometry.Params,
    /** Automatic cropping mode, for the crop area shown. */
    val cropMode: Int,
    method: Method,
    structure: PerspectiveStructure? = null,
) {
    enum class Method { LINES, QUAD, AUTO }

    data class Point(val x: Float, val y: Float)

    var params: AshiftGeometry.Params = initial
        private set
    var method: Method = method
        private set
    var lines: List<AshiftLine> = emptyList()
        private set

    /** The automatic cropping area for [params] in output fractions; full when cropping is off or fails. */
    var margins: AshiftGeometry.Margins = AshiftGeometry.Margins.FULL
        private set

    /** Bumped on every change, for redraws. */
    var revision = 0
        private set

    /** The display shows the image turned by 90 degrees: one-direction fits and line colours swap, as on desktop. */
    val isFlipped: Boolean get() = orientation and ImageOrientation.SWAP_XY != 0

    /** Whether the parameters differ from the ones the editor opened with. */
    val changed: Boolean
        get() = params.rotation != initial.rotation || params.lensShiftV != initial.lensShiftV ||
            params.lensShiftH != initial.lensShiftH || params.shear != initial.shear

    // the display mapping for the current params: forward homography, its inverse and the output extent
    private var h = FloatArray(9)
    private var hi = FloatArray(9)
    private var xmin = 0f
    private var ymin = 0f
    private var ew = 1f
    private var eh = 1f

    init {
        updateMapping()
        val s = structure?.takeIf { it.method == method }?.scaledTo(inputWidth, inputHeight)
        if (s != null) lines = s.lines else if (method == Method.QUAD) lines = initialQuad()
    }

    /** The lines the current method started with (remembered, restored from the params, the default quad, detected). */
    private var startLines: List<AshiftLine> = lines

    /**
     * Whether drawn lines or the quad were changed since their method started: desktop writes them into the params on
     * every such change (ashift.c `_draw_save_lines_to_params` on button release), so the app saves them on accept.
     */
    val structureEdited: Boolean get() = method != Method.AUTO && lines.isNotEmpty() && lines != startLines

    /**
     * The lines saved in the params ([AshiftSavedLines.restore]), like desktop's `_draw_retrieve_lines_from_params` when
     * a structure button opens its method; ignored for another method.
     */
    fun restore(saved: PerspectiveStructure) {
        if (saved.method != method || method == Method.AUTO) return
        lines = saved.scaledTo(inputWidth, inputHeight).lines
        startLines = lines
        endGesture()
        revision++
    }

    /** The structure to remember for the next session or the card's fit buttons; `null` without lines. */
    fun structure(): PerspectiveStructure? =
        if (lines.isEmpty()) null else PerspectiveStructure(method, lines, inputWidth, inputHeight)

    /** Width / height of the displayed (corrected, oriented) image. */
    val displayAspect: Float get() = if (isFlipped) eh / ew else ew / eh

    private fun updateMapping() {
        h = AshiftGeometry.homography(params, inputWidth, inputHeight)
        hi = invert(h)
        var x0 = Float.MAX_VALUE
        var x1 = -Float.MAX_VALUE
        var y0 = Float.MAX_VALUE
        var y1 = -Float.MAX_VALUE
        for ((x, y) in listOf(0f to 0f, inputWidth.toFloat() to 0f, 0f to inputHeight.toFloat(), inputWidth.toFloat() to inputHeight.toFloat())) {
            val po = AshiftGeometry.mulv(h, floatArrayOf(x, y, 1f))
            x0 = minOf(x0, po[0] / po[2])
            x1 = maxOf(x1, po[0] / po[2])
            y0 = minOf(y0, po[1] / po[2])
            y1 = maxOf(y1, po[1] / po[2])
        }
        xmin = x0
        ymin = y0
        ew = (x1 - x0).coerceAtLeast(1e-3f)
        eh = (y1 - y0).coerceAtLeast(1e-3f)
        margins = AshiftGeometry.autoCrop(params, cropMode, inputWidth, inputHeight) ?: AshiftGeometry.Margins.FULL
        revision++
    }

    /** Output fractions to displayed fractions (flip.c's orientation). */
    private fun orient(x: Float, y: Float): Point {
        val fx = if (orientation and ImageOrientation.FLIP_X != 0) 1f - x else x
        val fy = if (orientation and ImageOrientation.FLIP_Y != 0) 1f - y else y
        return if (isFlipped) Point(fy, fx) else Point(fx, fy)
    }

    /** Displayed fractions back to output fractions. */
    private fun unorient(p: Point): Point {
        var x = p.x
        var y = p.y
        if (isFlipped) {
            val t = x
            x = y
            y = t
        }
        if (orientation and ImageOrientation.FLIP_X != 0) x = 1f - x
        if (orientation and ImageOrientation.FLIP_Y != 0) y = 1f - y
        return Point(x, y)
    }

    /** Where ashift's input pixel ([x], [y]) is shown, as a fraction of the displayed image. */
    fun toDisplay(x: Float, y: Float): Point {
        val po = AshiftGeometry.mulv(h, floatArrayOf(x, y, 1f))
        return orient((po[0] / po[2] - xmin) / ew, (po[1] / po[2] - ymin) / eh)
    }

    /** The input pixel shown at the displayed fraction [p]; `null` beyond the horizon of the projection. */
    fun toInput(p: Point): Point? {
        val o = unorient(p)
        val pi = AshiftGeometry.mulv(hi, floatArrayOf(xmin + o.x * ew, ymin + o.y * eh, 1f))
        if (abs(pi[2]) < 1e-12f) return null
        return Point(pi[0] / pi[2], pi[1] / pi[2])
    }

    /**
     * Where the editor bitmap's corners (top left, top right, bottom right, bottom left; the bitmap is oriented like
     * the display) are shown, as fractions of the displayed image: a projective warp, exact through four points.
     */
    fun bitmapCorners(): List<Point> = listOf(Point(0f, 0f), Point(1f, 0f), Point(1f, 1f), Point(0f, 1f)).map { c ->
        val o = unorient(c)
        toDisplay(o.x * inputWidth, o.y * inputHeight)
    }

    /** The automatic cropping area in displayed fractions: left, top, right, bottom. */
    fun cropArea(): FloatArray {
        val a = orient(margins.cl, margins.ct)
        val b = orient(margins.cr, margins.cb)
        return floatArrayOf(minOf(a.x, b.x), minOf(a.y, b.y), maxOf(a.x, b.x), maxOf(a.y, b.y))
    }

    /**
     * `_update_colors`: selected vertical lines green, selected horizontal blue, deselected vertical red, deselected
     * horizontal yellow, irrelevant grey; with the display turned by 90 degrees the pairs swap.
     */
    fun colorOf(line: AshiftLine): LineColor = when (line.type and AshiftLine.MASK) {
        AshiftLine.VERTICAL_SELECTED -> if (isFlipped) LineColor.BLUE else LineColor.GREEN
        AshiftLine.VERTICAL_NOT_SELECTED -> if (isFlipped) LineColor.YELLOW else LineColor.RED
        AshiftLine.HORIZONTAL_SELECTED -> if (isFlipped) LineColor.GREEN else LineColor.BLUE
        AshiftLine.HORIZONTAL_NOT_SELECTED -> if (isFlipped) LineColor.RED else LineColor.YELLOW
        else -> LineColor.GREY
    }

    enum class LineColor { GREY, GREEN, RED, BLUE, YELLOW }

    /** Switches the structure method; like desktop's structure buttons the old structure is dropped. */
    fun selectMethod(m: Method) {
        method = m
        lines = if (m == Method.QUAD) initialQuad() else emptyList()
        startLines = lines
        endGesture()
        revision++
    }

    /** The automatic structure detection's lines ([Method.AUTO]), in this editor's input pixels. */
    fun setDetected(detected: List<AshiftLine>) {
        method = Method.AUTO
        lines = detected
        startLines = lines
        endGesture()
        revision++
    }

    /** `_do_get_structure_quad` without saved lines: 20 % and 80 % of the displayed image, mapped back to the input. */
    private fun initialQuad(): List<AshiftLine> {
        val pts = listOf(Point(0.2f, 0.2f), Point(0.2f, 0.8f), Point(0.8f, 0.2f), Point(0.8f, 0.8f)).map { clamp(toInput(it) ?: it) }
        fun line(a: Point, b: Point, type: Int) = AshiftLine.drawn(a.x, a.y, b.x, b.y, type)
        return listOf(
            line(pts[0], pts[1], AshiftLine.VERTICAL_SELECTED),
            line(pts[2], pts[3], AshiftLine.VERTICAL_SELECTED),
            line(pts[0], pts[2], AshiftLine.HORIZONTAL_SELECTED),
            line(pts[1], pts[3], AshiftLine.HORIZONTAL_SELECTED),
        ).map(::retype)
    }

    private fun retype(l: AshiftLine) = l.copy(type = AshiftLine.drawnType(l.x1, l.y1, l.x2, l.y2))

    /**
     * `nmsfit` + `do_crop` for one of desktop's fit buttons ([dir], e.g. [AshiftFit.VERTICALLY]); on success the
     * parameters change and the display follows.
     */
    fun fit(dir: Int): AshiftFit.Result {
        val r = AshiftFit.fit(params, lines, inputWidth, inputHeight, dir, isFlipped)
        if (r is AshiftFit.Result.Success) {
            params = params.copy(rotation = r.rotation, lensShiftV = r.lensShiftV, lensShiftH = r.lensShiftH, shear = r.shear)
            updateMapping()
        }
        return r
    }

    /**
     * A line found on the editor bitmap ([bitmapWidth] x [bitmapHeight], oriented like the display) in ashift's input
     * pixels: the orientation is a pure transpose/flip, so this only permutes coordinates.
     */
    fun bitmapLineToInput(line: AshiftLine, bitmapWidth: Int, bitmapHeight: Int): AshiftLine {
        fun map(x: Float, y: Float): Point {
            val o = unorient(Point(x / bitmapWidth, y / bitmapHeight))
            return Point(o.x * inputWidth, o.y * inputHeight)
        }
        val a = map(line.x1, line.y1)
        val b = map(line.x2, line.y2)
        // LSD classified the line on the turned bitmap: vertical and horizontal swap with the axes
        val type = if (isFlipped && line.type and AshiftLine.RELEVANT != 0) line.type xor AshiftLine.DIRVERT else line.type
        return line.copy(x1 = a.x, y1 = a.y, x2 = b.x, y2 = b.y, type = type)
    }

    /** Back to the parameters the editor opened with (the lines stay). */
    fun resetParams() {
        params = initial
        updateMapping()
    }

    // ---- gestures ----

    private var grabbedPoint = -1
    private var movedLine = -1
    private var last: Point? = null
    private var sweepSelect: Boolean? = null
    private var sweeping = false

    /** A finger goes down at [p] on a [widthPx] x [heightPx] display; [touchPx] is the grab distance. */
    fun press(p: Point, widthPx: Float, heightPx: Float, touchPx: Float) {
        endGesture()
        val input = toInput(p)?.let(::clamp) ?: return
        when (method) {
            Method.LINES, Method.QUAD -> {
                val limit = if (method == Method.QUAD) 2 else lines.size
                val point = nearPoint(p, widthPx, heightPx, touchPx, limit)
                if (point >= 0) {
                    grabbedPoint = point
                } else {
                    val line = nearLines(p, widthPx, heightPx, touchPx).firstOrNull()
                    if (line != null) {
                        movedLine = line
                        last = input
                    } else if (method == Method.LINES) {
                        lines = lines + AshiftLine.drawn(input.x, input.y, input.x, input.y, AshiftLine.VERTICAL_SELECTED)
                        grabbedPoint = lines.size * 2 - 1
                    }
                }
            }
            Method.AUTO -> {
                sweeping = true
                sweep(p, widthPx, heightPx, touchPx)
            }
        }
        revision++
    }

    /** The finger moves to [p]. */
    fun drag(p: Point, widthPx: Float, heightPx: Float, touchPx: Float) {
        if (sweeping) {
            sweep(p, widthPx, heightPx, touchPx)
            revision++
            return
        }
        val input = toInput(p)?.let(::clamp) ?: return
        if (grabbedPoint >= 0) {
            movePoint(grabbedPoint, input)
        } else if (movedLine >= 0) {
            val l = last ?: input
            moveLine(movedLine, input.x - l.x, input.y - l.y)
            last = input
        } else return
        revision++
    }

    /** The finger lifts: drawn lines get their vertical/horizontal type again (`button_released`). */
    fun release() {
        if (grabbedPoint >= 0) {
            // a tap on empty space would leave a zero-length line that cannot be seen or grabbed
            lines = lines.filter { it.length > 0f }.map(::retype)
        }
        endGesture()
        revision++
    }

    /** A long press at [p]: removes a drawn line, or deselects detected lines (desktop's right click). */
    fun longPress(p: Point, widthPx: Float, heightPx: Float, touchPx: Float) {
        endGesture()
        when (method) {
            Method.LINES -> nearLines(p, widthPx, heightPx, touchPx).firstOrNull()?.let { n ->
                lines = lines.filterIndexed { i, _ -> i != n }
            }
            Method.AUTO -> {
                val near = nearLines(p, widthPx, heightPx, touchPx, multiple = true).toSet()
                lines = lines.mapIndexed { i, l -> if (i in near) l.copy(type = l.type and AshiftLine.SELECTED.inv()) else l }
            }
            Method.QUAD -> Unit
        }
        revision++
    }

    private fun endGesture() {
        grabbedPoint = -1
        movedLine = -1
        last = null
        sweepSelect = null
        sweeping = false
    }

    private fun sweep(p: Point, widthPx: Float, heightPx: Float, touchPx: Float) {
        val near = nearLines(p, widthPx, heightPx, touchPx, multiple = true)
        if (near.isEmpty()) return
        val select = sweepSelect ?: !lines[near.first()].selected
        sweepSelect = select
        lines = lines.mapIndexed { i, l ->
            if (i !in near) l
            else if (select) l.copy(type = l.type or AshiftLine.SELECTED)
            else l.copy(type = l.type and AshiftLine.SELECTED.inv())
        }
    }

    /** End point [index] (line * 2 + end) takes [p]; a rectangle corner also moves the side that shares it. */
    private fun movePoint(index: Int, p: Point) {
        val l = index / 2
        val first = index % 2 == 0
        val out = lines.toMutableList()
        out[l] = if (first) out[l].copy(x1 = p.x, y1 = p.y) else out[l].copy(x2 = p.x, y2 = p.y)
        if (method == Method.QUAD) when (index) {
            0 -> out[2] = out[2].copy(x1 = p.x, y1 = p.y)
            1 -> out[3] = out[3].copy(x1 = p.x, y1 = p.y)
            2 -> out[2] = out[2].copy(x2 = p.x, y2 = p.y)
            3 -> out[3] = out[3].copy(x2 = p.x, y2 = p.y)
        }
        lines = out
    }

    /** Line [n] moves by ([dx], [dy]) input pixels, kept inside the image; a rectangle side drags its neighbours. */
    private fun moveLine(n: Int, dx: Float, dy: Float) {
        val out = lines.toMutableList()
        val w = inputWidth.toFloat()
        val hgt = inputHeight.toFloat()
        val m = out[n].let {
            it.copy(
                x1 = (it.x1 + dx).coerceIn(0f, w), y1 = (it.y1 + dy).coerceIn(0f, hgt),
                x2 = (it.x2 + dx).coerceIn(0f, w), y2 = (it.y2 + dy).coerceIn(0f, hgt),
            )
        }
        out[n] = m
        if (method == Method.QUAD) when (n) {
            0 -> {
                out[2] = out[2].copy(x1 = m.x1, y1 = m.y1)
                out[3] = out[3].copy(x1 = m.x2, y1 = m.y2)
            }
            1 -> {
                out[2] = out[2].copy(x2 = m.x1, y2 = m.y1)
                out[3] = out[3].copy(x2 = m.x2, y2 = m.y2)
            }
            2 -> {
                out[0] = out[0].copy(x1 = m.x1, y1 = m.y1)
                out[1] = out[1].copy(x1 = m.x2, y1 = m.y2)
            }
            3 -> {
                out[0] = out[0].copy(x2 = m.x1, y2 = m.y1)
                out[1] = out[1].copy(x2 = m.x2, y2 = m.y2)
            }
        }
        lines = out
    }

    /** `_draw_near_point`: the end point of the first [limit] lines within [touchPx] of [p] (nearest wins), or -1. */
    private fun nearPoint(p: Point, widthPx: Float, heightPx: Float, touchPx: Float, limit: Int): Int {
        var best = -1
        var bestD = touchPx
        for (n in 0 until minOf(limit, lines.size)) {
            val l = lines[n]
            for ((i, e) in listOf(toDisplay(l.x1, l.y1), toDisplay(l.x2, l.y2)).withIndex()) {
                val d = hypot((e.x - p.x) * widthPx, (e.y - p.y) * heightPx)
                if (d <= bestD) {
                    bestD = d
                    best = n * 2 + i
                }
            }
        }
        return best
    }

    /** `_get_near`: lines (not irrelevant ones) within [touchPx] of [p] on screen; nearest first. */
    private fun nearLines(p: Point, widthPx: Float, heightPx: Float, touchPx: Float, multiple: Boolean = false): List<Int> {
        val px = p.x * widthPx
        val py = p.y * heightPx
        val hits = lines.indices.mapNotNull { n ->
            val l = lines[n]
            if (l.type == AshiftLine.IRRELEVANT) return@mapNotNull null
            val a = toDisplay(l.x1, l.y1)
            val b = toDisplay(l.x2, l.y2)
            val d = segmentDistance(px, py, a.x * widthPx, a.y * heightPx, b.x * widthPx, b.y * heightPx)
            if (d <= touchPx) n to d else null
        }.sortedBy { it.second }.map { it.first }
        return if (multiple) hits else hits.take(1)
    }

    private fun clamp(p: Point) = Point(p.x.coerceIn(0f, inputWidth.toFloat()), p.y.coerceIn(0f, inputHeight.toFloat()))

    companion object {
        /** Distance from ([px], [py]) to the segment ([ax], [ay])-([bx], [by]). */
        fun segmentDistance(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
            val dx = bx - ax
            val dy = by - ay
            val len2 = dx * dx + dy * dy
            val t = if (len2 > 0f) (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0f, 1f) else 0f
            return hypot(px - (ax + t * dx), py - (ay + t * dy))
        }

        /** The inverse of a row-major 3x3 matrix (identity when singular). */
        fun invert(m: FloatArray): FloatArray {
            val a = DoubleArray(9) { m[it].toDouble() }
            val c00 = a[4] * a[8] - a[5] * a[7]
            val c01 = a[5] * a[6] - a[3] * a[8]
            val c02 = a[3] * a[7] - a[4] * a[6]
            val det = a[0] * c00 + a[1] * c01 + a[2] * c02
            if (abs(det) < 1e-300) return floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
            val r = doubleArrayOf(
                c00, a[2] * a[7] - a[1] * a[8], a[1] * a[5] - a[2] * a[4],
                c01, a[0] * a[8] - a[2] * a[6], a[2] * a[3] - a[0] * a[5],
                c02, a[1] * a[6] - a[0] * a[7], a[0] * a[4] - a[1] * a[3],
            )
            return FloatArray(9) { (r[it] / det).toFloat() }
        }
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.BlendColorspace
import droidtable.storage.BlendParams
import droidtable.storage.BrushPoint
import droidtable.storage.CirclePoint
import droidtable.storage.EllipsePoint
import droidtable.storage.GradientPoint
import droidtable.storage.GroupPoint
import droidtable.storage.MaskForm
import droidtable.storage.MaskMode
import droidtable.storage.MaskPoint
import droidtable.storage.MaskPoints
import droidtable.storage.MaskStateBits
import droidtable.storage.MaskType
import droidtable.storage.Masks
import droidtable.storage.PathPoint
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The full-screen mask editor's state (Roadmap_mask.md M3): the instance's blend params and the
 * image's complete form list, with the instance's group selected. All coordinates are darktable's
 * stored mask coordinates (fractions of the pixelpipe input, lengths in [MaskSpace] units); the
 * Compose layer converts touch pixels through [MaskMapping] before calling [hitAt] and the edits. Nothing reaches the edit session until the editor is
 * accepted ([DarkroomModel.acceptMaskEditor]); cancelling drops this object.
 *
 * Pure JVM logic; the drawing and wiring live in MaskScreens.kt and are checked on the phone.
 */
class MaskEditor(
    val operation: String,
    val priority: Int,
    blendBytes: ByteArray,
    forms: List<MaskForm>,
    /**
     * Single-line mode (the graduated density editor, [GraduatedndEditor]): the editor holds exactly one straight
     * gradient form — the module's graduated line, positioned in the module's own frame — whose anchor/rotation/
     * compression the graduated density editor turns into its params. Drawing a new gradient replaces it, the
     * curvature stays 0 (no curvature handle), and no blend mask is made of it.
     */
    val singleLine: Boolean = false,
) {
    /** The working blend params (a mutable copy of the opened or pending blob). */
    val blend: BlendParams = BlendParams.parse(blendBytes)

    private val forms = forms.map { it.copy() }.toMutableList()

    /** Whether any drawn form was added, changed or deleted in this editor session. */
    var drawnTouched = false
        private set

    /** The selected form (a shape), or null. */
    var selectedId: Int? = null
        private set

    /**
     * darktable's coordinate normalization for this image ([MaskSpace]: pipe input size); set from the engine's mask
     * geometry before shapes are drawn or hit, so radii and angles follow darktable's MIN(width, height) units.
     */
    var space: MaskSpace = MaskSpace.SQUARE

    /** The instance's group form, created on the first drawn shape when `blend.maskId` is 0. */
    val group: MaskForm? get() = forms.firstOrNull { it.formid == blend.maskId && it.shape == MaskType.GROUP }

    /** The group's children (group point + referenced form), in group order. */
    val children: List<Pair<GroupPoint, MaskForm?>>
        get() = group?.points.orEmpty().filterIsInstance<GroupPoint>()
            .map { it to forms.firstOrNull { f -> f.formid == it.formId } }

    /** The complete resulting form list (what the engine snapshots on accept). */
    fun forms(): List<MaskForm> = forms.toList()

    /** The resulting blend blob. */
    fun blendBytes(): ByteArray = blend.toByteArray()

    /** The next free form id (above every form in the image). */
    fun newFormId(): Int = (forms.maxOfOrNull { it.formid } ?: 0) + 1

    private fun rebuildGroup(points: List<GroupPoint>) {
        val g = group ?: return
        forms.remove(g)
        forms += MaskForm(0, g.formid, g.type, g.name, g.version, g.source.copyOf(), MaskPoints.encode(points), points.size)
    }

    private fun touchGroup(childId: Int, state: Int, opacity: Float) {
        drawnTouched = true
        val g = group ?: return
        val points = g.points.filterIsInstance<GroupPoint>().toMutableList()
        val i = points.indexOfFirst { it.formId == childId }
        if (i >= 0) points[i] = GroupPoint(childId, g.formid, state, opacity) else points += GroupPoint(childId, g.formid, state, opacity)
        rebuildGroup(points)
    }

    private fun withForm(id: Int, change: (MaskForm) -> MaskForm) {
        drawnTouched = true
        val i = forms.indexOfFirst { it.formid == id }
        if (i >= 0) forms[i] = change(forms[i])
    }

    private fun defaultName(shape: Int): String {
        val label = when (shape) {
            MaskType.CIRCLE -> "circle"
            MaskType.ELLIPSE -> "ellipse"
            MaskType.PATH -> "path"
            MaskType.BRUSH -> "brush"
            MaskType.GRADIENT -> "gradient"
            else -> "shape"
        }
        return "$label #${forms.count { it.shape == shape } + 1}"
    }

    /**
     * Adds a shape drawn by a drag from ([x0], [y0]) to ([x1], [y1]) (see [MaskShapes]) to the
     * instance's group and returns its new form id. Creates the group when the instance has none.
     */
    fun addShapeFromDrag(shape: Int, x0: Float, y0: Float, x1: Float, y1: Float, union: Boolean = false): Int {
        val points: List<MaskPoint> = when (shape) {
            MaskType.CIRCLE -> MaskShapes.circlePoints(x0, y0, x1, y1, space)
            MaskType.ELLIPSE -> MaskShapes.ellipsePoints(x0, y0, x1, y1, space)
            MaskType.GRADIENT -> MaskShapes.gradientPoints(x0, y0, x1, y1, space)
            MaskType.PATH -> MaskShapes.strokePoints(x0, y0, x1, y1, brush = false)
            MaskType.BRUSH -> MaskShapes.strokePoints(x0, y0, x1, y1, brush = true)
            else -> return -1
        }
        return addShape(shape, points, state = MaskStateBits.USE or MaskStateBits.SHOW or if (union) MaskStateBits.UNION else 0)
    }

    /** Adds [points] as a new form of [shape] and registers it in the instance's group. */
    fun addShape(shape: Int, points: List<MaskPoint>, name: String? = null, state: Int = MaskStateBits.USE or MaskStateBits.SHOW, opacity: Float = 1f, source: FloatArray = floatArrayOf(0f, 0f)): Int {
        if (singleLine && shape == MaskType.GRADIENT) {
            // single-line mode keeps exactly one line: a new gradient replaces the previous one
            for (f in forms.filter { it.shape == MaskType.GRADIENT }.toList()) deleteForm(f.formid)
        }
        val shapePoints = if (singleLine) points.map { if (it is GradientPoint) it.copy(curvature = 0f) else it } else points
        val id = newFormId()
        val form = MaskForm(0, id, shape, name ?: defaultName(shape), MaskForm.VERSION, source.copyOf(),
            MaskPoints.encode(shapePoints), shapePoints.size)
        forms += form
        if (group == null) {
            val gid = newFormId()
            blend.maskId = gid
            if (!singleLine) {
                // in single-line mode the blend is not saved; the mask id only links the synthetic group
                blend.maskMode = blend.maskMode or MaskMode.ENABLED or MaskMode.MASK
                if (blend.blendCst == BlendColorspace.NONE) blend.blendCst = BlendColorspace.RGB_SCENE
            }
            forms += MaskForm(0, gid, MaskType.GROUP, "group `$operation'", MaskForm.VERSION, floatArrayOf(0f, 0f), ByteArray(0), 0)
        }
        touchGroup(id, state, opacity)
        selectedId = id
        return id
    }

    /** The current line as a gradient point, or null when the editor holds no gradient form (single-line mode). */
    fun linePoint(): GradientPoint? {
        val form = forms.firstOrNull { it.shape == MaskType.GRADIENT } ?: return null
        return form.points.filterIsInstance<GradientPoint>().firstOrNull()
    }

    /** Replaces the line's gradient point (single-line mode), keeping the form id and selection. */
    fun setLine(p: GradientPoint) {
        val form = forms.firstOrNull { it.shape == MaskType.GRADIENT } ?: return
        setGradient(form.formid) { p.copy(curvature = if (singleLine) 0f else p.curvature) }
    }

    /** Deletes a form and its group child; the group itself goes when it becomes empty (mask_id 0). */
    fun deleteForm(id: Int) {
        drawnTouched = true
        val g = group
        forms.removeAll { it.formid == id }
        if (g != null) {
            val points = g.points.filterIsInstance<GroupPoint>().filter { it.formId != id }
            if (points.isEmpty()) {
                forms.remove(g)
                blend.maskId = 0
            } else rebuildGroup(points)
        }
        if (selectedId == id) selectedId = null
    }

    /** Duplicates a form (new id, same points and clone/heal source) and adds it to the group. */
    fun duplicateForm(id: Int): Int {
        val f = forms.firstOrNull { it.formid == id } ?: return -1
        return addShape(f.shape, f.points, name = f.name + " copy", source = f.source)
    }

    fun renameForm(id: Int, name: String) =
        withForm(id) { f -> MaskForm(f.num, f.formid, f.type, name, f.version, f.source, f.pointsBlob, f.nb) }

    /** Sets a form's clone/heal source point (retouch's `form->source`, stored mask coordinates). */
    fun setSource(id: Int, x: Float, y: Float) =
        withForm(id) { f -> MaskForm(f.num, f.formid, f.type, f.name, f.version, floatArrayOf(x, y), f.pointsBlob, f.nb) }

    /** The combine mode of one group child (union/intersection/difference/exclusion/sum bits). */
    fun setChildState(id: Int, state: Int) {
        val g = group ?: return
        val p = g.points.filterIsInstance<GroupPoint>().firstOrNull { it.formId == id } ?: return
        touchGroup(id, state, p.opacity)
    }

    fun setChildOpacity(id: Int, opacity: Float) {
        val g = group ?: return
        val p = g.points.filterIsInstance<GroupPoint>().firstOrNull { it.formId == id } ?: return
        touchGroup(id, p.state, opacity.coerceIn(0f, 1f))
    }

    /** Invert the whole drawn mask (DEVELOP_COMBINE_INV in mask_combine). */
    fun setInvert(on: Boolean) {
        val inv = 0x01
        blend.maskCombine = if (on) blend.maskCombine or inv else blend.maskCombine and inv.inv()
    }

    // ---- raster mask (blend_gui.c's raster box; no drawn forms involved) ---------------------

    /**
     * The raster mask mode (blend_gui.c's mask-mode radio "raster mask"): on sets
     * `mask_mode = ENABLED | RASTER`; off clears the mode and the source, like "off"/"no mask used".
     */
    fun setRaster(on: Boolean) {
        if (on) {
            blend.maskMode = MaskMode.ENABLED or MaskMode.RASTER
        } else {
            blend.maskMode = MaskMode.DISABLED
            setRasterSource(null)
        }
    }

    /**
     * The raster source (blend_gui.c's raster combo): the source module's op name, its instance priority and
     * `raster_mask_id = BLEND_RASTER_ID` (0); `null` is "no mask used" (empty source, instance 0,
     * id INVALID_MASKID = -1).
     */
    fun setRasterSource(operation: String?, priority: Int = 0) {
        if (operation == null) {
            blend.setRasterMaskSource("")
            blend.rasterMaskInstance = 0
            blend.rasterMaskId = INVALID_MASK_ID
        } else {
            blend.setRasterMaskSource(operation)
            blend.rasterMaskInstance = priority
            blend.rasterMaskId = BLEND_RASTER_ID
        }
    }

    /** The raster mask's polarity toggle (blend_gui.c's raster_polarity: raster_mask_invert). */
    fun setRasterInvert(on: Boolean) {
        blend.rasterMaskInvert = if (on) 1 else 0
    }

    /** The currently selected source of [sources], or null ("no mask used"). */
    fun selectedRasterSource(sources: List<RasterSource>): RasterSource? =
        sources.firstOrNull { it.operation == blend.rasterMaskSource && it.priority == blend.rasterMaskInstance }

    fun select(id: Int?) { selectedId = id }

    // ---- shape editing (drag handles) -------------------------------------------------

    private fun translate(p: MaskPoint, dx: Float, dy: Float): MaskPoint = when (p) {
        is CirclePoint -> p.copy(centerX = p.centerX + dx, centerY = p.centerY + dy)
        is EllipsePoint -> p.copy(centerX = p.centerX + dx, centerY = p.centerY + dy)
        is GradientPoint -> p.copy(anchorX = p.anchorX + dx, anchorY = p.anchorY + dy)
        is PathPoint -> p.copy(
            cornerX = p.cornerX + dx, cornerY = p.cornerY + dy,
            ctrl1X = p.ctrl1X + dx, ctrl1Y = p.ctrl1Y + dy, ctrl2X = p.ctrl2X + dx, ctrl2Y = p.ctrl2Y + dy,
        )
        is BrushPoint -> p.copy(
            cornerX = p.cornerX + dx, cornerY = p.cornerY + dy,
            ctrl1X = p.ctrl1X + dx, ctrl1Y = p.ctrl1Y + dy, ctrl2X = p.ctrl2X + dx, ctrl2Y = p.ctrl2Y + dy,
        )
        is GroupPoint -> p
    }

    /** Moves the selected shape by ([dx], [dy]). */
    fun moveSelected(dx: Float, dy: Float) {
        val id = selectedId ?: return
        withForm(id) { f ->
            MaskForm(f.num, f.formid, f.type, f.name, f.version, f.source, MaskPoints.encode(f.points.map { translate(it, dx, dy) }), f.nb)
        }
    }

    /** Scales the selected circle/ellipse around its center by [k] (a resize drag). */
    fun resizeSelected(k: Float) {
        val id = selectedId ?: return
        val kk = k.coerceIn(0.05f, 20f)
        withForm(id) { f ->
            val pts = f.points.map { p ->
                when (p) {
                    is CirclePoint -> p.copy(radius = (p.radius * kk).coerceAtLeast(0.005f))
                    is EllipsePoint -> p.copy(radiusX = (p.radiusX * kk).coerceAtLeast(0.005f), radiusY = (p.radiusY * kk).coerceAtLeast(0.005f))
                    else -> p
                }
            }
            MaskForm(f.num, f.formid, f.type, f.name, f.version, f.source, MaskPoints.encode(pts), f.nb)
        }
    }

    /**
     * Scales the selected circle/ellipse around its center by the ratio of the distances of ([toX], [toY]) and
     * ([fromX], [fromY]) from it (a resize drag between those stored points).
     */
    fun resizeSelectedBetween(fromX: Float, fromY: Float, toX: Float, toY: Float) {
        val f = forms.firstOrNull { it.formid == selectedId } ?: return
        val (cx, cy) = when (val p = f.points.firstOrNull()) {
            is CirclePoint -> p.centerX to p.centerY
            is EllipsePoint -> p.centerX to p.centerY
            else -> return
        }
        val r0 = space.distance(cx, cy, fromX, fromY)
        if (r0 > 1e-6f) resizeSelected(space.distance(cx, cy, toX, toY) / r0)
    }

    /**
     * Turns the selected ellipse/gradient so that its rotation handle points at the stored point ([x], [y]): the
     * ellipse's major axis, or the side where the gradient rises to 1 (see [MaskOutlines]).
     */
    fun rotateSelectedToward(x: Float, y: Float) {
        val id = selectedId ?: return
        withForm(id) { f ->
            val pts = f.points.map { p ->
                when (p) {
                    is EllipsePoint -> {
                        val angle = space.angle(p.centerX, p.centerY, x, y)
                        p.copy(rotation = if (p.radiusX >= p.radiusY) angle else angle + 90f)
                    }
                    is GradientPoint -> {
                        val dx = (x - p.anchorX) * space.scaleX
                        val dy = (y - p.anchorY) * space.scaleY
                        if (hypot(dx, dy) < 1e-6f) p
                        else p.copy(rotation = Math.toDegrees(atan2(-dx.toDouble(), -dy.toDouble())).toFloat())
                    }
                    else -> p
                }
            }
            MaskForm(f.num, f.formid, f.type, f.name, f.version, f.source, MaskPoints.encode(pts), f.nb)
        }
    }

    /** Sets the feather (border) of a circle/ellipse/path/brush form. */
    fun setBorder(id: Int, border: Float) {
        val b = border.coerceIn(0f, 0.5f)
        withForm(id) { f ->
            val pts = f.points.map { p ->
                when (p) {
                    is CirclePoint -> p.copy(border = b)
                    is EllipsePoint -> p.copy(border = b)
                    is PathPoint -> p.copy(borderX = b, borderY = b)
                    is BrushPoint -> p.copy(borderX = b, borderY = b)
                    else -> p
                }
            }
            MaskForm(f.num, f.formid, f.type, f.name, f.version, f.source, MaskPoints.encode(pts), f.nb)
        }
    }

    /** Sets the compression of a gradient form (the ramp width in diagonal units, 0.001..1). */
    fun setCompression(id: Int, compression: Float) = setGradient(id) { it.copy(compression = compression.coerceIn(0.001f, 1f)) }

    /** Sets the curvature of a gradient form (the line bend, y = curvature * x^2 in the line frame, -2..2). */
    fun setCurvature(id: Int, curvature: Float) = setGradient(id) { it.copy(curvature = curvature.coerceIn(-2f, 2f)) }

    private fun setGradient(id: Int, edit: (GradientPoint) -> GradientPoint) {
        withForm(id) { f ->
            val pts = f.points.map { p -> if (p is GradientPoint) edit(p) else p }
            MaskForm(f.num, f.formid, f.type, f.name, f.version, f.source, MaskPoints.encode(pts), f.nb)
        }
    }

    /**
     * The touch ([x], [y]) in the gradient's line frame: (along-line x0, perpendicular y0), both in units of
     * the input diagonal — the inverse of [MaskOutlines.gradient]'s point mapping, like gradient.c's get_mask.
     */
    private fun lineFrame(p: GradientPoint, x: Float, y: Float): Pair<Float, Float> {
        val dx = (x - p.anchorX) * space.scaleX
        val dy = (y - p.anchorY) * space.scaleY
        val diag = hypot(space.width, space.height) / minOf(space.width, space.height)
        val v = Math.toRadians(-p.rotation.toDouble())
        val c = Math.cos(v)
        val s = Math.sin(v)
        return ((c * dx + s * dy) / diag).toFloat() to ((s * dx - c * dy) / diag).toFloat()
    }

    /** gradient.c get_mask's signed distance of ([x], [y]) from the (bent) line, in input diagonals. */
    private fun gradientDistance(p: GradientPoint, x: Float, y: Float): Float {
        val (x0, y0) = lineFrame(p, x, y)
        return y0 - p.curvature * x0 * x0
    }

    /**
     * Dragging a ramp edge ([MaskOutlines.gradientBorders]): the compression is the touch's distance from the line,
     * in input diagonals (both edges are symmetric).
     */
    fun compressionSelectedTo(x: Float, y: Float) {
        val id = selectedId ?: return
        withForm(id) { f ->
            val pts = f.points.map { p ->
                if (p is GradientPoint) p.copy(compression = abs(gradientDistance(p, x, y)).coerceIn(0.001f, 1f)) else p
            }
            MaskForm(f.num, f.formid, f.type, f.name, f.version, f.source, MaskPoints.encode(pts), f.nb)
        }
    }

    /** Dragging the curvature handle: the line passes through the touch, so curvature = y0 / x0^2. */
    fun curvatureSelectedTo(x: Float, y: Float) {
        val id = selectedId ?: return
        withForm(id) { f ->
            val pts = f.points.map { p ->
                if (p is GradientPoint) {
                    val (x0, y0) = lineFrame(p, x, y)
                    if (abs(x0) > 1e-4f) p.copy(curvature = (y0 / (x0 * x0)).coerceIn(-2f, 2f)) else p
                } else p
            }
            MaskForm(f.num, f.formid, f.type, f.name, f.version, f.source, MaskPoints.encode(pts), f.nb)
        }
    }

    // ---- hit testing for the touch layer ----------------------------------------------

    enum class Hit { NONE, MOVE, RESIZE, ROTATE, FEATHER, COMPRESSION, CURVATURE }

    /**
     * What a touch at the stored point ([x], [y]) grabs on the selected form: [Hit.ROTATE] on an ellipse/gradient's
     * rotation handle ([MaskOutlines.ellipseHandle] / [MaskOutlines.gradientHandle]), [Hit.FEATHER] on the dashed
     * feather outline ([MaskOutlines.border]), [Hit.RESIZE] near a circle/ellipse outline, [Hit.MOVE] inside a
     * shape, on a gradient's anchor or near a path/brush curve, else [Hit.NONE]. Distances are measured in
     * darktable's mask units ([space]); [tol] is in those units ([MaskMapping.unitTolerance]).
     */
    fun hitAt(x: Float, y: Float, tol: Float): Hit {
        val f = forms.firstOrNull { it.formid == selectedId } ?: return Hit.NONE
        return when (val p = f.points.firstOrNull()) {
            is CirclePoint -> {
                val d = space.distance(p.centerX, p.centerY, x, y)
                when {
                    abs(d - (p.radius + p.border)) <= tol -> Hit.FEATHER
                    abs(d - p.radius) <= tol -> Hit.RESIZE
                    d <= p.radius + tol -> Hit.MOVE
                    else -> Hit.NONE
                }
            }
            is EllipsePoint -> {
                val (a, b, v) = MaskOutlines.ellipseAxes(p)
                val ux = (x - p.centerX) * space.scaleX
                val uy = (y - p.centerY) * space.scaleY
                val lx = ux * cos(v) + uy * sin(v)
                val ly = -ux * sin(v) + uy * cos(v)
                val on = (lx * lx) / (a * a) + (ly * ly) / (b * b)
                val (fa, fb) = MaskOutlines.ellipseFeatherRadii(p)
                val onF = (lx * lx) / (fa * fa) + (ly * ly) / (fb * fb)
                val (hx, hy) = MaskOutlines.ellipseHandle(p, space)
                when {
                    space.distance(hx, hy, x, y) <= tol * 2 -> Hit.ROTATE
                    abs(sqrt(onF) - 1.0) * fb <= tol -> Hit.FEATHER
                    abs(sqrt(on) - 1.0) * b <= tol -> Hit.RESIZE
                    on <= 1.0 -> Hit.MOVE
                    else -> Hit.NONE
                }
            }
            is GradientPoint -> {
                val (hx, hy) = MaskOutlines.gradientHandle(p, space, GRADIENT_HANDLE)
                val (ux, uy) = MaskOutlines.gradientCurvatureHandle(p, space)
                // tol is in MIN(w, h) units, the ramp edges are compression input diagonals from the line
                val tolDiag = tol * minOf(space.width, space.height) / hypot(space.width, space.height)
                val distance = gradientDistance(p, x, y)
                val edge = abs(abs(distance) - p.compression.coerceIn(0.001f, 1f))
                when {
                    space.distance(p.anchorX, p.anchorY, x, y) <= tol -> Hit.MOVE
                    space.distance(hx, hy, x, y) <= tol * 2 -> Hit.ROTATE
                    !singleLine && space.distance(ux, uy, x, y) <= tol * 2 -> Hit.CURVATURE
                    abs(distance) <= tolDiag -> Hit.MOVE // on the line itself (gradient.c: "in" moves the form)
                    edge <= tolDiag -> Hit.COMPRESSION
                    else -> Hit.NONE
                }
            }
            is PathPoint, is BrushPoint -> {
                val d = curveDistance(f, x, y)
                val border = when (p) {
                    is PathPoint -> maxOf(p.borderX, p.borderY)
                    is BrushPoint -> maxOf(p.borderX, p.borderY)
                    else -> 0f
                }
                when {
                    abs(d - border) <= tol -> Hit.FEATHER
                    d <= tol -> Hit.MOVE
                    else -> Hit.NONE
                }
            }
            else -> Hit.NONE
        }
    }

    /** The distance of the stored point ([x], [y]) to the selected path/brush curve, in mask units. */
    private fun curveDistance(f: MaskForm, x: Float, y: Float): Float {
        val line = MaskOutlines.bezier(f.points, closed = f.points.firstOrNull() is PathPoint)
        val pts = line.points
        val segments = if (line.closed) pts.size else pts.size - 1
        var best = Float.MAX_VALUE
        for (i in 0 until segments) {
            val (ax, ay) = pts[i]
            val (bx, by) = pts[(i + 1) % pts.size]
            val ex = (bx - ax) * space.scaleX
            val ey = (by - ay) * space.scaleY
            val px = (x - ax) * space.scaleX
            val py = (y - ay) * space.scaleY
            val len2 = ex * ex + ey * ey
            val t = if (len2 < 1e-12f) 0f else ((px * ex + py * ey) / len2).coerceIn(0f, 1f)
            best = minOf(best, hypot(px - t * ex, py - t * ey))
        }
        return best
    }

    /**
     * Sets the selected shape's feather (border) from a drag to the stored point ([x], [y]): the radial distance
     * of the touch from a circle/ellipse outline, or the distance to a path/brush stroke — in mask units,
     * clamped like [setBorder].
     */
    fun featherSelectedTo(x: Float, y: Float) {
        val id = selectedId ?: return
        val f = forms.firstOrNull { it.formid == id } ?: return
        val border = when (val p = f.points.firstOrNull()) {
            is CirclePoint -> space.distance(p.centerX, p.centerY, x, y) - p.radius
            is EllipsePoint -> {
                val (a, b, v) = MaskOutlines.ellipseAxes(p)
                val ux = (x - p.centerX) * space.scaleX
                val uy = (y - p.centerY) * space.scaleY
                val lx = ux * cos(v) + uy * sin(v)
                val ly = -ux * sin(v) + uy * cos(v)
                val k = sqrt((lx * lx) / (a * a) + (ly * ly) / (b * b))
                // proportional feather scales both radii, so the touch's scale factor k IS 1 + border
                if (p.flags and MaskOutlines.ELLIPSE_PROPORTIONAL != 0) (k - 1.0).toFloat() else ((k - 1.0) * b).toFloat()
            }
            is PathPoint, is BrushPoint -> curveDistance(f, x, y)
            else -> return
        }
        setBorder(id, border)
    }

    companion object {
        /** The gradient's rotation handle distance from its anchor, in mask units (gradient.c's pivots: 0.1). */
        const val GRADIENT_HANDLE = 0.1f
        /** darktable's BLEND_RASTER_ID (common/darktable.h:184): the raster mask id every source advertises. */
        const val BLEND_RASTER_ID = 0
        /** darktable's INVALID_MASKID: "no mask used" stores -1 in raster_mask_id. */
        const val INVALID_MASK_ID = -1
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.settings.BrushPressure
import droidtable.settings.BrushSmoothing
import droidtable.storage.BlendColorspace
import droidtable.storage.BlendModes
import droidtable.storage.BlendParams
import droidtable.storage.Blendif
import droidtable.storage.MaskCombine
import droidtable.storage.BrushPoint
import droidtable.storage.CirclePoint
import droidtable.storage.EllipsePoint
import droidtable.storage.GradientPoint
import droidtable.storage.GroupPoint
import droidtable.storage.MaskForm
import droidtable.storage.MaskMode
import droidtable.storage.MaskPoint
import droidtable.storage.MaskPointState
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

    /**
     * Which children the canvas draws and lets the user pick (the retouch editor shows only the current wavelet
     * scale's forms, like desktop's rt_show_forms_for_current_scale); `null` shows all.
     */
    var childFilter: ((Int) -> Boolean)? = null

    /** The [children] the canvas draws and hit-tests. */
    val shownChildren: List<Pair<GroupPoint, MaskForm?>>
        get() = childFilter?.let { f -> children.filter { f(it.first.formId) } } ?: children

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
        return addShape(shape, points, state = if (union) MaskStateBits.USE or MaskStateBits.SHOW or MaskStateBits.UNION else null)
    }

    /**
     * darktable's group state for a new child (masks.c `dt_masks_group_add_form`): shown and used, and — unless it is
     * the group's first child — combined by union, or by sum for a brush stroke. Without a combine bit darktable's
     * group copies the child over the shapes before it (group.c 438).
     */
    fun defaultChildState(shape: Int): Int {
        val base = MaskStateBits.USE or MaskStateBits.SHOW
        if (children.isEmpty()) return base
        return base or if (shape == MaskType.BRUSH) MaskStateBits.SUM else MaskStateBits.UNION
    }

    /** Adds [points] as a new form of [shape] and registers it in the instance's group ([state] null: [defaultChildState]). */
    fun addShape(shape: Int, points: List<MaskPoint>, name: String? = null, state: Int? = null, opacity: Float = 1f, source: FloatArray = floatArrayOf(0f, 0f)): Int {
        val childState = state ?: defaultChildState(shape)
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
        touchGroup(id, childState, opacity)
        selectedId = id
        selectedPoint = null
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

    // ---- parametric mask (blend_gui.c's blendif box; no drawn forms involved, Roadmap_mask.md M4) ----

    /**
     * The parametric mask mode (blend_gui.c's mask-mode toggle "parametric mask"): on sets
     * `mask_mode = ENABLED | CONDITIONAL` — keeping a drawn-mask bit, which gives MASK_CONDITIONAL —
     * and, when no channel is active yet, the colorspace's default channel mask so the mask starts
     * as darktable's default full ramp on every channel; off clears CONDITIONAL (and RASTER).
     */
    /**
     * darktable's mask mode buttons (blend_gui.c `masks_modes`): one exclusive mode per button, [bits] the exact
     * `mask_mode` it sets. [label] is desktop's tooltip.
     */
    enum class Mode(val bits: Int, val label: String) {
        OFF(MaskMode.DISABLED, "off"),
        UNIFORM(MaskMode.ENABLED, "uniformly"),
        DRAWN(MaskMode.ENABLED or MaskMode.MASK, "drawn mask"),
        PARAMETRIC(MaskMode.ENABLED or MaskMode.CONDITIONAL, "parametric mask"),
        BOTH(MaskMode.ENABLED or MaskMode.MASK or MaskMode.CONDITIONAL, "drawn & parametric mask"),
        RASTER(MaskMode.ENABLED or MaskMode.RASTER, "raster mask");

        val drawn: Boolean get() = bits and MaskMode.MASK != 0
        val parametric: Boolean get() = bits and MaskMode.CONDITIONAL != 0
    }

    /** The mode button the blend's `mask_mode` selects; the raster bit wins, as in blend.c's processing order. */
    val mode: Mode
        get() {
            val m = blend.maskMode
            return when {
                m and MaskMode.ENABLED == 0 -> Mode.OFF
                m and MaskMode.RASTER != 0 -> Mode.RASTER
                m and MaskMode.MASK != 0 && m and MaskMode.CONDITIONAL != 0 -> Mode.BOTH
                m and MaskMode.MASK != 0 -> Mode.DRAWN
                m and MaskMode.CONDITIONAL != 0 -> Mode.PARAMETRIC
                else -> Mode.UNIFORM
            }
        }

    /**
     * The buttons this module shows: blend_gui.c offers the parametric ones only in a Lab or RGB blend colorspace
     * (`blendif_support`); drawn and raster masks need no IOP_FLAGS_NO_MASKS, which no maskable module has.
     */
    fun modes(): List<Mode> {
        val blendif = blend.blendCst == BlendColorspace.LAB || blend.blendCst == BlendColorspace.RGB_DISPLAY ||
            blend.blendCst == BlendColorspace.RGB_SCENE
        return Mode.entries.filter { blendif || !it.parametric }
    }

    /**
     * A mode button (blend_gui.c `_blendop_masks_modes_toggle`): the mask mode becomes exactly [mode]; tapping the
     * selected button switches masking off. Drawn forms, the parametric ranges and the raster source stay stored,
     * like on desktop, and come back with their mode. A parametric mode without any channel range starts from the
     * colorspace's default ranges.
     */
    fun setMode(mode: Mode) {
        blend.maskMode = if (mode == this.mode && mode != Mode.OFF) MaskMode.DISABLED else mode.bits
        if (this.mode.parametric && blend.blendif and 0xFFFF == 0) blend.blendif = Blendif.defaultMask(blend.blendCst)
    }

    fun setParametric(on: Boolean) {
        if (on) {
            blend.maskMode = (blend.maskMode and MaskMode.RASTER.inv()) or MaskMode.ENABLED or MaskMode.CONDITIONAL
            if (blend.blendif and 0xFFFF == 0) blend.blendif = Blendif.defaultMask(blend.blendCst)
        } else {
            blend.maskMode = blend.maskMode and (MaskMode.CONDITIONAL or MaskMode.RASTER).inv()
        }
    }

    /**
     * The blend colorspace (blend_gui.c's colorspace combo); only LAB/RGB display/RGB scene have blendif channels.
     * Like `dt_develop_blend_init_blendif_parameters`, a colorspace change resets the blend mode to normal and the
     * fulcrum to 0 (the modes differ per colorspace).
     */
    fun setBlendCst(cst: Int) {
        if (cst != blend.blendCst) {
            blend.blendMode = BlendModes.DEFAULT
            blend.blendParameter = 0f
        }
        blend.blendCst = cst
    }

    // ---- blending box (blend_gui.c: blend mode combo, blend order toggle, fulcrum, opacity) ----

    /** The combo sections for the current colorspace, with the current mode appended when it is not offered. */
    fun blendModeSections(): List<BlendModes.Section> = BlendModes.sectionsFor(blend.blendCst, blend.blendMode)

    /** The blend mode without the reverse flag. */
    val blendMode: Int get() = blend.blendMode and BlendModes.MODE_MASK

    /** Whether the blend order is reversed (input on top of output). */
    val blendReversed: Boolean get() = blend.blendMode and BlendModes.REVERSE != 0

    /** Whether the fulcrum slider is shown and used for the current mode. */
    val fulcrumEnabled: Boolean get() = BlendModes.fulcrumEnabled(blend.blendCst, blend.blendMode)

    /**
     * Blending acts only when `mask_mode` is not DISABLED; a blend control used on an instance without any mask turns on
     * desktop's "uniformly" mode (`DEVELOP_MASK_ENABLED`: the whole image, no mask).
     */
    private fun enableBlending() {
        if (blend.maskMode == MaskMode.DISABLED) blend.maskMode = MaskMode.ENABLED
    }

    /** `_blendop_blend_mode_callback`: keeps the reverse flag; a mode without a fulcrum resets it to 0. */
    fun setBlendMode(mode: Int) {
        val m = mode and BlendModes.MODE_MASK
        if (m == blendMode) return
        blend.blendMode = m or (blend.blendMode and BlendModes.REVERSE)
        if (!fulcrumEnabled) blend.blendParameter = 0f
        enableBlending()
    }

    /** `_blendop_blend_order_clicked`: the reverse flag of `blend_mode`. */
    fun setBlendReversed(on: Boolean) {
        blend.blendMode = if (on) blend.blendMode or BlendModes.REVERSE else blend.blendMode and BlendModes.REVERSE.inv()
        enableBlending()
    }

    /** The blend fulcrum in EV (`blend_parameter`, hard range -18..18). */
    fun setBlendParameter(ev: Float) {
        blend.blendParameter = ev.coerceIn(BlendModes.FULCRUM_MIN, BlendModes.FULCRUM_MAX)
        enableBlending()
    }

    /** The channel tabs of the current colorspace ([Blendif.channelsFor]); empty when blendif is unsupported. */
    fun channels(): List<Blendif.Channel> = Blendif.channelsFor(blend.blendCst)

    /** Toggles one blendif channel (index 0..14) in the `blendif` bitmask. */
    fun setChannelActive(channel: Int, on: Boolean) {
        val bit = 1 shl channel
        blend.blendif = if (on) blend.blendif or bit else blend.blendif and bit.inv()
    }

    fun channelActive(channel: Int): Boolean = blend.blendif and (1 shl channel) != 0

    /**
     * The polarity (invert) bit of one blendif channel (blend_gui.c's polarity toggle sets bit
     * `ch + 16`; `_blendif_compute_factor` then returns `1 - factor`).
     */
    fun setChannelInverted(channel: Int, on: Boolean) {
        val bit = 1 shl (channel + 16)
        blend.blendif = if (on) blend.blendif or bit else blend.blendif and bit.inv()
    }

    fun channelInverted(channel: Int): Boolean = blend.blendif and (1 shl (channel + 16)) != 0

    /** One ramp point of [channel] (slot 0..3), coerced to 0..1 like the GUI's gradient slider. */
    fun setBlendifParam(channel: Int, slot: Int, value: Float) = blend.setBlendifParam(channel, slot, value)

    fun blendifParam(channel: Int, slot: Int): Float = blend.blendifParam(channel, slot)

    /**
     * The boost factor of the tab [ch]'s in (inOut 0) or out (inOut 1) param channel, as the GUI's EV
     * slider shows it (0..18 EV; the channel's boost offset is added back for storage, blend_gui.c:1244/1305).
     */
    fun setBoostFactor(ch: Blendif.Channel, inOut: Int, ev: Float) =
        blend.setBoostFactor(ch.paramChannel(inOut), ev.coerceIn(Blendif.BOOST_MIN, Blendif.BOOST_MAX) + ch.boostOffset)

    fun boostFactorOf(ch: Blendif.Channel, inOut: Int): Float = blend.boostFactor(ch.paramChannel(inOut)) - ch.boostOffset

    // blend_gui.c's blend sliders: opacity 0..100 %, feathering 0..250 px, blur 0..100 px, contrast/brightness/details -1..1
    fun setOpacity(v: Float) {
        blend.opacity = v.coerceIn(0f, 100f)
        enableBlending()
    }
    fun setFeatheringRadius(v: Float) { blend.featheringRadius = v.coerceIn(0f, 250f) }
    fun setBlurRadius(v: Float) { blend.blurRadius = v.coerceIn(0f, 100f) }
    fun setContrast(v: Float) { blend.contrast = v.coerceIn(-1f, 1f) }
    fun setBrightness(v: Float) { blend.brightness = v.coerceIn(-1f, 1f) }
    fun setDetails(v: Float) { blend.details = v.coerceIn(-1f, 1f) }

    /** The blend-level combine mode (the INV/INCL bits of `mask_combine`; MASKS_POS is kept, blend_gui.c's masks_combine combo). */
    fun setMaskCombine(mode: Int) {
        blend.maskCombine = (blend.maskCombine and MaskCombine.MASKS_POS) or (mode and (MaskCombine.INV or MaskCombine.INCL))
    }

    fun select(id: Int?) {
        if (id != selectedId) selectedPoint = null
        selectedId = id
    }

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
    fun hitAt(x: Float, y: Float, tol: Float, id: Int? = selectedId): Hit {
        val f = forms.firstOrNull { it.formid == id } ?: return Hit.NONE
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
            is PathPoint -> {
                // the dashed per-corner feather outline sets one border for all corners; inside or on the curve moves
                val d = curveDistance(f, x, y)
                val outline = MaskOutlines.pathBorder(f.points.filterIsInstance<PathPoint>(), space).firstOrNull()
                when {
                    d <= tol -> Hit.MOVE
                    outline != null && polylineDistance(outline, x, y) <= tol -> Hit.FEATHER
                    insidePath(f, x, y) -> Hit.MOVE
                    else -> Hit.NONE
                }
            }
            is BrushPoint -> {
                val d = curveDistance(f, x, y)
                when {
                    abs(d - maxOf(p.borderX, p.borderY)) <= tol -> Hit.FEATHER
                    d <= tol -> Hit.MOVE
                    else -> Hit.NONE
                }
            }
            else -> Hit.NONE
        }
    }

    /** Whether the stored point ([x], [y]) lies inside the selected path's closed Bézier outline (even-odd rule). */
    private fun insidePath(f: MaskForm, x: Float, y: Float): Boolean {
        val pts = MaskOutlines.bezier(f.points, closed = true).points
        var inside = false
        var j = pts.size - 1
        for (i in pts.indices) {
            val (xi, yi) = pts[i]
            val (xj, yj) = pts[j]
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside
            j = i
        }
        return inside
    }

    /** The distance of the stored point ([x], [y]) to a polyline, in mask units. */
    private fun polylineDistance(line: MaskOutlines.Polyline, x: Float, y: Float): Float {
        val pts = line.points
        if (pts.isEmpty()) return Float.MAX_VALUE
        if (pts.size == 1) return space.distance(pts[0].first, pts[0].second, x, y)
        val segments = if (line.closed) pts.size else pts.size - 1
        var best = Float.MAX_VALUE
        for (i in 0 until segments) {
            val (ax, ay) = pts[i]
            val (bx, by) = pts[(i + 1) % pts.size]
            best = minOf(best, segmentDistance(ax, ay, bx, by, x, y))
        }
        return best
    }

    private fun segmentDistance(ax: Float, ay: Float, bx: Float, by: Float, x: Float, y: Float): Float {
        val ex = (bx - ax) * space.scaleX
        val ey = (by - ay) * space.scaleY
        val px = (x - ax) * space.scaleX
        val py = (y - ay) * space.scaleY
        val len2 = ex * ex + ey * ey
        val t = if (len2 < 1e-12f) 0f else ((px * ex + py * ey) / len2).coerceIn(0f, 1f)
        return hypot(px - t * ex, py - t * ey)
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

    // ---- editor undo/redo (Roadmap_mask.md M3b) -----------------------------------------

    private class Snapshot(val forms: List<MaskForm>, val blend: ByteArray, val selectedId: Int?, val selectedPoint: Int?)

    private val undoStack = ArrayDeque<Snapshot>()
    private val redoStack = ArrayDeque<Snapshot>()
    private var pendingChange: Snapshot? = null

    private fun snapshot() = Snapshot(forms.map { it.copy() }, blend.toByteArray(), selectedId, selectedPoint)

    private fun sameForm(a: MaskForm, b: MaskForm) = a.formid == b.formid && a.type == b.type && a.name == b.name &&
        a.nb == b.nb && a.source.contentEquals(b.source) && a.pointsBlob.contentEquals(b.pointsBlob)

    private fun sameState(s: Snapshot) = s.blend.contentEquals(blend.toByteArray()) && s.forms.size == forms.size &&
        s.forms.zip(forms).all { (a, b) -> sameForm(a, b) }

    val canUndo: Boolean get() = undoStack.isNotEmpty() || (pendingChange?.let { !sameState(it) } ?: false)
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    /** Starts one undoable change (a gesture or a control action); nested calls join the open change. */
    fun beginChange() {
        if (pendingChange == null) pendingChange = snapshot()
    }

    /** Ends the open change: it becomes one undo step when it changed the forms or the blend params. */
    fun commitChange() {
        val s = pendingChange ?: return
        pendingChange = null
        if (sameState(s)) return
        undoStack.addLast(s)
        if (undoStack.size > UNDO_LIMIT) undoStack.removeFirst()
        redoStack.clear()
    }

    /** Runs [block] as one undoable change. */
    fun <T> change(block: () -> T): T {
        beginChange()
        try {
            return block()
        } finally {
            commitChange()
        }
    }

    fun undo(): Boolean {
        commitChange()
        val s = undoStack.removeLastOrNull() ?: return false
        redoStack.addLast(snapshot())
        restore(s)
        return true
    }

    fun redo(): Boolean {
        commitChange()
        val s = redoStack.removeLastOrNull() ?: return false
        undoStack.addLast(snapshot())
        restore(s)
        return true
    }

    private fun restore(s: Snapshot) {
        forms.clear()
        forms += s.forms.map { it.copy() }
        blend.restoreFrom(s.blend)
        selectedId = s.selectedId
        selectedPoint = s.selectedPoint
        draft = null
        strokeSamples.clear()
        drawnTouched = true
    }

    // ---- path creation: corner by corner (path.c `_path_events_button_pressed`) ---------

    /** The corners of the path being drawn with the path tool, or null when no path is being drawn. */
    var draft: List<PathPoint>? = null
        private set

    fun startDraft() {
        if (draft == null) draft = emptyList()
    }

    fun cancelDraft() {
        draft = null
    }

    /** Whether a tap at ([x], [y]) hits the draft's first corner and closes the path (desktop: ≥ 3 corners). */
    fun draftClosesAt(x: Float, y: Float, tol: Float): Boolean {
        val d = draft ?: return false
        return d.size >= 3 && space.distance(d[0].cornerX, d[0].cornerY, x, y) <= tol
    }

    /**
     * Adds a corner at ([x], [y]): smooth (`NORMAL`, catmull-rom controls) or [sharp] (`USER`, controls on the corner,
     * desktop's ctrl+click); border = desktop's default path border.
     */
    fun addDraftCorner(x: Float, y: Float, sharp: Boolean) {
        val d = draft ?: emptyList()
        val b = MaskCurves.DEFAULT_PATH_BORDER
        val p = if (sharp) PathPoint(x, y, x, y, x, y, b, b, MaskPointState.USER)
        else PathPoint(x, y, -1f, -1f, -1f, -1f, b, b, MaskPointState.NORMAL)
        draft = MaskCurves.initPathControls(d + p)
    }

    /** Moves the last draft corner (the one under the finger) to ([x], [y]), its controls with it. */
    fun moveDraftCorner(x: Float, y: Float) {
        val d = draft ?: return
        if (d.isEmpty()) return
        draft = MaskCurves.initPathControls(d.dropLast(1) + moveCornerTo(d.last(), x, y))
    }

    fun removeLastDraftCorner() {
        val d = draft ?: return
        if (d.isNotEmpty()) draft = MaskCurves.initPathControls(d.dropLast(1))
    }

    /** Adds the draft as a path form (needs ≥ 3 corners, like desktop) and returns its id, else -1. */
    fun finishDraft(): Int {
        val d = draft ?: return -1
        if (d.size < 3) return -1
        draft = null
        return addShape(MaskType.PATH, d)
    }

    /** The draft as a temporary path form for drawing, or null below 2 corners. */
    fun draftForm(): MaskForm? {
        val d = draft ?: return null
        if (d.size < 2) return null
        return MaskForm(0, -1, MaskType.PATH, "draft", MaskForm.VERSION, floatArrayOf(0f, 0f), MaskPoints.encode(d), d.size)
    }

    // ---- path / brush point editing ------------------------------------------------------

    /** The selected corner (path) or node (brush) of the selected form, or null. */
    var selectedPoint: Int? = null
        private set

    fun selectPoint(index: Int?) {
        selectedPoint = index
    }

    /** What a touch grabs on the selected path/brush: a corner/node, a Bézier handle, the corner's feather dot, a segment. */
    enum class PointPart { CORNER, CTRL1, CTRL2, FEATHER, SEGMENT }

    data class PointHit(val part: PointPart, val index: Int)

    private fun selectedForm(): MaskForm? = forms.firstOrNull { it.formid == selectedId }

    private fun curvePoints(f: MaskForm?): List<MaskPoint> =
        f?.points?.filter { it is PathPoint || it is BrushPoint }.orEmpty()

    /** The selected form's path corners, or empty. */
    fun selectedPathPoints(): List<PathPoint> = selectedForm()?.points?.filterIsInstance<PathPoint>().orEmpty()

    /** The selected form's brush nodes, or empty. */
    fun selectedBrushPoints(): List<BrushPoint> = selectedForm()?.points?.filterIsInstance<BrushPoint>().orEmpty()

    private fun corner(p: MaskPoint): Pair<Float, Float> = when (p) {
        is PathPoint -> p.cornerX to p.cornerY
        is BrushPoint -> p.cornerX to p.cornerY
        else -> 0f to 0f
    }

    /** A sharp corner: both controls on the corner (desktop's `USER` corner made by ctrl+click). */
    fun isSharp(p: PathPoint): Boolean =
        abs(p.ctrl1X - p.cornerX) < 1e-7f && abs(p.ctrl1Y - p.cornerY) < 1e-7f &&
            abs(p.ctrl2X - p.cornerX) < 1e-7f && abs(p.ctrl2Y - p.cornerY) < 1e-7f

    /** The feather dot of path corner [index]: its border point (path.c's `point_border` handle). */
    fun cornerFeather(index: Int): Pair<Float, Float>? = MaskOutlines.cornerFeather(selectedPathPoints(), index, space)

    /**
     * What a touch at ([x], [y]) grabs on the selected path or brush, in desktop's priority: the selected corner's
     * Bézier handles (not on a sharp corner, whose handles sit on it), a corner/node, the selected corner's feather
     * dot, a path segment; null when nothing is near.
     */
    fun pointHitAt(x: Float, y: Float, tol: Float): PointHit? {
        val pts = curvePoints(selectedForm())
        if (pts.isEmpty()) return null
        val path = pts.filterIsInstance<PathPoint>()
        val sp = selectedPoint
        if (path.isNotEmpty() && sp != null && sp in path.indices && !isSharp(path[sp])) {
            val p = path[sp]
            val d1 = space.distance(p.ctrl1X, p.ctrl1Y, x, y)
            val d2 = space.distance(p.ctrl2X, p.ctrl2Y, x, y)
            if (minOf(d1, d2) <= tol) return PointHit(if (d1 <= d2) PointPart.CTRL1 else PointPart.CTRL2, sp)
        }
        var best = -1
        var bestD = Float.MAX_VALUE
        pts.forEachIndexed { i, p ->
            val (cx, cy) = corner(p)
            val d = space.distance(cx, cy, x, y)
            if (d <= tol && d < bestD) { best = i; bestD = d }
        }
        if (best >= 0) return PointHit(PointPart.CORNER, best)
        if (path.isNotEmpty() && sp != null && sp in path.indices) {
            cornerFeather(sp)?.let { (fx, fy) -> if (space.distance(fx, fy, x, y) <= tol) return PointHit(PointPart.FEATHER, sp) }
        }
        segmentAt(x, y, tol)?.let { return PointHit(PointPart.SEGMENT, it) }
        return null
    }

    /**
     * Whether a drag on a [PointPart.SEGMENT] of the selected form moves the whole form instead of the segment: a
     * brush's segments are grabbed only for the long-press node insert, a drag keeps moving the stroke.
     */
    val segmentDragMovesShape: Boolean get() = selectedForm()?.points?.firstOrNull() is BrushPoint

    /**
     * The selected path's segment (corner k to k+1, closed) or brush's segment (node k to k+1, open) within [tol] of
     * ([x], [y]), the nearest one, or null. On a brush only touches that [hitAt] reads as [Hit.MOVE] count, so the
     * feather outline keeps its grab.
     */
    fun segmentAt(x: Float, y: Float, tol: Float): Int? {
        val brush = selectedBrushPoints()
        if (brush.size >= 2) {
            if (hitAt(x, y, tol) != Hit.MOVE) return null
            var best: Int? = null
            var bestD = Float.MAX_VALUE
            for (k in 0 until brush.size - 1) {
                val d = polylineDistance(MaskOutlines.bezier(listOf(brush[k], brush[k + 1]), closed = false), x, y)
                if (d <= tol && d < bestD) { best = k; bestD = d }
            }
            return best
        }
        val path = selectedPathPoints()
        if (path.size < 2) return null
        var best: Int? = null
        var bestD = Float.MAX_VALUE
        for (k in path.indices) {
            val line = MaskOutlines.bezier(listOf(path[k], path[(k + 1) % path.size]), closed = false)
            val d = polylineDistance(line, x, y)
            if (d <= tol && d < bestD) { best = k; bestD = d }
        }
        return best
    }

    private fun editPoints(block: (List<MaskPoint>) -> List<MaskPoint>) {
        val id = selectedId ?: return
        withForm(id) { f ->
            val pts = block(f.points)
            MaskForm(f.num, f.formid, f.type, f.name, f.version, f.source, MaskPoints.encode(pts), pts.size)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun reinit(pts: List<MaskPoint>): List<MaskPoint> = when (pts.firstOrNull()) {
        is PathPoint -> MaskCurves.initPathControls(pts as List<PathPoint>)
        is BrushPoint -> MaskCurves.initBrushControls(pts as List<BrushPoint>)
        else -> pts
    }

    private fun moveCornerTo(p: PathPoint, x: Float, y: Float): PathPoint {
        val dx = x - p.cornerX
        val dy = y - p.cornerY
        return p.copy(cornerX = x, cornerY = y, ctrl1X = p.ctrl1X + dx, ctrl1Y = p.ctrl1Y + dy, ctrl2X = p.ctrl2X + dx, ctrl2Y = p.ctrl2Y + dy)
    }

    /** Drags corner/node [index] to ([x], [y]): its controls move with it, then the curve is re-initialised (path.c). */
    fun moveCorner(index: Int, x: Float, y: Float) = editPoints { pts ->
        reinit(pts.mapIndexed { i, p ->
            if (i != index) p else when (p) {
                is PathPoint -> moveCornerTo(p, x, y)
                is BrushPoint -> p.copy(
                    cornerX = x, cornerY = y, ctrl1X = p.ctrl1X + x - p.cornerX, ctrl1Y = p.ctrl1Y + y - p.cornerY,
                    ctrl2X = p.ctrl2X + x - p.cornerX, ctrl2Y = p.ctrl2Y + y - p.cornerY,
                )
                else -> p
            }
        })
    }

    private var handleAngle = 0f
    private var handleScale = 1f

    /** Remembers corner [index]'s handle angle and length ratio at the start of a handle drag (path.c button press). */
    fun beginHandleDrag(index: Int) {
        val p = selectedPathPoints().getOrNull(index) ?: return
        val aspect = space.width / space.height
        handleAngle = MaskCurves.ctrlAngle(p, aspect)
        handleScale = MaskCurves.ctrlScale(p, aspect)
    }

    /** Drags Bézier handle [ctrl] (1/2) of corner [index] to ([x], [y]) in [mode]; the corner becomes `USER`. */
    fun moveHandle(index: Int, ctrl: Int, x: Float, y: Float, mode: MaskCurves.HandleMode) = editPoints { pts ->
        val aspect = space.width / space.height
        reinit(pts.mapIndexed { i, p ->
            if (i == index && p is PathPoint) {
                MaskCurves.moveHandle(p, ctrl, x, y, mode, handleAngle, handleScale, aspect).copy(state = MaskPointState.USER)
            } else p
        })
    }

    /** Drags corner [index]'s feather dot to ([x], [y]): its border is the distance from the corner (path.c). */
    fun setCornerFeather(index: Int, x: Float, y: Float) = editPoints { pts ->
        pts.mapIndexed { i, p ->
            if (i == index && p is PathPoint) {
                val b = space.distance(p.cornerX, p.cornerY, x, y).coerceIn(MaskCurves.PATH_BORDER_MIN, 1f)
                p.copy(borderX = b, borderY = b)
            } else p
        }
    }

    /** Drags path segment [index] (corners k and k+1 with their controls) by ([dx], [dy]). */
    fun moveSegment(index: Int, dx: Float, dy: Float) = editPoints { pts ->
        val next = (index + 1) % pts.size
        reinit(pts.mapIndexed { i, p ->
            if ((i == index || i == next) && p is PathPoint) moveCornerTo(p, p.cornerX + dx, p.cornerY + dy) else p
        })
    }

    /** Desktop's ctrl+click on a corner: smooth ↔ sharp. */
    fun toggleSharp(index: Int) = editPoints { pts ->
        reinit(pts.mapIndexed { i, p ->
            if (i != index || p !is PathPoint) p
            else if (p.state != MaskPointState.NORMAL) p.copy(state = MaskPointState.NORMAL)
            else p.copy(ctrl1X = p.cornerX, ctrl1Y = p.cornerY, ctrl2X = p.cornerX, ctrl2Y = p.cornerY, state = MaskPointState.USER)
        })
    }

    /** Desktop's right-click on a handle: the corner gets automatic (catmull-rom) controls again. */
    fun resetCurve(index: Int) = editPoints { pts ->
        reinit(pts.mapIndexed { i, p -> if (i == index && p is PathPoint) p.copy(state = MaskPointState.NORMAL) else p })
    }

    /** Whether corner/node [index] can go without removing the form (desktop: a path keeps 3 corners, a brush 2 nodes). */
    fun canDeletePoint(index: Int): Boolean {
        val pts = curvePoints(selectedForm())
        if (index !in pts.indices) return false
        return if (pts[0] is PathPoint) pts.size > 3 else pts.size > 2
    }

    /** Removes corner/node [index] (desktop's right-click); false — nothing removed — when [canDeletePoint] is false. */
    fun deletePoint(index: Int): Boolean {
        if (!canDeletePoint(index)) return false
        editPoints { pts -> reinit(pts.filterIndexed { i, _ -> i != index }) }
        selectedPoint = null
        return true
    }

    /**
     * Inserts a smooth corner at ([x], [y]) after corner [segment] (desktop's ctrl+click on a segment), its border
     * the mean of the two neighbours' — on a brush a node via [insertBrushNode]; the new corner is selected and its
     * index returned.
     */
    fun insertCorner(segment: Int, x: Float, y: Float): Int {
        if (selectedBrushPoints().isNotEmpty()) return insertBrushNode(segment, x, y)
        val path = selectedPathPoints()
        if (segment !in path.indices) return -1
        val left = path[segment]
        val right = path[(segment + 1) % path.size]
        val p = PathPoint(
            x, y, -1f, -1f, -1f, -1f,
            maxOf(MaskCurves.PATH_BORDER_MIN, (left.borderX + right.borderX) * 0.5f),
            maxOf(MaskCurves.PATH_BORDER_MIN, (left.borderY + right.borderY) * 0.5f),
            MaskPointState.NORMAL,
        )
        editPoints { pts -> reinit(pts.toMutableList().apply { add(segment + 1, p) }) }
        selectedPoint = segment + 1
        return segment + 1
    }

    /**
     * Inserts a node at ([x], [y]) after brush node [segment] (desktop's ctrl+click on a brush segment, brush.c
     * button_pressed): border, hardness and density interpolated at the segment position t, then the controls are
     * re-initialised; the new node is selected and its index returned, -1 on the last node or an invalid index.
     */
    private fun insertBrushNode(segment: Int, x: Float, y: Float): Int {
        val nodes = selectedBrushPoints()
        if (segment !in 0 until nodes.size - 1) return -1
        val t = brushPositionInSegment(nodes, segment, x, y)
        val a = nodes[segment]
        val b = nodes[segment + 1]
        fun mix(u: Float, v: Float) = u * (1f - t) + v * t
        val p = BrushPoint(
            x, y, -1f, -1f, -1f, -1f,
            mix(a.borderX, b.borderX), mix(a.borderY, b.borderY), mix(a.density, b.density), mix(a.hardness, b.hardness),
            MaskPointState.NORMAL,
        )
        editPoints { pts -> reinit(pts.toMutableList().apply { add(segment + 1, p) }) }
        selectedPoint = segment + 1
        return segment + 1
    }

    /**
     * brush.c `_brush_get_position_in_segment`, verbatim: the t (steps of 0.01) of the cubic Bézier through the
     * corners of nodes k..k+3 (clamped at the last node) nearest to ([x], [y]), in unscaled mask coordinates.
     */
    private fun brushPositionInSegment(nodes: List<BrushPoint>, k: Int, x: Float, y: Float): Float {
        val last = nodes.size - 1
        val p0 = nodes[k]
        val p1 = nodes[minOf(k + 1, last)]
        val p2 = nodes[minOf(k + 2, last)]
        val p3 = nodes[minOf(k + 3, last)]
        var tmin = 0f
        var dmin = Float.MAX_VALUE
        for (i in 0..100) {
            val t = i / 100.0f
            val ti = 1.0f - t
            val a = ti * ti * ti
            val b = 3.0f * t * ti * ti
            val c = 3.0f * (t * t) * ti
            val d = t * t * t
            val sx = p0.cornerX * a + p1.cornerX * b + p2.cornerX * c + p3.cornerX * d
            val sy = p0.cornerY * a + p1.cornerY * b + p2.cornerY * c + p3.cornerY * d
            val dist = (x - sx) * (x - sx) + (y - sy) * (y - sy)
            if (dist < dmin) { dmin = dist; tmin = t }
        }
        return tmin
    }

    // ---- brush painting (brush.c) -------------------------------------------------------

    /** The size (border), hardness and opacity of the next brush stroke (desktop's scroll / shift / ctrl+scroll). */
    var brushSize = MaskCurves.DEFAULT_BRUSH_BORDER
        set(value) { field = value.coerceIn(MaskCurves.BORDER_MIN, 0.5f) }
    var brushHardness = MaskCurves.DEFAULT_BRUSH_HARDNESS
        set(value) { field = value.coerceIn(MaskCurves.HARDNESS_MIN, 1f) }
    var brushOpacity = 1f
        set(value) { field = value.coerceIn(0f, 1f) }

    private val strokeSamples = mutableListOf<MaskCurves.Sample>()

    /** The samples of the stroke being painted. */
    val stroke: List<MaskCurves.Sample> get() = strokeSamples

    fun beginStroke(x: Float, y: Float, pressure: Float) {
        strokeSamples.clear()
        addStrokeSample(x, y, pressure)
    }

    fun addStrokeSample(x: Float, y: Float, pressure: Float) {
        strokeSamples += MaskCurves.Sample(x, y, brushSize, brushHardness, MaskCurves.DEFAULT_BRUSH_DENSITY, pressure.coerceIn(0f, 1f))
    }

    fun cancelStroke() = strokeSamples.clear()

    /** Ends the stroke: pressure, smoothing and control initialisation like desktop, added as a brush form; its id or -1. */
    fun finishStroke(pressure: BrushPressure, smoothing: BrushSmoothing): Int {
        if (strokeSamples.isEmpty()) return -1
        val pixel = if (space.width > 1f) 1f / space.width else 1e-4f
        val pts = MaskCurves.strokeFromSamples(strokeSamples.toList(), pressure, smoothing, brushSize, pixel)
        strokeSamples.clear()
        if (pts.size < 2) return -1
        return addShape(MaskType.BRUSH, pts, opacity = brushOpacity)
    }

    /** Sets the hardness of every node of brush form [id]. */
    fun setHardness(id: Int, hardness: Float) {
        val h = hardness.coerceIn(MaskCurves.HARDNESS_MIN, 1f)
        withForm(id) { f ->
            val pts = f.points.map { p -> if (p is BrushPoint) p.copy(hardness = h) else p }
            MaskForm(f.num, f.formid, f.type, f.name, f.version, f.source, MaskPoints.encode(pts), f.nb)
        }
    }

    companion object {
        /**
         * The shape tool after a stroke added brush form [id] (-1: none): the mask editor keeps painting
         * ([continuousBrush]), the retouch editor switches to editing the new stroke like after any other shape.
         */
        fun toolAfterStroke(id: Int, continuousBrush: Boolean): Int? =
            if (id <= 0 || continuousBrush) MaskType.BRUSH else null

        /** The editor's undo depth. */
        const val UNDO_LIMIT = 100
        /** The gradient's rotation handle distance from its anchor, in mask units (gradient.c's pivots: 0.1). */
        const val GRADIENT_HANDLE = 0.1f
        /** darktable's BLEND_RASTER_ID (common/darktable.h:184): the raster mask id every source advertises. */
        const val BLEND_RASTER_ID = 0
        /** darktable's INVALID_MASKID: "no mask used" stores -1 in raster_mask_id. */
        const val INVALID_MASK_ID = -1
    }
}

/**
 * Double taps on a path corner / brush node (remove it) or a segment (insert one there) in the mask and retouch
 * editors: [tap] reports the point hit of each tap with its time and position, and answers whether it completes a
 * double tap — the same part within [timeoutMs] of the previous tap and at most [slopPx] from it. Pure JVM logic.
 */
class PointDoubleTap(private val timeoutMs: Long, private val slopPx: Float) {
    private var last: MaskEditor.PointHit? = null
    private var lastTime = 0L
    private var lastX = 0f
    private var lastY = 0f

    /** True when this tap completes a double tap (which then starts over); otherwise it is remembered as a first tap. */
    fun tap(hit: MaskEditor.PointHit, timeMs: Long, x: Float, y: Float): Boolean {
        val previous = last
        val second = previous != null && previous.part == hit.part &&
            (hit.part == MaskEditor.PointPart.SEGMENT || previous.index == hit.index) &&
            timeMs - lastTime in 0..timeoutMs && kotlin.math.hypot(x - lastX, y - lastY) <= slopPx
        if (second) {
            last = null
        } else {
            last = hit
            lastTime = timeMs
            lastX = x
            lastY = y
        }
        return second
    }

    /** Anything else than a tap on a point (a drag, another gesture) ends a pending first tap. */
    fun reset() {
        last = null
    }
}
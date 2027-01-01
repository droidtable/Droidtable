// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.BrushPoint
import droidtable.storage.CirclePoint
import droidtable.storage.EllipsePoint
import droidtable.storage.GradientPoint
import droidtable.storage.MaskForm
import droidtable.storage.MaskPoints
import droidtable.storage.MaskType
import droidtable.storage.ModuleLayouts
import droidtable.storage.PathPoint
import droidtable.storage.RetouchForm
import droidtable.storage.RetouchForms

/**
 * The full-screen retouch editor's state: a [MaskEditor] for the drawn forms (the retouch targets) plus the
 * instance's params blob, whose `rt_forms` array carries each form's scale, algorithm and blur/fill settings.
 * Clone/heal forms additionally carry their source point in [MaskForm.source] (the `mask_src` sidecar field).
 * The blob is synced with the group's children when [params] is read. Pure JVM logic; the screens live in
 * RetouchScreens.kt and are checked on the phone.
 */
class RetouchEditor(
    val operation: String,
    val priority: Int,
    blendBytes: ByteArray,
    forms: List<MaskForm>,
    params: ByteArray,
) {
    val mask = MaskEditor(operation, priority, blendBytes, forms)

    private var params: ByteArray = params.copyOf()

    init {
        require(params.size == ModuleLayouts.RETOUCH_SIZE) { "unexpected retouch parameter size" }
    }

    /** The working blend blob. */
    fun blendBytes(): ByteArray = mask.blendBytes()

    /**
     * The complete resulting form list, with darktable's clone flags set the way desktop's retouch sets them at
     * creation (retouch.c:1068-1071, masks.c:391-392): the instance's group is `GROUP | CLONE` and each of its
     * children carries `CLONE` when its effective algorithm is clone/heal, `NON_CLONE` otherwise. Without these
     * bits desktop files the shapes as ordinary masks (mask manager: libs/masks.c:1325, "add existing shape":
     * masks.c:1658) and ignores their `mask_src` source (dt_masks_get_source_area: masks.c:490, GUI source
     * overlay: masks.c:203). Forms of other modules in the list pass through unchanged.
     */
    fun forms(): List<MaskForm> {
        val g = mask.group ?: return mask.forms()
        val childIds = mask.children.map { it.first.formId }.toSet()
        return mask.forms().map { f ->
            when {
                f.formid == g.formid -> f.withType(MaskType.GROUP or MaskType.CLONE)
                f.formid in childIds -> {
                    val algo = formAlgorithm(f.formid)
                    val flag = if (algo == ModuleLayouts.RT_ALGORITHM_CLONE || algo == ModuleLayouts.RT_ALGORITHM_HEAL) {
                        MaskType.CLONE
                    } else {
                        MaskType.NON_CLONE
                    }
                    f.withType(MaskType.shapeOf(f.type) or flag)
                }
                else -> f
            }
        }
    }

    private fun MaskForm.withType(type: Int) =
        MaskForm(num, formid, type, name, version, source, pointsBlob, nb)

    /**
     * The params blob with `rt_forms` synced to the group's children: entries for deleted forms are freed, and
     * every new form gets the module's current scale/algorithm/blur/fill with distort_mode 2 (darktable's mode
     * for forms written after v1). Existing entries keep their per-form settings.
     */
    fun params(): ByteArray = RetouchForms.sync(params, mask.children.map { it.first.formId }) { id -> defaultForm(id) }

    /** The module-level algorithm (the default for newly drawn forms), 1 clone / 2 heal / 3 blur / 4 fill. */
    fun algorithm(): Int = Math.round(ModuleLayouts.read(ModuleLayouts.RT_ALGORITHM, params))

    /** The wavelet scale newly drawn forms are assigned to (0 = original, 1..15 detail, num_scales+1 residual). */
    fun currScale(): Int = Math.round(ModuleLayouts.read(ModuleLayouts.RT_CURR_SCALE, params))

    fun numScales(): Int = Math.round(ModuleLayouts.read(ModuleLayouts.RT_NUM_SCALES, params))

    /** The scale from which the detail scales are merged (0 = no merging). */
    fun mergeFrom(): Int = Math.round(ModuleLayouts.read(ModuleLayouts.RT_MERGE_FROM, params))

    private fun write(field: ModuleLayouts.Field, value: Int) {
        params = ModuleLayouts.write(field, params, value.toFloat())
    }

    /**
     * Gives every form drawn in this session its rt_forms entry now, so it keeps the scale it was drawn on when the
     * current scale changes (an entry is otherwise only made on [params], with the current scale at that time).
     */
    private fun syncForms() {
        params = params()
    }

    /** The decompose bar's bottom slider (rt_num_scales_update): merge from follows down to the new number. */
    fun setNumScales(n: Int) {
        val num = RetouchScales.clampNumScales(n)
        write(ModuleLayouts.RT_NUM_SCALES, num)
        if (mergeFrom() > num) write(ModuleLayouts.RT_MERGE_FROM, num)
    }

    /** The decompose bar's top slider (rt_merge_from_scale_update). */
    fun setMergeFrom(m: Int) = write(ModuleLayouts.RT_MERGE_FROM, RetouchScales.clampMergeFrom(m, numScales()))

    /**
     * A box of the decompose bar (rt_curr_scale_update): the scale new forms go to, and the only one whose forms are
     * shown and editable (rt_show_forms_for_current_scale) — a selected form of another scale is deselected.
     */
    fun setCurrScale(c: Int) {
        syncForms()
        write(ModuleLayouts.RT_CURR_SCALE, RetouchScales.clampCurrScale(c))
        mask.selectedId?.let { if (!isShown(it)) mask.select(null) }
    }

    /** A form's wavelet scale: its rt_forms entry, the current scale while it has none yet. */
    fun formScale(formId: Int): Int = retouchFormOf(formId)?.scale ?: currScale()

    /** Whether a form is on the current scale: only those are drawn and can be picked, like desktop. */
    fun isShown(formId: Int): Boolean = formScale(formId) == currScale()

    /** The scales that carry forms (the bar's bottom line, rt_scale_has_shapes). */
    fun scalesWithShapes(): Set<Int> = mask.children.map { formScale(it.first.formId) }.toSet()

    /** The scale whose forms were cut (desktop's cut button), or -1. */
    var cutScale: Int = -1
        private set

    /** The cut button (rt_copypaste_scale_callback): marks the current scale's forms; again cancels. */
    fun cut() {
        cutScale = if (cutScale >= 0 || currScale() !in scalesWithShapes()) -1 else currScale()
    }

    /** The paste button (rt_paste_forms_from_scale): the cut scale's forms move to the current scale. */
    fun paste() {
        val from = cutScale
        cutScale = -1
        val to = currScale()
        if (from < 0 || from == to) return
        syncForms()
        for ((point, _) in mask.children) if (formScale(point.formId) == from) setFormScale(point.formId, to)
    }

    init {
        mask.childFilter = { id -> isShown(id) }
    }

    /** The "preview single scale" levels (preview_levels: black, gray, white in -3..3). */
    fun previewLevels(): FloatArray = ModuleLayouts.RT_PREVIEW_LEVELS.map { ModuleLayouts.read(it, params) }.toFloatArray()

    /** Stores levels — from the slider (rt_gslider_changed) or the engine's auto levels. */
    fun setPreviewLevels(levels: FloatArray) {
        require(levels.size == 3) { "three levels" }
        ModuleLayouts.RT_PREVIEW_LEVELS.forEachIndexed { i, f -> params = ModuleLayouts.write(f, params, levels[i]) }
    }

    /** Desktop's displayed_wavelet_scale: the automatic auto levels of the first display happen once per editor. */
    var autoLevelsDone = false

    /**
     * The levels render mode for a scale display: auto levels on the first display of a detail scale with the default
     * levels, like desktop (rt_display_wavelet_scale_callback / rt_curr_scale_update), else the stored levels.
     */
    fun takeFirstDisplayAutoLevels(): Boolean {
        if (autoLevelsDone || !RetouchScales.wantsAutoLevels(previewLevels(), currScale(), numScales())) return false
        autoLevelsDone = true
        return true
    }

    private fun blurType(): Int = Math.round(ModuleLayouts.read(ModuleLayouts.RT_BLUR_TYPE, params))
    private fun blurRadius(): Float = ModuleLayouts.read(ModuleLayouts.RT_BLUR_RADIUS, params)
    private fun fillMode(): Int = Math.round(ModuleLayouts.read(ModuleLayouts.RT_FILL_MODE, params))
    private fun fillColor(): FloatArray = ModuleLayouts.RT_FILL_COLOR.map { ModuleLayouts.read(it, params) }.toFloatArray()
    private fun fillBrightness(): Float = ModuleLayouts.read(ModuleLayouts.RT_FILL_BRIGHTNESS, params)

    private fun defaultForm(formId: Int) = RetouchForm(
        formId, currScale(), algorithm(), blurType(), blurRadius(), fillMode(), fillColor(), fillBrightness(),
        distortMode = 2,
    )

    /** A form's rt_forms entry, or `null` while it has none (it gets one on [params]). */
    fun retouchFormOf(formId: Int): RetouchForm? = RetouchForms.get(params, formId)

    /** Sets a form's per-form algorithm. */
    fun setFormAlgorithm(formId: Int, algorithm: Int) {
        val f = RetouchForms.get(params, formId) ?: defaultForm(formId)
        params = RetouchForms.put(params, f.with(algorithm = algorithm))
    }

    /** Sets a form's wavelet scale. */
    fun setFormScale(formId: Int, scale: Int) {
        val f = RetouchForms.get(params, formId) ?: defaultForm(formId)
        params = RetouchForms.put(params, f.with(scale = scale))
    }

    /** Sets a form's blur type and radius. */
    fun setFormBlur(formId: Int, blurType: Int, blurRadius: Float) {
        val f = RetouchForms.get(params, formId) ?: defaultForm(formId)
        params = RetouchForms.put(params, f.with(blurType = blurType, blurRadius = blurRadius))
    }

    /** Sets a form's fill mode, color and brightness. */
    fun setFormFill(formId: Int, fillMode: Int, color: FloatArray, brightness: Float) {
        val f = RetouchForms.get(params, formId) ?: defaultForm(formId)
        params = RetouchForms.put(params, f.with(fillMode = fillMode, fillColor = color, fillBrightness = brightness))
    }

    /** Sets the selected form's clone/heal source point (stored mask coordinates). */
    fun setSource(formId: Int, x: Float, y: Float) = mask.setSource(formId, x, y)

    /** The selected form's source point, or null. */
    fun sourceOf(formId: Int): FloatArray? =
        mask.forms().firstOrNull { it.formid == formId }?.source?.takeIf { it[0] != 0f || it[1] != 0f }

    /** A form's effective algorithm: its rt_forms entry, or the module-level one while it has no entry. */
    fun formAlgorithm(formId: Int): Int = retouchFormOf(formId)?.algorithm ?: algorithm()

    /**
     * darktable's `initial_source_pos` offsets (develop/masks brush.c:3190, path.c:4061, circle.c:1493,
     * ellipse.c:1994, with darktableconfig.xml.in's defaults 0.02/0.02/0.01414), as normalized image fractions
     * added to the form's anchor: brush and the fallback (0.01, 0.01), path (0.02, 0.02), circle (0.02, -0.02),
     * ellipse (0.02, -0.01414).
     */
    fun defaultSourceOffset(shape: Int): Pair<Float, Float> = when (shape) {
        MaskType.PATH -> 0.02f to 0.02f
        MaskType.CIRCLE -> 0.02f to -0.02f
        MaskType.ELLIPSE -> 0.02f to -0.01414f
        else -> 0.01f to 0.01f // brush, gradient and anything else
    }

    /** The form's anchor (its first point's center) in stored coordinates, or null. */
    fun anchorOf(formId: Int): Pair<Float, Float>? {
        val p = mask.forms().firstOrNull { it.formid == formId }?.points?.firstOrNull() ?: return null
        return when (p) {
            is CirclePoint -> p.centerX to p.centerY
            is EllipsePoint -> p.centerX to p.centerY
            is PathPoint -> p.cornerX to p.cornerY
            is BrushPoint -> p.cornerX to p.cornerY
            is GradientPoint -> p.anchorX to p.anchorY
            else -> null
        }
    }

    /**
     * The form shifted onto its clone/heal source — the area the retouch copies from — or null when the form does
     * not use a source or has none yet. Every point moves by source − [anchorOf], like desktop's source outline
     * (circle.c/ellipse.c draw it around `form->source`, brush.c:750/path.c:1355 offset by corner − source);
     * radii, borders and the other attributes stay.
     */
    fun sourceForm(formId: Int): MaskForm? {
        val algo = formAlgorithm(formId)
        if (algo != ModuleLayouts.RT_ALGORITHM_CLONE && algo != ModuleLayouts.RT_ALGORITHM_HEAL) return null
        val f = mask.forms().firstOrNull { it.formid == formId } ?: return null
        val src = sourceOf(formId) ?: return null
        val (ax, ay) = anchorOf(formId) ?: return null
        val dx = src[0] - ax
        val dy = src[1] - ay
        val points = f.points.map { p ->
            when (p) {
                is CirclePoint -> p.copy(centerX = p.centerX + dx, centerY = p.centerY + dy)
                is EllipsePoint -> p.copy(centerX = p.centerX + dx, centerY = p.centerY + dy)
                is PathPoint -> p.copy(
                    cornerX = p.cornerX + dx, cornerY = p.cornerY + dy, ctrl1X = p.ctrl1X + dx, ctrl1Y = p.ctrl1Y + dy,
                    ctrl2X = p.ctrl2X + dx, ctrl2Y = p.ctrl2Y + dy,
                )
                is BrushPoint -> p.copy(
                    cornerX = p.cornerX + dx, cornerY = p.cornerY + dy, ctrl1X = p.ctrl1X + dx, ctrl1Y = p.ctrl1Y + dy,
                    ctrl2X = p.ctrl2X + dx, ctrl2Y = p.ctrl2Y + dy,
                )
                else -> return null
            }
        }
        return MaskForm(f.num, f.formid, f.type, f.name, f.version, src.copyOf(), MaskPoints.encode(points), points.size)
    }

    /** True when the form runs clone/heal and has no source yet (darktable's unset source is (0, 0)). */
    fun needsSource(formId: Int): Boolean {
        val algo = formAlgorithm(formId)
        if (algo != ModuleLayouts.RT_ALGORITHM_CLONE && algo != ModuleLayouts.RT_ALGORITHM_HEAL) return false
        val src = mask.forms().firstOrNull { it.formid == formId }?.source ?: return false
        return src[0] == 0f && src[1] == 0f
    }

    /** The default source point for a form (anchor + [defaultSourceOffset]), in stored coordinates. */
    fun defaultSource(formId: Int): Pair<Float, Float>? {
        val a = anchorOf(formId) ?: return null
        val (ox, oy) = defaultSourceOffset(mask.forms().firstOrNull { it.formid == formId }?.shape ?: MaskType.CIRCLE)
        return (a.first + ox) to (a.second + oy)
    }

    /** Places [defaultSource] on a clone/heal form that has none yet; true when a source was placed. */
    fun ensureSource(formId: Int): Boolean {
        if (!needsSource(formId)) return false
        val s = defaultSource(formId) ?: return false
        setSource(formId, s.first, s.second)
        return true
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import darkdroid.storage.MaskForm
import darkdroid.storage.ModuleLayouts
import darkdroid.storage.RetouchForm
import darkdroid.storage.RetouchForms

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

    /** The complete resulting form list. */
    fun forms(): List<MaskForm> = mask.forms()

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
}

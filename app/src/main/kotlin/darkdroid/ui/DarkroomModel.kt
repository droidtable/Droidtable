// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import darkdroid.storage.ColorCalibration
import darkdroid.storage.EditOutcome
import darkdroid.storage.EditSession
import darkdroid.storage.ModuleLayouts
import darkdroid.storage.ImageOrientation
import darkdroid.storage.OrientationAction

class SliderModel(
    val field: ModuleLayouts.Field,
    val value: Float,
    val enabled: Boolean,
    /** `false` for controls darktable hides: the other mode's sliders, dependent CAT controls, other tabs. */
    val visible: Boolean = true,
) {
    /** The slider's range: darktable's soft range, widened to the value and kept inside the hard range. */
    val range: ClosedFloatingPointRange<Float>
        get() = minOf(this.field.softMin, value).coerceAtLeast(this.field.min)..maxOf(this.field.softMax, value).coerceAtMost(this.field.max)

    val valueText: String get() = "%.${this.field.decimals}f".format(value * this.field.displayScale)
    val text: String get() = "${this.field.label}: $valueText"

    /** Numeric entry uses display units, and can reach the hard range beyond the slider's soft range. */
    fun parseValue(text: String): Float? {
        val value = text.trim().replace(',', '.').toFloatOrNull()?.div(field.displayScale) ?: return null
        return value.takeIf { it.isFinite() && it >= field.min && it <= field.max }
    }
}

/** Which module cards are expanded in the darkroom. Purely visual: it never changes a module's on/off state or params. */
data class ExpandedModules(val open: Set<String> = emptySet()) {
    fun isOpen(moduleId: String) = moduleId in open

    fun toggle(moduleId: String) = ExpandedModules(if (moduleId in open) open - moduleId else open + moduleId)
}

/** One module of the darkroom: its sliders and whether it has a pending edit. */
class ModulePanel(
    val id: String,
    val title: String,
    val sliders: List<SliderModel>,
    val edited: Boolean,
    /** Whether the module is switched on in the pending state. */
    val on: Boolean = true,
    /** Read-only information and warnings shown above the controls. */
    val notes: List<String> = emptyList(),
    /** The module's tabs (empty: none) and the selected one. */
    val pages: List<String> = emptyList(),
    val page: String? = null,
    /** Whether the photo has this module in an editable layout (the switch works even while the controls are locked). */
    val editable: Boolean = sliders.any { it.enabled },
    /** Orientation only: whether rotate and flip can be applied (the current orientation is known). */
    val canTransform: Boolean = true,
) {
    /** `false` when the opened history cannot take edits for this module; the controls are shown but disabled. */
    val available: Boolean get() = editable
}

/**
 * What the darkroom shows and edits, on top of an [EditSession]. White balance and color calibration follow the
 * rules of [ColorCalibration]: only one of them adapts the white balance. Pure JVM logic; the Compose screens only
 * render it.
 */
class DarkroomModel(val session: EditSession) {
    private class Module(
        val id: String,
        val title: String,
        val operation: String,
        val fields: List<ModuleLayouts.Field>,
        val pages: List<String> = emptyList(),
    )

    private val selectedPages = HashMap<String, String>()
    private var ccState: ColorCalibration.GuiState? = null

    /**
     * darktable's flags of the photo's own orientation (0..7, see [ImageOrientation]), read from the RAW; `null` when
     * unknown. Needed to rotate or flip a photo whose orientation is still "auto".
     */
    var imageOrientation: Int? = null

    private fun resolvedOrientation(): Int? =
        Math.round(read(ModuleLayouts.ORIENTATION)).let { if (it == ImageOrientation.AUTO) imageOrientation else it }

    /**
     * Applies a rotate or flip button to the current orientation (an "auto" one is resolved from the photo first), like
     * darktable's flip module. Refused while the photo's orientation is unknown.
     */
    fun transform(action: OrientationAction): EditOutcome {
        val field = ModuleLayouts.ORIENTATION
        if (!session.canEdit(field)) return session.set(field, read(field))
        val current = resolvedOrientation() ?: return EditOutcome.OUT_OF_RANGE
        return set(field.id, ImageOrientation.apply(action, current).toFloat())
    }

    /** Returns the orientation to "auto": follow the photo's own orientation. */
    fun autoOrientation(): EditOutcome = set(ModuleLayouts.ORIENTATION.id, ImageOrientation.AUTO.toFloat())

    private fun read(f: ModuleLayouts.Field): Float = session.value(f) ?: f.neutral

    private fun guiState(): ColorCalibration.GuiState =
        ccState ?: ColorCalibration.guiState(::read).also { ccState = it }

    /** Whether color calibration's CAT adapts the white balance in the pending state. */
    val catActive: Boolean
        get() = session.canEdit(ModuleLayouts.CC_ADAPTATION) && ColorCalibration.catActive(
            session.enabled(ModuleLayouts.CC_ADAPTATION.operation) == true,
            Math.round(read(ModuleLayouts.CC_ADAPTATION)), Math.round(read(ModuleLayouts.CC_ILLUMINANT)),
        )

    private fun warnings(): List<String> {
        if (!session.canEdit(ModuleLayouts.WB_PRESET)) return emptyList()
        return ColorCalibration.warnings(
            catActive, session.enabled(ModuleLayouts.WB_PRESET.operation), Math.round(read(ModuleLayouts.WB_PRESET)),
            session.raw, ModuleLayouts.WHITE_BALANCE.map(::read),
        )
    }

    fun panels(): List<ModulePanel> {
        val pending = session.edits.map { it.operation }.toSet()
        val cat = catActive
        val warnings = warnings()
        return MODULES.map { m ->
            val mode = m.fields.firstOrNull { it.choices != null && it.page == null }?.let { Math.round(read(it)) }
            val page = page(m)
            val hueChroma = if (m.id == COLOR_CALIBRATION) ColorCalibration.hueChroma(::read, guiState()) else null
            val sliders = m.fields.map { f ->
                val editable = session.canEdit(f)
                val value = when (f) {
                    ModuleLayouts.CC_HUE -> hueChroma!![0]
                    ModuleLayouts.CC_CHROMA -> hueChroma!![1]
                    else -> read(f)
                }
                val locked = m.id == WHITE_BALANCE && cat
                val visible = (f.mode == null || f.mode == mode) && (f.page == null || f.page == page) &&
                    f.shownWhen?.invoke(::read) != false
                SliderModel(f, value, editable && !locked, visible)
            }
            val editable = m.fields.any { session.canEdit(it) }
            val notes = when {
                !editable -> emptyList()
                m.id == WHITE_BALANCE -> listOf(presetNote()) + (if (cat) listOf(ColorCalibration.NOTE_WB_LOCKED) else emptyList()) + warnings
                m.id == COLOR_CALIBRATION -> warnings
                m.id == COLOR_BALANCE_RGB -> listOf("Tap a value for precise numeric entry.")
                m.id == ORIENTATION && resolvedOrientation() == null ->
                    listOf("This photo's own orientation could not be read, so it cannot be rotated or flipped while Auto is set.")
                else -> emptyList()
            }
            ModulePanel(
                m.id, m.title, sliders, m.operation in pending, session.enabled(m.operation) ?: false,
                notes, m.pages, page, editable, canTransform = m.id != ORIENTATION || resolvedOrientation() != null,
            )
        }
    }

    private fun presetNote(): String {
        val f = ModuleLayouts.WB_PRESET
        val value = Math.round(read(f))
        val index = f.values!!.indexOf(value)
        return "${f.label}: ${if (index >= 0) f.choices!![index] else "unknown"}"
    }

    private fun page(m: Module): String? = if (m.pages.isEmpty()) null else selectedPages[m.id] ?: m.pages.first()

    /** Selects a notebook tab without changing the module's parameters. */
    fun selectPage(moduleId: String, page: String) {
        val module = MODULES.firstOrNull { it.id == moduleId } ?: return
        if (page in module.pages) selectedPages[moduleId] = page
    }

    /**
     * Sets a control by field id; the value is kept inside the control's range. Changing a module's mode sets the
     * parameters it shares with the other mode to the new mode's defaults, as darktable's GUI does. Color
     * calibration's CAT controls also commit the x/y/temperature the desktop derives; a white balance coefficient
     * edit makes its preset "user defined" and is refused while the CAT is active.
     */
    fun set(fieldId: String, value: Float): EditOutcome {
        val field = MODULES.flatMap { it.fields }.firstOrNull { it.id == fieldId } ?: return EditOutcome.NO_SUCH_INSTANCE
        val module = MODULES.first { field in it.fields }
        if (!value.isFinite()) return EditOutcome.OUT_OF_RANGE
        val choices = field.choices
        val target = when {
            choices != null -> {
                val v = field.coerceChoice(value)
                if (v in field.unselectable) return EditOutcome.OUT_OF_RANGE
                v.toFloat()
            }
            else -> value.coerceIn(field.min, field.max)
        }
        if (module.id == WHITE_BALANCE) {
            if (catActive) return EditOutcome.OUT_OF_RANGE
            val outcome = session.set(field, target)
            if (outcome == EditOutcome.APPLIED) session.set(ModuleLayouts.WB_PRESET, ModuleLayouts.WB_PRESET_USER.toFloat())
            return outcome
        }
        if (module.id == COLOR_CALIBRATION) {
            if (!session.canEdit(ModuleLayouts.CC_X)) return session.set(ModuleLayouts.CC_X, read(ModuleLayouts.CC_X))
            val state = guiState()
            val writes = ColorCalibration.writes(field, target, ::read, state)
            val first = writes.first()
            if (!first.first.derived) {
                val outcome = session.set(first.first, first.second)
                if (outcome != EditOutcome.APPLIED) return outcome
            }
            for ((f, v) in writes.drop(1)) {
                val outcome = session.set(f, v)
                if (outcome != EditOutcome.APPLIED) return outcome
            }
            return EditOutcome.APPLIED
        }
        if (choices == null) return session.set(field, target)
        val mode = Math.round(target)
        val previous = session.value(field)?.let { Math.round(it) }
        val outcome = session.set(field, target)
        if (outcome != EditOutcome.APPLIED || previous == mode) return outcome
        module.fields.filter { f -> f.mode == mode && module.fields.any { it.mode != null && it.mode != mode && it.offset == f.offset } }
            .forEach { session.set(it, it.neutral) }
        return outcome
    }

    /** Switches a module on or off (the on/off button of a darktable module). */
    fun setModuleOn(moduleId: String, on: Boolean): EditOutcome {
        val module = MODULES.firstOrNull { it.id == moduleId } ?: return EditOutcome.NO_SUCH_INSTANCE
        return session.setEnabled(module.operation, on)
    }

    fun resetModule(moduleId: String) {
        MODULES.firstOrNull { it.id == moduleId }?.let { session.discard(it.operation) }
        if (moduleId == COLOR_CALIBRATION) ccState = null
    }

    fun resetAll() {
        session.reset()
        ccState = null
    }

    val hasPendingEdits: Boolean get() = session.edits.isNotEmpty()

    companion object {
        const val ORIENTATION = "orientation"
        const val WHITE_BALANCE = "whiteBalance"
        const val COLOR_CALIBRATION = "colorCalibration"
        const val COLOR_BALANCE_RGB = "colorBalanceRgb"

        private val MODULES = listOf(
            Module(WHITE_BALANCE, "White balance", "temperature", ModuleLayouts.WHITE_BALANCE),
            Module("exposure", "Exposure", "exposure", listOf(
                    ModuleLayouts.EXPOSURE, ModuleLayouts.EXPOSURE_BLACK,
                    ModuleLayouts.EXPOSURE_COMPENSATE_BIAS, ModuleLayouts.EXPOSURE_COMPENSATE_HILITE,
                ),
            ),
            Module(
                COLOR_CALIBRATION, "Color calibration", "channelmixerrgb", ModuleLayouts.COLOR_CALIBRATION,
                ModuleLayouts.CC_PAGES,
            ),
            Module(
                COLOR_BALANCE_RGB, "Color balance rgb", "colorbalancergb", ModuleLayouts.COLOR_BALANCE_RGB,
                ModuleLayouts.CB_PAGES,
            ),
            Module("localContrast", "Local contrast", "bilat", ModuleLayouts.LOCAL_CONTRAST),
            Module(
                "sharpen", "Sharpen", "sharpen",
                listOf(ModuleLayouts.SHARPEN_RADIUS, ModuleLayouts.SHARPEN_AMOUNT, ModuleLayouts.SHARPEN_THRESHOLD),
            ),
            Module(ORIENTATION, "Orientation", "flip", listOf(ModuleLayouts.ORIENTATION)),
        )
    }
}
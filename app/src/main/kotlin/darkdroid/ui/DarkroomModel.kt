// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import darkdroid.storage.EditOutcome
import darkdroid.storage.EditSession
import darkdroid.storage.ModuleLayouts

class SliderModel(
    val field: ModuleLayouts.Field,
    val value: Float,
    val enabled: Boolean,
    /** `false` for the sliders of the module's other mode (darktable hides them). */
    val visible: Boolean = true,
)

/** One module of the darkroom: its sliders and whether it has a pending edit. */
class ModulePanel(
    val id: String,
    val title: String,
    val sliders: List<SliderModel>,
    val edited: Boolean,
    /** Whether the module is switched on in the pending state. */
    val on: Boolean = true,
) {
    /** `false` when the opened history cannot take edits for this module; the controls are shown but disabled. */
    val available: Boolean get() = sliders.any { it.enabled }
}

/**
 * What the darkroom shows and edits (Step 5 prototype: exposure, local contrast, sharpen), on top of an [EditSession].
 * Pure JVM logic; the Compose screens only render it.
 */
class DarkroomModel(val session: EditSession) {
    private class Module(val id: String, val title: String, val operation: String, val fields: List<ModuleLayouts.Field>)

    fun panels(): List<ModulePanel> {
        val pending = session.edits.map { it.operation }.toSet()
        return MODULES.map { m ->
            val mode = m.fields.firstOrNull { it.choices != null }?.let { Math.round(session.value(it) ?: it.neutral) }
            ModulePanel(
                m.id, m.title,
                m.fields.map { f ->
                    SliderModel(f, session.value(f) ?: f.neutral, session.canEdit(f), f.mode == null || f.mode == mode)
                },
                m.operation in pending,
                session.enabled(m.operation) ?: false,
            )
        }
    }

    /**
     * Sets a slider by field id; the value is kept inside the slider's range. Changing a module's mode sets the
     * parameters it shares with the other mode to the new mode's defaults, as darktable's GUI does.
     */
    fun set(fieldId: String, value: Float): EditOutcome {
        val field = ModuleLayouts.ALL.firstOrNull { it.id == fieldId } ?: return EditOutcome.NO_SUCH_INSTANCE
        val choices = field.choices ?: return session.set(field, value.coerceIn(field.min, field.max))
        val mode = Math.round(value).coerceIn(0, choices.size - 1)
        val previous = session.value(field)?.let { Math.round(it) }
        val outcome = session.set(field, mode.toFloat())
        if (outcome != EditOutcome.APPLIED || previous == mode) return outcome
        val module = MODULES.first { field in it.fields }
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
    }

    fun resetAll() = session.reset()

    val hasPendingEdits: Boolean get() = session.edits.isNotEmpty()

    companion object {
        private val MODULES = listOf(
            Module("exposure", "Exposure", "exposure", listOf(
                    ModuleLayouts.EXPOSURE, ModuleLayouts.EXPOSURE_BLACK,
                    ModuleLayouts.EXPOSURE_COMPENSATE_BIAS, ModuleLayouts.EXPOSURE_COMPENSATE_HILITE,
                ),
            ),
            Module("localContrast", "Local contrast", "bilat", ModuleLayouts.LOCAL_CONTRAST),
            Module(
                "sharpen", "Sharpen", "sharpen",
                listOf(ModuleLayouts.SHARPEN_RADIUS, ModuleLayouts.SHARPEN_AMOUNT, ModuleLayouts.SHARPEN_THRESHOLD),
            ),
        )
    }
}
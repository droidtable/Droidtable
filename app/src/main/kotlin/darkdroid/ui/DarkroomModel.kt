// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import darkdroid.storage.EditOutcome
import darkdroid.storage.EditSession
import darkdroid.storage.ModuleLayouts

class SliderModel(val field: ModuleLayouts.Field, val value: Float, val enabled: Boolean)

/** One module of the darkroom: its sliders and whether it has a pending edit. */
class ModulePanel(val id: String, val title: String, val sliders: List<SliderModel>, val edited: Boolean) {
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
            ModulePanel(
                m.id, m.title,
                m.fields.map { f -> SliderModel(f, session.value(f) ?: f.neutral, session.canEdit(f)) },
                m.operation in pending,
            )
        }
    }

    /** Sets a slider by field id; the value is kept inside the slider's range. */
    fun set(fieldId: String, value: Float): EditOutcome {
        val field = ModuleLayouts.ALL.firstOrNull { it.id == fieldId } ?: return EditOutcome.NO_SUCH_INSTANCE
        return session.set(field, value.coerceIn(field.min, field.max))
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
            Module("localContrast", "Local contrast", "bilat", listOf(ModuleLayouts.LOCAL_CONTRAST_DETAIL)),
            Module(
                "sharpen", "Sharpen", "sharpen",
                listOf(ModuleLayouts.SHARPEN_RADIUS, ModuleLayouts.SHARPEN_AMOUNT, ModuleLayouts.SHARPEN_THRESHOLD),
            ),
        )
    }
}
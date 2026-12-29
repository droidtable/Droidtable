// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.settings

import android.content.SharedPreferences
import droidtable.engine.MemoryLimit

/**
 * darktable's "auto-apply pixel workflow defaults" preference (`plugins/darkroom/workflow`, preferences > processing).
 * It decides how a photo without a sidecar opens: the default module order (darktable's legacy order for the
 * display-referred workflow, the v5.0 order otherwise) and the modules applied automatically (the tone mapper,
 * exposure, color calibration). [value] is darktable's setting value and label; the descriptions are darktable's.
 * The values must equal droidtable.engine.EngineProtocol.WORKFLOWS (checked by WorkflowTest).
 */
enum class Workflow(val value: String, val description: String, val shortName: String) {
    SIGMOID("scene-referred (sigmoid)", "modern workflow, fewer tonemapper controls", "sigmoid"),
    FILMIC("scene-referred (filmic)", "modern workflow, more tone mapping controls", "filmic"),
    AGX("scene-referred (AgX)", "modern workflow, maximum tone mapping control", "agx"),
    DISPLAY_REFERRED("display-referred (legacy)", "legacy workflow (not recommended)", "display"),
    NONE("none", "do not use a predefined workflow", "none"),
    ;

    companion object {
        /** darktable's default. */
        val DEFAULT = SIGMOID

        fun ofValue(value: String?): Workflow? = entries.firstOrNull { it.value == value }

        fun ofShortName(name: String?): Workflow? = entries.firstOrNull { it.shortName == name }
    }
}

/** The app settings of the Lighttable's settings dialog, and the darkroom's remembered state. */
interface AppSettingsStore {
    var workflow: Workflow

    /** The selected module group's name, like darktable's `plugins/darkroom/groups`; `null`: never chosen. */
    var moduleGroup: String?

    /**
     * The calibrated app-window backlight from the "Check display backlight" view (see [DisplayBacklight]);
     * `null`: the system default. Invalid values read back as `null`.
     */
    var displayBacklight: Float?

    /** darktable's `pressure_sensitivity` for painted brush masks (a stylus' pressure); default off. */
    var brushPressure: BrushPressure

    /** darktable's `brush_smoothing` for painted brush masks; default medium. */
    var brushSmoothing: BrushSmoothing

    /** The Lighttable filter in its encoded form (`LighttableFilter.encode`, issue #6); `null`: never set. */
    var lighttableFilter: String?

    /** Whether low free memory refuses an engine request or only warns ([MemoryLimit]); default: refuse. */
    var memoryLimit: MemoryLimit

    /** Settings > "Slider style": the plain slider or the wheel scroller for the fields that support both ([SliderStyle]). */
    var sliderStyle: SliderStyle
}

/** [AppSettingsStore] in SharedPreferences; an unknown or damaged value falls back to darktable's default. */
class PreferencesAppSettingsStore(private val preferences: SharedPreferences) : AppSettingsStore {
    override var workflow: Workflow
        get() = Workflow.ofValue(runCatching { preferences.getString(WORKFLOW, null) }.getOrNull()) ?: Workflow.DEFAULT
        set(value) {
            preferences.edit().putString(WORKFLOW, value.value).apply()
        }

    override var moduleGroup: String?
        get() = runCatching { preferences.getString(MODULE_GROUP, null) }.getOrNull()
        set(value) {
            preferences.edit().putString(MODULE_GROUP, value).apply()
        }

    override var displayBacklight: Float?
        get() = DisplayBacklight.sanitize(runCatching { preferences.getFloat(BACKLIGHT, Float.NaN) }.getOrNull())
        set(value) {
            preferences.edit().putFloat(BACKLIGHT, DisplayBacklight.sanitize(value) ?: Float.NaN).apply()
        }

    override var brushPressure: BrushPressure
        get() = BrushPressure.ofValue(runCatching { preferences.getString(BRUSH_PRESSURE, null) }.getOrNull()) ?: BrushPressure.DEFAULT
        set(value) {
            preferences.edit().putString(BRUSH_PRESSURE, value.value).apply()
        }

    override var brushSmoothing: BrushSmoothing
        get() = BrushSmoothing.ofValue(runCatching { preferences.getString(BRUSH_SMOOTHING, null) }.getOrNull()) ?: BrushSmoothing.DEFAULT
        set(value) {
            preferences.edit().putString(BRUSH_SMOOTHING, value.value).apply()
        }

    override var lighttableFilter: String?
        get() = runCatching { preferences.getString(LIGHTTABLE_FILTER, null) }.getOrNull()
        set(value) {
            preferences.edit().putString(LIGHTTABLE_FILTER, value).apply()
        }

    override var memoryLimit: MemoryLimit
        get() = MemoryLimit.ofValue(runCatching { preferences.getString(MEMORY_LIMIT, null) }.getOrNull()) ?: MemoryLimit.DEFAULT
        set(value) {
            preferences.edit().putString(MEMORY_LIMIT, value.value).apply()
        }

    override var sliderStyle: SliderStyle
        get() = SliderStyle.ofValue(runCatching { preferences.getString(SLIDER_STYLE, null) }.getOrNull()) ?: SliderStyle.DEFAULT
        set(value) {
            preferences.edit().putString(SLIDER_STYLE, value.value).apply()
        }

    private companion object {
        const val WORKFLOW = "workflow"
        const val BRUSH_PRESSURE = "brushPressure"
        const val BRUSH_SMOOTHING = "brushSmoothing"
        const val MODULE_GROUP = "moduleGroup"
        const val BACKLIGHT = "displayBacklight"
        const val LIGHTTABLE_FILTER = "lighttableFilter"
        const val MEMORY_LIMIT = "memoryLimit"
        const val SLIDER_STYLE = "sliderStyle"
    }
}
// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.settings

/**
 * darktable's `pressure_sensitivity` preference (preferences > darkroom, `dt_masks_pressure_sensitivity_t`): what a
 * stylus' pressure changes while painting a brush mask. [value] is darktable's setting value and label.
 */
enum class BrushPressure(val value: String) {
    OFF("off"),
    HARDNESS_REL("hardness (relative)"),
    HARDNESS_ABS("hardness (absolute)"),
    OPACITY_REL("opacity (relative)"),
    OPACITY_ABS("opacity (absolute)"),
    BRUSHSIZE_REL("brush size (relative)"),
    ;

    companion object {
        /** darktable's default. */
        val DEFAULT = OFF

        fun ofValue(value: String?): BrushPressure? = entries.firstOrNull { it.value == value }
    }
}

/**
 * darktable's `brush_smoothing` preference: how strongly a painted brush stroke is simplified (brush.c 1890-1897,
 * the Ramer-Douglas-Peucker tolerance factor).
 */
enum class BrushSmoothing(val value: String, val factor: Float) {
    LOW("low", 0.0025f),
    MEDIUM("medium", 0.01f),
    HIGH("high", 0.04f),
    ;

    companion object {
        /** darktable's default. */
        val DEFAULT = MEDIUM

        fun ofValue(value: String?): BrushSmoothing? = entries.firstOrNull { it.value == value }
    }
}

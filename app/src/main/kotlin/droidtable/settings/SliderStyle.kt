// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.settings

/**
 * Settings > "Slider style": how the darkroom draws the sliders of the fields that support both styles
 * ([droidtable.ui.SCROLLER_FIELD_IDS], the exposure card first) — the plain slider or the wheel "scroller"
 * (a wheel lying on its side, the value at the center, the scale scrolling under it; see [droidtable.ui.Scroller]).
 * [value] is the stored setting value, [label] what the settings dialog shows.
 */
enum class SliderStyle(val value: String, val label: String, val description: String) {
    SLIDER("slider", "Slider", "the whole range across the width, the thumb at the value"),
    SCROLLER("scroller", "Scroller", "the value at the center, the tick scale scrolls under it"),
    ;

    companion object {
        /** The default: the scroller (owner's preference, 2026-12-29). */
        val DEFAULT = SCROLLER

        fun ofValue(value: String?): SliderStyle? = entries.firstOrNull { it.value == value }
    }
}

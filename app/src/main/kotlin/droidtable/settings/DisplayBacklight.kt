// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.settings

/**
 * The "Check display backlight" calibration (the Lighttable settings' button, view in droidtable.ui.BacklightScreens):
 * the app window's backlight level chosen so that shadow detail stays visible while editing images. The view draws
 * test patches on black and a slider that live-sets the window brightness (WindowManager.LayoutParams.screenBrightness,
 * applied by the view); this object holds the test pattern and the slider mapping, JVM-tested (DisplayBacklightTest).
 * An app window can only dim below the system backlight, never exceed it, so [MAX] is "full" relative to the system.
 */
object DisplayBacklight {
    /** The dimmest level the slider offers; 0 would be a black screen the user could not get out of. */
    const val MIN = 0.05f

    /** The brightest: the app window at full backlight relative to the system level. */
    const val MAX = 1.0f

    /**
     * The black-point test strip: the grey levels of the patches drawn left (black) to right (white). At the
     * calibrated backlight the darkest patches should just barely stay distinguishable from the black background;
     * if they merge into it, the backlight is too low for shadow work, if everything looks washed out it is too high.
     */
    val BLACK_POINT_PATCHES = listOf(0.00f, 0.02f, 0.04f, 0.06f, 0.09f, 0.13f, 0.18f, 0.25f, 0.35f, 0.50f, 0.75f, 1.00f)

    /** [value] clamped to the slider's range. */
    fun clamp(value: Float): Float = value.coerceIn(MIN, MAX)

    /**
     * A stored backlight is valid only as a real number in [MIN, MAX]; anything else (null, NaN, out of range,
     * wrong type) is the system default (`null`, WindowManager's BRIGHTNESS_OVERRIDE_NONE).
     */
    fun sanitize(stored: Float?): Float? =
        if (stored != null && !stored.isNaN() && stored in MIN..MAX) stored else null

    /** Slider position 0..1 to window brightness. */
    fun sliderToBrightness(fraction: Float): Float = MIN + (MAX - MIN) * fraction.coerceIn(0f, 1f)

    /** Window brightness back to slider position 0..1. */
    fun brightnessToSlider(brightness: Float): Float = (clamp(brightness) - MIN) / (MAX - MIN)
}

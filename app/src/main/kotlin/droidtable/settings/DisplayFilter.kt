// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.settings

import android.content.ContentResolver
import android.net.Uri
import android.provider.Settings

/**
 * Detects display-level color shifts that make on-screen colors inaccurate for photo editing: AOSP's Night Light
 * (blue light filter, `Settings.Secure` "night_display_activated"), the accessibility color correction (daltonizer)
 * and color inversion, and common OEM blue-light variants (Samsung "blue_light_filter" / "eye_comfort_shield",
 * Xiaomi "reading_mode", ...). The dark theme (night mode) only re-themes app UIs and leaves the display's colors
 * untouched, so it is not checked.
 *
 * The decision [anyColorShiftActive] works on setting name->value pairs and is JVM-tested (DisplayFilterTest);
 * [activeColorShift] reads the curated [ACTIVATION_KEYS] directly and additionally scans both settings tables for
 * other keys ending in "_enabled" / "_activated" with a known name fragment, so unknown OEM keys are caught too. What no normal
 * app can see is the applied color matrix itself — that would need root or a MediaProjection screen capture.
 */
object DisplayFilter {
    /** AOSP's Settings.Secure key: 1 while Night Light (the blue light filter) is on. */
    const val NIGHT_DISPLAY_ACTIVATED = "night_display_activated"

    /** Curated activation keys, read directly from the secure and system tables before scanning. */
    val ACTIVATION_KEYS = listOf(
        NIGHT_DISPLAY_ACTIVATED,
        "night_light_enabled",
        "blue_light_filter",
        "blue_light_filter_enabled",
        "eye_comfort_shield",
        "reading_mode",
        "accessibility_display_daltonizer_enabled",
        "accessibility_display_inversion_enabled",
    )

    /**
     * Name fragments that mark a display color shift. Only exact names in [ACTIVATION_KEYS] or keys ending in
     * "_enabled" / "_activated" with one of these fragments count, so sibling keys like "night_display_auto_mode"
     * or "night_display_color_temperature" (set whenever Night Light is merely configured) do not false-positive.
     */
    private val KEY_FRAGMENTS = listOf(
        "night_display", "night_light", "blue_light", "eye_comfort", "reading_mode",
        "daltonizer", "inversion", "color_correction",
    )

    /** True for the value of an on-switch ("1", "true"). */
    fun isTruthy(value: String?): Boolean = value == "1" || value.equals("true", ignoreCase = true)

    /** True if [name] is a known display-color-shift switch. */
    fun isColorShiftKey(name: String): Boolean {
        val n = name.lowercase()
        if (n in ACTIVATION_KEYS) return true
        if (!n.endsWith("_enabled") && !n.endsWith("_activated")) return false
        return KEY_FRAGMENTS.any { n.contains(it) }
    }

    /** Pure decision over setting name->value pairs: is a color-shifting display feature active? */
    fun anyColorShiftActive(settings: Map<String, String?>): Boolean =
        settings.any { (name, value) -> isColorShiftKey(name) && isTruthy(value) }

    /** The Lighttable's warning text while a display color shift is active, else `null`. */
    fun warning(colorShiftActive: Boolean): String? =
        if (colorShiftActive)
            "A display color shift is active on this phone (blue light filter / Night Light, color correction or " +
                "inversion); the screen colors may not be accurate for editing."
        else null

    /** Reads the curated activation keys, then scans both settings tables for other matching keys. */
    fun activeColorShift(resolver: ContentResolver): Boolean {
        for (key in ACTIVATION_KEYS) {
            // on a device every value is text; read both forms so non-numeric and numeric values both count
            val text = runCatching {
                Settings.Secure.getString(resolver, key) ?: Settings.System.getString(resolver, key)
            }.getOrNull()
            if (isTruthy(text)) return true
            val int = runCatching { Settings.Secure.getInt(resolver, key, 0) }.getOrDefault(
                runCatching { Settings.System.getInt(resolver, key, 0) }.getOrDefault(0),
            )
            if (int != 0) return true
        }
        val scanned = scanTable(resolver, Settings.Secure.CONTENT_URI) + scanTable(resolver, Settings.System.CONTENT_URI)
        return anyColorShiftActive(scanned)
    }

    private fun scanTable(resolver: ContentResolver, uri: Uri): Map<String, String?> =
        runCatching {
            resolver.query(uri, arrayOf("name", "value"), null, null, null)?.use { c ->
                buildMap {
                    while (c.moveToNext()) put(c.getString(0), c.getString(1))
                }
            } ?: emptyMap()
        }.getOrDefault(emptyMap())
}

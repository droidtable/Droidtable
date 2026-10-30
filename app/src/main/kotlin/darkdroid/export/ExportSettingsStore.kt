// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.export

import android.content.SharedPreferences

/** Remembers the export dialog's settings between exports, as darktable keeps them in darktablerc. */
interface ExportSettingsStore {
    fun load(): ExportSettings
    fun save(settings: ExportSettings)
}

/** [ExportSettingsStore] in SharedPreferences; unknown or damaged values fall back to darktable's defaults. */
class PreferencesExportSettingsStore(private val preferences: SharedPreferences) : ExportSettingsStore {
    override fun load(): ExportSettings {
        val defaults = ExportSettings()
        val values = ExportFormat.entries.associateWith { format ->
            format.settings.mapNotNull { setting ->
                preferences.getString(key(format, setting), null)?.takeIf(setting::accepts)?.let { setting.key to it }
            }.toMap()
        }.filterValues { it.isNotEmpty() }
        return ExportSettings(
            format = ExportFormat.ofModule(preferences.getString(FORMAT, null)) ?: defaults.format,
            formatValues = values,
            sizeMode = enumOrNull<SizeMode>(preferences.getString(SIZE_MODE, null)) ?: defaults.sizeMode,
            maxWidth = preferences.getInt(MAX_WIDTH, 0).takeIf { it in 0..ExportSettings.MAX_DIMENSION } ?: 0,
            maxHeight = preferences.getInt(MAX_HEIGHT, 0).takeIf { it in 0..ExportSettings.MAX_DIMENSION } ?: 0,
            scale = preferences.getString(SCALE, null) ?: defaults.scale,
            upscale = preferences.getBoolean(UPSCALE, defaults.upscale),
            highQuality = preferences.getBoolean(HIGH_QUALITY, defaults.highQuality),
            profile = enumOrNull<ExportProfile>(preferences.getString(PROFILE, null)) ?: defaults.profile,
            intent = enumOrNull<ExportIntent>(preferences.getString(INTENT, null)) ?: defaults.intent,
            pattern = preferences.getString(PATTERN, null)?.takeIf { it.isNotBlank() } ?: defaults.pattern,
            conflict = enumOrNull<ConflictMode>(preferences.getString(CONFLICT, null)) ?: defaults.conflict,
        )
    }

    override fun save(settings: ExportSettings) {
        val editor = preferences.edit()
            .putString(FORMAT, settings.format.module)
            .putString(SIZE_MODE, settings.sizeMode.name)
            .putInt(MAX_WIDTH, settings.maxWidth)
            .putInt(MAX_HEIGHT, settings.maxHeight)
            .putString(SCALE, settings.scale)
            .putBoolean(UPSCALE, settings.upscale)
            .putBoolean(HIGH_QUALITY, settings.highQuality)
            .putString(PROFILE, settings.profile.name)
            .putString(INTENT, settings.intent.name)
            .putString(PATTERN, settings.pattern)
            .putString(CONFLICT, settings.conflict.name)
        for ((format, values) in settings.formatValues) {
            for (setting in format.settings) {
                values[setting.key]?.let { editor.putString(key(format, setting), it) }
            }
        }
        editor.apply()
    }

    private fun key(format: ExportFormat, setting: FormatSetting) = "format.${format.module}.${setting.key}"

    private inline fun <reified E : Enum<E>> enumOrNull(name: String?): E? =
        enumValues<E>().firstOrNull { it.name == name }

    private companion object {
        const val FORMAT = "format"
        const val SIZE_MODE = "size_mode"
        const val MAX_WIDTH = "max_width"
        const val MAX_HEIGHT = "max_height"
        const val SCALE = "scale"
        const val UPSCALE = "upscale"
        const val HIGH_QUALITY = "high_quality"
        const val PROFILE = "profile"
        const val INTENT = "intent"
        const val PATTERN = "pattern"
        const val CONFLICT = "conflict"
    }
}

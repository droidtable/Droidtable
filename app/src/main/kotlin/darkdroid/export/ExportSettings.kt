// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.export

import darkdroid.engine.ExportOptions

/** dt_colorspaces_color_profile_type_t values darktable's export module offers (built-in profiles only). */
enum class ExportProfile(val iccType: Int, val label: String) {
    IMAGE_SETTINGS(-1, "image settings"),
    SRGB(1, "sRGB (web-safe)"),
    ADOBE_RGB(2, "Adobe RGB (compatible)"),
    LINEAR_REC709(3, "linear Rec709 RGB"),
    LINEAR_REC2020(4, "linear Rec2020 RGB"),
    REC709(20, "Rec709 RGB"),
    PROPHOTO(21, "linear ProPhoto RGB"),
    PQ_REC2020(22, "PQ Rec2020 RGB"),
    HLG_REC2020(23, "HLG Rec2020 RGB"),
    PQ_P3(24, "PQ P3 RGB"),
    HLG_P3(25, "HLG P3 RGB"),
    DISPLAY_P3(26, "Display P3 RGB"),
}

/** dt_iop_color_intent_t; DT_INTENT_LAST means "use the image's output color profile settings". */
enum class ExportIntent(val value: Int, val label: String) {
    IMAGE_SETTINGS(4, "image settings"),
    PERCEPTUAL(0, "perceptual"),
    RELATIVE(1, "relative colorimetric"),
    SATURATION(2, "saturation"),
    ABSOLUTE(3, "absolute colorimetric"),
}

/** darktable's "set size" choice. */
enum class SizeMode(val label: String) { PIXELS("in pixels (for file)"), SCALE("by scale (for file)") }

/** dt_disk_onconflict_actions_t of darktable's "file on disk" storage. */
enum class ConflictMode(val label: String) {
    UNIQUE("create unique filename"),
    OVERWRITE("overwrite"),
    OVERWRITE_IF_CHANGED("overwrite if changed"),
    SKIP("skip"),
}

/**
 * The export dialog's state, mirroring darktable's export module ("file on disk" storage). Defaults are darktable
 * 5.6.2's darktablerc defaults.
 */
data class ExportSettings(
    val format: ExportFormat = ExportFormat.JPEG,
    /** Format settings by format; missing keys use the format's defaults. */
    val formatValues: Map<ExportFormat, Map<String, String>> = emptyMap(),
    val sizeMode: SizeMode = SizeMode.PIXELS,
    val maxWidth: Int = 0,
    val maxHeight: Int = 0,
    /** plugins/lighttable/export/resizing_factor, parsed with [ScaleFactor.parse]. */
    val scale: String = "1",
    val upscale: Boolean = false,
    val highQuality: Boolean = false,
    val profile: ExportProfile = ExportProfile.IMAGE_SETTINGS,
    val intent: ExportIntent = ExportIntent.IMAGE_SETTINGS,
    val pattern: String = DEFAULT_PATTERN,
    val conflict: ConflictMode = ConflictMode.UNIQUE,
) {
    fun values(format: ExportFormat = this.format): Map<String, String> = formatValues[format].orEmpty()

    fun withValue(key: String, value: String): ExportSettings =
        copy(formatValues = formatValues + (format to (values() + (key to value))))

    /** Why these settings cannot be exported, or null. */
    fun problem(): String? = when {
        maxWidth !in 0..MAX_DIMENSION || maxHeight !in 0..MAX_DIMENSION -> "Size must be 0 to $MAX_DIMENSION pixels"
        sizeMode == SizeMode.SCALE && ScaleFactor.parse(scale) <= 0.0 -> "The scale must be positive"
        sizeMode == SizeMode.SCALE && scale.length > FormatSetting.MAX_TEXT -> "The scale is too long"
        pattern.isBlank() -> "The file name pattern is empty"
        pattern.length > MAX_PATTERN -> "The file name pattern is too long"
        pattern.any { it.isISOControl() } -> "The file name pattern contains control characters"
        else -> format.settings.firstOrNull { setting ->
            format.isVisible(setting, values()) && values()[setting.key]?.let { !setting.accepts(it) } == true
        }
            ?.let { setting ->
                if (setting is FormatSetting.Number) "${setting.label} must be ${setting.range.first} to ${setting.range.last}"
                else "${setting.label} is not valid"
            }
    }

    /** The engine's export options, derived as darktable's export module does (libs/export.c, control_jobs.c). */
    fun toOptions(): ExportOptions {
        check(problem() == null) { problem()!! }
        var width = maxWidth
        var height = maxHeight
        // With upscaling, a single bound means "fit this edge"; darktable lifts the other to 100x.
        if (upscale && width == 0 && height != 0) width = height * 100
        if (upscale && height == 0 && width != 0) height = width * 100
        val scaling = sizeMode == SizeMode.SCALE
        return ExportOptions(
            format = format.module,
            settings = format.resolve(values()),
            maxWidth = width,
            maxHeight = height,
            isScaling = scaling,
            // imageio.c caps the scale at 100 (max_scale); the engine rejects anything above.
            scaleFactor = if (scaling) minOf(ScaleFactor.parse(scale), 100.0) else 1.0,
            upscale = if (maxWidth == 0 && maxHeight == 0 && !scaling) false else upscale,
            highQuality = highQuality,
            iccType = profile.iccType,
            iccIntent = intent.value,
            pattern = pattern,
        )
    }

    companion object {
        const val DEFAULT_PATTERN = "\$(FILE_FOLDER)/darktable_exported/\$(FILE_NAME)"
        /** Keeps the upscale derivation (x100) within EngineProtocol.MAX_EXPORT_DIMENSION. */
        const val MAX_DIMENSION = 32768
        /** EngineProtocol.MAX_EXPORT_PATTERN. */
        const val MAX_PATTERN = 1024
    }
}

/** darktable's dt_imageio_resizing_factor_get_and_parsing: "0.5", "1/2", "/3" or "2,5". */
object ScaleFactor {
    private val number = Regex("""^\s*[+-]?(\d+\.?\d*|\.\d+)([eE][+-]?\d+)?""")

    fun parse(text: String): Double {
        val normalized = text.replace(',', '.')
        val slash = normalized.indexOf('/')
        var num = if (slash == 0) 1.0 else atof(if (slash < 0) normalized else normalized.substring(0, slash))
        var den = if (slash < 0) 1.0 else atof(normalized.substring(slash + 1))
        if (num == 0.0) num = 1.0
        if (den == 0.0) den = 1.0
        return num / den
    }

    /** C's atof for decimal input: the longest numeric prefix, or 0. */
    private fun atof(text: String): Double = number.find(text)?.value?.trim()?.toDoubleOrNull() ?: 0.0
}

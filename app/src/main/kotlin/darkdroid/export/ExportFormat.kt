// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.export

/**
 * One option of a darktable format module, stored as its darktablerc value (key below
 * `plugins/imageio/format/<format>/`). Defaults and ranges are darktable 5.6.2's (darktableconfig.xml.in and the format
 * modules' gui_init).
 */
sealed class FormatSetting(val key: String, val label: String, val default: String) {
    /** Accepts [value] when the format module could have stored it; anything else falls back to [default]. */
    abstract fun accepts(value: String): Boolean

    class Choice(key: String, label: String, default: String, val options: List<Pair<String, String>>) :
        FormatSetting(key, label, default) {
        override fun accepts(value: String) = options.any { it.first == value }
    }

    class Number(key: String, label: String, default: Int, val range: IntRange) :
        FormatSetting(key, label, default.toString()) {
        override fun accepts(value: String) = value.toIntOrNull()?.let { it in range } == true
    }

    /** darktable reads booleans with dt_conf_get_bool; "TRUE"/"FALSE" is what dt_conf_set_bool writes. */
    class Toggle(key: String, label: String, default: Boolean) :
        FormatSetting(key, label, if (default) TRUE else FALSE) {
        override fun accepts(value: String) = value == TRUE || value == FALSE
    }

    class Text(key: String, label: String, default: String, val hint: String = "") :
        FormatSetting(key, label, default) {
        override fun accepts(value: String) = value.length <= MAX_TEXT && value.none { it.isISOControl() }
    }

    companion object {
        const val TRUE = "TRUE"
        const val FALSE = "FALSE"
        /** EngineProtocol.MAX_EXPORT_TEXT. */
        const val MAX_TEXT = 128
    }
}

/**
 * The export formats Darkdroid offers: darktable's format module name, its file extension and MIME type, and the
 * settings of the module's GUI. TIFF's "pixelformat" (16-bit half float) needs Imath, which the Android engine is
 * built without, so it is not offered.
 */
enum class ExportFormat(
    val module: String,
    val label: String,
    val extension: String,
    val mimeType: String,
    val settings: List<FormatSetting>,
) {
    JPEG(
        "jpeg", "JPEG", "jpg", "image/jpeg",
        listOf(
            FormatSetting.Number("quality", "Quality", 95, 5..100),
            FormatSetting.Choice(
                "subsample", "Chroma subsampling", "0",
                listOf("0" to "auto", "1" to "4:4:4", "2" to "4:4:0", "3" to "4:2:2", "4" to "4:2:0"),
            ),
        ),
    ),
    PNG(
        "png", "PNG", "png", "image/png",
        listOf(
            FormatSetting.Choice("bpp", "Bit depth", "8", listOf("8" to "8 bit", "16" to "16 bit")),
            FormatSetting.Number("compression", "Compression", 5, 0..9),
        ),
    ),
    TIFF(
        "tiff", "TIFF", "tif", "image/tiff",
        listOf(
            FormatSetting.Choice(
                "bpp", "Bit depth", "8",
                listOf("8" to "8 bit", "16" to "16 bit", "32" to "32 bit (float)"),
            ),
            FormatSetting.Choice(
                "compress", "Compression", "2",
                listOf("0" to "uncompressed", "1" to "deflate", "2" to "deflate with predictor"),
            ),
            FormatSetting.Number("compresslevel", "Compression level", 6, 1..9),
            FormatSetting.Toggle("shortfile", "B&W as grayscale", false),
        ),
    ),
    PDF(
        "pdf", "PDF", "pdf", "application/pdf",
        listOf(
            FormatSetting.Text("title", "Title", "", hint = "untitled"),
            FormatSetting.Text("size", "Paper size", "a4", hint = "a4, a3, letter, legal or width x height"),
            FormatSetting.Choice("orientation", "Page orientation", "0", listOf("0" to "portrait", "1" to "landscape")),
            FormatSetting.Text("border", "Border", "0 mm", hint = "for example 10 mm or 1 in"),
            FormatSetting.Number("dpi", "dpi", 300, 1..5000),
            FormatSetting.Toggle("rotate", "Rotate to fit the page", false),
            FormatSetting.Toggle("icc", "Embed ICC profiles", false),
            FormatSetting.Choice("bpp", "Bit depth", "8", listOf("8" to "8 bit", "16" to "16 bit")),
            FormatSetting.Choice("compression", "Compression", "1", listOf("0" to "uncompressed", "1" to "deflate")),
            FormatSetting.Choice("mode", "Image mode", "0", listOf("0" to "normal", "1" to "draft", "2" to "debug")),
        ),
    ),
    PPM("ppm", "PPM (16-bit)", "ppm", "image/x-portable-pixmap", emptyList()),
    PFM("pfm", "PFM (float)", "pfm", "application/octet-stream", emptyList());

    /** [values] completed with the defaults; values the module would not accept become the default. */
    fun resolve(values: Map<String, String>): List<Pair<String, String>> =
        settings.map { setting -> setting.key to (values[setting.key]?.takeIf(setting::accepts) ?: setting.default) }

    /** darktable hides TIFF's compression level when the file is uncompressed. */
    fun isVisible(setting: FormatSetting, values: Map<String, String>): Boolean =
        !(this == TIFF && setting.key == "compresslevel" && resolve(values).toMap()["compress"] == "0")

    companion object {
        fun ofModule(module: String?): ExportFormat? = entries.firstOrNull { it.module == module }
    }
}

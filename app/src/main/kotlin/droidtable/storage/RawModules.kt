// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

/**
 * darktable 5.6.2's color profile menus (src/common/colorspaces.c `dt_colorspaces_init`): the built-in profiles in
 * the order of its profile registry, as (`dt_colorspaces_color_profile_type_t`, label). The engine ships no ICC files,
 * so no file profiles (type 0) are listed.
 */
object ColorProfiles {
    const val FILE = 0
    const val SRGB = 1
    const val ADOBE_RGB = 2
    const val LIN_REC709 = 3
    const val LIN_REC2020 = 4
    const val XYZ = 5
    const val LAB = 6
    const val EMBEDDED_ICC = 9
    const val EMBEDDED_MATRIX = 10
    const val STANDARD_MATRIX = 11
    const val ENHANCED_MATRIX = 12
    const val VENDOR_MATRIX = 13
    const val ALTERNATE_MATRIX = 14
    const val PROPHOTO_RGB = 21

    /** colorin's image-specific entries (update_profile_list), offered only when the engine reports them. */
    val IMAGE = listOf(
        EMBEDDED_ICC to "embedded ICC profile", EMBEDDED_MATRIX to "embedded matrix",
        STANDARD_MATRIX to "standard color matrix", ENHANCED_MATRIX to "enhanced color matrix",
        VENDOR_MATRIX to "vendor color matrix", ALTERNATE_MATRIX to "alternate color matrix",
    )

    private val RGB = listOf(
        ADOBE_RGB to "Adobe RGB (compatible)", LIN_REC709 to "linear Rec709 RGB", 20 to "Rec709 RGB",
        LIN_REC2020 to "linear Rec2020 RGB", 22 to "PQ Rec2020 RGB", 23 to "HLG Rec2020 RGB", 24 to "PQ P3 RGB",
        25 to "HLG P3 RGB", 26 to "Display P3 RGB", PROPHOTO_RGB to "linear ProPhoto RGB",
    )

    /** colorin's "input profile": the image's entries, then every profile with an `in_pos`. */
    val INPUT = IMAGE + listOf(SRGB to "sRGB") + RGB +
        listOf(XYZ to "linear XYZ", LAB to "Lab", 7 to "linear infrared BGR", 15 to "BRG (for testing)")

    /** colorin's "working profile": every profile with a `work_pos`. */
    val WORK = listOf(SRGB to "sRGB (web-safe)") + RGB

    /** colorout's "export profile": every profile with an `out_pos`; XYZ and Lab only with `allow_lab_output`. */
    val OUTPUT = WORK + listOf(XYZ to "linear XYZ", LAB to "Lab", 15 to "BRG (for testing)")
}

/**
 * What the GUIs of darktable's always-on RAW modules show for the open image, as the engine reports it
 * (protocol 23, `dd_host_image_options`). `null` fields of the darkroom mean "not reported yet".
 */
data class ImageOptions(
    /** rawprepare applies (else desktop shows "raw black/white point correction only works for the sensors that need it"). */
    val raw: Boolean,
    /** demosaic applies (else "not applicable"). */
    val demosaic: Boolean,
    val sensor: Sensor,
    val monochrome: Boolean,
    val sRaw: Boolean,
    val gainMaps: Boolean,
    /** colorin's image-specific input profiles ([ColorProfiles.IMAGE] types). */
    val inputProfiles: Set<Int>,
    val labOutput: Boolean,
) {
    enum class Sensor { BAYER, XTRANS, BAYER4, MONO }

    companion object {
        /** The engine's `key=value` lines; `null` when a required key is missing or malformed. */
        fun parse(text: String?): ImageOptions? {
            if (text == null) return null
            val values = text.lines().mapNotNull { line ->
                val at = line.indexOf('=')
                if (at <= 0) null else line.substring(0, at).trim() to line.substring(at + 1).trim()
            }.toMap()
            fun flag(key: String): Boolean? = when (values[key]) { "1" -> true; "0" -> false; else -> null }
            val sensor = when (values["sensor"]) {
                "bayer" -> Sensor.BAYER
                "xtrans" -> Sensor.XTRANS
                "bayer4" -> Sensor.BAYER4
                "mono" -> Sensor.MONO
                else -> return null
            }
            val input = values["input"] ?: return null
            val types = input.split(',').filter { it.isNotBlank() }.map { it.trim().toIntOrNull() ?: return null }
                .filter { t -> ColorProfiles.IMAGE.any { it.first == t } }.toSet()
            return ImageOptions(
                flag("raw") ?: return null, flag("demosaic") ?: return null, sensor,
                flag("monochrome") ?: return null, flag("sraw") ?: return null, flag("gainmaps") ?: return null,
                types, flag("labout") ?: return null,
            )
        }
    }
}

/**
 * The GUI rules of darktable 5.6.2's rawprepare, demosaic, colorin and colorout as pure functions on the module's
 * fields ([read]) and the [ImageOptions]: which controls show (gui_update/gui_changed), which combobox entries the
 * image offers, and the extra writes a control makes. Without options (not reported yet) the darkroom assumes a
 * Bayer RAW and offers only the input profile already chosen among the image-specific ones.
 */
object RawModules {
    private fun sensorOf(options: ImageOptions?) = options?.sensor ?: ImageOptions.Sensor.BAYER

    /** demosaic.c gui_changed: the method the GUI uses for this sensor (a mismatching one is replaced). */
    fun effectiveMethod(method: Int, options: ImageOptions?): Int {
        val sensor = sensorOf(options)
        var use = method
        val xmethod = (use and ModuleLayouts.DM_XTRANS) != 0
        val dual = (use and ModuleLayouts.DM_DUAL) != 0
        if (sensor == ImageOptions.Sensor.BAYER && xmethod) {
            use = if (dual) ModuleLayouts.DM_DUAL or ModuleLayouts.DM_RCD else ModuleLayouts.DM_RCD
        }
        if (sensor == ImageOptions.Sensor.XTRANS && !xmethod) {
            use = if (dual) ModuleLayouts.DM_DUAL or ModuleLayouts.DM_XTRANS or 2 else ModuleLayouts.DM_MARKESTEIJN
        }
        if (sensor == ImageOptions.Sensor.MONO) use = ModuleLayouts.DM_MONO
        val bayerPassing = use == ModuleLayouts.DM_PASSTHROUGH_MONOCHROME || use == ModuleLayouts.DM_PASSTHROUGH_COLOR
        if (sensor == ImageOptions.Sensor.BAYER4 && !bayerPassing) use = ModuleLayouts.DM_VNG4
        return use
    }

    /** Whether desktop shows [field] (a control of one of the four modules; others are always shown). */
    fun visible(field: ModuleLayouts.Field, read: (ModuleLayouts.Field) -> Float, options: ImageOptions?): Boolean =
        when (field.operation) {
            "rawprepare" -> options?.raw != false && rawprepareVisible(field, options)
            "demosaic" -> options?.demosaic != false && demosaicVisible(field, read, options)
            else -> true
        }

    private fun rawprepareVisible(field: ModuleLayouts.Field, options: ImageOptions?): Boolean {
        val mono = options?.monochrome == true
        return when (field) {
            ModuleLayouts.RP_BLACK[1], ModuleLayouts.RP_BLACK[2] -> !mono
            ModuleLayouts.RP_BLACK[3] -> !(mono || options?.sRaw == true)
            ModuleLayouts.RP_FLAT_FIELD -> options?.gainMaps == true
            else -> true
        }
    }

    private fun demosaicVisible(field: ModuleLayouts.Field, read: (ModuleLayouts.Field) -> Float, options: ImageOptions?): Boolean {
        val sensor = sensorOf(options)
        val bayer = sensor == ImageOptions.Sensor.BAYER
        val bayer4 = sensor == ImageOptions.Sensor.BAYER4
        val mono = sensor == ImageOptions.Sensor.MONO
        val use = effectiveMethod(Math.round(read(ModuleLayouts.DM_METHOD)), options)
        val dual = (use and ModuleLayouts.DM_DUAL) != 0 && !bayer4 && !mono
        val passing = use == ModuleLayouts.DM_PASSTHROUGH_MONOCHROME || use == ModuleLayouts.DM_PASSTHROUGH_COLOR ||
            use == ModuleLayouts.DM_PASSTHR_MONOX || use == ModuleLayouts.DM_PASSTHR_COLORX
        val captureSupport = !passing && !bayer4
        val capture = captureSupport && read(ModuleLayouts.DM_CS_ENABLED) >= 0.5f
        return when (field) {
            ModuleLayouts.DM_METHOD -> true
            ModuleLayouts.DM_DUAL_THRESHOLD -> dual
            ModuleLayouts.DM_MEDIAN_THRESHOLD -> bayer && use == ModuleLayouts.DM_PPG
            ModuleLayouts.DM_LMMSE_REFINE -> use == ModuleLayouts.DM_LMMSE
            ModuleLayouts.DM_COLOR_SMOOTHING -> !passing && !bayer4 && !dual && !mono
            ModuleLayouts.DM_GREEN_EQ -> !passing && !bayer4 && sensor != ImageOptions.Sensor.XTRANS && !mono
            ModuleLayouts.DM_CS_ENABLED -> captureSupport
            ModuleLayouts.DM_CS_CENTER -> capture && read(ModuleLayouts.DM_CS_BOOST) != 0f
            else -> capture
        }
    }

    private val BAYER_METHODS = setOf(0, 1, 2, 5, 6, 2053, 2049, 3, 4)
    private val XTRANS_METHODS = setOf(1024, 1025, 1026, 1028, 3074, 1027, 1029)
    private val BAYER4_METHODS = setOf(2, 3, 4)
    private val MONO_METHODS = setOf(ModuleLayouts.DM_MONO)

    /** Enum values of [field] the image does not offer (desktop leaves them out of its combobox). */
    fun hiddenChoices(field: ModuleLayouts.Field, current: Int, options: ImageOptions?): Set<Int> {
        val all = field.values?.toSet() ?: return emptySet()
        return when (field) {
            ModuleLayouts.DM_METHOD -> all - when (sensorOf(options)) {
                ImageOptions.Sensor.BAYER -> BAYER_METHODS
                ImageOptions.Sensor.XTRANS -> XTRANS_METHODS
                ImageOptions.Sensor.BAYER4 -> BAYER4_METHODS
                ImageOptions.Sensor.MONO -> MONO_METHODS
            }
            ModuleLayouts.CI_PROFILE -> {
                val offered = options?.inputProfiles ?: setOf(current)
                ColorProfiles.IMAGE.map { it.first }.filter { it !in offered }.toSet()
            }
            ModuleLayouts.CO_PROFILE ->
                if (options?.labOutput == true) emptySet() else setOf(ColorProfiles.XYZ, ColorProfiles.LAB) - current
            else -> emptySet()
        }
    }

    /**
     * rawprepare.c gui_changed: on a monochrome sensor the first black level sets all four; on an sRaw the fourth
     * follows the rounded mean of the first three. Returns the writes of a [value] for [field], the field's own first.
     */
    fun rawprepareWrites(
        field: ModuleLayouts.Field, value: Float, read: (ModuleLayouts.Field) -> Float, options: ImageOptions?,
    ): List<Pair<ModuleLayouts.Field, Float>> {
        val writes = mutableListOf(field to value)
        val black = ModuleLayouts.RP_BLACK
        if (options?.monochrome == true) {
            if (field == black[0]) black.drop(1).forEach { writes += it to value }
        } else if (options?.sRaw == true && field in black.take(3)) {
            val levels = black.take(3).map { if (it == field) Math.round(value).coerceIn(0, 0xFFFF).toFloat() else read(it) }
            writes += black[3] to Math.round(levels.sum() / 3f).toFloat()
        }
        return writes
    }

    /** The file name field a profile combobox clears (desktop copies the built-in profile's empty file name). */
    fun fileNameOf(field: ModuleLayouts.Field): ModuleLayouts.Field? = when (field) {
        ModuleLayouts.CI_PROFILE -> ModuleLayouts.CI_FILENAME
        ModuleLayouts.CI_WORK -> ModuleLayouts.CI_WORK_FILENAME
        ModuleLayouts.CO_PROFILE -> ModuleLayouts.CO_FILENAME
        else -> null
    }
}

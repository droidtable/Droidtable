// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.ModuleLayouts
import droidtable.storage.ModuleLayouts.Field

/**
 * The pure parts of the filmic rgb card ([FilmicPanel]): desktop's rows per notebook page (filmicrgb.c gui_init), the
 * slider units and value texts, the dependent labels and sensitivity, the choices desktop hides and the picker hints.
 * JVM-tested in FilmicTest; the composables only draw.
 */
object FilmicPanelLayout {
    private val L = ModuleLayouts

    sealed class Row {
        data class Label(val text: String) : Row()
        data class Slider(val field: Field, val picker: FilmicMath.Picker? = null) : Row()
        data class Toggle(val field: Field) : Row()
        data class Combo(val field: Field) : Row()
        object AutoTune : Row()
        object HighlightMask : Row()
    }

    /** The rows of [page] in desktop's order. */
    fun rows(page: String?): List<Row> = when (page) {
        L.FILMIC_PAGE_RECONSTRUCT -> listOf(
            Row.Label("highlights clipping"), Row.Toggle(L.FM_ENABLE_RECONSTRUCTION),
            Row.Slider(L.FM_THRESHOLD), Row.Slider(L.FM_FEATHER), Row.HighlightMask,
            Row.Label("balance"),
            Row.Slider(L.FM_STRUCTURE_VS_TEXTURE), Row.Slider(L.FM_BLOOM_VS_DETAILS), Row.Slider(L.FM_GREY_VS_COLOR),
        )
        L.FILMIC_PAGE_LOOK -> listOf(
            Row.Slider(L.FM_CONTRAST), Row.Slider(L.FM_OUTPUT_POWER), Row.Slider(L.FM_LATITUDE),
            Row.Slider(L.FM_BALANCE), Row.Slider(L.FM_SATURATION),
        )
        L.FILMIC_PAGE_DISPLAY -> listOf(Row.Slider(L.FM_BLACK_TARGET), Row.Slider(L.FM_GREY_TARGET), Row.Slider(L.FM_WHITE_TARGET))
        L.FILMIC_PAGE_OPTIONS -> listOf(
            Row.Combo(L.FM_VERSION), Row.Combo(L.FM_PRESERVE_COLOR), Row.Combo(L.FM_HIGHLIGHTS), Row.Combo(L.FM_SHADOWS),
            Row.Toggle(L.FM_CUSTOM_GREY), Row.Toggle(L.FM_AUTO_HARDNESS), Row.Slider(L.FM_HQ_RECONSTRUCTION),
            Row.Slider(L.FM_NOISE_LEVEL), Row.Combo(L.FM_NOISE_DISTRIBUTION),
        )
        else -> listOf(
            Row.Slider(L.FM_GREY_SOURCE, FilmicMath.Picker.GREY), Row.Slider(L.FM_WHITE_SOURCE, FilmicMath.Picker.WHITE),
            Row.Slider(L.FM_BLACK_SOURCE, FilmicMath.Picker.BLACK), Row.Slider(L.FM_SECURITY), Row.AutoTune,
        )
    }

    private val EV = setOf(L.FM_WHITE_SOURCE.id, L.FM_BLACK_SOURCE.id, L.FM_THRESHOLD.id, L.FM_FEATHER.id)
    private val PERCENT = setOf(
        L.FM_GREY_SOURCE.id, L.FM_SECURITY.id, L.FM_STRUCTURE_VS_TEXTURE.id, L.FM_BLOOM_VS_DETAILS.id, L.FM_GREY_VS_COLOR.id,
        L.FM_LATITUDE.id, L.FM_BALANCE.id, L.FM_SATURATION.id, L.FM_BLACK_TARGET.id, L.FM_GREY_TARGET.id, L.FM_WHITE_TARGET.id,
    )

    /** bauhaus' unit of [f] (desktop's set_format). */
    fun unit(f: Field): String = when (f.id) {
        in EV -> " EV"
        in PERCENT -> "%"
        else -> ""
    }

    /** dt_bauhaus_slider_get_text: the value with desktop's digits and unit, "+" when the hard range spans 0. */
    fun valueText(f: Field, value: Float): String =
        BauhausSliderGeometry.format(value, f.decimals, unit(f), f.min, f.max)

    /** The slider's label: desktop's lowercase descriptions; the saturation label follows the color science. */
    fun label(f: Field, p: FilmicParams): String =
        if (f == L.FM_SATURATION) FilmicMath.saturationLabel(p) else f.label.lowercase()

    /** Whether the row's control is sensitive (reconstruct balance sliders, gui_changed). */
    fun enabled(f: Field, p: FilmicParams): Boolean = FilmicMath.balanceEnabled(p, f)

    /** The choices of a combobox row (enum value to label); preserve chrominance hides the legacy euclidean norm. */
    fun choices(f: Field): List<Pair<Int, String>> = f.choices!!.mapIndexed { i, label -> i to label }
        .filter { (v, _) -> f != L.FM_PRESERVE_COLOR || v != L.FILMIC_METHOD_EUCLIDEAN_V1 }

    /** The region editor's hint (desktop's picker tooltips). */
    fun pickHint(which: FilmicMath.Picker): String = when (which) {
        FilmicMath.Picker.GREY -> "Drag a region: its average luminance becomes middle gray"
        FilmicMath.Picker.WHITE -> "Drag a region: its brightest value becomes the white relative exposure"
        FilmicMath.Picker.BLACK -> "Drag a region: its darkest value becomes the black relative exposure"
        FilmicMath.Picker.AUTO_TUNE -> "Drag a region: fit the luminance range inside its histogram bounds"
    }
}

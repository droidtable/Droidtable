// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.ModuleLayouts
import droidtable.storage.ModuleLayouts.Field

/**
 * The pure parts of the AgX card ([AgxPanel]): desktop's slider units, the pivot slider's EV display
 * (`_update_pivot_slider_settings`), the colored primaries tracks (`_paint_slider_gradient` with
 * `_update_hsv_for_hue` / `_update_hsv_for_purity`), the card's control order per page and the curve warnings.
 * JVM-tested in AgxPanelLayoutTest; the composables only draw.
 */
object AgxPanelLayout {
    private val L = ModuleLayouts

    /** bauhaus' unit suffix of [f] (desktop's set_format). */
    fun unit(f: Field): String = when {
        f.id == L.AGX_WHITE.id || f.id == L.AGX_BLACK.id || f.id == L.AGX_PIVOT_X.id -> " EV"
        f in HUE_FIELDS -> "°"
        f.displayScale == 100f -> "%"
        else -> ""
    }

    /**
     * The field a slider shows: the pivot's x as EV (factor = white - black, offset = black, so 0..1 spans the
     * exposure range), every other field as is. Numeric entry ([SliderModel.parseValue]) then works in EV too.
     */
    fun displayField(f: Field, p: AgxParams): Field {
        if (f != L.AGX_PIVOT_X) return f
        val range = p[L.AGX_WHITE] - p[L.AGX_BLACK]
        return Field(
            f.operation, f.modversion, f.size, f.offset, id = f.id, label = f.label, min = f.min, max = f.max,
            neutral = AgxMath.pivotDefault(p), softMin = f.softMin, softMax = f.softMax, decimals = f.decimals,
            page = f.page, displayScale = range, displayOffset = p[L.AGX_BLACK],
        )
    }

    /** The value text: dt_bauhaus_slider_get_text in display units, a "+" when the displayed hard range spans 0. */
    fun valueText(f: Field, value: Float): String {
        val lo = f.min * f.displayScale + f.displayOffset
        val hi = f.max * f.displayScale + f.displayOffset
        return BauhausSliderGeometry.format(
            value * f.displayScale + f.displayOffset, f.decimals, unit(f), minOf(lo, hi), maxOf(lo, hi),
        )
    }

    // ---- primaries tracks ----

    private const val STOPS = 20 // DT_BAUHAUS_SLIDER_MAX_STOPS

    /** Hue slider id -> (primary hue in degrees, reversed): the rotation sliders before, the unrotations after. */
    private val HUE_TRACKS = mapOf(
        L.AGX_RED_ROTATION to (0f to false), L.AGX_GREEN_ROTATION to (120f to false), L.AGX_BLUE_ROTATION to (240f to false),
        L.AGX_RED_UNROTATION to (0f to true), L.AGX_GREEN_UNROTATION to (120f to true), L.AGX_BLUE_UNROTATION to (240f to true),
    )
    /** Purity slider -> (primary hue in degrees, attenuating): the insets attenuate, the outsets boost. */
    private val PURITY_TRACKS = mapOf(
        L.AGX_RED_INSET to (0f to true), L.AGX_GREEN_INSET to (120f to true), L.AGX_BLUE_INSET to (240f to true),
        L.AGX_RED_OUTSET to (0f to false), L.AGX_GREEN_OUTSET to (120f to false), L.AGX_BLUE_OUTSET to (240f to false),
    )
    val HUE_FIELDS: Set<Field> = HUE_TRACKS.keys

    /** dt_HSV_2_RGB (h, s, v in 0..1). */
    fun hsvToRgb(h: Float, s: Float, v: Float): FloatArray {
        val c = s * v
        val m = v - c
        val hh = (h - kotlin.math.floor(h)) * 6f
        val x = c * (1f - kotlin.math.abs(hh % 2f - 1f))
        val (r, g, b) = when (hh.toInt()) {
            0 -> Triple(c, x, 0f)
            1 -> Triple(x, c, 0f)
            2 -> Triple(0f, c, x)
            3 -> Triple(0f, x, c)
            4 -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        return floatArrayOf(r + m, g + m, b + m)
    }

    /**
     * The track stops (position 0..1, RGB) of a primaries slider, or `null` for the other sliders. Hue sliders sweep
     * ±60° around the primary (reversed for the unrotations) at saturation 0.7; purity sliders go from the primary to
     * white (attenuation) or white to the primary (purity boost). These sliders have no soft range, so the stops
     * span the whole track.
     */
    fun trackStops(f: Field): List<Pair<Float, FloatArray>>? {
        HUE_TRACKS[f]?.let { (hue, reverse) ->
            return (0 until STOPS).map { i ->
                val pos = i / (STOPS - 1f)
                var offset = -60f + pos * 120f
                if (reverse) offset = -offset
                pos to hsvToRgb(((hue + offset + 360f) % 360f) / 360f, 0.7f, 1f)
            }
        }
        PURITY_TRACKS[f]?.let { (hue, attenuate) ->
            return (0 until STOPS).map { i ->
                val pos = i / (STOPS - 1f)
                pos to hsvToRgb(hue / 360f, if (attenuate) 1f - pos else pos, 1f)
            }
        }
        return null
    }

    // ---- layout ----

    /** One row of the card, in desktop's order. */
    sealed class Row {
        data class Label(val text: String) : Row()
        data class Section(val title: String) : Row()
        data class Slider(val field: Field, val picker: AgxMath.Picker? = null) : Row()
        data class Toggle(val field: Field) : Row()
        data class Combo(val field: Field) : Row()
        object AutoTune : Row()
        object Graph : Row()
        object ResetPrimaries : Row()
        object ReverseAll : Row()
    }

    /** The settings page (gui_init: exposure box, basic curve, "show curve", advanced, look) and the primaries page. */
    fun rows(page: String?): List<Row> = if (page == L.AGX_PAGE_PRIMARIES) listOf(
        Row.Combo(L.AGX_BASE_PRIMARIES), Row.Toggle(L.AGX_DISABLE_PRIMARIES),
        Row.ResetPrimaries,
        Row.Label("before tone mapping"),
        Row.Slider(L.AGX_RED_INSET), Row.Slider(L.AGX_RED_ROTATION), Row.Slider(L.AGX_GREEN_INSET),
        Row.Slider(L.AGX_GREEN_ROTATION), Row.Slider(L.AGX_BLUE_INSET), Row.Slider(L.AGX_BLUE_ROTATION),
        Row.Label("after tone mapping"),
        Row.ReverseAll,
        Row.Slider(L.AGX_MASTER_OUTSET), Row.Slider(L.AGX_MASTER_UNROTATION),
        Row.Slider(L.AGX_RED_OUTSET), Row.Slider(L.AGX_RED_UNROTATION), Row.Slider(L.AGX_GREEN_OUTSET),
        Row.Slider(L.AGX_GREEN_UNROTATION), Row.Slider(L.AGX_BLUE_OUTSET), Row.Slider(L.AGX_BLUE_UNROTATION),
    ) else listOf(
        Row.Label("input exposure range"),
        Row.Slider(L.AGX_WHITE, AgxMath.Picker.WHITE), Row.Slider(L.AGX_BLACK, AgxMath.Picker.BLACK),
        Row.Slider(L.AGX_DR_SCALING), Row.AutoTune,
        Row.Label("basic curve parameters"),
        Row.Slider(L.AGX_PIVOT_X, AgxMath.Picker.PIVOT_X), Row.Slider(L.AGX_PIVOT_Y, AgxMath.Picker.PIVOT_XY),
        Row.Slider(L.AGX_CONTRAST), Row.Slider(L.AGX_SHOULDER_POWER), Row.Slider(L.AGX_TOE_POWER),
        Row.Section(L.AGX_SECTION_GRAPH), Row.Graph,
        Row.Section(L.AGX_SECTION_ADVANCED),
        Row.Slider(L.AGX_SHOULDER_START), Row.Slider(L.AGX_TARGET_WHITE), Row.Slider(L.AGX_TOE_START),
        Row.Slider(L.AGX_TARGET_BLACK), Row.Toggle(L.AGX_AUTO_GAMMA), Row.Slider(L.AGX_GAMMA),
        Row.Section(L.AGX_SECTION_LOOK),
        Row.Slider(L.AGX_SLOPE), Row.Slider(L.AGX_LIFT), Row.Slider(L.AGX_BRIGHTNESS), Row.Slider(L.AGX_SATURATION),
        Row.Slider(L.AGX_HUE_MIX),
    )

    /**
     * The section a settings row belongs to (rows after a [Row.Section] header until the next one), so a collapsed
     * section hides them; `null` outside sections.
     */
    fun sectionsOf(rows: List<Row>): List<String?> {
        var current: String? = null
        return rows.map { row ->
            when (row) {
                is Row.Section -> { current = row.title; null }
                is Row.Label -> { current = null; null }
                else -> current
            }
        }
    }

    // ---- curve warnings (_update_curve_warnings) ----

    /** The warning text of the toe/shoulder power slider when the curve lost its S shape there, else `null`. */
    fun warning(f: Field, t: AgxMath.ToneMapping): String? = when {
        f == L.AGX_TOE_POWER && t.needConvexToe ->
            "Toe power cannot be applied because the curve has lost its 'S' shape. Increase contrast, decrease the " +
                "pivot target output, decrease black relative exposure or decrease the curve y gamma."
        f == L.AGX_SHOULDER_POWER && t.needConcaveShoulder ->
            "Shoulder power cannot be applied because the curve has lost its 'S' shape. Increase contrast, the " +
                "pivot target output, white relative exposure or the curve y gamma."
        else -> null
    }
}

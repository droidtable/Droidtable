// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.w3c.dom.Document
import org.w3c.dom.Element

/**
 * Read-only model of darktable 5.6.2 masks and blend params (Roadmap_mask.md M0). Layouts are the
 * pinned ones at commit 20891f6c6f: `src/develop/masks.h` (form types, point structs, states),
 * `src/develop/blend.h` (`dt_develop_blend_params_t`, 420 bytes at `DEVELOP_BLEND_VERSION` 14),
 * and the sidecar serialization in `src/common/exif.cc` (`darktable:masks_history` rows and the
 * `blendop_params` blob of each history item). Pure JVM; no engine calls.
 */

/** darktable's `dt_masks_type_t` (`src/develop/masks.h:41-53`). */
object MaskType {
    const val NONE = 0
    const val CIRCLE = 1
    const val PATH = 1 shl 1
    const val GROUP = 1 shl 2
    const val CLONE = 1 shl 3 // flag bit: the form may serve as a clone (retouch) source
    const val GRADIENT = 1 shl 4
    const val ELLIPSE = 1 shl 5
    const val BRUSH = 1 shl 6
    const val NON_CLONE = 1 shl 7 // flag bit
    // DT_MASKS_OBJECT (1 shl 8) needs HAVE_AI, which the engine build disables.

    /** The shape bits of a raw mask_type (CLONE/NON_CLONE stripped). */
    const val SHAPE_MASK = CIRCLE or PATH or GROUP or GRADIENT or ELLIPSE or BRUSH

    fun shapeOf(type: Int): Int = type and SHAPE_MASK
    fun isClone(type: Int): Boolean = type and CLONE != 0
    fun isNonClone(type: Int): Boolean = type and NON_CLONE != 0

    /** sizeof of one point struct of the shape (`form->functions->point_struct_size`). */
    fun pointStructSize(shape: Int): Int = when (shape) {
        CIRCLE -> 16
        PATH -> 36
        GROUP -> 16
        GRADIENT -> 28
        ELLIPSE -> 28
        BRUSH -> 44
        else -> 0
    }
}

/** darktable's `dt_masks_state_t` (`src/develop/masks.h:56-69`), used in group points. */
object MaskStateBits {
    const val NONE = 0
    const val USE = 1
    const val SHOW = 2
    const val INVERSE = 4
    const val UNION = 8
    const val INTERSECTION = 16
    const val DIFFERENCE = 32
    const val EXCLUSION = 64
    const val SUM = 128
}

/** darktable's `dt_masks_points_states_t` (`src/develop/masks.h:77-80`), stored in path/brush points. */
object MaskPointState {
    const val NORMAL = 1
    const val USER = 2
}

/** darktable's `dt_develop_mask_mode_t` (`src/develop/blend.h:93-101`): the `mask_mode` bits of blend params. */
object MaskMode {
    const val DISABLED = 0
    const val ENABLED = 1 // uniformly, no mask
    const val MASK = 1 shl 1 // drawn mask
    const val CONDITIONAL = 1 shl 2 // parametric mask ("blendif")
    const val RASTER = 1 shl 3
    const val MASK_CONDITIONAL = MASK or CONDITIONAL
}

/** darktable's `dt_develop_blend_colorspace_t` (`src/develop/blend.h:35-41`): the `blend_cst` field. */
object BlendColorspace {
    const val NONE = 0
    const val RAW = 1
    const val LAB = 2
    const val RGB_DISPLAY = 3
    const val RGB_SCENE = 4

    /** The combo labels (`dt_develop_blend_colorspace_names` in blend_gui.c), without RAW (blendif unsupported there). */
    val BLENDIF_COLORSPACES = listOf(
        LAB to "Lab", RGB_DISPLAY to "RGB (display)", RGB_SCENE to "RGB (scene)",
    )
}

/** darktable's `dt_develop_mask_combine_mode_t` (`src/develop/blend.h:104-116`): the `mask_combine` bits of blend params. */
object MaskCombine {
    const val NORM = 0x00
    const val INV = 0x01
    const val EXCL = 0x00
    const val INCL = 0x02
    const val MASKS_POS = 0x04
    const val NORM_EXCL = NORM or EXCL
    const val NORM_INCL = NORM or INCL
    const val INV_EXCL = INV or EXCL
    const val INV_INCL = INV or INCL

    /** The combo entries (`dt_develop_combine_masks_names` in blend_gui.c). */
    val MODES = listOf(
        NORM_EXCL to "exclusive", NORM_INCL to "inclusive",
        INV_EXCL to "exclusive & inverted", INV_INCL to "inclusive & inverted",
    )
}

/**
 * darktable's `dt_develop_blend_mode_t` (`src/develop/blend.h:46-93`, the `blend_mode` field of blend params) and the
 * blend-mode combo of the blending box (`blend_gui.c`: `dt_develop_blend_mode_names` and the per-colorspace sections of
 * `dt_iop_gui_update_blending`, the fulcrum visibility of `_blendif_blend_parameter_enabled`).
 */
object BlendModes {
    const val LIGHTEN = 0x02
    const val DARKEN = 0x03
    const val MULTIPLY = 0x04
    const val AVERAGE = 0x05
    const val ADD = 0x06
    const val SUBTRACT = 0x07
    const val DIFFERENCE = 0x08
    const val SCREEN = 0x09
    const val OVERLAY = 0x0A
    const val SOFTLIGHT = 0x0B
    const val HARDLIGHT = 0x0C
    const val VIVIDLIGHT = 0x0D
    const val LINEARLIGHT = 0x0E
    const val PINLIGHT = 0x0F
    const val LIGHTNESS = 0x10
    const val CHROMATICITY = 0x11
    const val HUE = 0x12
    const val COLOR = 0x13
    const val COLORADJUST = 0x16
    const val DIFFERENCE2 = 0x17
    const val NORMAL2 = 0x18
    const val BOUNDED = 0x19
    const val LAB_LIGHTNESS = 0x1A
    const val LAB_COLOR = 0x1B
    const val HSV_VALUE = 0x1C
    const val HSV_COLOR = 0x1D
    const val LAB_L = 0x1E
    const val LAB_A = 0x1F
    const val LAB_B = 0x20
    const val RGB_R = 0x21
    const val RGB_G = 0x22
    const val RGB_B = 0x23
    const val SUBTRACT_INVERSE = 0x25
    const val DIVIDE = 0x26
    const val DIVIDE_INVERSE = 0x27
    const val GEOMETRIC_MEAN = 0x28
    const val HARMONIC_MEAN = 0x29

    /** The blend-order flag (blend_gui.c's "toggle blend order": input on top of output). */
    const val REVERSE = 0x80000000.toInt()
    const val MODE_MASK = 0xFF

    /** `_default_blendop_params.blend_mode` (blend.c:44). */
    const val DEFAULT = NORMAL2

    /** The blend fulcrum slider's hard and soft range in EV (blend_gui.c: -18..18, soft -3..3). */
    const val FULCRUM_MIN = -18f
    const val FULCRUM_MAX = 18f
    const val FULCRUM_SOFT_MIN = -3f
    const val FULCRUM_SOFT_MAX = 3f

    /** `dt_develop_blend_mode_names` in its order (the order the combo's ranges are taken from), deprecated last. */
    private val NAMES: List<Pair<Int, String>> = listOf(
        NORMAL2 to "normal", AVERAGE to "average", DIFFERENCE2 to "difference",
        BOUNDED to "normal bounded", LIGHTEN to "lighten", DARKEN to "darken", SCREEN to "screen",
        MULTIPLY to "multiply", DIVIDE to "divide", ADD to "addition", SUBTRACT to "subtract",
        GEOMETRIC_MEAN to "geometric mean", HARMONIC_MEAN to "harmonic mean",
        OVERLAY to "overlay", SOFTLIGHT to "softlight", HARDLIGHT to "hardlight", VIVIDLIGHT to "vividlight",
        LINEARLIGHT to "linearlight", PINLIGHT to "pinlight",
        LIGHTNESS to "lightness", CHROMATICITY to "chromaticity",
        LAB_LIGHTNESS to "Lab lightness", LAB_A to "Lab a-channel", LAB_B to "Lab b-channel", LAB_COLOR to "Lab color",
        RGB_R to "RGB red channel", RGB_G to "RGB green channel", RGB_B to "RGB blue channel",
        HSV_VALUE to "HSV value", HSV_COLOR to "HSV color",
        HUE to "hue", COLOR to "color", COLORADJUST to "coloradjustment",
        DIFFERENCE to "difference (deprecated)", SUBTRACT_INVERSE to "subtract inverse (deprecated)",
        DIVIDE_INVERSE to "divide inverse (deprecated)", LAB_L to "Lab L-channel (deprecated)",
    )

    /** One titled group of the combo. */
    data class Section(val title: String, val modes: List<Int>)

    /** The modes from [start] through [end] in [NAMES] order, like `_add_blendmode_combo` (dt_bauhaus_combobox_add_introspection). */
    private fun range(start: Int, end: Int): List<Int> {
        val values = NAMES.map { it.first }
        return values.subList(values.indexOf(start), values.indexOf(end) + 1)
    }

    /** The mode's combo label (without the reverse flag); unknown values show their number. */
    fun label(mode: Int): String = (mode and MODE_MASK).let { m -> NAMES.firstOrNull { it.first == m }?.second ?: "unknown ($m)" }

    /**
     * The combo's sections for blend colorspace [cst] (`dt_iop_gui_update_blending`); a [current] mode that is not offered
     * (a deprecated or foreign one from a sidecar) is appended in a "deprecated" section, as desktop does. Empty for
     * [BlendColorspace.NONE] (no blending colorspace, no combo).
     */
    fun sectionsFor(cst: Int, current: Int? = null): List<Section> {
        val sections = mutableListOf<Section>()
        when (cst) {
            BlendColorspace.LAB, BlendColorspace.RGB_DISPLAY, BlendColorspace.RAW -> {
                sections += Section("normal & difference", range(NORMAL2, DIFFERENCE2) + range(BOUNDED, BOUNDED))
                sections += Section("lighten", listOf(LIGHTEN, ADD, SCREEN))
                sections += Section("darken", listOf(DARKEN, SUBTRACT, MULTIPLY))
                sections += Section("contrast enhancing", range(OVERLAY, PINLIGHT))
                if (cst != BlendColorspace.RAW) {
                    val channel = if (cst == BlendColorspace.LAB) range(LAB_LIGHTNESS, LAB_COLOR) else range(RGB_R, HSV_COLOR)
                    sections += Section("color channel", channel + range(HUE, COLORADJUST))
                    sections += Section("chromaticity & lightness", range(LIGHTNESS, CHROMATICITY))
                }
            }
            BlendColorspace.RGB_SCENE -> {
                sections += Section("normal & arithmetic", range(NORMAL2, DIFFERENCE2) + range(MULTIPLY, HARMONIC_MEAN))
                sections += Section("color channel", range(RGB_R, RGB_B))
                sections += Section("chromaticity & lightness", range(LIGHTNESS, CHROMATICITY))
            }
            else -> return emptyList()
        }
        val m = current?.and(MODE_MASK)
        if (m != null && sections.none { m in it.modes }) sections += Section("deprecated", listOf(m))
        return sections
    }

    /** Whether the blend fulcrum applies (`_blendif_blend_parameter_enabled`): scene-referred RGB arithmetic and channel modes. */
    fun fulcrumEnabled(cst: Int, mode: Int): Boolean =
        cst == BlendColorspace.RGB_SCENE && (mode and REVERSE.inv()) in setOf(
            ADD, MULTIPLY, SUBTRACT, SUBTRACT_INVERSE, DIVIDE, DIVIDE_INVERSE, RGB_R, RGB_G, RGB_B,
        )
}

/**
 * darktable's `DEVELOP_BLENDIF_SIZE` and masks (`src/develop/blend.h:126-175`), plus the GUI channel
 * tables (`blend_gui.c`'s `Lab_channels`/`rgb_channels`/`rgbj_channels`, Roadmap_mask.md M4).
 */
object Blendif {
    const val SIZE = 16
    const val ACTIVE = 31
    const val LAB_MASK = 0x3377
    const val RGB_MASK = 0x77FF
    const val OUTPUT_MASK = 0xF0F0

    /** darktable's default boost-factor offset of the Jz/Cz channels (`_blend_init_blendif_boost_parameters`). */
    const val JZ_CZ_BOOST_OFFSET = -6.64385619f

    /** One blendif channel tab (`dt_iop_gui_blendif_channel_t`): the in/out param channel indices, boost-factor handling and the track gradient. */
    class Channel(
        val label: String, val name: String,
        val inChannel: Int, val outChannel: Int,
        val boostEnabled: Boolean, val boostOffset: Float,
        /** The track gradient of the channel (`_gradient_*` in blend_gui.c): (stop 0..1, packed ARGB) pairs. */
        val gradient: List<Pair<Float, Long>>,
        /** The channel tab's `display_channel` (blend_gui.c): the DISPLAY_* bits shown on 'c' over its slider. */
        val displayChannel: Int,
    ) {
        /** The `blendif_parameters`/`blendif_boost_factors` index of this tab's [inOut] (0 = in, 1 = out). */
        fun paramChannel(inOut: Int): Int = if (inOut == 0) inChannel else outChannel
    }

    /** Packs 0..1 floats into an ARGB long (the track gradient colors). */
    private fun argb(r: Float, g: Float, b: Float): Long {
        fun c(v: Float) = (v.coerceIn(0f, 1f) * 255).toInt().toLong()
        return (0xFFL shl 24) or (c(r) shl 16) or (c(g) shl 8) or c(b)
    }

    private fun stops(vararg stops: Pair<Float, Triple<Float, Float, Float>>) =
        stops.map { (p, rgb) -> p to argb(rgb.first, rgb.second, rgb.third) }

    // blend_gui.c's _gradient_* tables (NEUTRAL_GRAY = 0.5)
    private val GRADIENT_GRAY = stops(
        0.0f to Triple(0f, 0f, 0f), 0.125f to Triple(0.0625f, 0.0625f, 0.0625f),
        0.25f to Triple(0.125f, 0.125f, 0.125f), 0.5f to Triple(0.25f, 0.25f, 0.25f),
        1.0f to Triple(0.5f, 0.5f, 0.5f),
    )
    private val GRADIENT_A = stops(
        0.000f to Triple(0.0112790f, 0.7500000f, 0.5609999f), 0.250f to Triple(0.2888855f, 0.7500000f, 0.6318934f),
        0.375f to Triple(0.4872486f, 0.7500000f, 0.6825501f), 0.500f to Triple(0.7500000f, 0.7499399f, 0.7496052f),
        0.625f to Triple(0.7500000f, 0.5054633f, 0.5676756f), 0.750f to Triple(0.7500000f, 0.3423850f, 0.4463195f),
        1.000f to Triple(0.7500000f, 0.1399815f, 0.2956989f),
    )
    private val GRADIENT_B = stops(
        0.000f to Triple(0.0162050f, 0.1968228f, 0.7500000f), 0.250f to Triple(0.2027354f, 0.3168822f, 0.7500000f),
        0.375f to Triple(0.3645722f, 0.4210476f, 0.7500000f), 0.500f to Triple(0.6167146f, 0.5833379f, 0.7500000f),
        0.625f to Triple(0.7500000f, 0.6172369f, 0.5412091f), 0.750f to Triple(0.7500000f, 0.5590797f, 0.3071980f),
        1.000f to Triple(0.7500000f, 0.4963975f, 0.0549797f),
    )
    private val GRADIENT_RED = stops(
        0.000f to Triple(0f, 0f, 0f), 0.125f to Triple(0.09375f, 0f, 0f), 0.250f to Triple(0.1875f, 0f, 0f),
        0.500f to Triple(0.375f, 0f, 0f), 1.000f to Triple(0.75f, 0f, 0f),
    )
    private val GRADIENT_GREEN = stops(
        0.000f to Triple(0f, 0f, 0f), 0.125f to Triple(0f, 0.09375f, 0f), 0.250f to Triple(0f, 0.1875f, 0f),
        0.500f to Triple(0f, 0.375f, 0f), 1.000f to Triple(0f, 0.75f, 0f),
    )
    private val GRADIENT_BLUE = stops(
        0.000f to Triple(0f, 0f, 0f), 0.125f to Triple(0f, 0f, 0.09375f), 0.250f to Triple(0f, 0f, 0.1875f),
        0.500f to Triple(0f, 0f, 0.375f), 1.000f to Triple(0f, 0f, 0.75f),
    )
    private val GRADIENT_CHROMA = stops(
        0.000f to Triple(0.5f, 0.5f, 0.5f), 0.125f to Triple(0.5f, 0.4375f, 0.5f), 0.250f to Triple(0.5f, 0.375f, 0.5f),
        0.500f to Triple(0.5f, 0.25f, 0.5f), 1.000f to Triple(0.5f, 0f, 0.5f),
    )
    private val GRADIENT_LCH_HUE = stops(
        0.000f to Triple(0.75f, 0.2200405f, 0.4480174f), 0.104f to Triple(0.75f, 0.2475123f, 0.2488547f),
        0.200f to Triple(0.75f, 0.3921083f, 0.2017670f), 0.295f to Triple(0.75f, 0.7440329f, 0.3011876f),
        0.377f to Triple(0.3813996f, 0.75f, 0.3799668f), 0.503f to Triple(0.0747526f, 0.75f, 0.7489037f),
        0.650f to Triple(0.0282981f, 0.3736209f, 0.75f), 0.803f to Triple(0.2583821f, 0.2591069f, 0.75f),
        0.928f to Triple(0.75f, 0.2788102f, 0.7492077f), 1.000f to Triple(0.75f, 0.2200405f, 0.4480174f),
    )
    private val GRADIENT_HSL_HUE = stops(
        0.000f to Triple(0.75f, 0.25f, 0.25f), 0.167f to Triple(0.75f, 0.75f, 0.25f), 0.333f to Triple(0.25f, 0.75f, 0.25f),
        0.500f to Triple(0.25f, 0.75f, 0.75f), 0.667f to Triple(0.25f, 0.25f, 0.75f), 0.833f to Triple(0.75f, 0.25f, 0.75f),
        1.000f to Triple(0.75f, 0.25f, 0.25f),
    )
    private val GRADIENT_JZCZHZ_HUE = stops(
        0.000f to Triple(0.75f, 0.1946971f, 0.3697612f), 0.082f to Triple(0.75f, 0.2278141f, 0.2291548f),
        0.150f to Triple(0.75f, 0.3132381f, 0.1653960f), 0.275f to Triple(0.7483232f, 0.75f, 0.1939316f),
        0.378f to Triple(0.2642865f, 0.75f, 0.2642768f), 0.570f to Triple(0.0233180f, 0.7493543f, 0.75f),
        0.650f to Triple(0.1119025f, 0.5116763f, 0.75f), 0.762f to Triple(0.3331225f, 0.3337235f, 0.75f),
        0.883f to Triple(0.7464700f, 0.2754816f, 0.75f), 1.000f to Triple(0.75f, 0.1946971f, 0.3697612f),
    )

    private val LAB = listOf(
        Channel("L", "lightness", 0, 4, boostEnabled = true, boostOffset = 0f, gradient = GRADIENT_GRAY, displayChannel = DISP_L),
        Channel("a", "green/red", 1, 5, boostEnabled = true, boostOffset = 0f, gradient = GRADIENT_A, displayChannel = DISP_a),
        Channel("b", "blue/yellow", 2, 6, boostEnabled = true, boostOffset = 0f, gradient = GRADIENT_B, displayChannel = DISP_b),
        Channel("C", "saturation", 8, 12, boostEnabled = true, boostOffset = 0f, gradient = GRADIENT_CHROMA, displayChannel = DISP_LCH_C),
        Channel("h", "hue", 9, 13, boostEnabled = false, boostOffset = 0f, gradient = GRADIENT_LCH_HUE, displayChannel = DISP_LCH_h),
    )
    private val RGB = listOf(
        Channel("g", "gray", 0, 4, boostEnabled = true, boostOffset = 0f, gradient = GRADIENT_GRAY, displayChannel = DISP_GRAY),
        Channel("R", "red", 1, 5, boostEnabled = true, boostOffset = 0f, gradient = GRADIENT_RED, displayChannel = DISP_R),
        Channel("G", "green", 2, 6, boostEnabled = true, boostOffset = 0f, gradient = GRADIENT_GREEN, displayChannel = DISP_G),
        Channel("B", "blue", 3, 7, boostEnabled = true, boostOffset = 0f, gradient = GRADIENT_BLUE, displayChannel = DISP_B),
        Channel("H", "hue", 8, 12, boostEnabled = false, boostOffset = 0f, gradient = GRADIENT_HSL_HUE, displayChannel = DISP_HSL_H),
        Channel("S", "chroma", 9, 13, boostEnabled = false, boostOffset = 0f, gradient = GRADIENT_CHROMA, displayChannel = DISP_HSL_S),
        Channel("L", "luminance", 10, 14, boostEnabled = false, boostOffset = 0f, gradient = GRADIENT_GRAY, displayChannel = DISP_HSL_l),
    )
    private val RGB_SCENE = listOf(
        Channel("g", "gray", 0, 4, boostEnabled = true, boostOffset = 0f, gradient = GRADIENT_GRAY, displayChannel = DISP_GRAY),
        Channel("R", "red", 1, 5, boostEnabled = true, boostOffset = 0f, gradient = GRADIENT_RED, displayChannel = DISP_R),
        Channel("G", "green", 2, 6, boostEnabled = true, boostOffset = 0f, gradient = GRADIENT_GREEN, displayChannel = DISP_G),
        Channel("B", "blue", 3, 7, boostEnabled = true, boostOffset = 0f, gradient = GRADIENT_BLUE, displayChannel = DISP_B),
        Channel("Jz", "luminance", 8, 12, boostEnabled = true, boostOffset = JZ_CZ_BOOST_OFFSET, gradient = GRADIENT_GRAY, displayChannel = DISP_Jz),
        Channel("Cz", "chroma", 9, 13, boostEnabled = true, boostOffset = JZ_CZ_BOOST_OFFSET, gradient = GRADIENT_CHROMA, displayChannel = DISP_Cz),
        Channel("hz", "hue", 10, 14, boostEnabled = false, boostOffset = 0f, gradient = GRADIENT_JZCZHZ_HUE, displayChannel = DISP_hz),
    )

    /** The channel tabs of a [blendCst] (blend_gui.c's `dt_iop_gui_update_blendif`); empty for RAW/NONE, where blendif is unsupported. */
    fun channelsFor(blendCst: Int): List<Channel> = when (blendCst) {
        BlendColorspace.LAB -> LAB
        BlendColorspace.RGB_DISPLAY -> RGB
        BlendColorspace.RGB_SCENE -> RGB_SCENE
        else -> emptyList()
    }

    /** The default `blendif` bitmask of a colorspace (its `*_MASK`); 0 when blendif is unsupported. */
    fun defaultMask(blendCst: Int): Int = when (blendCst) {
        BlendColorspace.LAB -> LAB_MASK
        BlendColorspace.RGB_DISPLAY, BlendColorspace.RGB_SCENE -> RGB_MASK
        else -> 0
    }

    /** darktable's default ramp of one channel (`_default_blendop_params.blendif_parameters`: 0, 0, 1, 1 = blend fully). */
    val DEFAULT_RAMP = floatArrayOf(0f, 0f, 1f, 1f)

    // dt_dev_pixelpipe_display_mask_t bits (pixelpipe.h:70-90), as used by blend_gui.c's channel tables
    const val DISPLAY_MASK = 1 shl 0
    const val DISPLAY_CHANNEL = 1 shl 1
    const val DISPLAY_OUTPUT = 1 shl 2
    const val DISP_L = 1 shl 3
    const val DISP_a = 2 shl 3
    const val DISP_b = 3 shl 3
    const val DISP_R = 4 shl 3
    const val DISP_G = 5 shl 3
    const val DISP_B = 6 shl 3
    const val DISP_GRAY = 7 shl 3
    const val DISP_LCH_C = 8 shl 3
    const val DISP_LCH_h = 9 shl 3
    const val DISP_HSL_H = 10 shl 3
    const val DISP_HSL_S = 11 shl 3
    const val DISP_HSL_l = 12 shl 3
    const val DISP_Jz = 13 shl 3
    const val DISP_Cz = 14 shl 3
    const val DISP_hz = 15 shl 3

    // desktop's widget ranges (blend_gui.c): ramp points 0..1, boost factor 0..18 EV hard (soft 0..3)
    const val PARAM_MIN = 0f
    const val PARAM_MAX = 1f
    const val BOOST_MIN = 0f
    const val BOOST_MAX = 18f
}

/** One point of a drawn form; each subclass encodes to darktable's point struct (little-endian). */
sealed class MaskPoint {
    abstract val shape: Int
    abstract fun encode(): ByteArray

    protected fun buffer(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
}

/** `dt_masks_point_circle_t` (`masks.h:157-161`): 16 bytes. */
data class CirclePoint(
    val centerX: Float, val centerY: Float, val radius: Float, val border: Float,
) : MaskPoint() {
    override val shape = MaskType.CIRCLE
    override fun encode() = buffer(16).putFloat(centerX).putFloat(centerY).putFloat(radius).putFloat(border).array()
}

/** `dt_masks_point_ellipse_t` (`masks.h:164-170`): 28 bytes. */
data class EllipsePoint(
    val centerX: Float, val centerY: Float, val radiusX: Float, val radiusY: Float,
    val rotation: Float, val border: Float, val flags: Int,
) : MaskPoint() {
    override val shape = MaskType.ELLIPSE
    override fun encode() = buffer(28)
        .putFloat(centerX).putFloat(centerY).putFloat(radiusX).putFloat(radiusY)
        .putFloat(rotation).putFloat(border).putInt(flags).array()
}

/** `dt_masks_point_path_t` (`masks.h:178-184`): 36 bytes per corner. */
data class PathPoint(
    val cornerX: Float, val cornerY: Float,
    val ctrl1X: Float, val ctrl1Y: Float, val ctrl2X: Float, val ctrl2Y: Float,
    val borderX: Float, val borderY: Float, val state: Int,
) : MaskPoint() {
    override val shape = MaskType.PATH
    override fun encode() = buffer(36)
        .putFloat(cornerX).putFloat(cornerY).putFloat(ctrl1X).putFloat(ctrl1Y)
        .putFloat(ctrl2X).putFloat(ctrl2Y).putFloat(borderX).putFloat(borderY).putInt(state).array()
}

/** `dt_masks_point_brush_t` (`masks.h:187-194`): 44 bytes per stroke point. */
data class BrushPoint(
    val cornerX: Float, val cornerY: Float,
    val ctrl1X: Float, val ctrl1Y: Float, val ctrl2X: Float, val ctrl2Y: Float,
    val borderX: Float, val borderY: Float, val density: Float, val hardness: Float, val state: Int,
) : MaskPoint() {
    override val shape = MaskType.BRUSH
    override fun encode() = buffer(44)
        .putFloat(cornerX).putFloat(cornerY).putFloat(ctrl1X).putFloat(ctrl1Y)
        .putFloat(ctrl2X).putFloat(ctrl2Y).putFloat(borderX).putFloat(borderY)
        .putFloat(density).putFloat(hardness).putInt(state).array()
}

/** `dt_masks_point_gradient_t` (`masks.h:197-203`): one anchor, 28 bytes. */
data class GradientPoint(
    val anchorX: Float, val anchorY: Float, val rotation: Float, val compression: Float,
    val steepness: Float, val curvature: Float, val state: Int,
) : MaskPoint() {
    override val shape = MaskType.GRADIENT
    override fun encode() = buffer(28)
        .putFloat(anchorX).putFloat(anchorY).putFloat(rotation).putFloat(compression)
        .putFloat(steepness).putFloat(curvature).putInt(state).array()
}

/** `dt_masks_point_group_t` (`masks.h:206-211`): one child reference of a group, 16 bytes. */
data class GroupPoint(
    val formId: Int, val parentId: Int, val state: Int, val opacity: Float,
) : MaskPoint() {
    override val shape = MaskType.GROUP
    override fun encode() = buffer(16).putInt(formId).putInt(parentId).putInt(state).putFloat(opacity).array()
}

/** Decodes/encodes the point blob of a form (`mask_points`), whose layout is the shape's point struct. */
object MaskPoints {
    /** Decodes [blob] into points of [shape]; [blob] must be exactly `nb * pointStructSize(shape)` bytes. */
    fun decode(shape: Int, blob: ByteArray, nb: Int): List<MaskPoint> {
        val size = MaskType.pointStructSize(shape)
        if (size == 0) return emptyList()
        if (blob.size != nb * size) {
            throw XmpFormatException("mask point blob is ${blob.size} bytes, expected ${nb * size} for $nb point(s) of shape $shape")
        }
        return (0 until nb).map { i -> decodeOne(shape, blob, i * size) }
    }

    private fun decodeOne(shape: Int, blob: ByteArray, offset: Int): MaskPoint {
        // absolute gets on the full blob: slice-relative buffers are error-prone across JDKs
        val b = ByteBuffer.wrap(blob).order(ByteOrder.LITTLE_ENDIAN)
        return when (shape) {
            MaskType.CIRCLE -> CirclePoint(
                b.getFloat(offset + 0), b.getFloat(offset + 4), b.getFloat(offset + 8), b.getFloat(offset + 12),
            )
            MaskType.ELLIPSE -> EllipsePoint(
                b.getFloat(offset + 0), b.getFloat(offset + 4), b.getFloat(offset + 8), b.getFloat(offset + 12),
                b.getFloat(offset + 16), b.getFloat(offset + 20), b.getInt(offset + 24),
            )
            MaskType.PATH -> PathPoint(
                b.getFloat(offset + 0), b.getFloat(offset + 4), b.getFloat(offset + 8), b.getFloat(offset + 12),
                b.getFloat(offset + 16), b.getFloat(offset + 20), b.getFloat(offset + 24), b.getFloat(offset + 28),
                b.getInt(offset + 32),
            )
            MaskType.BRUSH -> BrushPoint(
                b.getFloat(offset + 0), b.getFloat(offset + 4), b.getFloat(offset + 8), b.getFloat(offset + 12),
                b.getFloat(offset + 16), b.getFloat(offset + 20), b.getFloat(offset + 24), b.getFloat(offset + 28),
                b.getFloat(offset + 32), b.getFloat(offset + 36), b.getInt(offset + 40),
            )
            MaskType.GRADIENT -> GradientPoint(
                b.getFloat(offset + 0), b.getFloat(offset + 4), b.getFloat(offset + 8), b.getFloat(offset + 12),
                b.getFloat(offset + 16), b.getFloat(offset + 20), b.getInt(offset + 24),
            )
            MaskType.GROUP -> GroupPoint(
                b.getInt(offset + 0), b.getInt(offset + 4), b.getInt(offset + 8), b.getFloat(offset + 12),
            )
            else -> throw XmpFormatException("unknown mask shape $shape")
        }
    }

    fun encode(points: List<MaskPoint>): ByteArray {
        val out = ByteArray(points.sumOf { it.encode().size })
        var pos = 0
        for (p in points) {
            val e = p.encode()
            System.arraycopy(e, 0, out, pos, e.size)
            pos += e.size
        }
        return out
    }
}

/**
 * One `darktable:masks_history` row: a drawn form as darktable serializes it (`exif.cc:4734-4770`).
 * [pointsBlob] is the decoded `mask_points` payload; [points] the typed view (empty for unknown shapes).
 */
class MaskForm(
    val num: Int,
    val formid: Int,
    val type: Int,
    val name: String,
    val version: Int,
    val source: FloatArray,
    val pointsBlob: ByteArray,
    val nb: Int,
) {
    val shape: Int get() = MaskType.shapeOf(type)
    val points: List<MaskPoint> =
        if (MaskType.pointStructSize(shape) > 0) MaskPoints.decode(shape, pointsBlob, nb) else emptyList()

    init {
        require(source.size == 2) { "mask source must be 2 floats" }
    }

    /** A copy with defensive copies of the mutable arrays (the form is otherwise immutable). */
    fun copy() = MaskForm(num, formid, type, name, version, source.copyOf(), pointsBlob.copyOf(), nb)

    companion object {
        /** darktable's `DEVELOP_MASKS_VERSION` (`src/develop/masks.h:33`). */
        const val VERSION = 6

        fun parse(entry: Element): MaskForm {
            val dt = XmpCanonical.DT_NS
            fun attr(local: String): String? = entry.getAttributeNS(dt, local).ifEmpty { null }
            val type = attr("mask_type")?.toIntOrNull() ?: MaskType.NONE
            val pointsBlob = XmpCanonical.decodeBlob(attr("mask_points") ?: "")
            val size = MaskType.pointStructSize(MaskType.shapeOf(type))
            val nb = attr("mask_nb")?.toIntOrNull()
                ?: if (size > 0) pointsBlob.size / size else 0
            val srcBlob = XmpCanonical.decodeBlob(attr("mask_src") ?: "")
            if (srcBlob.size != 8) throw XmpFormatException("mask_src must decode to 2 floats")
            val src = ByteBuffer.wrap(srcBlob).order(ByteOrder.LITTLE_ENDIAN)
            return MaskForm(
                num = attr("mask_num")?.toIntOrNull() ?: -1,
                formid = attr("mask_id")?.toIntOrNull() ?: -1,
                type = type,
                name = attr("mask_name") ?: "",
                version = attr("mask_version")?.toIntOrNull() ?: 0,
                source = floatArrayOf(src.getFloat(0), src.getFloat(4)),
                pointsBlob = pointsBlob,
                nb = nb,
            )
        }
    }
}

/**
 * `dt_develop_blend_params_t` at `DEVELOP_BLEND_VERSION` 14 (`src/develop/blend.h:180-222`):
 * 420 bytes, little-endian, the `blendop_params` blob of a history item. The fields are mutable
 * views over the backing bytes; [copy] clones.
 */
class BlendParams private constructor(private val bytes: ByteArray) {
    private fun buf() = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

    var maskMode: Int
        get() = buf().getInt(0)
        set(value) { buf().putInt(0, value) }
    var blendCst: Int
        get() = buf().getInt(4)
        set(value) { buf().putInt(4, value) }
    var blendMode: Int
        get() = buf().getInt(8)
        set(value) { buf().putInt(8, value) }
    var blendParameter: Float
        get() = buf().getFloat(12)
        set(value) { buf().putFloat(12, value) }
    var opacity: Float
        get() = buf().getFloat(16)
        set(value) { buf().putFloat(16, value) }
    var maskCombine: Int
        get() = buf().getInt(20)
        set(value) { buf().putInt(20, value) }
    var maskId: Int
        get() = buf().getInt(24)
        set(value) { buf().putInt(24, value) }
    var blendif: Int
        get() = buf().getInt(28)
        set(value) { buf().putInt(28, value) }
    var featheringRadius: Float
        get() = buf().getFloat(32)
        set(value) { buf().putFloat(32, value) }
    var featheringGuide: Int
        get() = buf().getInt(36)
        set(value) { buf().putInt(36, value) }
    var blurRadius: Float
        get() = buf().getFloat(40)
        set(value) { buf().putFloat(40, value) }
    var contrast: Float
        get() = buf().getFloat(44)
        set(value) { buf().putFloat(44, value) }
    var brightness: Float
        get() = buf().getFloat(48)
        set(value) { buf().putFloat(48, value) }
    var details: Float
        get() = buf().getFloat(52)
        set(value) { buf().putFloat(52, value) }
    var featherVersion: Int
        get() = buf().getInt(56)
        set(value) { buf().putInt(56, value) }

    /** `blendif_parameters[4 * DEVELOP_BLENDIF_SIZE]`, 64 floats at offset 68: channel `c`, slot `i` at `68 + (c * 4 + i) * 4`. */
    val blendifParameters: FloatArray
        get() = FloatArray(4 * Blendif.SIZE) { buf().getFloat(68 + it * 4) }

    /** The ramp point [slot] (0..3) of [channel] (0..14): a ramp x-position in 0..1 (blend.c `_blendif_compute_factor`). */
    fun blendifParam(channel: Int, slot: Int): Float {
        require(channel in 0 until Blendif.SIZE && slot in 0..3)
        return buf().getFloat(68 + (channel * 4 + slot) * 4)
    }

    /** Sets the ramp point [slot] of [channel], coerced into 0..1 like the GUI's gradient slider. */
    fun setBlendifParam(channel: Int, slot: Int, value: Float) {
        require(channel in 0 until Blendif.SIZE && slot in 0..3)
        buf().putFloat(68 + (channel * 4 + slot) * 4, value.coerceIn(Blendif.PARAM_MIN, Blendif.PARAM_MAX))
    }

    /** `blendif_boost_factors[DEVELOP_BLENDIF_SIZE]`, 16 floats at offset 324. */
    val blendifBoostFactors: FloatArray
        get() = FloatArray(Blendif.SIZE) { buf().getFloat(324 + it * 4) }

    /** The stored boost factor of [channel] (EV; the kernel applies `exp2f`, blend.c:184-190). */
    fun boostFactor(channel: Int): Float {
        require(channel in 0 until Blendif.SIZE)
        return buf().getFloat(324 + channel * 4)
    }

    fun setBoostFactor(channel: Int, ev: Float) {
        require(channel in 0 until Blendif.SIZE)
        buf().putFloat(324 + channel * 4, ev)
    }

    /** `raster_mask_source`, `char[20]` at offset 388, zero-terminated UTF-8. */
    val rasterMaskSource: String
        get() {
            var end = 388 + 20
            for (i in 388 until end) if (bytes[i] == 0.toByte()) { end = i; break }
            return bytes.decodeToString(388, end)
        }

    /** Writes `raster_mask_source` (blend_gui.c memcpy's the source module's op): zero-terminated within the 20 bytes, like dt_strlcpy_to_fixed. */
    fun setRasterMaskSource(value: String) {
        val b = value.take(19).toByteArray(Charsets.UTF_8).copyOf(20)
        System.arraycopy(b, 0, bytes, 388, 20)
    }
    var rasterMaskInstance: Int
        get() = buf().getInt(408)
        set(value) { buf().putInt(408, value) }
    var rasterMaskId: Int
        get() = buf().getInt(412)
        set(value) { buf().putInt(412, value) }
    var rasterMaskInvert: Int
        get() = buf().getInt(416)
        set(value) { buf().putInt(416, value) }

    val drawn: Boolean get() = maskMode and MaskMode.MASK != 0
    val parametric: Boolean get() = maskMode and MaskMode.CONDITIONAL != 0
    val raster: Boolean get() = maskMode and MaskMode.RASTER != 0

    fun copy(): BlendParams = BlendParams(bytes.copyOf())
    fun toByteArray(): ByteArray = bytes.copyOf()

    /** Overwrites these params with [other]'s bytes (an editor undo); the sizes must match. */
    fun restoreFrom(other: ByteArray) {
        require(other.size == bytes.size) { "blend params size mismatch" }
        other.copyInto(bytes)
    }

    companion object {
        const val SIZE = 420
        const val VERSION = 14

        /** Parses the `blendop_params` blob; requires the pinned 5.6.2 layout (420 bytes). */
        fun parse(bytes: ByteArray): BlendParams {
            if (bytes.size != SIZE) {
                throw XmpFormatException("blendop_params must be $SIZE bytes at version $VERSION, got ${bytes.size}")
            }
            return BlendParams(bytes.copyOf())
        }
    }
}

/** One child of a module's mask group: the group point plus the referenced form. */
class GroupChild(val point: GroupPoint, val form: MaskForm?)

/**
 * The mask state of one module instance's active history item: its blend params and, when
 * `blend.maskId` points at a group form, the group's children. Resolved like darktable does on
 * load (`dt_masks_read_masks_history`, `src/develop/masks/masks.c:921`): only rows with
 * `mask_num < history_end` count, and of those the ones with the highest `mask_num` are the
 * current snapshot of all forms (each mask write snapshots the full form list).
 */
class MaskState(
    val blend: BlendParams?,
    val group: MaskForm?,
    val children: List<GroupChild>,
) {
    val drawn: Boolean get() = blend != null && blend.drawn && group != null
    val parametric: Boolean get() = blend != null && blend.parametric
    val raster: Boolean get() = blend != null && blend.raster
}

/** Sidecar-level reading of `masks_history` and per-instance mask state (Roadmap_mask.md M0). */
object Masks {
    /** All `masks_history` rows in file order. */
    fun entries(document: Document): List<MaskForm> {
        val seq = childSeq(XmpCanonical.versionedDescription(document), "masks_history") ?: return emptyList()
        return elements(seq).map { MaskForm.parse(it) }
    }

    /** The current form snapshot: the rows with the highest `mask_num` below `history_end`. */
    fun effectiveForms(document: Document): List<MaskForm> {
        val description = XmpCanonical.versionedDescription(document)
        val end = historyEnd(description)
        val rows = entries(document).filter { it.num in 0 until end }
        val maxNum = rows.maxOfOrNull { it.num } ?: return emptyList()
        return rows.filter { it.num == maxNum }
    }

    /** [maskState] on raw sidecar bytes. */
    fun maskState(sidecar: ByteArray, operation: String, priority: Int): MaskState? =
        maskState(XmpCanonical.parse(sidecar), operation, priority)

    /**
     * The mask state of the last active history item of (operation, priority), like
     * [SidecarModules.instanceState] resolves the instance; `null` when the instance has no active
     * item. The group is looked up by `blend.maskId` in [effectiveForms].
     */
    fun maskState(document: Document, operation: String, priority: Int): MaskState? =
        maskState(document, operation, priority, effectiveForms(document))

    /** [maskState] with a precomputed [forms] snapshot, e.g. the cached one of [EditSession.effectiveForms]. */
    fun maskState(document: Document, operation: String, priority: Int, forms: List<MaskForm>): MaskState? {
        val description = XmpCanonical.versionedDescription(document)
        val item = lastActiveItem(description, operation, priority) ?: return null
        val dt = XmpCanonical.DT_NS
        val blend = item.getAttributeNS(dt, "blendop_params").ifEmpty { null }?.let { blob ->
            BlendParams.parse(XmpCanonical.decodeBlob(blob))
        }
        val group = blend?.let { b -> forms.firstOrNull { it.formid == b.maskId && it.shape == MaskType.GROUP } }
        val children = group?.points.orEmpty().map { point ->
            GroupChild(point as GroupPoint, forms.firstOrNull { it.formid == point.formId })
        }
        return MaskState(blend, group, children)
    }

    /** The sidecar's `history_end` (the active item count); all items when absent. */
    private fun historyEnd(description: Element): Int {
        val dt = XmpCanonical.DT_NS
        val seq = childSeq(description, "history")
        return description.getAttributeNS(dt, "history_end").toIntOrNull()
            ?: (seq?.let { elements(it).size } ?: 0)
    }

    /** The last item within `history_end` for (operation, priority), like [SidecarModules.instanceState]. */
    private fun lastActiveItem(description: Element, operation: String, priority: Int): Element? {
        val dt = XmpCanonical.DT_NS
        val seq = childSeq(description, "history") ?: return null
        val end = description.getAttributeNS(dt, "history_end").toIntOrNull() ?: elements(seq).size
        return elements(seq).take(end).lastOrNull {
            it.getAttributeNS(dt, "operation") == operation && it.getAttributeNS(dt, "multi_priority").toIntOrNull() == priority
        }
    }

    /**
     * The wire format of a mask edit's form list (Roadmap_mask.md M1/M2): the complete form list
     * after the edit, as the engine will snapshot it. Little-endian:
     * `u32 version (=1)`, `u32 count`, then per form `i32 formid`, `i32 type`, `char[128] name`
     * (UTF-8, zero-padded), `i32 version`, `f32 source[2]`, `i32 nb`, `u8 points[nb * pointStructSize]`.
     * The history num is not part of the TLV; the engine assigns it (the new item's num).
     */
    const val TLV_VERSION = 1
    const val MAX_FORMS = 1024
    const val MAX_TLV_BYTES = 1024 * 1024

    fun encodeForms(forms: List<MaskForm>): ByteArray {
        require(forms.size <= MAX_FORMS) { "too many mask forms" }
        val points = forms.map { it.pointsBlob }
        val size = 8 + forms.sumOf { 152 + it.pointsBlob.size }
        require(size <= MAX_TLV_BYTES) { "mask forms TLV too large" }
        val out = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        out.putInt(TLV_VERSION).putInt(forms.size)
        for ((form, blob) in forms.zip(points)) {
            out.putInt(form.formid).putInt(form.type)
            val name = form.name.toByteArray(Charsets.UTF_8).copyOf(128)
            out.put(name)
            out.putInt(form.version).putFloat(form.source[0]).putFloat(form.source[1]).putInt(form.nb)
            out.put(blob)
        }
        return out.array()
    }

    /** Decodes [encodeForms] output; every byte must be consumed and form ids must be unique and valid. */
    fun decodeForms(bytes: ByteArray): List<MaskForm> {
        if (bytes.size < 8 || bytes.size > MAX_TLV_BYTES) throw XmpFormatException("invalid mask forms TLV size")
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (b.getInt(0) != TLV_VERSION) throw XmpFormatException("unsupported mask forms TLV version")
        val count = b.getInt(4)
        if (count < 0 || count > MAX_FORMS) throw XmpFormatException("invalid mask forms count")
        var pos = 8
        val forms = ArrayList<MaskForm>(count)
        repeat(count) {
            if (pos + 152 > bytes.size) throw XmpFormatException("truncated mask form header")
            val formid = b.getInt(pos)
            val type = b.getInt(pos + 4)
            val nameBytes = bytes.copyOfRange(pos + 8, pos + 136)
            val name = nameBytes.decodeToString(0, nameBytes.indexOfFirst { it == 0.toByte() }.let { if (it < 0) 128 else it })
            val version = b.getInt(pos + 136)
            val source = floatArrayOf(b.getFloat(pos + 140), b.getFloat(pos + 144))
            val nb = b.getInt(pos + 148)
            val pointSize = MaskType.pointStructSize(MaskType.shapeOf(type))
            val blobSize = nb * pointSize
            if (nb < 0 || blobSize < 0 || pos + 152 + blobSize > bytes.size) {
                throw XmpFormatException("truncated mask form points")
            }
            val blob = bytes.copyOfRange(pos + 152, pos + 152 + blobSize)
            pos += 152 + blobSize
            forms += MaskForm(num = -1, formid = formid, type = type, name = name, version = version, source = source, pointsBlob = blob, nb = nb)
        }
        if (pos != bytes.size) throw XmpFormatException("trailing bytes in mask forms TLV")
        val ids = forms.map { it.formid }
        if (ids.any { it <= 0 } || ids.distinct().size != ids.size) throw XmpFormatException("invalid or duplicate mask form id")
        return forms
    }

    /** Two form lists are the same when every form matches field by field, including the point blob. */
    fun formsEqual(a: List<MaskForm>?, b: List<MaskForm>?): Boolean {
        if (a == null || b == null) return a == null && b == null
        if (a.size != b.size) return false
        return a.zip(b).all { (x, y) ->
            x.formid == y.formid && x.type == y.type && x.name == y.name && x.version == y.version &&
                x.source.contentEquals(y.source) && x.nb == y.nb && x.pointsBlob.contentEquals(y.pointsBlob)
        }
    }

    /**
     * The editable operations whose module has `IOP_FLAGS_SUPPORTS_BLENDING` in the pinned 5.6.2 fork
     * (dumped from the iop source directory, intersected with [droidtable.engine.EngineProtocol.EDITABLE_OPERATIONS];
     * the module's op name is its source file's base name). Only these can carry a mask; the UI hides
     * the mask button for the others. Note: temperature, flip, crop, ashift, lens, cacorrect, enlargecanvas and
     * borders are NOT in the set. retouch is in the set (it blends) but gets the dedicated retouch editor instead
     * of the generic mask button (IOP_FLAGS_NO_MASKS — see DarkroomModel).
     */
    val BLENDING_OPERATIONS = setOf(
        "exposure", "bilat", "sharpen", "channelmixerrgb", "colorbalancergb", "highlights", "vignette",
        "toneequal", "sigmoid", "primaries", "colorequal", "nlmeans", "hazeremoval", "hotpixels",
        "cacorrectrgb", "grain", "censorize", "blurs", "colorharmonizer", "retouch", "graduatednd", "agx", "filmicrgb",
        "atrous", "diffuse", "rgbcurve", "rgblevels", "bloom",
    )

    /** The `rdf:Seq` child of the description's `darktable:[localName]` element (as in [SidecarModules]). */
    private fun childSeq(description: Element, localName: String): Element? =
        description.getElementsByTagNameNS(XmpCanonical.RDF_NS, "Seq").let { seqs ->
            (0 until seqs.length).map { seqs.item(it) as Element }
                .firstOrNull { (it.parentNode as? Element)?.let { p -> p.namespaceURI == XmpCanonical.DT_NS && p.localName == localName } == true }
        }

    private fun elements(parent: Element): List<Element> {
        val out = mutableListOf<Element>()
        var node = parent.firstChild
        while (node != null) {
            if (node is Element) out += node
            node = node.nextSibling
        }
        return out
    }
}

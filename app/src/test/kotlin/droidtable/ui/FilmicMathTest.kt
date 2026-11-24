// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.ModuleLayouts
import droidtable.storage.ModuleLayouts.Field
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ln

class FilmicMathTest {
    private val L = ModuleLayouts

    private fun base(vararg overrides: Pair<Field, Float>): FilmicParams =
        FilmicParams.read { it.neutral }.also { p -> overrides.forEach { (f, v) -> p[f] = v } }

    /**
     * Golden values: filmicrgb.c lines 97-198 (enums, params and spline structs), 936-1027 (`filmic_spline`, the
     * desaturation curves) and 2726-3029 (`dt_iop_filmic_rgb_compute_spline`) of darktable 5.6.2 plus
     * gaussian_elimination.h's solver, compiled verbatim with droidtable-build\msys64\ucrt64\bin\gcc.exe and a harness
     * printing: contrast clamped, the five nodes (x y), `filmic_spline` at x = 0, 0.1, ..., 1 and
     * `filmic_desaturate_v1`/`_v2` at 0.3 (%.9g).
     */
    private val golden = mapOf(
        "default" to "0 0 0.110992022 0.666626453 0.655335307 0.666666687 0.655388892 0.66669184 0.65542239 1 1 0.110992022 0.124755003 0.166326746 0.234828174 0.3276425 0.440415263 0.567054391 0.699825287 0.832237005 0.947110653 1.00000286 0.598022819 0.598022819",
        "raw" to "0 0 0.12431597 0.540006399 0.51635319 0.626535654 0.669826627 0.660966814 0.730895877 1 1 0.12431597 0.116070047 0.122876965 0.17640087 0.287435502 0.445903987 0.622761488 0.799088478 0.938500404 0.997563362 1.00000381 0.792199671 0.862275481",
        "soft" to "0 0 0.376060307 0.611790895 0.599932253 0.666666687 0.668740332 0.798724532 0.834326029 1 0.974003732 0.376060307 0.276231259 0.249252424 0.280889422 0.356907845 0.463073373 0.585151732 0.71053654 0.835925579 0.946957111 0.974003792 0.661101341 0.661101341",
        "safe" to "0 0 0.110992022 0.591290832 0.49473685 0.666666687 0.655388892 0.713921487 0.756105244 1 1 0.110992044 0.121658504 0.138581693 0.167370379 0.220511466 0.325487554 0.513299048 0.726433694 0.901595533 0.972253382 1 0.686007023 0.686007023",
        "clamped" to "1 0 0.110992022 0.666615367 0.655335307 0.666666687 0.655388892 0.666698813 0.655422449 1 1 0.110992022 0.134680063 0.195387959 0.279781461 0.377459705 0.480955333 0.585734367 0.690484047 0.807324409 0.932579994 1.00000191 0.598035038 0.598035038",
        "v2" to "0 0 0.110992022 0.410056442 0.27047354 0.666666687 0.655388892 0.740056515 0.765473664 1 1 0.110992022 0.0816002265 0.0659187734 0.124830291 0.25540638 0.405388892 0.555388927 0.705388844 0.852767944 0.962358475 1.00000477 0.910060406 0.910060406",
        "v1" to "0 0 0.00999999978 0.446666658 0.325388849 0.666666687 0.655388892 0.776666701 0.820388973 1 1 0.00999999978 0.0123917283 0.04480955 0.127307981 0.256195486 0.405388892 0.555388927 0.705388844 0.855075836 0.969322205 1.00000381 0.868659496 0.868659496",
    )

    private val cases = mapOf(
        "default" to base(),
        "raw" to base(
            L.FM_BLACK_SOURCE to -7.65f, L.FM_WHITE_SOURCE to 4.56f, L.FM_OUTPUT_POWER to 4.2175f, L.FM_CONTRAST to 1.35f,
            L.FM_LATITUDE to 25f, L.FM_BALANCE to 12f, L.FM_SATURATION to 10f,
        ),
        "soft" to base(
            L.FM_SHADOWS to 1f, L.FM_HIGHLIGHTS to 1f, L.FM_LATITUDE to 40f, L.FM_BALANCE to -20f, L.FM_CUSTOM_GREY to 1f,
            L.FM_GREY_TARGET to 20f, L.FM_WHITE_TARGET to 90f, L.FM_BLACK_TARGET to 2f,
        ),
        "safe" to base(L.FM_SHADOWS to 2f, L.FM_HIGHLIGHTS to 2f, L.FM_CONTRAST to 1.6f, L.FM_LATITUDE to 30f),
        "clamped" to base(L.FM_CONTRAST to 0.2f),
        "v2" to base(L.FM_SPLINE_VERSION to 1f, L.FM_CONTRAST to 1.5f, L.FM_LATITUDE to 33f, L.FM_BALANCE to 10f),
        "v1" to base(L.FM_SPLINE_VERSION to 0f, L.FM_CONTRAST to 1.5f, L.FM_LATITUDE to 33f, L.FM_BLACK_TARGET to 1f),
    )

    private fun close(expected: Float, actual: Float, what: String) =
        assertEquals(what, expected, actual, 3e-5f * maxOf(1f, kotlin.math.abs(expected)))

    @Test
    fun splineCurveAndDesaturationMatchDesktopsC() {
        cases.forEach { (name, p) ->
            val g = golden.getValue(name).split(' ').map { it.toFloat() }
            val s = FilmicMath.spline(p)
            assertEquals("$name clamped", g[0] == 1f, s.contrastClamped)
            for (i in 0 until 5) {
                close(g[1 + 2 * i], s.x[i], "$name x$i")
                close(g[2 + 2 * i], s.y[i], "$name y$i")
            }
            for (i in 0..10) close(g[11 + i], FilmicMath.splineAt(i / 10f, s), "$name spline($i)")
            val sat = 2f * p[L.FM_SATURATION] / 100f + 1f
            val st = (s.latitudeMin / 3f).let { it * it }
            val ss = ((1f - s.latitudeMax) / 3f).let { it * it }
            close(g[22], FilmicMath.desaturate(0.3f, 0, st, ss, sat), "$name desat v1")
            close(g[23], FilmicMath.desaturate(0.3f, 1, st, ss, sat), "$name desat v2")
        }
    }

    @Test
    fun guiChangedCascadesFollowFilmicrgbC() {
        // dynamic range scaling 0 -> 20: ratio 0.2 scales black and white; auto hardness recomputes the power
        val p = base()
        p[L.FM_SECURITY] = 20f
        FilmicMath.changed(p, L.FM_SECURITY, 0f)
        assertEquals(-9.6f, p[L.FM_BLACK_SOURCE], 1e-5f)
        assertEquals(4.8f, p[L.FM_WHITE_SOURCE], 1e-5f)
        val expected = (ln(0.1845) / ln(9.6 / 14.4)).toFloat()
        assertEquals(expected, p[L.FM_OUTPUT_POWER], 1e-5f)
        assertEquals(expected, FilmicMath.outputPower(p), 0f)
        // a new middle gray shifts black and white by log2(prev / new)
        val q = base(L.FM_CUSTOM_GREY to 1f)
        q[L.FM_GREY_SOURCE] = 9.225f
        FilmicMath.changed(q, L.FM_GREY_SOURCE, 18.45f)
        assertEquals(-9f, q[L.FM_BLACK_SOURCE], 1e-5f)
        assertEquals(5f, q[L.FM_WHITE_SOURCE], 1e-5f)
        // without auto hardness the power stays
        val r = base(L.FM_AUTO_HARDNESS to 0f)
        r[L.FM_WHITE_SOURCE] = 6f
        FilmicMath.changed(r, L.FM_WHITE_SOURCE, 4f)
        assertEquals(4f, r[L.FM_OUTPUT_POWER], 0f)
        // the power clamps to the hardness slider's range
        val t = base(L.FM_BLACK_SOURCE to -0.2f, L.FM_WHITE_SOURCE to 16f)
        assertEquals(1f, FilmicMath.outputPower(t), 0f)
        // threshold and transition switch the reconstruction on
        val u = base()
        assertFalse(u.on(L.FM_ENABLE_RECONSTRUCTION))
        u[L.FM_FEATHER] = 2f
        FilmicMath.changed(u, L.FM_FEATHER, 3f)
        assertTrue(u.on(L.FM_ENABLE_RECONSTRUCTION))
    }

    @Test
    fun sensitivityAndLabelsFollowGuiChanged() {
        val p = base()
        assertFalse(FilmicMath.balanceEnabled(p, L.FM_BLOOM_VS_DETAILS))
        p[L.FM_ENABLE_RECONSTRUCTION] = 1f
        assertTrue(FilmicMath.balanceEnabled(p, L.FM_GREY_VS_COLOR))
        assertTrue(FilmicMath.balanceEnabled(p, L.FM_STRUCTURE_VS_TEXTURE))
        p[L.FM_BLOOM_VS_DETAILS] = -100f
        assertFalse(FilmicMath.balanceEnabled(p, L.FM_STRUCTURE_VS_TEXTURE))
        assertTrue(FilmicMath.balanceEnabled(p, L.FM_CONTRAST))
        assertEquals("highlights saturation mix", FilmicMath.saturationLabel(p))
        p[L.FM_VERSION] = 3f
        assertEquals("extreme luminance saturation", FilmicMath.saturationLabel(p))
        p[L.FM_VERSION] = 1f
        assertEquals("mid-tones saturation", FilmicMath.saturationLabel(p))
    }

    @Test
    fun pickersFollowColorPickerApply() {
        // stats: mean RGB, min RGB, max RGB, mean luminance
        val stats = floatArrayOf(0.2f, 0.3f, 0.4f, 0.01f, 0.02f, 0.03f, 1f, 2f, 3f, 0.25f)
        val black = base()
        FilmicMath.applyPick(black, FilmicMath.Picker.BLACK, stats)
        // max3(min) = 0.03: log2(0.03 / 0.1845)
        assertEquals((ln(0.03 / 0.1845) / ln(2.0)).toFloat(), black[L.FM_BLACK_SOURCE], 1e-5f)
        assertEquals(FilmicMath.outputPower(black), black[L.FM_OUTPUT_POWER], 0f)
        val white = base(L.FM_SECURITY to 10f)
        FilmicMath.applyPick(white, FilmicMath.Picker.WHITE, stats)
        assertEquals((ln(3 / 0.1845) / ln(2.0) * 1.1).toFloat(), white[L.FM_WHITE_SOURCE], 1e-4f)
        // gray: norm per preserve chrominance (power norm here) / 2, then black/white shift
        val grey = base(L.FM_CUSTOM_GREY to 1f)
        FilmicMath.applyPick(grey, FilmicMath.Picker.GREY, stats)
        val power = (0.008f + 0.027f + 0.064f) / (0.04f + 0.09f + 0.16f)
        assertEquals(100f * power / 2f, grey[L.FM_GREY_SOURCE], 1e-4f)
        val shift = (ln(18.45 / (100.0 * power / 2.0)) / ln(2.0)).toFloat()
        assertEquals(-8f - shift, grey[L.FM_BLACK_SOURCE], 1e-4f)
        assertEquals(4f + shift, grey[L.FM_WHITE_SOURCE], 1e-4f)
        // luminance norm uses the work-profile luminance; "no" falls back to it too
        assertEquals(0.25f, FilmicMath.pixelNorm(floatArrayOf(0.2f, 0.3f, 0.4f), 2, 0.25f), 0f)
        assertEquals(0.25f, FilmicMath.pixelNorm(floatArrayOf(0.2f, 0.3f, 0.4f), 0, 0.25f), 0f)
        assertEquals(1f, FilmicMath.pixelNorm(floatArrayOf(1f, 1f, 1f), 5, 0f), 1e-6f)
        // auto tune keeps the gray without custom gray, and clamps black/white into ±1..16 EV
        val tune = base()
        FilmicMath.applyPick(tune, FilmicMath.Picker.AUTO_TUNE, floatArrayOf(0f, 0f, 0f, 0.1f, 0.1f, 0.1f, 1e9f, 1e9f, 1e9f, 0f))
        assertEquals(18.45f, tune[L.FM_GREY_SOURCE], 0f)
        assertEquals(-1f, tune[L.FM_BLACK_SOURCE], 0f)
        assertEquals(16f, tune[L.FM_WHITE_SOURCE], 0f)
    }

    @Test
    fun graphViewsFollowTonecurveDraw() {
        val p = base(L.FM_LATITUDE to 25f)
        val s = FilmicMath.spline(p)
        val look = FilmicMath.toneCurve(p, s, FilmicMath.GraphView.LOOK)
        assertEquals(256, look.size)
        assertEquals(1f, look.last().x, 1e-6f)
        val lin = FilmicMath.toneCurve(p, s, FilmicMath.GraphView.BASECURVE)
        assertEquals(256, lin.size)
        // the gray node in the linear view sits at the scene gray (18.45 %) and the display gray (power applied)
        val nodes = FilmicMath.nodes(p, s, FilmicMath.GraphView.BASECURVE)
        assertEquals(0.1845f, nodes[2].x, 1e-4f)
        assertEquals(0.1845f, nodes[2].y, 1e-4f)
        assertTrue(FilmicMath.nodes(p, s, FilmicMath.GraphView.BASECURVE_LOG)[2].x < 1f)
        // v7 color science has no desaturation curve; v4 draws one
        assertTrue(FilmicMath.desaturationCurve(p, s, FilmicMath.GraphView.LOOK).isEmpty())
        p[L.FM_VERSION] = 1f
        assertEquals(256, FilmicMath.desaturationCurve(p, s, FilmicMath.GraphView.LOOK).size)
        assertEquals(listOf("-8.0", "+0.0", "+4.0", "0", "18", "100"), FilmicMath.axisLabels(p, FilmicMath.GraphView.LOOK, 1f))
        assertEquals("100 \u2192", FilmicMath.axisLabels(p, FilmicMath.GraphView.BASECURVE, 1.5f)[2])
        assertEquals(FilmicMath.GraphView.LOOK, FilmicMath.GraphView.RANGES.next())
        // ranges: display DR 12 EV at 100 % white, gray 1.4 EV under white
        val r = FilmicMath.ranges(p, s)
        assertEquals(12f, r.displayDr, 1e-6f)
        assertEquals((-ln(0.1845) / ln(2.0)).toFloat(), r.displayHlEv, 1e-5f)
        assertEquals(listOf(-8, -7, -6, -5, -4, -3, -2, -1, 0, 1, 2, 3), r.arrows.map { it.first })
        assertNull(r.arrows.first().second)
        assertEquals(0f, r.arrows.first { it.first == 0 }.second!!, 0.05f)
    }
}

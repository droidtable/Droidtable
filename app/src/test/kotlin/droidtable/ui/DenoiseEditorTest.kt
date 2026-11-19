// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.EditOutcome
import droidtable.storage.EditSession
import droidtable.storage.ModuleLayouts
import droidtable.storage.SidecarValidation
import droidtable.storage.SidecarValidator
import droidtable.storage.TestXmp
import droidtable.storage.openedOf
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DenoiseEditorTest {
    private fun defaults() = ModuleLayouts.defaultParams("denoiseprofile")!!

    private fun editor(params: ByteArray = defaults()) = DenoiseEditor("denoiseprofile", 0, params)

    private fun f(params: ByteArray, offset: Int) =
        ByteBuffer.wrap(params).order(ByteOrder.LITTLE_ENDIAN).getFloat(offset)

    private fun setInt(params: ByteArray, offset: Int, v: Int): ByteArray =
        ByteBuffer.wrap(params.copyOf()).order(ByteOrder.LITTLE_ENDIAN).putInt(offset, v).array()

    private fun setFloat(params: ByteArray, offset: Int, v: Float): ByteArray =
        ByteBuffer.wrap(params.copyOf()).order(ByteOrder.LITTLE_ENDIAN).putFloat(offset, v).array()

    private fun model() =
        DarkroomModel(EditSession(openedOf(TestXmp.build(items = listOf(TestXmp.exposureItem(0.5f)))), raw = true))

    @Test
    fun curveArraysSitAtThePinnedV12Offsets() {
        // x[6][7] at 60, y[6][7] at 228 (verified against the decoded denoiseprofile item of docs/IMG_8136.CR2.xmp)
        val d = defaults()
        assertEquals(0f, f(d, DenoiseEditor.X_OFFSET), 0f) // x[0][0]
        assertEquals(1f, f(d, DenoiseEditor.X_OFFSET + 6 * 4), 0f) // x[0][6] = 6/6
        assertEquals(0f, f(d, DenoiseEditor.X_OFFSET + 7 * 4), 0f) // x[1][0]
        assertEquals(0.5f, f(d, DenoiseEditor.Y_OFFSET), 0f) // y[0][0]
        assertEquals(0.5f, f(d, DenoiseEditor.Y_OFFSET + (5 * 7 + 6) * 4), 0f) // y[5][6]
        assertEquals(1, ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN).getInt(408)) // color mode Y0U0V0
    }

    @Test
    fun channelTabsFollowTheColorModeLikeDesktopsNotebooks() {
        val rgb = editor(setInt(defaults(), 408, DenoiseEditor.COLOR_RGB))
        assertEquals(listOf(DenoiseEditor.CH_ALL, DenoiseEditor.CH_R, DenoiseEditor.CH_G, DenoiseEditor.CH_B), rgb.channels())
        assertEquals(DenoiseEditor.CH_ALL, rgb.channel)
        rgb.selectChannel(DenoiseEditor.CH_B)
        assertEquals(DenoiseEditor.CH_B, rgb.channel)
        rgb.selectChannel(DenoiseEditor.CH_Y0) // not a tab in RGB mode: ignored
        assertEquals(DenoiseEditor.CH_B, rgb.channel)
        val y0u0v0 = editor() // default color mode Y0U0V0
        assertEquals(listOf(DenoiseEditor.CH_Y0, DenoiseEditor.CH_U0V0), y0u0v0.channels())
        assertEquals(DenoiseEditor.CH_Y0, y0u0v0.channel)
        y0u0v0.selectChannel(DenoiseEditor.CH_R) // not a tab in Y0U0V0 mode: ignored
        assertEquals(DenoiseEditor.CH_Y0, y0u0v0.channel)
    }

    @Test
    fun theBrushPaintsTheCurveWithDesktopsGaussianFalloff() {
        val e = editor()
        e.brushRadius = DenoiseEditor.BRUSH_DEFAULT // 1/14, desktop's gui_init mouse_radius
        // flat 0.5 curve: pressing at band 3's knot (x = 0.5, y = 0.5) picks the offset 0
        e.press(0.5f, 0.5f)
        e.drag(0.5f, 1f)
        e.release()
        // band 3 sits under the pointer: f = exp(0) = 1, y becomes the drag target 1
        assertEquals(1f, e.y(DenoiseEditor.CH_Y0, 3), 1e-6f)
        // band 2: dx = 1/6, f = exp(-(1/6)^2 / (1/14)^2) = exp(-196/36)
        val g = exp(-196.0 / 36.0).toFloat()
        assertEquals(0.5f + 0.5f * g, e.y(DenoiseEditor.CH_Y0, 2), 1e-5f)
        // the x knots are not moved (desktop 5.6.2 never edits them)
        assertEquals(0.5f, e.x(DenoiseEditor.CH_Y0, 3), 0f)
        // other channels untouched
        assertEquals(0.5f, e.y(DenoiseEditor.CH_U0V0, 3), 0f)
    }

    @Test
    fun doubleTapResetRestoresTheChannelsDefaults() {
        val e = editor()
        e.press(0.5f, 0.5f)
        e.drag(0.5f, 1f)
        e.release()
        assertFalse(e.isDefaultChannel(DenoiseEditor.CH_Y0))
        e.resetChannel()
        assertTrue(e.isDefaultChannel(DenoiseEditor.CH_Y0))
        assertEquals(0.5f, e.y(DenoiseEditor.CH_Y0, 3), 0f)
    }

    @Test
    fun catmullRomLutOfTheFlatDefaultCurveIsHalfEverywhere() {
        val lut = editor().curveLut(DenoiseEditor.CH_Y0)!!
        assertEquals(DenoiseEditor.CURVE_RES, lut.size)
        lut.forEach { assertEquals(0.5f, it, 1e-4f) }
    }

    @Test
    fun catmullRomLutMatchesTheHermiteSplineAndClampsToUnit() {
        // tilted curve on channel ALL: y[k] = k/6 over the default x knots k/6
        var params = defaults()
        for (k in 0 until DenoiseEditor.BANDS) {
            params = setFloat(params, DenoiseEditor.Y_OFFSET + k * 4, k / 6f)
        }
        val e = editor(params)
        val lut = e.curveLut(DenoiseEditor.CH_ALL)!!
        // the identity curve y = x reproduces the sampling abscissa: lut[i] = quantize(i/63) to desktop's
        // fixed-point output resolution (int(t * 65535 + 0.5) / 65536); at i = 31: 32247/65536
        assertEquals(32247 / 65536f, lut[31], 1e-6f)
        assertEquals(0f, lut[0], 1e-6f)
        assertEquals(65535 / 65536f, lut[lut.size - 1], 1e-6f)
        lut.forEachIndexed { i, v -> if (i > 0) assertTrue("not monotonic at $i", v >= lut[i - 1] - 1e-6f) }
        // clamped to [0, 1] through desktop's fixed-point output resolution
        params = setFloat(params, DenoiseEditor.Y_OFFSET + 3 * 4, 5f)
        editor(params).curveLut(DenoiseEditor.CH_ALL)!!.forEach { assertTrue(it in 0f..1f) }
        // non-monotonic x knots: desktop's interpolate_set fails, the app draws no spline
        params = setFloat(params, DenoiseEditor.X_OFFSET + 4, 0.9f) // x[1] = 0.9 > x[2] = 2/6
        assertNull(editor(params).curveLut(DenoiseEditor.CH_ALL))
    }

    @Test
    fun theModelOpensTheEditorOnlyInWaveletModes() {
        val m = model()
        assertNotNull(m.openDenoiseEditor(DarkroomModel.DENOISEPROFILE)) // default mode: wavelets
        assertEquals(EditOutcome.APPLIED, m.set("dnMode", 0f)) // non-local means: no graph on desktop either
        assertNull(m.openDenoiseEditor(DarkroomModel.DENOISEPROFILE))
        assertEquals(EditOutcome.APPLIED, m.set("dnMode", 4f)) // wavelets auto
        assertNotNull(m.openDenoiseEditor(DarkroomModel.DENOISEPROFILE))
        assertNull(m.openDenoiseEditor(DarkroomModel.RETOUCH)) // other cards have no wavelet editor
    }

    @Test
    fun thePanelOffersTheCurveEditorInWaveletModesOnly() {
        val m = model()
        fun panel() = m.panels().single { it.id == DarkroomModel.DENOISEPROFILE }
        assertTrue(panel().canEditWaveletCurves)
        assertEquals(EditOutcome.APPLIED, m.set("dnMode", 0f))
        assertFalse(panel().canEditWaveletCurves)
        assertEquals(EditOutcome.APPLIED, m.set("dnMode", 2f)) // compute variance
        assertFalse(panel().canEditWaveletCurves)
    }

    @Test
    fun anAcceptedCurveEditProducesAValidatorAcceptedWholeParamsEdit() {
        val m = model()
        val editor = m.openDenoiseEditor(DarkroomModel.DENOISEPROFILE)!!
        editor.press(0.5f, 0.5f)
        editor.drag(0.5f, 0.9f)
        editor.release()
        assertEquals(EditOutcome.APPLIED, m.acceptDenoiseEditor(editor))
        val edits = m.session.edits
        assertEquals(listOf("denoiseprofile"), edits.map { it.operation })
        // the curve edit rides the whole-params blob: y[Y0][3] moved off the 0.5 default
        val p = ByteBuffer.wrap(edits.single().params).order(ByteOrder.LITTLE_ENDIAN)
        assertTrue(p.getFloat(DenoiseEditor.Y_OFFSET + (DenoiseEditor.CH_Y0 * 7 + 3) * 4) > 0.5f)
        // and the validator accepts the new-instance save, like the scalar edits
        var items = listOf(TestXmp.exposureItem(0.5f))
        for (e in edits) items = items + TestXmp.newInstanceItem(e.operation, e.params, 12)
        val staged = TestXmp.build(items = items, currentHash = TestXmp.HASH_B)
        assertEquals(
            SidecarValidation.Accepted,
            SidecarValidator.validate(TestXmp.build(items = listOf(TestXmp.exposureItem(0.5f))), staged, edits),
        )
    }
}

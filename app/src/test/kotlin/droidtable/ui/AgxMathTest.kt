// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.ModuleLayouts
import droidtable.storage.ModuleLayouts.Field
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgxMathTest {
    private val L = ModuleLayouts

    /** agx.c `_set_default_curve_and_look_params` with the scene-referred primaries, as the C harness's base(). */
    private fun base(vararg overrides: Pair<Field, Float>): AgxParams {
        val p = AgxParams.read { f -> f.neutral }
        p[L.AGX_PIVOT_X] = 10f / 16.5f
        overrides.forEach { (f, v) -> p[f] = v }
        return p
    }

    /**
     * Golden values: agx.c lines 87-155, 204-252, 502-620, 679-706 and 773-958 of darktable 5.6.2 (the params and
     * tone-mapping structs, the curve functions and `_calculate_tone_mapping_params`) compiled verbatim with
     * droidtable-build\msys64\ucrt64\bin\gcc.exe and a harness printing the tone params and `_apply_curve` at x = 0,
     * 0.1, ..., 1 (%.9g). Each row: gamma, pivot x/y, slope, intercept, target black/white, toe transition x/y, toe
     * scale, shoulder transition x/y, shoulder scale, convex toe, concave shoulder, then the 11 curve samples.
     */
    private val golden = mapOf(
        "default" to "2.20000005 0.606060624 0.45865646 3 -1.35952544 0 1 0.606060624 0.45865646 -0.502009213 0.606060624 0.45865646 0.554473937 0 0 8.94069672e-08 0.0116517842 0.0293617547 0.0583333075 0.110549271 0.216333225 0.440557718 0.731912732 0.918593407 0.98118639 1",
        "fixture" to "2.20000005 0.712000012 0.626930773 2.1684444 -0.917001665 0 1 0.712000012 0.626930773 -0.62832427 0.712000012 0.626930773 0.39658156 0 0 0 0.00155425072 0.00565803051 0.0182445049 0.061263442 0.18439132 0.384481966 0.600909412 0.812863529 0.952738941 1",
        "advanced" to "3.42428732 0.606060624 0.606060624 2.54684353 -0.937480986 0.26057747 0.969699919 0.565365195 0.502415717 -0.253613859 0.663172781 0.751516342 0.218910128 0 0 0.26057747 0.264268577 0.270325899 0.281480044 0.30600661 0.377137005 0.590625226 0.843641698 0.957849443 0.968138933 0.969699919",
        "fallback" to "2.20000005 0.606060624 0.256225735 0.600000024 -0.10741064 0 1 0.606060624 0.256225735 -0.465379298 0.606060624 0.256225735 65.7933273 0 1 5.96046448e-08 0.0272485316 0.0595536828 0.0977928489 0.142727375 0.194648027 0.252591044 0.31790626 0.400368989 0.518917024 1",
        "toe" to "2.20000005 0.606060624 0.792792737 0.600000024 0.429156363 0 1 0.606060624 0.792792737 -10000.0029 0.606060624 0.792792737 0.284232855 1 0 0 0.346926123 0.476774186 0.57422471 0.655222058 0.725836754 0.789146483 0.849074662 0.907366335 0.959381759 1",
    )

    private val cases = mapOf(
        "default" to base(),
        "fixture" to base(
            L.AGX_BLACK to -6.8476f, L.AGX_WHITE to 2.7705f, L.AGX_PIVOT_X to 0.712f, L.AGX_PIVOT_Y to 0.358f,
            L.AGX_CONTRAST to 3.72f, L.AGX_TOE_POWER to 5f,
        ),
        "advanced" to base(
            L.AGX_AUTO_GAMMA to 1f, L.AGX_TOE_START to 0.3f, L.AGX_SHOULDER_START to 0.4f,
            L.AGX_TARGET_BLACK to 0.01f, L.AGX_TARGET_WHITE to 0.9f,
        ),
        "fallback" to base(L.AGX_CONTRAST to 0.6f, L.AGX_PIVOT_Y to 0.05f),
        "toe" to base(L.AGX_CONTRAST to 0.6f, L.AGX_PIVOT_Y to 0.6f),
    )

    private fun close(expected: Float, actual: Float, what: String) {
        val tolerance = 2e-5f * maxOf(1f, kotlin.math.abs(expected))
        assertEquals(what, expected, actual, tolerance)
    }

    @Test
    fun toneMappingAndCurveMatchDesktopsC() {
        cases.forEach { (name, p) ->
            val g = golden.getValue(name).split(' ').map { it.toFloat() }
            val t = AgxMath.toneMapping(p)
            val values = listOf(
                t.gamma, t.pivotX, t.pivotY, t.slope, t.intercept, t.targetBlack, t.targetWhite, t.toeTransitionX,
                t.toeTransitionY, t.toeScale, t.shoulderTransitionX, t.shoulderTransitionY, t.shoulderScale,
            )
            values.forEachIndexed { i, v -> close(g[i], v, "$name[$i]") }
            assertEquals("$name convex toe", g[13] == 1f, t.needConvexToe)
            assertEquals("$name concave shoulder", g[14] == 1f, t.needConcaveShoulder)
            for (i in 0..10) close(g[15 + i], AgxMath.applyCurve(i / 10f, t), "$name curve($i)")
        }
    }

    @Test
    fun theRangeSlidersKeepThePivotsEvAndScalingScalesBothEnds() {
        val p = base()
        assertEquals(0f, AgxMath.pivotEv(p), 1e-5f)
        // black -10 -> -8: the pivot stays at 0 EV, so its x is 8 / 14.5
        p[L.AGX_BLACK] = -8f
        AgxMath.changed(p, L.AGX_BLACK, -10f)
        assertEquals(8f / 14.5f, p[L.AGX_PIVOT_X], 1e-6f)
        assertEquals(0f, AgxMath.pivotEv(p), 1e-5f)
        // white below the pivot's EV clamps the pivot to the white end
        p[L.AGX_PIVOT_X] = 1f // pivot at +6.5 EV
        p[L.AGX_WHITE] = 3f
        AgxMath.changed(p, L.AGX_WHITE, 6.5f)
        assertEquals(1f, p[L.AGX_PIVOT_X], 1e-6f)
        // dynamic range scaling 0.1 -> 0.5: ratio (0.5 - 0.1) / 1.1 scales black and white, the pivot keeps 0 EV
        val q = base()
        q[L.AGX_DR_SCALING] = 0.5f
        AgxMath.changed(q, L.AGX_DR_SCALING, 0.1f)
        val ratio = 0.4f / 1.1f
        assertEquals(-10f * (1f + ratio), q[L.AGX_BLACK], 1e-5f)
        assertEquals(6.5f * (1f + ratio), q[L.AGX_WHITE], 1e-5f)
        assertEquals(0f, AgxMath.pivotEv(q), 1e-4f)
    }

    @Test
    fun autoGammaWritesTheRoundedComputedGamma() {
        val p = base()
        assertNull(AgxMath.autoGamma(p))
        p[L.AGX_AUTO_GAMMA] = 1f
        AgxMath.changed(p, L.AGX_AUTO_GAMMA, 0f)
        // log2(0.18) / log2(10 / 16.5) = 3.4243, stored with the slider's 2 digits
        assertEquals(3.42f, p[L.AGX_GAMMA], 1e-6f)
        // the curve itself still uses the exact gamma
        close(3.42428732f, AgxMath.toneMapping(p).gamma, "gamma")
    }

    @Test
    fun primariesPresetsAndSetFromAboveMatchAgxC() {
        val p = base(L.AGX_DISABLE_PRIMARIES to 1f, L.AGX_REVERSE_ALL to 1f)
        AgxMath.resetPrimaries(p, AgxMath.PrimariesPreset.SMOOTH)
        assertEquals(0f, p[L.AGX_DISABLE_PRIMARIES]); assertEquals(0f, p[L.AGX_REVERSE_ALL])
        assertEquals(L.AGX_WORK_PROFILE.toFloat(), p[L.AGX_BASE_PRIMARIES])
        assertEquals(0.15f, p[L.AGX_BLUE_INSET]); assertEquals(0.15f, p[L.AGX_BLUE_OUTSET])
        assertEquals(Math.toRadians(-3.0).toFloat(), p[L.AGX_BLUE_ROTATION], 1e-7f)
        assertEquals(p[L.AGX_BLUE_ROTATION], p[L.AGX_BLUE_UNROTATION])
        assertEquals(0f, p[L.AGX_MASTER_OUTSET]); assertEquals(1f, p[L.AGX_MASTER_UNROTATION])
        AgxMath.resetPrimaries(p, AgxMath.PrimariesPreset.BLENDER_LIKE)
        assertEquals(0.29462451f, p[L.AGX_RED_INSET]); assertEquals(0.290776401758f, p[L.AGX_RED_OUTSET])
        assertEquals(L.AGX_REC2020.toFloat(), p[L.AGX_BASE_PRIMARIES]); assertEquals(0f, p[L.AGX_MASTER_UNROTATION])
        AgxMath.setFromAbove(p)
        assertEquals(1f, p[L.AGX_MASTER_OUTSET]); assertEquals(1f, p[L.AGX_MASTER_UNROTATION])
        assertEquals(p[L.AGX_RED_INSET], p[L.AGX_RED_OUTSET]); assertEquals(p[L.AGX_GREEN_INSET], p[L.AGX_GREEN_OUTSET])
        AgxMath.resetPrimaries(p, AgxMath.PrimariesPreset.UNMODIFIED)
        listOf(L.AGX_RED_INSET, L.AGX_GREEN_ROTATION, L.AGX_BLUE_OUTSET, L.AGX_RED_UNROTATION).forEach { assertEquals(0f, p[it]) }
        assertEquals(1f, p[L.AGX_MASTER_OUTSET]); assertEquals(1f, p[L.AGX_MASTER_UNROTATION])
    }

    @Test
    fun pickersFollowColorPickerApply() {
        // black: log2(min / 0.18) * (1 + scaling), clamped; the pivot keeps 0 EV
        val p = base()
        AgxMath.applyPick(p, AgxMath.Picker.BLACK, minimum = 0.18f / 256f)
        assertEquals(-8f * 1.1f, p[L.AGX_BLACK], 1e-4f)
        assertEquals(0f, AgxMath.pivotEv(p), 1e-4f)
        AgxMath.applyPick(p, AgxMath.Picker.WHITE, maximum = 0.18f * 16f)
        assertEquals(4f * 1.1f, p[L.AGX_WHITE], 1e-4f)
        // auto tune: a zero minimum is taken as 1e-6 (-17.46 EV, scaled), a huge maximum clamps to +20 EV
        AgxMath.applyPick(p, AgxMath.Picker.AUTO_TUNE, minimum = 0f, maximum = 1e6f)
        assertEquals((Math.log(1e-6 / 0.18) / Math.log(2.0) * 1.1).toFloat(), p[L.AGX_BLACK], 1e-4f)
        assertEquals(20f, p[L.AGX_WHITE])
        // pivot x: the picked luminance's EV in the range, output unchanged
        val q = base()
        AgxMath.applyPick(q, AgxMath.Picker.PIVOT_X, luminance = 0.36f)
        assertEquals(11f / 16.5f, q[L.AGX_PIVOT_X], 1e-5f)
        assertEquals(0.18f, q[L.AGX_PIVOT_Y])
        // pivot xy: the new pivot output is the current curve's output there, linearized with the gamma
        val r = base()
        val expectedY = Math.pow(AgxMath.applyCurve(11f / 16.5f, AgxMath.toneMapping(r)).toDouble(), 2.2).toFloat()
        AgxMath.applyPick(r, AgxMath.Picker.PIVOT_XY, luminance = 0.36f)
        assertEquals(11f / 16.5f, r[L.AGX_PIVOT_X], 1e-5f)
        assertEquals(expectedY, r[L.AGX_PIVOT_Y], 1e-5f)
        // the picker leaves the stored gamma alone even with auto gamma (desktop sets only the slider)
        val s = base(L.AGX_AUTO_GAMMA to 1f)
        AgxMath.applyPick(s, AgxMath.Picker.PIVOT_X, luminance = 0.36f)
        assertEquals(2.2f, s[L.AGX_GAMMA])
    }

    @Test
    fun readExposureSetsTheRangeFromTheEffectiveExposure() {
        val p = base()
        AgxMath.readExposure(p, 1f)
        assertEquals(-7.5f * 1.1f, p[L.AGX_BLACK], 1e-5f)
        assertEquals(4.8f * 1.1f, p[L.AGX_WHITE], 1e-5f)
        assertEquals(0f, AgxMath.pivotEv(p), 1e-4f)
        AgxMath.readExposure(p, 30f)
        assertEquals(-0.1f, p[L.AGX_BLACK]); assertEquals(20f, p[L.AGX_WHITE])
    }

    @Test
    fun theGraphGuidesFollowAgxDrawCurve() {
        val t = AgxMath.toneMapping(base())
        val guides = AgxMath.evGuides(t)
        assertEquals((-10..6).toList(), guides.map { it.first })
        assertEquals(listOf(-10, -5, 0, 5, 6), guides.filter { it.second }.map { it.first })
        assertEquals(10f / 16.5f, AgxMath.evX(0, t), 1e-6f)
        assertEquals(Math.pow(0.18, 1 / 2.2).toFloat(), AgxMath.guideY(0.18f, t), 1e-6f)
        assertTrue(AgxMath.LINEAR_GUIDES.size == 8)
        assertFalse(t.needConvexToe)
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Golden values come from desktop darktable 5.6.2's `nmsfit` and `model_fitness` (with `_homography` and
 * `simplex`), compiled verbatim.
 */
class AshiftFitTest {
    private val v = AshiftLine.VERTICAL_SELECTED
    private val h = AshiftLine.HORIZONTAL_SELECTED

    /** A keystoned rectangle: two converging verticals and two nearly level horizontals. */
    private val quad = listOf(
        AshiftLine.drawn(300f, 100f, 250f, 600f, v),
        AshiftLine.drawn(700f, 100f, 750f, 600f, v),
        AshiftLine.drawn(300f, 100f, 700f, 110f, h),
        AshiftLine.drawn(250f, 600f, 750f, 590f, h),
    )

    /** Lines with LSD-like widths and weights, one deselected and one irrelevant line that the fit must ignore. */
    private val detected = listOf(
        AshiftLine(100f, 50f, 112f, 600f, v, 1.5f, 820f),
        AshiftLine(500f, 80f, 505f, 590f, v, 2f, 1020f),
        AshiftLine(880f, 60f, 870f, 610f, v, 1.2f, 660f),
        AshiftLine(400f, 300f, 380f, 500f, AshiftLine.VERTICAL_NOT_SELECTED, 1f, 200f),
        AshiftLine(50f, 640f, 950f, 655f, h, 1.1f, 990f),
        AshiftLine(10f, 10f, 12f, 13f, AshiftLine.IRRELEVANT, 1f, 3f),
    )

    private val generic = AshiftGeometry.Params(0f)

    private fun assertFit(expected: FloatArray, actual: AshiftFit.Result) {
        assertTrue("fit failed: $actual", actual is AshiftFit.Result.Success)
        val s = actual as AshiftFit.Result.Success
        val got = floatArrayOf(s.rotation, s.lensShiftV, s.lensShiftH, s.shear)
        for (i in 0 until 4) assertEquals("parameter $i", expected[i], got[i], 2e-4f)
    }

    @Test
    fun theFitButtonsMatchDesktop() {
        fun fit(dir: Int, flipped: Boolean = false) = AshiftFit.fit(generic, quad, 1000, 667, dir, flipped)
        assertFit(floatArrayOf(-7.68838049e-07f, 0.300884187f, 0f, 0f), fit(AshiftFit.VERTICALLY))
        assertFit(floatArrayOf(0.230060667f, 0f, -0.0919005647f, 0f), fit(AshiftFit.HORIZONTALLY))
        assertFit(floatArrayOf(0.24845767f, 0.30078581f, -0.0908471942f, 0f), fit(AshiftFit.BOTH))
        assertFit(floatArrayOf(0.220597744f, 0.30058229f, -0.0919135511f, -0.00452599442f), fit(AshiftFit.BOTH_SHEAR))
        assertFit(floatArrayOf(0.00240325928f, 0f, 0f, 0f), fit(AshiftFit.ROTATION_VERTICAL_LINES))
        assertFit(floatArrayOf(0f, 0.300884217f, 0f, 0f), fit(AshiftFit.VERTICALLY_NO_ROTATION))
        assertFit(floatArrayOf(0f, 0.299613804f, -0.089856863f, 0f), fit(AshiftFit.BOTH_NO_ROTATION))
        assertFit(floatArrayOf(0.0722747147f, 0f, 0f, 0f), fit(AshiftFit.ROTATION_BOTH_LINES))
    }

    @Test
    fun aFlippedImageFitsTheOtherDirection() {
        assertFit(
            floatArrayOf(0.230060667f, 0f, -0.0919005647f, 0f),
            AshiftFit.fit(generic, quad, 1000, 667, AshiftFit.VERTICALLY, isFlipped = true),
        )
    }

    @Test
    fun theFitStartsFromTheCurrentParameters() {
        assertFit(
            floatArrayOf(-5.64329184e-06f, 0.300884098f, 0f, 0f),
            AshiftFit.fit(AshiftGeometry.Params(2f, 0.1f), quad, 1000, 667, AshiftFit.VERTICALLY, false),
        )
    }

    @Test
    fun theSpecificLensModelMatchesDesktop() {
        val (f, o, a) = AshiftGeometry.lensModel(1, 50f, 1.5f, 100f, 1.2f)
        val p = AshiftGeometry.Params(0f, fLengthKb = f, orthocorr = o, aspect = a)
        assertFit(
            floatArrayOf(0.295956671f, 0.300851554f, -0.124452494f, 0f),
            AshiftFit.fit(p, quad, 1000, 667, AshiftFit.BOTH, false),
        )
    }

    @Test
    fun weightedLinesIgnoreDeselectedAndIrrelevantOnes() {
        assertFit(
            floatArrayOf(-0.27936554f, -0.0338429138f, 0f, 0f),
            AshiftFit.fit(generic, detected, 1000, 667, AshiftFit.VERTICALLY, false),
        )
        assertFit(
            floatArrayOf(-0.364608258f, 0f, 0f, 0f),
            AshiftFit.fit(generic, detected, 667, 1000, AshiftFit.ROTATION_VERTICAL_LINES, false),
        )
        assertEquals(3 to 1, AshiftFit.counts(detected))
    }

    @Test
    fun tooFewLinesInADirectionCannotBeFitted() {
        // one selected horizontal line: desktop needs MINIMUM_FITLINES (2) per direction it uses
        assertEquals(AshiftFit.Result.NotEnoughLines, AshiftFit.fit(generic, detected, 1000, 667, AshiftFit.HORIZONTALLY, false))
        assertEquals(AshiftFit.Result.NotEnoughLines, AshiftFit.fit(generic, emptyList(), 1000, 667, AshiftFit.BOTH, false))
    }
}

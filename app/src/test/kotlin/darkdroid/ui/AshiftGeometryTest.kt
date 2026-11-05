package darkdroid.ui

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Golden values come from desktop darktable 5.6.2's `_homography`, `crop_fitness` and `simplex`, compiled verbatim. */
class AshiftGeometryTest {
    private fun crop(rotation: Float, mode: Int, w: Int, h: Int, lsv: Float = 0f, lsh: Float = 0f, shear: Float = 0f) =
        AshiftGeometry.autoCrop(AshiftGeometry.Params(rotation, lsv, lsh, shear), mode, w, h)

    private fun assertMargins(expected: FloatArray, actual: AshiftGeometry.Margins?) {
        assertNotNull(actual)
        assertArrayEquals(expected, floatArrayOf(actual!!.cl, actual.cr, actual.ct, actual.cb), 2e-4f)
    }

    @Test
    fun homographyMatchesDesktop() {
        assertArrayEquals(
            floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f),
            AshiftGeometry.homography(AshiftGeometry.Params(0f), 1000, 667), 1e-6f,
        )
        assertArrayEquals(
            floatArrayOf(0.998134792f, 0.0610485449f, 0f, -0.0610485449f, 0.998134792f, 60.9874954f, 0f, 0f, 1f),
            AshiftGeometry.homography(AshiftGeometry.Params(3.5f), 1000, 667), 1e-4f,
        )
        val h = AshiftGeometry.homography(AshiftGeometry.Params(-12.25f, 0.1f, -0.2f, 0.05f), 667, 1000)
        val expected = floatArrayOf(
            0.849124491f, -0.108546637f, 108.438087f, 0.114373632f, 0.988032818f, 0f,
            -0.000256909727f, 0.000139048061f, 0.967801332f,
        )
        for (i in 0 until 9) assertEquals("element $i", expected[i], h[i], maxOf(1e-6f, kotlin.math.abs(expected[i]) * 1e-4f))
    }

    @Test
    fun autoCropMatchesDesktop() {
        assertMargins(floatArrayOf(0.0357606374f, 0.964061081f, 0.0809902549f, 0.919059575f), crop(3.5f, 1, 1000, 667))
        assertMargins(floatArrayOf(0.0583040155f, 0.941695988f, 0.0788149834f, 0.921017051f), crop(3.5f, 2, 1000, 667))
        assertMargins(floatArrayOf(0.145276561f, 0.854946494f, 0.0627101064f, 0.936506152f), crop(-7f, 1, 667, 1000))
        assertMargins(floatArrayOf(0.137849778f, 0.861839294f, 0.103814043f, 0.896185935f), crop(-7f, 2, 667, 1000))
        assertMargins(floatArrayOf(0.214401662f, 0.817135215f, 0.300890625f, 0.678369105f), crop(30f, 1, 1000, 750))
        assertMargins(floatArrayOf(0.249500096f, 0.749499977f, 0.25000006f, 0.74999994f), crop(-45f, 2, 1000, 1000))
        assertMargins(floatArrayOf(0.0791111887f, 0.918083906f, 0.189062834f, 0.808215499f), crop(170f, 1, 1000, 667))
        assertMargins(
            floatArrayOf(0.1437186f, 0.892524064f, 0.0692048222f, 0.973439574f),
            crop(2f, 1, 1000, 667, 0.3f, -0.1f, 0.02f),
        )
    }

    @Test
    fun specificLensModelMatchesDesktop() {
        val (f, o, a) = AshiftGeometry.lensModel(1, 50f, 1.5f, 100f, 1.2f)
        val p = AshiftGeometry.Params(4f, 0.4f, 0.1f, fLengthKb = f, orthocorr = o, aspect = a)
        val expected = floatArrayOf(
            0.876121283f, 0.400371283f, 0f, -0.0732724816f, 1.42477071f, 73.1992035f,
            2.49755758e-05f, 0.000779785041f, 1.03888321f,
        )
        val h = AshiftGeometry.homography(p, 1000, 667)
        for (i in 0 until 9) assertEquals("element $i", expected[i], h[i], maxOf(1e-7f, kotlin.math.abs(expected[i]) * 1e-4f))
        assertMargins(floatArrayOf(0.187918231f, 0.876364172f, 0.087506637f, 0.913635373f), AshiftGeometry.autoCrop(p, 1, 1000, 667))
        assertEquals(Triple(28f, 0f, 1f), AshiftGeometry.lensModel(0, 50f, 1.5f, 100f, 1.2f))
    }

    @Test
    fun autoCropAtZeroRotationKeepsTheWholeImage() {
        assertMargins(floatArrayOf(0f, 1f, 0f, 1f), crop(0f, 1, 1000, 667))
    }

    @Test
    fun autoCropOffReturnsFullMargins() {
        assertEquals(AshiftGeometry.Margins.FULL, crop(12f, 0, 1000, 667))
    }

    @Test
    fun outputSizeOfNeutralParamsIsTheInput() {
        assertEquals(1000 to 667, AshiftGeometry.outputSize(AshiftGeometry.Params(0f), 1000, 667))
    }

    @Test
    fun outputSizeGrowsWithRotationAndShrinksWithMargins() {
        val (w, h) = AshiftGeometry.outputSize(AshiftGeometry.Params(10f), 1000, 667)
        assertTrue(w > 1000 && h > 667)
        val m = crop(10f, 1, 1000, 667)!!
        val (cw, ch) = AshiftGeometry.outputSize(AshiftGeometry.Params(10f, cl = m.cl, cr = m.cr, ct = m.ct, cb = m.cb), 1000, 667)
        assertTrue(cw < 1000 && ch < 667)
    }

    @Test
    fun originalFormatKeepsTheInputAspect() {
        val m = crop(-7f, 2, 667, 1000)!!
        val p = AshiftGeometry.Params(-7f, cl = m.cl, cr = m.cr, ct = m.ct, cb = m.cb)
        assertEquals(0.667, AshiftGeometry.outputAspect(p, 0.667), 0.005)
    }

    @Test
    fun inputAspectInvertsOutputAspect() {
        for (rotation in listOf(3.5f, -7f, 20f, 170f)) for (aspect in listOf(1.5, 0.667, 1.0, 2.4)) {
            val p = AshiftGeometry.Params(rotation)
            val out = AshiftGeometry.outputAspect(p, aspect)
            assertEquals("rotation $rotation aspect $aspect", aspect, AshiftGeometry.inputAspect(p, out)!!, 1e-3)
        }
    }

    @Test
    fun inputAspectOfNeutralParamsIsTheOutput() {
        assertEquals(1.5, AshiftGeometry.inputAspect(AshiftGeometry.Params(0f), 1.5)!!, 0.0)
    }

    @Test
    fun inputAspectIsUnknownAt45Degrees() {
        assertNull(AshiftGeometry.inputAspect(AshiftGeometry.Params(45f), 1.0))
    }

    @Test
    fun fitFrameHasTheLongEdgeAtOneThousand() {
        assertEquals(1000 to 667, AshiftGeometry.fitFrame(1.5))
        assertEquals(667 to 1000, AshiftGeometry.fitFrame(0.667))
    }

    @Test
    fun straighteningLevelsTheNearestAxis() {
        assertEquals(0f, AshiftGeometry.straightening(10f, 0f)!!, 1e-5f)
        // y points down: a line falling to the right by 5 degrees needs -5 degrees of change, i.e. rotation + 5
        assertEquals(-5f, AshiftGeometry.straightening(100f, 100f * kotlin.math.tan(Math.toRadians(5.0)).toFloat())!!, 1e-3f)
        assertEquals(5f, AshiftGeometry.straightening(-100f, 100f * kotlin.math.tan(Math.toRadians(5.0)).toFloat())!!, 1e-3f)
        // a near-vertical line is levelled to the vertical
        assertEquals(-3f, AshiftGeometry.straightening(100f * kotlin.math.tan(Math.toRadians(3.0)).toFloat(), -100f)!!, 1e-3f)
        assertNull(AshiftGeometry.straightening(0f, 0f))
    }
}
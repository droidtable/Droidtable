package droidtable.ui

import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Golden values come from desktop darktable 5.6.2's `line_detect` (ashift.c, with ashift_lsd.c's
 * `LineSegmentDetection`, bilateral.c and the Lab conversions) compiled verbatim with gcc on [facade] images
 * generated identically in C (strict IEEE, no fast-math; `cbrtf` correctly rounded as on the JVM, since msys2's is not).
 */
class AshiftLineDetectorTest {
    private class Golden(
        val vertical: Int,
        val horizontal: Int,
        val verticalWeight: Float,
        val horizontalWeight: Float,
        /** x1, y1, x2, y2, width, weight, type per line. */
        val lines: FloatArray,
    )

    private fun assertDetection(g: Golden, d: AshiftDetection?) {
        assertNotNull(d)
        d!!
        assertEquals(g.lines.size / 7, d.lines.size)
        assertEquals(g.vertical, d.verticalCount)
        assertEquals(g.horizontal, d.horizontalCount)
        assertEquals(g.verticalWeight, d.verticalWeight, g.verticalWeight * 1e-4f)
        assertEquals(g.horizontalWeight, d.horizontalWeight, g.horizontalWeight * 1e-4f)
        for ((n, l) in d.lines.withIndex()) {
            val e = 7 * n
            val msg = "line $n"
            assertArrayEquals(
                msg,
                floatArrayOf(g.lines[e], g.lines[e + 1], g.lines[e + 2], g.lines[e + 3]),
                floatArrayOf(l.x1, l.y1, l.x2, l.y2),
                1e-3f,
            )
            assertEquals(msg, g.lines[e + 4], l.width, 1e-4f)
            assertEquals(msg, g.lines[e + 5], l.weight, g.lines[e + 5] * 1e-4f)
            assertEquals(msg, g.lines[e + 6].toInt(), l.type)
        }
    }

    @Test
    fun detectMatchesDesktopWithoutEnhancement() =
        assertDetection(NONE, AshiftLineDetector.detect(facade(), W, H, AshiftLineDetector.ENHANCE_NONE, false))

    @Test
    fun detectMatchesDesktopWithEdgeEnhancement() =
        assertDetection(EDGES, AshiftLineDetector.detect(facade(), W, H, AshiftLineDetector.ENHANCE_EDGES, false))

    @Test
    fun detectMatchesDesktopWithDetailEnhancement() =
        assertDetection(DETAIL, AshiftLineDetector.detect(facade(), W, H, AshiftLineDetector.ENHANCE_DETAIL, false))

    @Test
    fun detectMatchesDesktopForRawGamma() =
        assertDetection(RAW, AshiftLineDetector.detect(facade(), W, H, AshiftLineDetector.ENHANCE_NONE, true))

    @Test
    fun detectMatchesDesktopWithBothEnhancementsForRaw() = assertDetection(
        EDGES_DETAIL_RAW,
        AshiftLineDetector.detect(
            facade(), W, H, AshiftLineDetector.ENHANCE_EDGES or AshiftLineDetector.ENHANCE_DETAIL, true,
        ),
    )

    @Test
    fun detectMatchesDesktopWithOffsetAndScale() {
        val d = AshiftLineDetector.detect(facade(), W, H, AshiftLineDetector.ENHANCE_NONE, false, 10, 20, 0.5f)
        assertDetection(OFFSET_SCALE, d)
        assertEquals(W, d!!.width)
        assertEquals(H, d.height)
        assertEquals(10, d.xOff)
        assertEquals(20, d.yOff)
    }

    @Test
    fun detectFindsNoLineInFlatNoise() {
        assertNull(AshiftLineDetector.detect(noise(32, 24, 777), 32, 24, AshiftLineDetector.ENHANCE_NONE, false))
    }

    @Test
    fun detectDoesNotModifyInput() {
        val img = facade()
        val copy = img.copyOf()
        AshiftLineDetector.detect(
            img, W, H, AshiftLineDetector.ENHANCE_EDGES or AshiftLineDetector.ENHANCE_DETAIL, true,
        )
        assertArrayEquals(copy, img, 0f)
    }

    @Test
    fun rgbaOfScalesChannelsAndSetsAlpha() {
        val rgba = AshiftLineDetector.rgbaOf(intArrayOf(0x80336699.toInt(), 0xFFFFFFFF.toInt(), 0), 3, 1)
        assertArrayEquals(
            floatArrayOf(
                0x33 / 255f, 0x66 / 255f, 0x99 / 255f, 1f,
                1f, 1f, 1f, 1f,
                0f, 0f, 0f, 1f,
            ),
            rgba,
            0f,
        )
    }

    /** A line through (x0, 100) and the vanishing point (500, 5000), from y = 100 to y = 900. */
    private fun converging(x0: Float): AshiftLine {
        val x900 = 500f + (x0 - 500f) * (5000f - 900f) / (5000f - 100f)
        return AshiftLine(x0, 100f, x900, 900f, AshiftLine.VERTICAL_SELECTED, 2f, 10f + x0 / 100f)
    }

    private fun outlierScene(): AshiftDetection {
        val lines = listOf(
            converging(100f),
            AshiftLine(300f, 100f, 600f, 900f, AshiftLine.VERTICAL_SELECTED, 2f, 12f), // outlier
            converging(250f),
            converging(400f),
            AshiftLine(10f, 10f, 13f, 12f, AshiftLine.IRRELEVANT, 1f, 0.5f),
            converging(600f),
            AshiftLine(700f, 100f, 450f, 900f, AshiftLine.VERTICAL_SELECTED, 2f, 9f), // outlier
            converging(750f),
            AshiftLine(100f, 500f, 900f, 520f, AshiftLine.HORIZONTAL_SELECTED, 2f, 16f),
            converging(900f),
            AshiftLine(100f, 700f, 900f, 690f, AshiftLine.HORIZONTAL_SELECTED, 2f, 16f),
            AshiftLine(100f, 300f, 900f, 310f, AshiftLine.HORIZONTAL_NOT_SELECTED, 2f, 16f),
        )
        val vw = lines.filter { it.type == AshiftLine.VERTICAL_SELECTED }.fold(0f) { s, l -> s + l.weight }
        val hw = lines.filter { it.type == AshiftLine.HORIZONTAL_SELECTED }.fold(0f) { s, l -> s + l.weight }
        return AshiftDetection(lines, 8, 2, vw, hw, 1000, 1000)
    }

    @Test
    fun removeOutliersDeselectsLinesMissingTheVanishingPoint() {
        val scene = outlierScene()
        for (seed in 1L..5L) {
            val d = AshiftLineDetector.removeOutliers(scene, Random(seed))
            val expected = scene.lines.mapIndexed { n, l ->
                when (n) {
                    1, 6 -> AshiftLine.VERTICAL_NOT_SELECTED
                    // like desktop, fewer than three lines of a direction lose their selection
                    8, 10 -> AshiftLine.HORIZONTAL_NOT_SELECTED
                    else -> l.type
                }
            }
            assertEquals("seed $seed", expected, d.lines.map { it.type })
            assertEquals(6, d.verticalCount)
            assertEquals(0, d.horizontalCount)
            assertEquals(scene.verticalWeight, d.verticalWeight, 0f)
            assertEquals(scene.horizontalWeight, d.horizontalWeight, 0f)
            for ((a, b) in scene.lines.zip(d.lines)) {
                assertEquals(a.copy(type = b.type), b)
            }
        }
    }

    @Test
    fun removeOutliersPermutesSmallSets() {
        // five horizontal lines (complete permutations instead of random sampling): four meet at (-20000, 500)
        fun towardsVp(y0: Float): AshiftLine {
            val y900 = 500f + (y0 - 500f) * (20000f + 900f) / (20000f + 100f)
            return AshiftLine(100f, y0, 900f, y900, AshiftLine.HORIZONTAL_SELECTED, 2f, 10f)
        }
        val lines = listOf(
            towardsVp(100f), towardsVp(300f),
            AshiftLine(100f, 400f, 900f, 700f, AshiftLine.HORIZONTAL_SELECTED, 2f, 10f),
            towardsVp(700f), towardsVp(900f),
        )
        val scene = AshiftDetection(lines, 0, 5, 0f, 50f, 1000, 1000)
        for (seed in 1L..3L) {
            val d = AshiftLineDetector.removeOutliers(scene, Random(seed))
            assertEquals(
                listOf(5, 5, AshiftLine.HORIZONTAL_NOT_SELECTED, 5, 5),
                d.lines.map { it.type },
            )
            assertEquals(4, d.horizontalCount)
            assertEquals(0, d.verticalCount)
        }
    }

    @Test
    fun removeOutliersKeepsAConsistentSet() {
        val lines = listOf(100f, 250f, 400f, 600f, 750f, 900f).map(::converging)
        val scene = AshiftDetection(lines, 6, 0, lines.fold(0f) { s, l -> s + l.weight }, 0f, 1000, 1000)
        val d = AshiftLineDetector.removeOutliers(scene, Random(7))
        assertEquals(scene, d)
    }

    @Test
    fun removeOutliersOfNoLinesIsIdentity() {
        val scene = AshiftDetection(emptyList(), 0, 0, 0f, 0f, 10, 10)
        assertSame(scene, AshiftLineDetector.removeOutliers(scene, Random(1)))
    }

    @Test
    fun structureIsDetectFollowedByRemoveOutliers() {
        val img = facade()
        val s = AshiftLineDetector.structure(img, W, H, AshiftLineDetector.ENHANCE_NONE, false, Random(3))
        val d = AshiftLineDetector.detect(img, W, H, AshiftLineDetector.ENHANCE_NONE, false)!!
        assertEquals(AshiftLineDetector.removeOutliers(d, Random(3)), s)
        assertTrue(s!!.verticalCount in 3..d.verticalCount)
        assertTrue(s.horizontalCount in 3..d.horizontalCount)
        assertNull(AshiftLineDetector.structure(noise(32, 24, 777), 32, 24, 0, false, Random(3)))
    }

    private companion object {
        const val W = 120
        const val H = 90

        /** The harness's LCG: identical in C. */
        class Lcg(var state: Int) {
            fun next(): Float {
                state = state * 1664525 + 1013904223
                return (state ushr 8).toFloat() / 16777216.0f
            }
        }

        fun cover(lo: Float, a: Float, b: Float): Float {
            val l = maxOf(lo, a)
            val h = minOf(lo + 1.0f, b)
            return if (h > l) h - l else 0.0f
        }

        /** Two slightly converging vertical bars and a slightly tilted horizontal band on a gradient, with noise. */
        fun facade(): FloatArray {
            val img = FloatArray(4 * W * H)
            val rnd = Lcg(12345)
            for (y in 0 until H) {
                for (x in 0 until W) {
                    val fy = y.toFloat() + 0.5f
                    val fx = x.toFloat() + 0.5f
                    var v = 0.15f + 0.2f * x.toFloat() / W.toFloat()
                    for (k in 0 until 2) {
                        val c = 30.0f + 50.0f * k.toFloat()
                        val xa = c + (c - 60.0f) / 800.0f * fy
                        v += 0.5f * cover(x.toFloat(), xa, xa + 10.0f)
                    }
                    val ya = 25.0f + 0.03f * fx
                    v += 0.3f * cover(y.toFloat(), ya, ya + 8.0f)
                    v += (rnd.next() - 0.5f) * 0.01f
                    val p = 4 * (y * W + x)
                    img[p] = v
                    img[p + 1] = v * 0.9f
                    img[p + 2] = v * 0.8f
                    img[p + 3] = 1.0f
                }
            }
            return img
        }

        fun noise(w: Int, h: Int, seed: Int): FloatArray {
            val img = FloatArray(4 * w * h)
            val rnd = Lcg(seed)
            for (k in 0 until w * h) {
                val v = 0.4f + (rnd.next() - 0.5f) * 0.02f
                img[4 * k] = v
                img[4 * k + 1] = v
                img[4 * k + 2] = v
                img[4 * k + 3] = 1.0f
            }
            return img
        }

        // desktop output, see the class comment
        private val NONE = Golden(9, 10, 137.947708f, 69.4721146f, floatArrayOf(
            91.74134f, 89.4357758f, 90.24204f, 28.76692f, 3.440257f, 26.09752f, 7.0f,
            90.19828f, 25.7928982f, 89.46272f, 0.4737075f, 3.43967748f, 10.8908234f, 7.0f,
            80.43529f, 36.86537f, 81.75248f, 89.43355f, 3.383581f, 22.2405624f, 7.0f,
            38.2666f, 31.8699856f, 39.4295464f, 0.4876542f, 2.99137f, 11.7425747f, 7.0f,
            79.4939346f, 0.473821819f, 80.14599f, 25.7616253f, 3.47192526f, 10.9783182f, 7.0f,
            28.1501389f, 34.82505f, 26.14299f, 89.44522f, 3.36999536f, 23.0242443f, 7.0f,
            28.4739189f, 26.7579384f, 28.31645f, 31.83489f, 3.091476f, 1.96285284f, 7.0f,
            80.25902f, 28.76376f, 80.361084f, 32.85205f, 2.12041569f, 1.0839473f, 0.0f,
            29.4885426f, 0.450900972f, 28.5316715f, 23.76831f, 3.276253f, 9.557254f, 7.0f,
            36.1037025f, 89.44167f, 38.2576027f, 32.8042755f, 3.028114f, 21.45356f, 7.0f,
            26.7816982f, 25.2578278f, 0.483093262f, 24.5199566f, 2.69932f, 8.877036f, 5.0f,
            36.8735657f, 25.5766678f, 29.7807789f, 25.3854389f, 2.128362f, 1.8876878f, 5.0f,
            78.31163f, 26.8461647f, 39.9020424f, 25.6588345f, 2.779179f, 13.3497648f, 5.0f,
            118.7081f, 28.0268135f, 92.409584f, 27.2932911f, 2.52635026f, 8.308137f, 5.0f,
            29.773037f, 33.3439026f, 36.8759842f, 33.6875f, 2.066648f, 1.83705711f, 5.0f,
            39.87291f, 33.6765556f, 79.2916946f, 34.8885765f, 2.780526f, 13.7070932f, 5.0f,
            0.485243529f, 32.54446f, 26.7834053f, 33.26166f, 2.70788026f, 8.904843f, 5.0f,
            92.38128f, 35.27632f, 118.710938f, 36.0629921f, 2.787623f, 9.178739f, 5.0f,
            82.29026f, 34.9441032f, 88.40567f, 35.1264534f, 2.19993973f, 1.68243921f, 5.0f,
            88.412384f, 27.1882019f, 82.26837f, 26.8907261f, 2.262083f, 1.73931849f, 5.0f,
        ))

        private val EDGES = Golden(14, 16, 252.2753f, 121.944023f, floatArrayOf(
            88.36483f, 0.480770558f, 90.54356f, 89.41527f, 3.004656f, 33.41222f, 7.0f,
            92.946785f, 89.43205f, 91.4034348f, 28.78815f, 2.82373738f, 21.4122372f, 7.0f,
            82.9498749f, 89.42994f, 81.38331f, 28.7860661f, 2.89887047f, 21.982172f, 7.0f,
            78.34524f, 0.478476822f, 80.5487747f, 89.41288f, 3.10443258f, 34.52195f, 7.0f,
            91.38258f, 25.7584839f, 90.65602f, 0.497802943f, 2.658274f, 8.397198f, 7.0f,
            81.386734f, 26.765604f, 80.64717f, 0.495362252f, 2.70160651f, 8.874997f, 7.0f,
            27.31396f, 89.41489f, 29.4052963f, 34.8721581f, 3.14729238f, 21.4735069f, 7.0f,
            26.908411f, 35.82718f, 24.9716015f, 89.43853f, 3.0531342f, 20.4736786f, 7.0f,
            29.8913879f, 23.740324f, 30.6262436f, 0.467414379f, 3.12442923f, 9.093849f, 7.0f,
            28.2173347f, 0.488139719f, 27.2293243f, 33.82213f, 2.96912074f, 12.3770132f, 7.0f,
            37.2961464f, 89.41059f, 39.38302f, 35.8384857f, 3.19821453f, 21.4331284f, 7.0f,
            36.8889f, 35.82362f, 34.99522f, 89.4348f, 3.14646f, 21.09883f, 7.0f,
            39.80173f, 23.7718f, 40.68095f, 0.458352745f, 3.104284f, 9.05287552f, 7.0f,
            38.3340874f, 0.480768383f, 37.3172874f, 23.7128f, 2.98323774f, 8.671627f, 7.0f,
            0.4736188f, 25.7275257f, 25.7649212f, 26.5386562f, 3.028746f, 9.580039f, 5.0f,
            25.7785873f, 24.1202869f, 0.486768275f, 23.2730083f, 2.52636266f, 7.991519f, 5.0f,
            30.7873535f, 26.505331f, 35.8619576f, 26.6459961f, 2.13138f, 0.169063509f, 5.0f,
            77.27618f, 25.64434f, 40.915493f, 24.5371666f, 2.63412833f, 11.9778872f, 5.0f,
            93.40898f, 28.3747921f, 117.736237f, 29.4082184f, 2.89896059f, 8.82342f, 5.0f,
            40.90225f, 27.0371037f, 77.29372f, 27.9615517f, 2.86604047f, 13.0416336f, 5.0f,
            117.6783f, 26.672205f, 92.43224f, 26.2679558f, 2.81967735f, 8.899357f, 5.0f,
            30.7937222f, 34.5162849f, 35.8633461f, 34.62367f, 2.10531449f, 0.08340271f, 5.0f,
            25.7806339f, 32.10544f, 0.48940146f, 31.298645f, 2.40564585f, 7.60908747f, 5.0f,
            0.474599957f, 33.6997643f, 25.7668343f, 34.5835037f, 2.92263722f, 9.245643f, 5.0f,
            35.8625f, 32.44607f, 30.8021832f, 32.3942757f, 2.03043485f, 0.08027485f, 5.0f,
            40.87875f, 35.0340958f, 78.27967f, 35.98309f, 3.19359136f, 14.9352131f, 5.0f,
            77.277504f, 33.6939735f, 40.8868561f, 32.490654f, 2.65336633f, 12.0763121f, 5.0f,
            93.41262f, 36.35777f, 117.740845f, 37.4164772f, 2.851775f, 8.680535f, 5.0f,
            117.679581f, 34.68337f, 93.40978f, 34.2698555f, 2.77174568f, 8.409934f, 5.0f,
            87.42357f, 33.9824066f, 83.28064f, 33.7440224f, 2.248966f, 1.16658974f, 0.0f,
            87.436554f, 26.1302719f, 83.23783f, 25.7164631f, 2.30767536f, 0.304257274f, 0.0f,
            83.31793f, 36.379f, 88.39519f, 36.2193f, 2.1462307f, 0.340698451f, 5.0f,
        ))

        private val DETAIL = Golden(9, 9, 152.572f, 74.22367f, floatArrayOf(
            89.9151154f, 33.84491f, 89.83424f, 27.7853832f, 3.05699348f, 2.31569767f, 7.0f,
            81.316124f, 34.7807961f, 88.41761f, 35.0948143f, 2.24133968f, 1.99154961f, 5.0f,
            29.3669834f, 0.4599692f, 28.3854218f, 31.83719f, 3.785763f, 14.8556042f, 7.0f,
            91.69858f, 89.43026f, 90.5983047f, 36.8434868f, 3.72257447f, 24.4751282f, 7.0f,
            88.40354f, 27.3628922f, 81.30088f, 27.0255928f, 2.161672f, 1.921366f, 5.0f,
            80.04374f, 0.490975142f, 80.2457047f, 25.7580338f, 4.121012f, 13.0161486f, 7.0f,
            35.9008942f, 89.43778f, 38.17457f, 34.8608055f, 3.02751279f, 20.671978f, 7.0f,
            80.68837f, 36.8383179f, 81.83289f, 89.4266f, 4.49984741f, 29.5869083f, 7.0f,
            38.9011269f, 23.7376766f, 38.8940735f, 0.504742265f, 2.027255f, 5.88738632f, 7.0f,
            79.88308f, 28.7519627f, 80.13553f, 32.8999519f, 2.26191783f, 0.5874857f, 0.0f,
            89.82793f, 25.7622356f, 90.09919f, 0.5017769f, 3.2904408f, 10.3903542f, 7.0f,
            36.8742752f, 25.6285839f, 29.7731342f, 25.320919f, 2.14947677f, 1.90975714f, 5.0f,
            28.3786373f, 34.8311958f, 26.071104f, 89.44986f, 4.591081f, 31.3728f, 7.0f,
            118.694496f, 28.6721573f, 91.40714f, 26.873867f, 3.54357052f, 12.1130514f, 5.0f,
            39.8718452f, 33.51997f, 78.3154f, 35.0286865f, 3.463692f, 16.6573925f, 5.0f,
            78.3069153f, 26.8891659f, 39.9238968f, 25.8488064f, 2.97445369f, 14.2763062f, 5.0f,
            92.36709f, 35.1089249f, 118.712715f, 36.29406f, 2.845671f, 9.38085f, 5.0f,
            26.78156f, 24.9053078f, 0.498633176f, 25.2177563f, 2.3322444f, 7.662818f, 5.0f,
            0.4897268f, 33.20303f, 25.7762661f, 32.59316f, 2.62848544f, 8.310578f, 5.0f,
        ))

        private val RAW = Golden(10, 8, 123.358086f, 63.4773865f, floatArrayOf(
            28.0880165f, 34.8224831f, 26.058651f, 89.44266f, 3.1032207f, 21.2019272f, 7.0f,
            29.3417034f, 0.454970062f, 28.5123749f, 24.7380657f, 2.99406f, 9.09343f, 7.0f,
            91.7776947f, 89.40998f, 90.44927f, 35.8574638f, 3.12956619f, 20.9559612f, 7.0f,
            80.3623352f, 35.8571f, 81.70182f, 89.4094849f, 3.15564275f, 21.13063f, 7.0f,
            79.42931f, 0.472741455f, 80.14199f, 25.7621136f, 3.14291763f, 9.939246f, 7.0f,
            90.3395157f, 25.7948265f, 89.46156f, 0.467691869f, 3.13346434f, 9.92616749f, 7.0f,
            38.3153267f, 31.8721676f, 39.4864578f, 0.4896556f, 2.77217031f, 10.8822775f, 7.0f,
            36.13887f, 89.44339f, 38.2321434f, 34.8233147f, 2.8346653f, 19.3679123f, 7.0f,
            90.46796f, 34.8457756f, 90.20963f, 28.753294f, 2.18954563f, 0.208621129f, 7.0f,
            26.7825356f, 25.1807556f, 0.485319227f, 24.503336f, 2.669824f, 8.779029f, 5.0f,
            28.4293232f, 26.7557335f, 28.2601547f, 31.83425f, 2.05271077f, 0.651906669f, 7.0f,
            0.483353436f, 32.57817f, 26.7822189f, 33.3289833f, 2.71119881f, 8.916313f, 5.0f,
            80.2263641f, 28.7617836f, 80.34081f, 32.8554649f, 2.132326f, 1.09155917f, 0.0f,
            78.31233f, 26.8099537f, 39.902607f, 25.6389027f, 2.751857f, 13.218399f, 5.0f,
            39.87194f, 33.7328033f, 78.31202f, 34.882412f, 2.66660786f, 12.8188066f, 5.0f,
            118.708595f, 27.9868126f, 92.41052f, 27.2735023f, 2.457666f, 8.081956f, 5.0f,
            92.4106f, 35.3076553f, 118.71003f, 36.0890579f, 2.49928832f, 8.219858f, 5.0f,
            82.2513657f, 34.90169f, 88.4203339f, 35.3186378f, 2.28806424f, 1.76839972f, 5.0f,
            88.4161758f, 27.3393116f, 82.2401657f, 26.8838043f, 2.163325f, 1.67462587f, 5.0f,
        ))

        private val EDGES_DETAIL_RAW = Golden(34, 24, 299.31546f, 208.404358f, floatArrayOf(
            80.27499f, 36.231884f, 90.39476f, 36.99222f, 4.48312569f, 5.68701172f, 5.0f,
            92.3902054f, 36.552f, 116.821678f, 37.75133f, 7.062203f, 21.5934734f, 5.0f,
            78.72817f, 0.479617536f, 79.1522751f, 24.7499332f, 3.13572979f, 9.514596f, 7.0f,
            30.8221817f, 35.0602875f, 36.85604f, 34.6585541f, 3.15781617f, 2.38700056f, 5.0f,
            91.61832f, 34.8302765f, 90.98478f, 27.7259884f, 2.69271874f, 2.4007206f, 7.0f,
            79.82808f, 37.8799629f, 79.74809f, 74.24787f, 3.05917478f, 13.9070072f, 7.0f,
            91.83349f, 69.19291f, 91.8131943f, 57.0700378f, 2.03710914f, 3.08695579f, 7.0f,
            82.2850342f, 28.2008266f, 88.47756f, 28.75996f, 3.2905283f, 2.55744767f, 5.0f,
            92.39794f, 28.5063953f, 116.718063f, 29.38439f, 3.92844629f, 11.9503164f, 5.0f,
            89.41822f, 26.4380035f, 80.30237f, 25.76653f, 2.81114769f, 3.211929f, 5.0f,
            38.8961525f, 24.0990314f, 28.7789345f, 24.3022728f, 3.151416f, 3.98624945f, 5.0f,
            107.606987f, 26.107605f, 92.41818f, 26.3077087f, 4.199729f, 7.9743f, 5.0f,
            30.787f, 26.8041744f, 35.89647f, 26.90709f, 3.11105347f, 1.9873817f, 5.0f,
            91.03461f, 24.7531242f, 91.25186f, 0.5035966f, 4.13073349f, 12.5215435f, 7.0f,
            88.73263f, 0.4970699f, 88.4399643f, 24.7481518f, 4.24732f, 12.8762f, 7.0f,
            60.06695f, 35.4790649f, 78.25028f, 36.4611626f, 7.060416f, 16.071125f, 5.0f,
            89.25995f, 37.881546f, 90.3208f, 89.41644f, 4.966281f, 31.9988766f, 7.0f,
            38.1884041f, 70.23357f, 37.7303963f, 60.0622063f, 2.33622527f, 2.97333336f, 7.0f,
            40.89873f, 27.186573f, 78.3245239f, 28.11229f, 3.70375371f, 17.33229f, 5.0f,
            40.11347f, 17.6731567f, 39.9434433f, 7.57500935f, 4.12485552f, 5.20741272f, 7.0f,
            39.266037f, 45.9476471f, 38.94632f, 35.8567657f, 3.09275913f, 3.903041f, 7.0f,
            76.26982f, 25.4140282f, 51.97459f, 24.9052067f, 4.377921f, 13.2982407f, 5.0f,
            30.580122f, 22.7311363f, 30.2033672f, 0.4981809f, 4.87863541f, 13.560257f, 7.0f,
            88.46813f, 34.22325f, 82.38197f, 33.4027061f, 3.67794466f, 2.823385f, 5.0f,
            28.4656639f, 68.1834641f, 28.50917f, 49.9969177f, 4.064556f, 9.240056f, 7.0f,
            36.0619545f, 31.80289f, 30.7586365f, 32.3408279f, 3.32064056f, 2.21259713f, 5.0f,
            26.8186035f, 89.39883f, 28.7755146f, 68.9969559f, 4.40772247f, 11.2923136f, 7.0f,
            9.595192f, 34.1834641f, 21.71859f, 34.21042f, 4.058361f, 6.150156f, 5.0f,
            82.94332f, 89.43172f, 82.13477f, 37.8500748f, 5.299954f, 34.17674f, 7.0f,
            26.0397587f, 49.99868f, 26.025938f, 68.18202f, 3.02646375f, 6.878905f, 7.0f,
            112.861862f, 26.82633f, 105.973038f, 25.12052f, 3.93128753f, 3.487484f, 5.0f,
            39.88998f, 35.37187f, 59.1457443f, 35.70333f, 5.13668251f, 12.365675f, 5.0f,
            24.9055824f, 80.24523f, 24.2732f, 89.56733f, 4.09950447f, 4.78797674f, 7.0f,
            81.8037643f, 24.7340679f, 81.14102f, 0.4821504f, 4.53557253f, 13.754673f, 7.0f,
            92.49416f, 56.0932732f, 92.36923f, 40.9095421f, 6.12688541f, 11.6290159f, 7.0f,
            27.2599716f, 34.84623f, 27.1983414f, 48.9917755f, 2.07739425f, 3.67326951f, 7.0f,
            35.4173279f, 57.0649376f, 35.25866f, 69.19728f, 4.15894175f, 6.307753f, 7.0f,
            36.825695f, 89.44566f, 37.2623863f, 81.28017f, 2.233092f, 2.28254533f, 7.0f,
            116.672607f, 34.2259369f, 92.42683f, 34.13774f, 4.0330286f, 12.2230721f, 5.0f,
            27.5208359f, 0.477102637f, 27.9353523f, 11.6477966f, 4.26236439f, 5.955792f, 7.0f,
            36.4910965f, 35.86173f, 36.6592522f, 56.06235f, 4.07389641f, 10.287262f, 7.0f,
            37.7623367f, 59.2383957f, 40.00598f, 45.64384f, 3.00931263f, 5.18296051f, 7.0f,
            37.7003555f, 81.1880341f, 38.9732361f, 69.09448f, 4.28263569f, 6.509796f, 7.0f,
            37.4494972f, 0.496471018f, 37.7781219f, 22.743681f, 5.154388f, 14.3354063f, 7.0f,
            93.58595f, 89.6106949f, 92.0563f, 69.2956848f, 5.28507233f, 13.4587793f, 7.0f,
            26.343977f, 69.17186f, 26.100853f, 74.3065f, 4.13143158f, 1.32732463f, 7.0f,
            35.3194466f, 68.7847443f, 36.7109947f, 77.2985f, 4.639236f, 5.002679f, 7.0f,
            78.2929f, 33.3503532f, 40.91424f, 32.5788f, 3.592489f, 16.7888775f, 5.0f,
            35.6211662f, 76.3651f, 33.85741f, 89.66438f, 5.006668f, 8.396014f, 7.0f,
            29.62181f, 49.0282555f, 29.4641685f, 35.8504944f, 4.13677645f, 6.814669f, 7.0f,
            51.02534f, 24.6852436f, 40.9120178f, 24.5415211f, 5.121762f, 6.475408f, 5.0f,
            25.7668724f, 31.7309456f, 0.481933355f, 31.5167484f, 4.01458931f, 12.6890364f, 5.0f,
            28.303587f, 12.6135168f, 28.0372257f, 22.7341f, 2.2586813f, 2.858386f, 7.0f,
            79.82637f, 76.17948f, 80.796524f, 82.4037552f, 1.99610054f, 1.57178617f, 7.0f,
            0.477723f, 26.03518f, 25.7831612f, 26.5722084f, 3.88947439f, 12.3058767f, 5.0f,
            26.0886326f, 75.11157f, 25.15942f, 79.58811f, 2.55646729f, 0.7305046f, 0.0f,
            22.7345257f, 23.8739281f, 10.6057625f, 23.7732353f, 6.08555365f, 9.226598f, 5.0f,
            80.74051f, 83.3018341f, 80.87327f, 89.40351f, 2.15155864f, 1.64140284f, 7.0f,
            10.544589f, 23.920496f, 0.4703164f, 23.4015f, 2.870385f, 3.61942339f, 5.0f,
        ))

        private val OFFSET_SCALE = Golden(10, 10, 556.1266f, 277.8885f, floatArrayOf(
            203.482681f, 218.871552f, 200.484085f, 97.533844f, 6.880514f, 104.390083f, 7.0f,
            200.396561f, 91.5858f, 198.925446f, 40.9474144f, 6.879355f, 43.5632973f, 7.0f,
            180.870575f, 113.730743f, 183.504959f, 218.8671f, 6.767162f, 88.96225f, 7.0f,
            96.5332f, 103.739975f, 98.85909f, 40.9753075f, 5.98274f, 46.9703026f, 7.0f,
            178.987869f, 40.9476433f, 180.291977f, 91.5232544f, 6.94385052f, 43.9132729f, 7.0f,
            76.30028f, 109.6501f, 72.28598f, 218.890442f, 6.73999071f, 92.09698f, 7.0f,
            76.94784f, 93.51588f, 76.6329041f, 103.669785f, 6.182952f, 7.851414f, 7.0f,
            180.518036f, 97.52752f, 180.722168f, 105.7041f, 4.24083138f, 4.335789f, 7.0f,
            78.97708f, 40.9018021f, 77.06334f, 87.53662f, 6.552506f, 38.2290154f, 7.0f,
            92.2074051f, 218.883347f, 96.5152054f, 105.608551f, 6.056228f, 85.81424f, 7.0f,
            73.5634f, 90.5156555f, 20.9661865f, 89.03992f, 5.39864f, 35.50815f, 5.0f,
            93.74713f, 91.1533356f, 79.561554f, 90.770874f, 4.256724f, 7.55075359f, 5.0f,
            176.62326f, 93.69233f, 99.8040848f, 91.31767f, 5.558358f, 53.39906f, 5.0f,
            257.4162f, 96.05363f, 204.819168f, 94.58658f, 5.05270052f, 33.23255f, 5.0f,
            79.5460739f, 106.687805f, 93.75197f, 107.375f, 4.133296f, 7.34822845f, 5.0f,
            99.74582f, 107.353111f, 178.583389f, 109.777153f, 5.561052f, 54.828373f, 5.0f,
            20.9704876f, 105.088921f, 73.56681f, 106.523323f, 5.41576052f, 35.6193733f, 5.0f,
            204.762558f, 110.552643f, 257.421875f, 112.125984f, 5.575246f, 36.7149544f, 5.0f,
            184.580521f, 109.888206f, 196.81134f, 110.252907f, 4.39987946f, 6.729757f, 5.0f,
            196.824768f, 94.3764f, 184.536743f, 93.78145f, 4.524166f, 6.957274f, 5.0f,
        ))
    }
}

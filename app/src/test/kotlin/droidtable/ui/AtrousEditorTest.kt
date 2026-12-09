// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.ModuleLayouts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AtrousEditor against darktable 5.6.2: the golden lines come from catmull_rom_set/catmull_rom_val/CurveDataSample
 * (curve_tools.c), dt_draw_curve_calc_value (draw.h) and _apply_mix/get_params/init_presets (atrous.c), copied
 * verbatim into a C program and compiled with droidtable-build\msys64\ucrt64\bin\gcc.exe (-O0 -ffp-contract=off).
 */
class AtrousEditorTest {
    private val golden = """        sample a 32768 34480 36444 38581 40812 43059 45243 47286 49108 50632 51778 52468 52624 52142 50801 48689 45963 42782 39302 35680 32074 28641 25538 22923 20953 19784 19548 20176 21512 23399 25678 28194 30788 33303 35583 37469 38805 39433 39193 37894 35646 32655 29127 25268 21286 17387 13776 10661 8248 6742 6352 7210 9088 11835 15323 19425 24012 28956 34131 39408 44659 49757 54574 58982
        sample b 13107 18465 24590 31126 37716 44003 49628 54235 57468 58967 58590 57218 55079 52277 48913 45088 40906 36468 31876 27233 22640 18199 14013 10183 6812 4002 1855 472 0 7243 34837 60798 65535 65535 65535 65535 65535 64622 63381 61885 60165 58250 56172 53960 51645 49257 46826 44384 41960 39585 37289 35102 33055 31178 29501 28056 26871 26046 26534 28299 30900 33898 36852 39321
        sample c 19660 19660 19660 19660 19660 19660 19502 20013 20487 20950 21429 21951 22540 23223 24006 24866 25781 26729 27685 28628 29534 30381 31145 31803 32333 32712 32962 33159 33298 33368 33359 33262 33066 32763 32341 31792 31105 30271 29241 26923 23403 19466 15898 13487 13017 14439 16751 19781 23365 27340 31544 35813 39984 43894 45874 45874 45874 45874 45874 45874 45874 45874 45874 45874
        value b 3e4ccccd 3f1d9f68 3f666666 3ec1a3bf 3eb317c2 3f800000 3f1f2584 3eee147b 3f19999a
        brush L 3f0402a9 3f47712b 3f47712a 3f0402a8 3f00033c 3f000000
        brush Lt 3c06641c 3d5b15bc 3e589fd6 3f01e9e9 3f3d05f8 3f26d000
        mix 3e851eb9 00000000 3f800000 00000000 3ed78d50 3f195810 3f7db22d 3d1374bc 3ef0a3d7 3f547ae1 3f7851ec 3df5c28f 3f04dd2f 3f800000 3f72f1ab 3e50e560 3f0a3d70 3f800000 3f70a3d8 3e75c28f
        preset coarse|7 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 3f400000 3f266666 3f0ccccd 3f000000 3f000000 3f000000 3f0ccccd 3f000000 3f000000 3f000000 3f000000 3f000000 3e4ccccd 3e8a3d71 3eae147b 3ed1eb85 3ef5c28f 3f000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000
        preset denoise & sharpen|7 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 3f000000 3f0aaaab 3f155555 3f200000 3f2aaaab 3f355555 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 00000000 3d088889 3d888889 3dcccccd 3e088889 3e2aaaab 00000000 3d4ccccd 3dcccccd 3e19999a 3e4ccccd 3e800000
        preset sharpen|7 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 3f000000 3f0aaaab 3f155555 3f200000 3f2aaaab 3f355555 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000
        preset denoise chroma|7 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 3dcccccc 3e4ccccc
        preset denoise|7 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 00000000 3d088889 3d888889 3dcccccd 3e088889 3e2aaaab 00000000 3d4ccccd 3dcccccd 3e19999a 3e4ccccd 3e800000
        preset bloom|7 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 3f000000 3ebd70a4 3ee147ae 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000
        preset clarity|7 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 3f19999a 3f19999a 3f19999a 3f19999a 3f19999a 3f19999a 3f0ccccd 3f0ccccd 3f0ccccd 3f0ccccd 3f0ccccd 3f0ccccd 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000 00000000
        preset deblur | large blur | strength 3|7 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 3f02589d 3f03b201 3f05f8e3 3f0abb5a 3f140949 3f1a542f 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f02589d 3f03b201 3f05f8e3 3f0abb5a 3f140949 3f1a542f 3a962736 3aec8054 3b3f1c69 3babb59d 3c204a48 3c52a17a 3a962736 3aec8054 3b3f1c69 3babb59d 3c204a48 3c52a17a
        preset deblur | medium blur | strength 3|7 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 3f0077cc 3f0148a0 3f030afe 3f075dba 3f1060c8 3f16914d 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f0077cc 3f0148a0 3f030afe 3f075dba 3f1060c8 3f16914d 396f9714 3a244fc0 3ac2bf94 3b6bb732 3c03063e 3c348a68 396f9714 3a244fc0 3ac2bf94 3b6bb732 3c03063e 3c348a68
        preset deblur | fine blur | strength 3|7 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 3f00000f 3f000325 3f00468b 3f028af6 3f09a587 3f0f0b89 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f00000f 3f000325 3f00468b 3f028af6 3f09a587 3f0f0b89 33ebc6a8 36c923b7 390d162e 3aa2bd7d 3b9a5874 3bf0b88b 33ebc6a8 36c923b7 390d162e 3aa2bd7d 3b9a5874 3bf0b88b
        preset deblur | large blur | strength 2|7 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 3f019069 3f0276ac 3f03fb42 3f072791 3f0d5b86 3f118d75 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f019069 3f0276ac 3f03fb42 3f072791 3f0d5b86 3f118d75 3a483448 3a9daae3 3afed08c 3b64f227 3bd5b860 3c0c6ba7 3a483448 3a9daae3 3afed08c 3b64f227 3bd5b860 3c0c6ba7
        preset deblur | medium blur | strength 2|7 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 3f004fdd 3f00db15 3f020754 3f04e926 3f0aeb30 3f0f0b89 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f004fdd 3f00db15 3f020754 3f04e926 3f0aeb30 3f0f0b89 391fba0d 39db1500 3a81d50d 3b1d24cc 3baeb2fd 3bf0b88b 391fba0d 39db1500 3a81d50d 3b1d24cc 3baeb2fd 3bf0b88b
        preset deblur | fine blur | strength 2|7 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 3f00000a 3f000218 3f002f07 3f01b1f9 3f066e5a 3f0a07b0 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f00000a 3f000218 3f002f07 3f01b1f9 3f066e5a 3f0a07b0 339d2f1b 368617cf 38bc1d93 3a58fca7 3b4dcb45 3ba07b07 339d2f1b 368617cf 38bc1d93 3a58fca7 3b4dcb45 3ba07b07
        preset deblur | large blur | strength 1|7 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 3f012c4e 3f01d901 3f02fc72 3f055dad 3f0a04a4 3f0d2a18 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f012c4e 3f01d901 3f02fc72 3f055dad 3f0a04a4 3f0d2a18 3a962736 3aec8054 3b3f1c69 3babb59d 3c204a48 3c52a17a 3a962736 3aec8054 3b3f1c69 3babb59d 3c204a48 3c52a17a
        preset deblur | medium blur | strength 1|7 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 3f003be6 3f00a450 3f01857f 3f03aedd 3f083064 3f0b48a6 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f003be6 3f00a450 3f01857f 3f03aedd 3f083064 3f0b48a6 396f9714 3a244fc0 3ac2bf94 3b6bb732 3c03063e 3c348a68 396f9714 3a244fc0 3ac2bf94 3b6bb732 3c03063e 3c348a68
        preset deblur | fine blur | strength 1|7 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 00000000 3e4ccccd 3ecccccd 3f19999a 3f4ccccd 3f800000 3f000007 3f000192 3f002346 3f01457b 3f04d2c4 3f0785c4 3f000000 3f000000 3f000000 3f000000 3f000000 3f000000 3f000007 3f000192 3f002346 3f01457b 3f04d2c4 3f0785c4 33ebc6a8 36c923b7 390d162e 3aa2bd7d 3b9a5874 3bf0b88b 33ebc6a8 36c923b7 390d162e 3aa2bd7d 3b9a5874 3bf0b88b
    """.trimIndent().lines().associate { line ->
        val key = when {
            line.startsWith("preset ") -> line.substringBeforeLast('|')
            line.startsWith("mix ") -> "mix"
            else -> line.split(' ').take(2).joinToString(" ")
        }
        key to line.removePrefix(key).trim().removePrefix("|").trim()
    }

    private fun bits(f: Float) = "%08x".format(java.lang.Float.floatToRawIntBits(f))

    /** The pointer goes through floats and the pick offset rounds, so drags compare within a few float steps. */
    private fun assertClose(expected: AtrousParams, actual: AtrousParams) {
        ModuleLayouts.ATROUS.forEach { assertEquals(it.id, expected[it], actual[it], 1e-6f) }
    }

    private fun samples(xs: FloatArray, ys: FloatArray) =
        AtrousCurve.sample(xs, ys)!!.joinToString(" ") { Math.round(it * 65536f).toString() }

    @Test
    fun curveSamplingMatchesCurveDataSample() {
        val xd = FloatArray(6) { it / 5f }
        assertEquals(golden.getValue("sample a"), samples(xd, floatArrayOf(0.5f, 0.8f, 0.3f, 0.6f, 0.1f, 0.9f)))
        val xb = floatArrayOf(0f, 0.15f, 0.45f, 0.5f, 0.9f, 1f)
        val yb = floatArrayOf(0.2f, 0.9f, 0f, 1f, 0.4f, 0.6f)
        assertEquals(golden.getValue("sample b"), samples(xb, yb))
        // knots inside (0, 1): flat before the first and after the last knot
        assertEquals(
            golden.getValue("sample c"),
            samples(floatArrayOf(0.1f, 0.2f, 0.4f, 0.6f, 0.7f, 0.85f), floatArrayOf(0.3f, 0.35f, 0.5f, 0.45f, 0.2f, 0.7f)),
        )
        val ts = floatArrayOf(0f, 0.07f, 0.15f, 0.31f, 0.47f, 0.5f, 0.77f, 0.95f, 1f)
        assertEquals(golden.getValue("value b"), ts.joinToString(" ") { bits(AtrousCurve.calcValue(xb, yb, it)) })
        // knots that are not increasing: no curve (desktop draws nothing, calc_value gives 0)
        assertEquals(null, AtrousCurve.sample(floatArrayOf(0f, .5f, .5f, .6f, .8f, 1f), FloatArray(6)))
        assertEquals(0f, AtrousCurve.calcValue(floatArrayOf(0f, .5f, .4f, .6f, .8f, 1f), FloatArray(6) { .7f }, .3f), 0f)
    }

    @Test
    fun brushAndMixMatchDesktop() {
        val p = AtrousParams.defaults()
        AtrousEditor.brush(p, AtrousEditor.L, 0.3, 0.9, 1f / 6)
        assertEquals(golden.getValue("brush L"), p.y[AtrousEditor.L].joinToString(" ") { bits(it) })
        AtrousEditor.brush(p, AtrousEditor.LT, 0.85, 0.65 + 0.1, 0.4f)
        assertEquals(golden.getValue("brush Lt"), p.y[AtrousEditor.LT].joinToString(" ") { bits(it) })
        val mixes = floatArrayOf(-2f, 0.3f, 1f, 1.7f, 2f)
        val mixed = mixes.joinToString(" ") { m ->
            val (x1, y1) = AtrousEditor.applyMix(1, 2, m, 0.47f, 0.83f)
            val (x2, y2) = AtrousEditor.applyMix(4, 5, m, 0.97f, 0.12f)
            listOf(x1, y1, x2, y2).joinToString(" ") { bits(it) }
        }
        assertEquals(golden.getValue("mix"), mixed)
    }

    @Test
    fun presetsAreDesktops() {
        assertEquals(16, AtrousEditor.PRESETS.size)
        AtrousEditor.PRESETS.forEach { (name, p) ->
            val expected = golden.getValue("preset $name").split(' ')
            assertEquals(name, "7", expected[0])
            assertEquals(name, 7, p.octaves)
            assertEquals(name, 1f, p.mix, 0f)
            val actual = (p.x.flatMap { it.toList() } + p.y.flatMap { it.toList() }).map { bits(it) }
            assertEquals(name, expected.drop(1), actual)
        }
        assertEquals(listOf("coarse", "denoise & sharpen", "sharpen", "denoise chroma", "denoise", "bloom", "clarity"),
            AtrousEditor.PRESETS.take(7).map { it.first })
    }

    @Test
    fun defaultsAndFieldMapping() {
        val d = AtrousParams.defaults()
        assertEquals(3, d.octaves)
        assertEquals(1f, d.mix, 0f)
        for (c in 0 until 5) for (k in 0 until 6) {
            assertEquals(k / 5f, d.x[c][k], 0f)
            assertEquals(if (c >= 3) 0f else 0.5f, d.y[c][k], 0f)
        }
        ModuleLayouts.ATROUS.forEach { assertEquals(it.id, it.neutral, d[it], 0f) }
        val p = d.copy().also { it.y[2][4] = 0.7f; it.x[3][1] = 0.25f; it.mix = 1.5f }
        assertEquals(
            listOf(ModuleLayouts.AT_MIX to 1.5f, ModuleLayouts.AT_X[3][1] to 0.25f, ModuleLayouts.AT_Y[2][4] to 0.7f),
            p.changes(d),
        )
        assertEquals(p, AtrousParams.read { p[it] })
        assertNotEquals(p, d)
    }

    @Test
    fun hoverPicksTheCurveNearestThePointer() {
        val p = AtrousParams.defaults().also { it.y[AtrousEditor.L][1] = 0.8f; it.y[AtrousEditor.LT][1] = 0.1f }
        val e = AtrousEditor(p)
        assertEquals(AtrousEditor.L, e.channel2)
        e.hover(0.22f, 0.2f, below = false) // nearest band 1: closer to the threshold curve
        assertEquals(AtrousEditor.LT, e.channel2)
        assertEquals(-1, e.xMove)
        e.hover(0.22f, 0.7f, below = false)
        assertEquals(AtrousEditor.L, e.channel2)
        // edges has no threshold curve
        e.selectChannel(AtrousEditor.S)
        e.hover(0.5f, 0.0f, below = false)
        assertEquals(AtrousEditor.S, e.channel2)
        // below the graph: the nearest x knot
        e.hover(0.62f, 0.5f, below = true)
        assertEquals(3, e.xMove)
        assertEquals(0.0, e.mouseY, 0.0)
        assertFalse(e.showsHover())
        e.release()
        assertEquals(-1, e.xMove)
        assertEquals(AtrousEditor.TABS, listOf("luma", "chroma", "edges"))
        assertEquals("contrasty" to "smooth", AtrousEditor.labels(AtrousEditor.C))
        assertEquals("smooth" to "noisy", AtrousEditor.labels(AtrousEditor.CT))
        assertEquals("bold" to "dull", AtrousEditor.labels(AtrousEditor.S))
    }

    @Test
    fun aDragRepaintsFromThePressSnapshotWithTheBrush() {
        val e = AtrousEditor(AtrousParams.defaults())
        e.touch(0.3f, 0.5f, below = false)
        assertTrue(e.dragging)
        assertTrue(e.inCurve)
        assertEquals(1f, e.drawMix(), 0f)
        // the pick offset: the curve (0.5) minus the pointer (0.5) is 0, so the brush pulls towards the pointer
        e.move(0.9f, 0.9f)
        val once = AtrousParams.defaults().also { AtrousEditor.brush(it, AtrousEditor.L, 0.3, 0.9, AtrousEditor.RADIUS_DEFAULT) }
        assertClose(once, e.params) // mouse_x stays at the press position, the drag is not accumulative
        val first = e.params
        e.move(0.9f, 0.9f)
        assertEquals(first, e.params)
        e.release()
        assertFalse(e.dragging)
        assertEquals(-1.0, e.mouseY, 0.0)
        // a press above the curve keeps the offset: the knot under the finger does not jump to it
        val f = AtrousEditor(AtrousParams.defaults())
        f.touch(0.4f, 0.8f, below = false)
        f.move(0.4f, 0.8f)
        assertClose(AtrousParams.defaults(), f.params)
    }

    @Test
    fun belowTheGraphTheInnerKnotsMoveWithinTheirNeighbours() {
        val e = AtrousEditor(AtrousParams.defaults())
        e.touch(0.41f, 0f, below = true)
        assertEquals(2, e.xMove)
        e.move(0.9f, 0.3f)
        assertEquals(0.6f - 0.001f, e.params.x[AtrousEditor.L][2], 0f)
        assertEquals(0.6f - 0.001f, e.params.x[AtrousEditor.LT][2], 0f) // the threshold curve follows
        assertEquals(0.4f, e.params.x[AtrousEditor.C][2], 0f)
        e.move(0.33f, 0.3f)
        assertEquals(0.33f, e.params.x[AtrousEditor.L][2], 0f)
        e.release()
        assertEquals(0.33f, e.xMarkers()[1], 0f)
        // the end knots never move
        val f = AtrousEditor(AtrousParams.defaults())
        f.touch(0.02f, 0f, below = true)
        assertEquals(0, f.xMove)
        f.move(0.1f, 0f)
        assertEquals(AtrousParams.defaults(), f.params)
    }

    @Test
    fun resetRadiusPresetsAndCancel() {
        val p = AtrousParams.defaults().also { it.y[AtrousEditor.CT][3] = 0.4f; it.x[AtrousEditor.CT][3] = 0.65f; it.y[AtrousEditor.C][3] = 0.9f }
        val e = AtrousEditor(p)
        e.selectChannel(AtrousEditor.C)
        e.touch(0.62f, 0.35f, below = false)
        assertEquals(AtrousEditor.CT, e.channel2)
        e.resetCurve()
        e.release()
        assertEquals(AtrousParams.defaults().y[AtrousEditor.CT].toList(), e.params.y[AtrousEditor.CT].toList())
        assertEquals(0.6f, e.params.x[AtrousEditor.CT][3], 0f)
        assertEquals(0.9f, e.params.y[AtrousEditor.C][3], 0f) // only the curve under the finger
        // the radius: desktop's scroll step and limits
        e.scroll(1)
        assertEquals(1f / 6 * 1.1f, e.radius, 1e-7f)
        repeat(100) { e.scroll(-1) }
        assertEquals(AtrousEditor.RADIUS_MIN, e.radius, 0f)
        e.scaleRadius(1000f)
        assertEquals(1f, e.radius, 0f)
        // a pinch during a drag restores the press-time params
        val g = AtrousEditor(AtrousParams.defaults())
        g.touch(0.5f, 0.5f, below = false)
        g.move(0.5f, 1f)
        assertNotEquals(AtrousParams.defaults(), g.params)
        g.cancelDrag()
        assertEquals(AtrousParams.defaults(), g.params)
        g.move(0.5f, 1f)
        assertEquals(AtrousParams.defaults(), g.params)
        // presets replace the params; sync is ignored during a drag
        g.applyPreset(6)
        assertEquals(AtrousEditor.PRESETS[6].second, g.params)
        g.touch(0.5f, 0.5f, below = false)
        g.sync(AtrousParams.defaults())
        assertEquals(AtrousEditor.PRESETS[6].second, g.params)
        g.release()
        g.sync(AtrousParams.defaults())
        assertEquals(AtrousParams.defaults(), g.params)
    }

    @Test
    fun theGraphDrawsLikeAreaDraw() {
        val p = AtrousParams.defaults().also { it.mix = 2f; it.y[AtrousEditor.L][0] = 0.7f }
        val e = AtrousEditor(p)
        val areas = e.areas()
        // the selected tab (luma) is drawn last at full alpha; luma and chroma are filled down to their threshold curve
        assertEquals(listOf(AtrousEditor.C, AtrousEditor.S, AtrousEditor.L), areas.map { it.colorChannel })
        assertEquals(listOf(false, false, true), areas.map { it.selected })
        assertEquals(1 + 63 + 64, areas[2].points.size)
        assertEquals(1f to 0f, areas[2].points.first())
        assertEquals(64 + 2, areas[1].points.size) // edges: from the bottom left to the bottom right
        // not touching: the mix applies (y[0] = 0.7 with mix 2 is 0.9)
        assertEquals(0.9f, areas[2].points[64].second, 1f / 65536)
        assertEquals(null, e.brushBand())
        e.touch(0.1f, 0.6f, below = false)
        assertEquals(0.7f, e.areas()[2].points[64].second, 1f / 65536) // in_curve: no mix while drawing
        assertEquals(2 * 64, e.brushBand()!!.size)
        assertEquals(6, e.knots().size)
        assertEquals(listOf(0.2f, 0.4f, 0.6f, 0.8f), e.xMarkers())
        assertTrue(e.circleY() in 0f..1f)
        // the threshold curve under the finger is drawn as the upper curve of its fill
        val t = AtrousEditor(AtrousParams.defaults())
        t.touch(0.5f, 0.05f, below = false)
        assertEquals(AtrousEditor.LT, t.channel2)
        assertEquals(AtrousEditor.L, t.areas()[2].colorChannel)
    }
}
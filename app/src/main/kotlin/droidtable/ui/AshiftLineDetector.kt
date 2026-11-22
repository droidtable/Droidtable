// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import java.util.Random
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.sqrt

/**
 * Result of ashift.c `line_detect` (and optionally `_remove_outliers`): all kept lines and desktop's counters.
 * [xOff]/[yOff] are `line_detect`'s offsets, which `_remove_outliers` uses for the image frame.
 */
data class AshiftDetection(
    val lines: List<AshiftLine>,
    val verticalCount: Int,
    val horizontalCount: Int,
    val verticalWeight: Float,
    val horizontalWeight: Float,
    val width: Int,
    val height: Int,
    val xOff: Int = 0,
    val yOff: Int = 0,
)

/**
 * The automatic structure detection of darktable 5.6.2's "rotate and perspective" module: ashift.c `line_detect`
 * with the LSD line segment detector (ashift_lsd.c `LineSegmentDetection`, R. Grompone von Gioi) and the outlier
 * removal `_remove_outliers`/`ransac`. Same float/double arithmetic as the C code. Pure JVM logic.
 */
object AshiftLineDetector {
    // dt_iop_ashift_enhance_t
    const val ENHANCE_NONE = 0
    const val ENHANCE_EDGES = 1
    const val ENHANCE_DETAIL = 2

    private const val MIN_LINE_LENGTH = 5
    private const val MAX_TANGENTIAL_DEVIATION = 30
    private const val LSD_SCALE = 0.99
    private const val LSD_SIGMA_SCALE = 0.6
    private const val LSD_QUANT = 2.0
    private const val LSD_ANG_TH = 22.5
    private const val LSD_LOG_EPS = 0.0
    private const val LSD_DENSITY_TH = 0.7
    private const val LSD_N_BINS = 1024
    private const val LSD_GAMMA = 0.45f
    private const val RANSAC_RUNS = 400
    private const val RANSAC_EPSILON = 2
    private const val RANSAC_EPSILON_STEP = 1
    private const val RANSAC_ELIMINATION_RATIO = 60
    private const val RANSAC_OPTIMIZATION_STEPS = 5
    private const val RANSAC_OPTIMIZATION_DRY_RUNS = 50
    private const val RANSAC_HURDLE = 5
    private const val M_PI_F = 3.1415927f

    /**
     * `line_detect`: [rgba] is width*height*4 floats (RGBA, roughly 0..1). `null` when no line is found.
     * Does not modify [rgba].
     */
    fun detect(
        rgba: FloatArray,
        width: Int,
        height: Int,
        enhance: Int,
        isRaw: Boolean,
        xOff: Int = 0,
        yOff: Int = 0,
        scale: Float = 1f,
    ): AshiftDetection? {
        require(width > 0 && height > 0) { "invalid size ${width}x$height" }
        require(rgba.size >= 4 * width * height) { "buffer too small" }
        val buf = rgba.copyOf(4 * width * height)

        if (isRaw) gammaCorrect(buf, width, height)
        if (enhance and ENHANCE_DETAIL != 0) detailEnhance(buf, width, height)

        val greyscale = DoubleArray(width * height)
        rgb2grey256(buf, greyscale, width, height)
        if (enhance and ENHANCE_EDGES != 0) edgeEnhance(greyscale, greyscale, width, height)

        val lsd = Lsd(greyscale, width, height).run(
            LSD_SCALE, LSD_SIGMA_SCALE, LSD_QUANT, LSD_ANG_TH, LSD_LOG_EPS, LSD_DENSITY_TH, LSD_N_BINS,
        )
        val linesCount = lsd.size / 7

        val lines = ArrayList<AshiftLine>(linesCount)
        var verticalCount = 0
        var horizontalCount = 0
        var verticalWeight = 0f
        var horizontalWeight = 0f
        for (n in 0 until linesCount) {
            val x1 = lsd[n * 7 + 0].toFloat()
            val y1 = lsd[n * 7 + 1].toFloat()
            val x2 = lsd[n * 7 + 2].toFloat()
            val y2 = lsd[n * 7 + 3].toFloat()

            // lines running along image borders are likely processing artifacts
            if ((abs(x1 - x2) < 1 && max(x1, x2) < 2) ||
                (abs(x1 - x2) < 1 && min(x1, x2) > (width - 3).toFloat()) ||
                (abs(y1 - y2) < 1 && max(y1, y2) < 2) ||
                (abs(y1 - y2) < 1 && min(y1, y2) > (height - 3).toFloat())
            ) continue

            val px1 = (xOff + x1) / scale
            val py1 = (yOff + y1) / scale
            val px2 = (xOff + x2) / scale
            val py2 = (yOff + y2) / scale

            val length = sqrt(((px2 - px1) * (px2 - px1) + (py2 - py1) * (py2 - py1)).toDouble()).toFloat()
            val lineWidth = (lsd[n * 7 + 4] / scale).toFloat()
            val weight = ((length * lineWidth).toDouble() * lsd[n * 7 + 5]).toFloat()

            val angle = atan2((py2 - py1).toDouble(), (px2 - px1).toDouble()).toFloat() / M_PI_F * 180f
            val vertical = abs(abs(angle) - 90f) < MAX_TANGENTIAL_DEVIATION
            val horizontal = abs(abs(abs(angle) - 90f) - 90f) < MAX_TANGENTIAL_DEVIATION
            val relevant = length > MIN_LINE_LENGTH

            var type = AshiftLine.IRRELEVANT
            if (vertical && relevant) {
                type = AshiftLine.VERTICAL_SELECTED
                verticalCount++
                verticalWeight += weight
            } else if (horizontal && relevant) {
                type = AshiftLine.HORIZONTAL_SELECTED
                horizontalCount++
                horizontalWeight += weight
            }
            lines += AshiftLine(px1, py1, px2, py2, type, lineWidth, weight)
        }
        if (lines.isEmpty()) return null
        return AshiftDetection(
            lines, verticalCount, horizontalCount, verticalWeight, horizontalWeight, width, height, xOff, yOff,
        )
    }

    /**
     * `_remove_outliers` (`ransac` per direction): returns the detection with SELECTED flags/counts updated like
     * desktop (weights unchanged). Like desktop, a direction with only one or two selected lines loses its selection.
     */
    fun removeOutliers(d: AshiftDetection, random: Random): AshiftDetection {
        val count = d.lines.size
        if (count < 1) return d
        val xmin = d.xOff
        val ymin = d.yOff
        val xmax = xmin + d.width
        val ymax = ymin + d.height

        val types = IntArray(count) { d.lines[it].type }
        val weights = FloatArray(count) { d.lines[it].weight }
        val homogeneous = FloatArray(3 * count)
        for (n in 0 until count) lineCoordinates(d.lines[n], homogeneous, 3 * n)

        val linesSet = IntArray(count)
        val inoutSet = IntArray(count)

        fun pass(wanted: Int, totalWeight: Float): Int {
            var nb = 0
            for (n in 0 until count) {
                if (types[n] and AshiftLine.MASK != wanted) continue
                linesSet[nb] = n
                inoutSet[nb] = 0
                nb++
            }
            if (nb > 2) ransac(homogeneous, weights, linesSet, inoutSet, nb, totalWeight, xmin, xmax, ymin, ymax, random)
            var selected = 0
            for (n in 0 until nb) {
                val m = linesSet[n]
                if (inoutSet[n] == 1) {
                    types[m] = types[m] or AshiftLine.SELECTED
                    selected++
                } else {
                    types[m] = types[m] and AshiftLine.SELECTED.inv()
                }
            }
            return selected
        }

        val verticalCount = pass(AshiftLine.VERTICAL_SELECTED, d.verticalWeight)
        val horizontalCount = pass(AshiftLine.HORIZONTAL_SELECTED, d.horizontalWeight)
        return d.copy(
            lines = d.lines.mapIndexed { n, l -> if (l.type == types[n]) l else l.copy(type = types[n]) },
            verticalCount = verticalCount,
            horizontalCount = horizontalCount,
        )
    }

    /**
     * Convenience for the app: an ARGB_8888 int array (android Bitmap.getPixels order, display-referred sRGB) to the
     * RGBA float buffer `line_detect` expects (channel/255f, alpha 1).
     */
    fun rgbaOf(argb: IntArray, width: Int, height: Int): FloatArray {
        val n = width * height
        require(argb.size >= n) { "pixel array too small" }
        val out = FloatArray(4 * n)
        for (k in 0 until n) {
            val c = argb[k]
            out[4 * k + 0] = ((c shr 16) and 0xff) / 255f
            out[4 * k + 1] = ((c shr 8) and 0xff) / 255f
            out[4 * k + 2] = (c and 0xff) / 255f
            out[4 * k + 3] = 1f
        }
        return out
    }

    /** [detect] + [removeOutliers], what desktop's "auto" structure button does (`_do_get_structure_auto`). */
    fun structure(
        rgba: FloatArray,
        width: Int,
        height: Int,
        enhance: Int,
        isRaw: Boolean,
        random: Random,
    ): AshiftDetection? = detect(rgba, width, height, enhance, isRaw)?.let { removeOutliers(it, random) }

    // ---------------------------------------------------------------------------------------------------------------
    // ashift.c preprocessing

    /** `gamma_correct`. */
    private fun gammaCorrect(buf: FloatArray, width: Int, height: Int) {
        val n = 4 * width * height
        var index = 0
        while (index < n) {
            for (c in 0 until 3) buf[index + c] = buf[index + c].pow(LSD_GAMMA)
            index += 4
        }
    }

    /** `rgb2grey256`: greyscale roughly in [0; 256]. */
    private fun rgb2grey256(input: FloatArray, out: DoubleArray, width: Int, height: Int) {
        for (index in 0 until width * height) {
            out[index] =
                (0.3f * input[4 * index + 0] + 0.59f * input[4 * index + 1] + 0.11f * input[4 * index + 2])
                    .toDouble() * 256.0
        }
    }

    private val HKERNEL = doubleArrayOf(1.0, 0.0, -1.0, 2.0, 0.0, -2.0, 1.0, 0.0, -1.0)
    private val VKERNEL = doubleArrayOf(1.0, 2.0, 1.0, 0.0, 0.0, 0.0, -1.0, -2.0, -1.0)

    /** `edge_enhance_1d`: Sobel in one direction, with the border filled from the inside. */
    private fun edgeEnhance1d(input: DoubleArray, out: DoubleArray, width: Int, height: Int, horizontal: Boolean) {
        val kernel = if (horizontal) HKERNEL else VKERNEL
        val kwidth = 3
        val khwidth = 1
        for (j in khwidth until height - khwidth) {
            for (i in khwidth until width - khwidth) {
                val inp = j * width + i
                var sum = 0.0
                for (jj in 0 until kwidth) {
                    val k = jj * kwidth
                    val l = (jj - khwidth) * width
                    for (ii in 0 until kwidth) sum += input[inp + l + ii - khwidth] * kernel[k + ii]
                }
                out[inp] = sum
            }
        }
        for (j in 0 until height) {
            var i = 0
            while (i < width) {
                var v = out[j * width + i]
                if (j < khwidth) {
                    v = out[(khwidth - j) * width + i]
                } else if (j >= height - khwidth) {
                    v = out[(j - khwidth) * width + i]
                } else if (i < khwidth) {
                    v = out[j * width + (khwidth - i)]
                } else if (i >= width - khwidth) {
                    v = out[j * width + (i - khwidth)]
                }
                out[j * width + i] = v
                // jump over center of image
                if (i == khwidth && j >= khwidth && j < height - khwidth) i = width - khwidth
                i++
            }
        }
    }

    /** `edge_enhance`: Sobel magnitude ([input] and [out] may be the same array). */
    private fun edgeEnhance(input: DoubleArray, out: DoubleArray, width: Int, height: Int) {
        // desktop mallocs these and reads two never-written top corner values; zeroed here
        val gx = DoubleArray(width * height)
        val gy = DoubleArray(width * height)
        edgeEnhance1d(input, gx, width, height, true)
        edgeEnhance1d(input, gy, width, height, false)
        for (k in 0 until width * height) out[k] = sqrt(gx[k] * gx[k] + gy[k] * gy[k])
    }

    /** `detail_enhance`: Lab detail boost with a bilateral grid, in place. */
    private fun detailEnhance(buf: FloatArray, width: Int, height: Int) {
        val sigmaR = 5.0f
        val sigmaS = min(width.toFloat(), height.toFloat()) * 0.02f
        val detail = 10.0f
        val n = 4 * width * height
        var index = 0
        while (index < n) {
            rec709ToLab(buf, index)
            index += 4
        }
        val b = Bilateral(width, height, sigmaS, sigmaR)
        b.splat(buf)
        b.blur()
        b.sliceToOutput(buf, detail)
        index = 0
        while (index < n) {
            labToLinearRgb(buf, index)
            index += 4
        }
    }

    // colorspaces_inline_conversions.h, D50
    private const val D50_X = 0.9642f
    private const val D50_Z = 0.8249f
    private const val D50_INV_X = 1.0f / 0.9642f
    private const val D50_INV_Z = 1.0f / 0.8249f
    private const val LAB_EPSILON = 216.0f / 24389.0f
    private const val LAB_KAPPA = 24389.0f / 27.0f

    private fun labF(x: Float): Float = if (x > LAB_EPSILON) cbrt(x) else (LAB_KAPPA * x + 16.0f) / 116.0f

    private fun labFInv(x: Float): Float =
        if (x > 0.20689655172413796f) x * x * x else (116.0f * x - 16.0f) / LAB_KAPPA

    /** `dt_Rec709_to_XYZ_D50` + `dt_XYZ_to_Lab`. */
    private fun rec709ToLab(p: FloatArray, i: Int) {
        val r = p[i]
        val g = p[i + 1]
        val b = p[i + 2]
        val x = 0.4360747f * r + 0.3850649f * g + 0.1430804f * b
        val y = 0.2225045f * r + 0.7168786f * g + 0.0606169f * b
        val z = 0.0139322f * r + 0.0971045f * g + 0.7141733f * b
        val f0 = labF(x * D50_INV_X)
        val f1 = labF(y * 1.0f)
        val f2 = labF(z * D50_INV_Z)
        p[i] = 116.0f * (f1 - 0.0f) - 16.0f
        p[i + 1] = 500.0f * (f0 - f1) - 0.0f
        p[i + 2] = -200.0f * (f2 - f1) - 0.0f
        p[i + 3] = 0.0f
    }

    /** `dt_Lab_to_XYZ` + `dt_XYZ_to_linearRGB`. */
    private fun labToLinearRgb(p: FloatArray, i: Int) {
        val s0 = (p[i + 1] + 0.0f) * (1.0f / 500.0f)
        val s1 = (p[i] + 16.0f) * (1.0f / 116.0f)
        val s2 = (p[i + 2] + 0.0f) * (-1.0f / 200.0f)
        val x = D50_X * labFInv(s0 + s1 * 1.0f)
        val y = 1.0f * labFInv(s1 + s1 * 0.0f)
        val z = D50_Z * labFInv(s2 + s1 * 1.0f)
        p[i] = 3.1338561f * x + -1.6168667f * y + -0.4906146f * z
        p[i + 1] = -0.9787684f * x + 1.9161415f * y + 0.0334540f * z
        p[i + 2] = 0.0719453f * x + -0.2289914f * y + 1.4052427f * z
        p[i + 3] = 0.0f
    }

    /** C `roundf` (half away from zero) for the non-negative values used here. */
    private fun roundf(x: Float): Int {
        val t = floor(x)
        return (if (x - t >= 0.5f) t + 1f else t).toInt()
    }

    private fun clamps(a: Float, l: Float, h: Float): Float = if (a > l) (if (a < h) a else h) else l

    /**
     * bilateral.c `dt_bilateral_t` with `init`, `splat`, `blur` and `slice_to_output`, single-threaded (one slice).
     */
    private class Bilateral(val width: Int, val height: Int, sigmaSIn: Float, sigmaRIn: Float) {
        val sizeX: Int
        val sizeY: Int
        val sizeZ: Int
        val sigmaS: Float
        val sigmaR: Float
        val sigmaSInv: Float
        val sigmaRInv: Float
        val buf: FloatArray

        init {
            // dt_bilateral_grid_size with L_range 100
            val lRange = 100.0f
            val sS = if (sigmaSIn < 0.5) 0.5f else sigmaSIn
            val gx = clampi(roundf(width / sS), 4, 3000).toFloat()
            val gy = clampi(roundf(height / sS), 4, 3000).toFloat()
            val gz = clampi(roundf(lRange / sigmaRIn), 4, 50).toFloat()
            val a = height / gy
            val b = width / gx
            sigmaS = if (a > b) a else b
            sigmaR = lRange / gz
            sigmaSInv = 1.0f / sigmaS
            sigmaRInv = 1.0f / sigmaR
            sizeX = ceil(width * sigmaSInv).toInt() + 1
            sizeY = ceil(height * sigmaSInv).toInt() + 1
            sizeZ = ceil(lRange * sigmaRInv).toInt() + 1
            val slicerows = sizeY + 2
            buf = FloatArray(sizeX * sizeZ * slicerows)
        }

        private fun clampi(a: Int, l: Int, h: Int): Int = if (a > l) (if (a < h) a else h) else l

        fun splat(input: FloatArray) {
            val ox = sizeZ
            val oy = sizeX * sizeZ
            val oz = 1
            val sigmaS2 = sigmaS * sigmaS
            val offsets = intArrayOf(0, ox, oy, ox + oy, oz, oz + ox, oz + oy, oz + oy + ox)
            val contrib = FloatArray(4)
            for (j in 0 until height) {
                val y = clamps(j * sigmaSInv, 0f, (sizeY - 1).toFloat())
                val yi = min(y.toInt(), sizeY - 2)
                val yf = y - yi
                val base = yi * oy
                for (i in 0 until width) {
                    val l = input[4 * (j * width + i)]
                    val x = clamps(i * sigmaSInv, 0f, (sizeX - 1).toFloat())
                    val z = clamps(l * sigmaRInv, 0f, (sizeZ - 1).toFloat())
                    val xi = min(x.toInt(), sizeX - 2)
                    val zi = min(z.toInt(), sizeZ - 2)
                    val xf = x - xi
                    val zf = z - zi
                    val gridIndex = base + xi * sizeZ + zi
                    contrib[0] = (1.0f - xf) * (1.0f - yf) * 100.0f / sigmaS2
                    contrib[1] = xf * (1.0f - yf) * 100.0f / sigmaS2
                    contrib[2] = (1.0f - xf) * yf * 100.0f / sigmaS2
                    contrib[3] = xf * yf * 100.0f / sigmaS2
                    for (k in 0 until 4) {
                        buf[gridIndex + offsets[k]] += contrib[k] * (1.0f - zf)
                        buf[gridIndex + offsets[k + 4]] += contrib[k] * zf
                    }
                }
            }
        }

        fun blur() {
            val ox = sizeZ
            val oy = sizeX * sizeZ
            val oz = 1
            blurLine(oz, oy, ox, sizeZ, sizeY, sizeX)
            blurLine(oz, ox, oy, sizeZ, sizeX, sizeY)
            blurLineZ(ox, oy, oz, sizeX, sizeY, sizeZ)
        }

        private fun blurLineZ(offset1: Int, offset2: Int, offset3: Int, size1: Int, size2: Int, size3: Int) {
            val w1 = 4f / 16f
            val w2 = 2f / 16f
            for (k in 0 until size1) {
                var index = k * offset1
                for (j in 0 until size2) {
                    var tmp1 = buf[index]
                    buf[index] = w1 * buf[index + offset3] + w2 * buf[index + 2 * offset3]
                    index += offset3
                    var tmp2 = buf[index]
                    buf[index] = w1 * (buf[index + offset3] - tmp1) + w2 * buf[index + 2 * offset3]
                    index += offset3
                    for (i in 2 until size3 - 2) {
                        val tmp3 = buf[index]
                        buf[index] = +w1 * (buf[index + offset3] - tmp2) + w2 * (buf[index + 2 * offset3] - tmp1)
                        index += offset3
                        tmp1 = tmp2
                        tmp2 = tmp3
                    }
                    val tmp3 = buf[index]
                    buf[index] = w1 * (buf[index + offset3] - tmp2) - w2 * tmp1
                    index += offset3
                    buf[index] = -w1 * tmp3 - w2 * tmp2
                    index += offset3
                    index += offset2 - offset3 * size3
                }
            }
        }

        private fun blurLine(offset1: Int, offset2: Int, offset3: Int, size1: Int, size2: Int, size3: Int) {
            val w0 = 6f / 16f
            val w1 = 4f / 16f
            val w2 = 1f / 16f
            for (k in 0 until size1) {
                var index = k * offset1
                for (j in 0 until size2) {
                    var tmp1 = buf[index]
                    buf[index] = buf[index] * w0 + w1 * buf[index + offset3] + w2 * buf[index + 2 * offset3]
                    index += offset3
                    var tmp2 = buf[index]
                    buf[index] = buf[index] * w0 + w1 * (buf[index + offset3] + tmp1) + w2 * buf[index + 2 * offset3]
                    index += offset3
                    for (i in 2 until size3 - 2) {
                        val tmp3 = buf[index]
                        buf[index] = buf[index] * w0 + w1 * (buf[index + offset3] + tmp2) +
                            w2 * (buf[index + 2 * offset3] + tmp1)
                        index += offset3
                        tmp1 = tmp2
                        tmp2 = tmp3
                    }
                    val tmp3 = buf[index]
                    buf[index] = buf[index] * w0 + w1 * (buf[index + offset3] + tmp2) + w2 * tmp1
                    index += offset3
                    buf[index] = buf[index] * w0 + w1 * tmp3 + w2 * tmp2
                    index += offset3
                    index += offset2 - offset3 * size3
                }
            }
        }

        /** `dt_bilateral_slice_to_output` with in == out. */
        fun sliceToOutput(out: FloatArray, detail: Float) {
            val norm = -detail * sigmaR * 0.04f
            val ox = sizeZ
            val oy = sizeX * sizeZ
            val oz = 1
            for (j in 0 until height) {
                for (i in 0 until width) {
                    val index = 4 * (j * width + i)
                    val l = out[index]
                    val x = clamps(i * sigmaSInv, 0f, (sizeX - 1).toFloat())
                    val y = clamps(j * sigmaSInv, 0f, (sizeY - 1).toFloat())
                    val z = clamps(l * sigmaRInv, 0f, (sizeZ - 1).toFloat())
                    val xi = min(x.toInt(), sizeX - 2)
                    val yi = min(y.toInt(), sizeY - 2)
                    val zi = min(z.toInt(), sizeZ - 2)
                    val xf = x - xi
                    val yf = y - yi
                    val zf = z - zi
                    val gi = (xi + yi * sizeX) * sizeZ + zi
                    val lOut = norm * (
                        buf[gi] * (1.0f - xf) * (1.0f - yf) * (1.0f - zf) +
                            buf[gi + ox] * (xf) * (1.0f - yf) * (1.0f - zf) +
                            buf[gi + oy] * (1.0f - xf) * (yf) * (1.0f - zf) +
                            buf[gi + ox + oy] * (xf) * (yf) * (1.0f - zf) +
                            buf[gi + oz] * (1.0f - xf) * (1.0f - yf) * (zf) +
                            buf[gi + ox + oz] * (xf) * (1.0f - yf) * (zf) +
                            buf[gi + oy + oz] * (1.0f - xf) * (yf) * (zf) +
                            buf[gi + ox + oy + oz] * (xf) * (yf) * (zf)
                        )
                    val v = out[index] + lOut
                    out[index] = if (0.0f > v) 0.0f else v
                }
            }
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // ashift.c outlier removal

    /** `vec3prodn` of (x1, y1, 1) and (x2, y2, 1) followed by `vec3lnorm`, written to [dst] at [o]. */
    private fun lineCoordinates(l: AshiftLine, dst: FloatArray, o: Int) {
        vec3prodn(dst, o, l.x1, l.y1, 1.0f, l.x2, l.y2, 1.0f)
        val sq = sqrt(dst[o] * dst[o] + dst[o + 1] * dst[o + 1])
        val f = if (sq > 0.0f) 1.0f / sq else 1.0f
        dst[o] *= f
        dst[o + 1] *= f
        dst[o + 2] *= f
    }

    private fun vec3prodn(
        dst: FloatArray, o: Int, a0: Float, a1: Float, a2: Float, b0: Float, b1: Float, b2: Float,
    ) {
        val l1 = a1 * b2 - a2 * b1
        val l2 = a2 * b0 - a0 * b2
        val l3 = a0 * b1 - a1 * b0
        val sq = sqrt(l1 * l1 + l2 * l2 + l3 * l3)
        val f = if (sq > 0.0f) 1.0f / sq else 1.0f
        dst[o] = l1 * f
        dst[o + 1] = l2 * f
        dst[o + 2] = l3 * f
    }

    /** `quickperm`; [i] is the one-element iteration state. */
    private fun quickperm(a: IntArray, p: IntArray, n: Int, i: IntArray): Boolean {
        if (i[0] >= n) return false
        p[i[0]]--
        val j = if (i[0] % 2 == 1) p[i[0]] else 0
        val tmp = a[j]
        a[j] = a[i[0]]
        a[i[0]] = tmp
        i[0] = 1
        while (p[i[0]] == 0) {
            p[i[0]] = i[0]
            i[0]++
        }
        return true
    }

    /** `shuffle` (Fisher-Yates) with [random] in place of `rand()`. */
    private fun shuffle(a: IntArray, n: Int, random: Random) {
        for (i in 0 until n) {
            val j = i + random.nextInt(n - i)
            val tmp = a[j]
            a[j] = a[i]
            a[i] = tmp
        }
    }

    private fun fact(n: Int): Int = if (n == 1) 1 else n * fact(n - 1)

    /** `ransac`: pseudo-RANSAC on vantage points with self-tuning epsilon. */
    private fun ransac(
        lineL: FloatArray,
        weights: FloatArray,
        indexSet: IntArray,
        inoutSet: IntArray,
        setCount: Int,
        totalWeight: Float,
        xmin: Int,
        xmax: Int,
        ymin: Int,
        ymax: Int,
        random: Random,
    ) {
        if (setCount < 3) return
        val bestSet = indexSet.copyOf(setCount)
        val bestInout = IntArray(setCount)
        var bestQuality = 0.0f

        var epsilon = 10.0f.pow(-RANSAC_EPSILON.toFloat())
        var epsilonStep = RANSAC_EPSILON_STEP.toFloat()
        var linesEliminated = 0
        var validRuns = 0

        val optiruns = RANSAC_OPTIMIZATION_STEPS * RANSAC_OPTIMIZATION_DRY_RUNS
        val riter = if (setCount > RANSAC_HURDLE) RANSAC_RUNS else fact(setCount)

        val perm = IntArray(setCount + 1) { it }
        val piter = intArrayOf(1)
        val inout = IntArray(setCount)
        val v = FloatArray(3)

        for (r in 0 until optiruns + riter) {
            if (setCount > RANSAC_HURDLE || r < optiruns) shuffle(indexSet, setCount, random)
            else quickperm(indexSet, perm, setCount, piter)

            var quality = 0.0f
            val l1 = 3 * indexSet[0]
            val l2 = 3 * indexSet[1]
            vec3prodn(
                v, 0, lineL[l1], lineL[l1 + 1], lineL[l1 + 2], lineL[l2], lineL[l2 + 1], lineL[l2 + 2],
            )
            val isNull = abs(v[0]) < 1e-10f && abs(v[1]) < 1e-10f && abs(v[2]) < 1e-10f
            if (isNull ||
                (abs(v[2]) > 0.0f && v[0] / v[2] >= xmin && v[1] / v[2] >= ymin &&
                    v[0] / v[2] <= xmax && v[1] / v[2] <= ymax)
            ) {
                quality = 0.0f
            } else {
                // vec3norm
                val sq = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
                val f = if (sq > 0.0f) 1.0f / sq else 1.0f
                v[0] *= f
                v[1] *= f
                v[2] *= f

                inout[0] = 1
                inout[1] = 1
                for (n in 2 until setCount) {
                    val l3 = 3 * indexSet[n]
                    val d = abs(v[0] * lineL[l3] + v[1] * lineL[l3 + 1] + v[2] * lineL[l3 + 2])
                    inout[n] = if (d < epsilon) 1 else 0
                    val q: Float
                    if (inout[n] == 1) {
                        val w = weights[indexSet[n]]
                        q = 0.33f / setCount.toFloat() +
                            0.33f * w / totalWeight +
                            0.33f * (1.0f - d / epsilon) * setCount.toFloat() * w / totalWeight
                    } else {
                        q = 0.0f
                        linesEliminated++
                    }
                    quality += q
                }
                validRuns++
            }

            if (r < optiruns) {
                if (r % RANSAC_OPTIMIZATION_DRY_RUNS == RANSAC_OPTIMIZATION_DRY_RUNS - 1 && validRuns > 0) {
                    val ratio = 100.0f * linesEliminated.toFloat() / (setCount.toFloat() * validRuns)
                    if (ratio < RANSAC_ELIMINATION_RATIO) {
                        epsilon = 10.0f.pow((log10(epsilon.toDouble()) - epsilonStep).toFloat())
                    } else if (ratio > RANSAC_ELIMINATION_RATIO) {
                        epsilon = 10.0f.pow((log10(epsilon.toDouble()) + epsilonStep).toFloat())
                    }
                    epsilonStep /= 2.0f
                    linesEliminated = 0
                    validRuns = 0
                }
            } else if (quality > bestQuality) {
                indexSet.copyInto(bestSet, 0, 0, setCount)
                inout.copyInto(bestInout, 0, 0, setCount)
                bestQuality = quality
            }
        }
        bestSet.copyInto(indexSet, 0, 0, setCount)
        bestInout.copyInto(inoutSet, 0, 0, setCount)
    }
}

/**
 * ashift_lsd.c `LineSegmentDetection` (LSD 1.6 by R. Grompone von Gioi et al.) on a greyscale [img] of X*Y doubles,
 * restricted to the code paths `line_detect` uses (no region image). [run] returns 7 doubles per segment:
 * x1, y1, x2, y2, width, p, -log10(NFA).
 */
private class Lsd(private val img: DoubleArray, private val sizeX: Int, private val sizeY: Int) {
    private lateinit var angles: DoubleArray
    private lateinit var modgrad: DoubleArray
    private lateinit var used: ByteArray
    private lateinit var regX: IntArray
    private lateinit var regY: IntArray
    private var xsize = 0
    private var ysize = 0
    private var regSize = 0
    private var regAngle = 0.0

    // pixels (x, y) roughly ordered by decreasing gradient magnitude (ll_angle's list_p)
    private lateinit var listX: IntArray
    private lateinit var listY: IntArray

    private class Rect {
        var x1 = 0.0; var y1 = 0.0; var x2 = 0.0; var y2 = 0.0
        var width = 0.0
        var x = 0.0; var y = 0.0
        var theta = 0.0
        var dx = 0.0; var dy = 0.0
        var prec = 0.0
        var p = 0.0

        fun copyFrom(o: Rect) {
            x1 = o.x1; y1 = o.y1; x2 = o.x2; y2 = o.y2; width = o.width; x = o.x; y = o.y
            theta = o.theta; dx = o.dx; dy = o.dy; prec = o.prec; p = o.p
        }
    }

    /** `rect_iter` with `ri_ini`, `ri_end` and `ri_inc`. */
    private class RectIter {
        val vx = DoubleArray(4)
        val vy = DoubleArray(4)
        var ys = 0.0
        var ye = 0.0
        var x = 0
        var y = 0

        fun ini(r: Rect) {
            val cx = DoubleArray(4)
            val cy = DoubleArray(4)
            cx[0] = r.x1 - r.dy * r.width / 2.0
            cy[0] = r.y1 + r.dx * r.width / 2.0
            cx[1] = r.x2 - r.dy * r.width / 2.0
            cy[1] = r.y2 + r.dx * r.width / 2.0
            cx[2] = r.x2 + r.dy * r.width / 2.0
            cy[2] = r.y2 - r.dx * r.width / 2.0
            cx[3] = r.x1 + r.dy * r.width / 2.0
            cy[3] = r.y1 - r.dx * r.width / 2.0
            val offset = if (r.x1 < r.x2 && r.y1 <= r.y2) 0
            else if (r.x1 >= r.x2 && r.y1 < r.y2) 1
            else if (r.x1 > r.x2 && r.y1 >= r.y2) 2
            else 3
            for (n in 0 until 4) {
                vx[n] = cx[(offset + n) % 4]
                vy[n] = cy[(offset + n) % 4]
            }
            x = ceil(vx[0]).toInt() - 1
            y = ceil(vy[0]).toInt()
            ys = -Double.MAX_VALUE
            ye = -Double.MAX_VALUE
            inc()
        }

        fun end(): Boolean = x.toDouble() > vx[2]

        fun inc() {
            if (!end()) y++
            while (y.toDouble() > ye && !end()) {
                x++
                if (end()) return
                ys = if (x.toDouble() < vx[3]) interLow(x.toDouble(), vx[0], vy[0], vx[3], vy[3])
                else interLow(x.toDouble(), vx[3], vy[3], vx[2], vy[2])
                ye = if (x.toDouble() < vx[1]) interHi(x.toDouble(), vx[0], vy[0], vx[1], vy[1])
                else interHi(x.toDouble(), vx[1], vy[1], vx[2], vy[2])
                y = ceil(ys).toInt()
            }
        }
    }

    private val iter = RectIter()

    fun run(
        scale: Double,
        sigmaScale: Double,
        quant: Double,
        angTh: Double,
        logEps: Double,
        densityTh: Double,
        nBins: Int,
    ): DoubleArray {
        val prec = angTh * Math.PI / 180.0
        val p = angTh / 180.0
        val rho = quant / sin(prec)

        if (scale != 1.0) {
            val scaled = gaussianSampler(img, sizeX, sizeY, scale, sigmaScale)
            llAngle(scaled, xsize, ysize, rho, nBins)
        } else {
            xsize = sizeX
            ysize = sizeY
            llAngle(img, xsize, ysize, rho, nBins)
        }

        val logNT = 5.0 * (log10(xsize.toDouble()) + log10(ysize.toDouble())) / 2.0 + log10(11.0)
        val minRegSize = (-logNT / log10(p)).toInt()

        used = ByteArray(xsize * ysize)
        regX = IntArray(xsize * ysize)
        regY = IntArray(xsize * ysize)

        var out = DoubleArray(7 * 16)
        var outSize = 0
        val rec = Rect()

        for (k in listX.indices) {
            val lx = listX[k]
            val ly = listY[k]
            if (used[lx + ly * xsize] != NOTUSED || angles[lx + ly * xsize] == NOTDEF) continue

            regionGrow(lx, ly, prec)
            if (regSize < minRegSize) continue

            region2rect(regAngle, prec, p, rec)
            if (!refine(prec, p, rec, densityTh)) continue

            val logNfa = rectImprove(rec, logNT, logEps)
            if (logNfa <= logEps) continue

            rec.x1 += 0.5; rec.y1 += 0.5
            rec.x2 += 0.5; rec.y2 += 0.5
            if (scale != 1.0) {
                rec.x1 /= scale; rec.y1 /= scale
                rec.x2 /= scale; rec.y2 /= scale
                rec.width /= scale
            }

            if (out.size < outSize + 7) out = out.copyOf(out.size * 2)
            out[outSize++] = rec.x1
            out[outSize++] = rec.y1
            out[outSize++] = rec.x2
            out[outSize++] = rec.y2
            out[outSize++] = rec.width
            out[outSize++] = rec.p
            out[outSize++] = logNfa
        }
        return out.copyOf(outSize)
    }

    /** `gaussian_sampler`: Gaussian sub-sampling; sets [xsize]/[ysize] to the output size. */
    private fun gaussianSampler(input: DoubleArray, inX: Int, inY: Int, scale: Double, sigmaScale: Double): DoubleArray {
        val n = ceil(inX * scale).toInt()
        val m = ceil(inY * scale).toInt()
        val aux = DoubleArray(n * inY)
        val out = DoubleArray(n * m)

        val sigma = if (scale < 1.0) sigmaScale / scale else sigmaScale
        val prec = 3.0
        val h = ceil(sigma * sqrt(2.0 * prec * ln(10.0))).toInt()
        val kdim = 1 + 2 * h
        val kernel = DoubleArray(kdim)

        val doubleXSize = 2 * inX
        val doubleYSize = 2 * inY

        for (x in 0 until n) {
            val xx = x.toDouble() / scale
            val xc = floor(xx + 0.5).toInt()
            gaussianKernel(kernel, sigma, h.toDouble() + xx - xc.toDouble())
            for (y in 0 until inY) {
                var sum = 0.0
                for (i in 0 until kdim) {
                    var j = xc - h + i
                    while (j < 0) j += doubleXSize
                    while (j >= doubleXSize) j -= doubleXSize
                    if (j >= inX) j = doubleXSize - 1 - j
                    sum += input[j + y * inX] * kernel[i]
                }
                aux[x + y * n] = sum
            }
        }
        for (y in 0 until m) {
            val yy = y.toDouble() / scale
            val yc = floor(yy + 0.5).toInt()
            gaussianKernel(kernel, sigma, h.toDouble() + yy - yc.toDouble())
            for (x in 0 until n) {
                var sum = 0.0
                for (i in 0 until kdim) {
                    var j = yc - h + i
                    while (j < 0) j += doubleYSize
                    while (j >= doubleYSize) j -= doubleYSize
                    if (j >= inY) j = doubleYSize - 1 - j
                    sum += aux[x + j * n] * kernel[i]
                }
                out[x + y * n] = sum
            }
        }
        xsize = n
        ysize = m
        return out
    }

    /** `gaussian_kernel`. */
    private fun gaussianKernel(kernel: DoubleArray, sigma: Double, mean: Double) {
        var sum = 0.0
        for (i in kernel.indices) {
            val v = (i.toDouble() - mean) / sigma
            kernel[i] = exp(-0.5 * v * v)
            sum += kernel[i]
        }
        if (sum >= 0.0) for (i in kernel.indices) kernel[i] /= sum
    }

    /** `ll_angle`: level-line angles, gradient magnitude and the pseudo-ordered pixel list. */
    private fun llAngle(input: DoubleArray, p: Int, n: Int, threshold: Double, nBins: Int) {
        val g = DoubleArray(p * n)
        val mod = DoubleArray(p * n)
        for (x in 0 until p) g[(n - 1) * p + x] = NOTDEF
        for (y in 0 until n) g[p * y + p - 1] = NOTDEF

        var maxGrad = 0.0
        for (x in 0 until p - 1) {
            for (y in 0 until n - 1) {
                val adr = y * p + x
                val com1 = input[adr + p + 1] - input[adr]
                val com2 = input[adr + 1] - input[adr + p]
                val gx = com1 + com2
                val gy = com1 - com2
                val norm2 = gx * gx + gy * gy
                val norm = sqrt(norm2 / 4.0)
                mod[adr] = norm
                if (norm <= threshold) {
                    g[adr] = NOTDEF
                } else {
                    g[adr] = atan2(gx, -gy)
                    if (norm > maxGrad) maxGrad = norm
                }
            }
        }

        // bin by gradient magnitude, then list the bins from the highest down, each in insertion order
        val count = max(p - 1, 0) * max(n - 1, 0)
        val bin = IntArray(count)
        val binCount = IntArray(nBins)
        var c = 0
        for (x in 0 until p - 1) {
            for (y in 0 until n - 1) {
                val norm = mod[y * p + x]
                var i = (norm * nBins.toDouble() / maxGrad).toInt()
                if (i >= nBins || i < 0) i = nBins - 1
                bin[c++] = i
                binCount[i]++
            }
        }
        val start = IntArray(nBins)
        var pos = 0
        for (i in nBins - 1 downTo 0) {
            start[i] = pos
            pos += binCount[i]
        }
        listX = IntArray(count)
        listY = IntArray(count)
        c = 0
        for (x in 0 until p - 1) {
            for (y in 0 until n - 1) {
                val at = start[bin[c++]]++
                listX[at] = x
                listY[at] = y
            }
        }
        angles = g
        modgrad = mod
    }

    /** `isaligned`. */
    private fun isAligned(x: Int, y: Int, thetaIn: Double, prec: Double): Boolean {
        val a = angles[x + y * xsize]
        if (a == NOTDEF) return false
        var theta = thetaIn - a
        if (theta < 0.0) theta = -theta
        if (theta > M_3_2_PI) {
            theta -= M_2__PI
            if (theta < 0.0) theta = -theta
        }
        return theta <= prec
    }

    /** `rect_nfa`. */
    private fun rectNfa(rec: Rect, logNT: Double): Double {
        var pts = 0
        var alg = 0
        iter.ini(rec)
        while (!iter.end()) {
            val x = iter.x
            val y = iter.y
            if (x >= 0 && y >= 0 && x < xsize && y < ysize) {
                ++pts
                if (isAligned(x, y, rec.theta, rec.prec)) ++alg
            }
            iter.inc()
        }
        return nfa(pts, alg, rec.p, logNT)
    }

    /** `get_theta`. */
    private fun getTheta(x: Double, y: Double, regAngle: Double, prec: Double): Double {
        var ixx = 0.0
        var iyy = 0.0
        var ixy = 0.0
        for (i in 0 until regSize) {
            val weight = modgrad[regX[i] + regY[i] * xsize]
            ixx += (regY[i].toDouble() - y) * (regY[i].toDouble() - y) * weight
            iyy += (regX[i].toDouble() - x) * (regX[i].toDouble() - x) * weight
            ixy -= (regX[i].toDouble() - x) * (regY[i].toDouble() - y) * weight
        }
        val lambda = 0.5 * (ixx + iyy - sqrt((ixx - iyy) * (ixx - iyy) + 4.0 * ixy * ixy))
        var theta = if (abs(ixx) > abs(iyy)) atan2(lambda - ixx, ixy) else atan2(ixy, lambda - iyy)
        if (angleDiff(theta, regAngle) > prec) theta += Math.PI
        return theta
    }

    /** `region2rect`. */
    private fun region2rect(regAngle: Double, prec: Double, p: Double, rec: Rect) {
        var x = 0.0
        var y = 0.0
        var sum = 0.0
        for (i in 0 until regSize) {
            val weight = modgrad[regX[i] + regY[i] * xsize]
            x += regX[i].toDouble() * weight
            y += regY[i].toDouble() * weight
            sum += weight
        }
        x /= sum
        y /= sum

        val theta = getTheta(x, y, regAngle, prec)

        val dx = cos(theta)
        val dy = sin(theta)
        var lMin = 0.0
        var lMax = 0.0
        var wMin = 0.0
        var wMax = 0.0
        for (i in 0 until regSize) {
            val l = (regX[i].toDouble() - x) * dx + (regY[i].toDouble() - y) * dy
            val w = -(regX[i].toDouble() - x) * dy + (regY[i].toDouble() - y) * dx
            if (l > lMax) lMax = l
            if (l < lMin) lMin = l
            if (w > wMax) wMax = w
            if (w < wMin) wMin = w
        }

        rec.x1 = x + lMin * dx
        rec.y1 = y + lMin * dy
        rec.x2 = x + lMax * dx
        rec.y2 = y + lMax * dy
        rec.width = wMax - wMin
        rec.x = x
        rec.y = y
        rec.theta = theta
        rec.dx = dx
        rec.dy = dy
        rec.prec = prec
        rec.p = p
        if (rec.width < 1.0) rec.width = 1.0
    }

    /** `region_grow`: sets [regSize], [regX]/[regY] and [regAngle]. */
    private fun regionGrow(x: Int, y: Int, prec: Double) {
        regSize = 1
        regX[0] = x
        regY[0] = y
        regAngle = angles[x + y * xsize]
        var sumdx = cos(regAngle)
        var sumdy = sin(regAngle)
        used[x + y * xsize] = USED

        var i = 0
        while (i < regSize) {
            for (xx in regX[i] - 1..regX[i] + 1) {
                for (yy in regY[i] - 1..regY[i] + 1) {
                    if (xx >= 0 && yy >= 0 && xx < xsize && yy < ysize &&
                        used[xx + yy * xsize] != USED && isAligned(xx, yy, regAngle, prec)
                    ) {
                        used[xx + yy * xsize] = USED
                        regX[regSize] = xx
                        regY[regSize] = yy
                        ++regSize
                        sumdx += cos(angles[xx + yy * xsize])
                        sumdy += sin(angles[xx + yy * xsize])
                        regAngle = atan2(sumdy, sumdx)
                    }
                }
            }
            i++
        }
    }

    /** `rect_improve`. */
    private fun rectImprove(rec: Rect, logNT: Double, logEps: Double): Double {
        val r = Rect()
        val delta = 0.5
        val delta2 = delta / 2.0

        var logNfa = rectNfa(rec, logNT)
        if (logNfa > logEps) return logNfa

        // try finer precisions
        r.copyFrom(rec)
        for (n in 0 until 5) {
            r.p /= 2.0
            r.prec = r.p * Math.PI
            val logNfaNew = rectNfa(r, logNT)
            if (logNfaNew > logNfa) {
                logNfa = logNfaNew
                rec.copyFrom(r)
            }
        }
        if (logNfa > logEps) return logNfa

        // try to reduce width
        r.copyFrom(rec)
        for (n in 0 until 5) {
            if ((r.width - delta) >= 0.5) {
                r.width -= delta
                val logNfaNew = rectNfa(r, logNT)
                if (logNfaNew > logNfa) {
                    rec.copyFrom(r)
                    logNfa = logNfaNew
                }
            }
        }
        if (logNfa > logEps) return logNfa

        // try to reduce one side of the rectangle
        r.copyFrom(rec)
        for (n in 0 until 5) {
            if ((r.width - delta) >= 0.5) {
                r.x1 += -r.dy * delta2
                r.y1 += r.dx * delta2
                r.x2 += -r.dy * delta2
                r.y2 += r.dx * delta2
                r.width -= delta
                val logNfaNew = rectNfa(r, logNT)
                if (logNfaNew > logNfa) {
                    rec.copyFrom(r)
                    logNfa = logNfaNew
                }
            }
        }
        if (logNfa > logEps) return logNfa

        // try to reduce the other side of the rectangle
        r.copyFrom(rec)
        for (n in 0 until 5) {
            if ((r.width - delta) >= 0.5) {
                r.x1 -= -r.dy * delta2
                r.y1 -= r.dx * delta2
                r.x2 -= -r.dy * delta2
                r.y2 -= r.dx * delta2
                r.width -= delta
                val logNfaNew = rectNfa(r, logNT)
                if (logNfaNew > logNfa) {
                    rec.copyFrom(r)
                    logNfa = logNfaNew
                }
            }
        }
        if (logNfa > logEps) return logNfa

        // try even finer precisions
        r.copyFrom(rec)
        for (n in 0 until 5) {
            r.p /= 2.0
            r.prec = r.p * Math.PI
            val logNfaNew = rectNfa(r, logNT)
            if (logNfaNew > logNfa) {
                logNfa = logNfaNew
                rec.copyFrom(r)
            }
        }
        return logNfa
    }

    private fun rectDensity(rec: Rect): Double = regSize.toDouble() / (dist(rec.x1, rec.y1, rec.x2, rec.y2) * rec.width)

    /** `reduce_region_radius`. */
    private fun reduceRegionRadius(regAngle: Double, prec: Double, p: Double, rec: Rect, densityTh: Double): Boolean {
        var density = rectDensity(rec)
        if (density >= densityTh) return true

        val xc = regX[0].toDouble()
        val yc = regY[0].toDouble()
        val radius1 = dist(xc, yc, rec.x1, rec.y1)
        val radius2 = dist(xc, yc, rec.x2, rec.y2)
        var rad = if (radius1 > radius2) radius1 else radius2

        while (density < densityTh) {
            rad *= 0.75
            var i = 0
            while (i < regSize) {
                if (dist(xc, yc, regX[i].toDouble(), regY[i].toDouble()) > rad) {
                    used[regX[i] + regY[i] * xsize] = NOTUSED
                    regX[i] = regX[regSize - 1]
                    regY[i] = regY[regSize - 1]
                    --regSize
                    --i
                }
                i++
            }
            if (regSize < 2) return false
            region2rect(regAngle, prec, p, rec)
            density = rectDensity(rec)
        }
        return true
    }

    /** `refine`. */
    private fun refine(prec: Double, p: Double, rec: Rect, densityTh: Double): Boolean {
        var density = rectDensity(rec)
        if (density >= densityTh) return true

        // first try: reduce angle tolerance
        val xc = regX[0].toDouble()
        val yc = regY[0].toDouble()
        val angC = angles[regX[0] + regY[0] * xsize]
        var sum = 0.0
        var sSum = 0.0
        var n = 0
        for (i in 0 until regSize) {
            used[regX[i] + regY[i] * xsize] = NOTUSED
            if (dist(xc, yc, regX[i].toDouble(), regY[i].toDouble()) < rec.width) {
                val angle = angles[regX[i] + regY[i] * xsize]
                val angD = angleDiffSigned(angle, angC)
                sum += angD
                sSum += angD * angD
                ++n
            }
        }
        if (n == 0) return false
        val meanAngle = sum / n.toDouble()
        val tau = 2.0 * sqrt((sSum - 2.0 * meanAngle * sum) / n.toDouble() + meanAngle * meanAngle)

        regionGrow(regX[0], regY[0], tau)
        val regAngle = this.regAngle
        if (regSize < 2) return false

        region2rect(regAngle, prec, p, rec)
        density = rectDensity(rec)

        // second try: reduce region radius
        if (density < densityTh) return reduceRegionRadius(regAngle, prec, p, rec, densityTh)
        return true
    }

    companion object {
        private const val NOTDEF = -1024.0
        private const val M_3_2_PI = Math.PI * 3.0 / 2.0
        private const val M_2__PI = 2.0 * Math.PI
        private const val NOTUSED: Byte = 0
        private const val USED: Byte = 1
        private const val RELATIVE_ERROR_FACTOR = 100.0
        private const val DBL_EPSILON = 2.220446049250313e-16
        private const val M_LN10 = 2.30258509299404568402

        /** `double_equal`. */
        private fun doubleEqual(a: Double, b: Double): Boolean {
            if (a == b) return true
            val absDiff = abs(a - b)
            val aa = abs(a)
            val bb = abs(b)
            var absMax = if (aa > bb) aa else bb
            if (absMax < java.lang.Double.MIN_NORMAL) absMax = java.lang.Double.MIN_NORMAL
            return (absDiff / absMax) <= (RELATIVE_ERROR_FACTOR * DBL_EPSILON)
        }

        private fun dist(x1: Double, y1: Double, x2: Double, y2: Double): Double =
            sqrt((x2 - x1) * (x2 - x1) + (y2 - y1) * (y2 - y1))

        private fun angleDiff(aIn: Double, b: Double): Double {
            var a = aIn - b
            while (a <= -Math.PI) a += M_2__PI
            while (a > Math.PI) a -= M_2__PI
            if (a < 0.0) a = -a
            return a
        }

        private fun angleDiffSigned(aIn: Double, b: Double): Double {
            var a = aIn - b
            while (a <= -Math.PI) a += M_2__PI
            while (a > Math.PI) a -= M_2__PI
            return a
        }

        private val Q = doubleArrayOf(
            75122.6331530, 80916.6278952, 36308.2951477, 8687.24529705, 1168.92649479, 83.8676043424, 2.50662827511,
        )

        private fun logGammaLanczos(x: Double): Double {
            var a = (x + 0.5) * ln(x + 5.5) - (x + 5.5)
            var b = 0.0
            for (n in 0 until 7) {
                a -= ln(x + n.toDouble())
                b += Q[n] * x.pow(n.toDouble())
            }
            return a + ln(b)
        }

        private fun logGammaWindschitl(x: Double): Double =
            0.918938533204673 + (x - 0.5) * ln(x) - x + 0.5 * x * ln(x * sinh(1 / x) + 1 / (810.0 * x.pow(6.0)))

        private fun logGamma(x: Double): Double = if (x > 15.0) logGammaWindschitl(x) else logGammaLanczos(x)

        /** `nfa`: -log10(NFA) of [k] aligned points among [n] with probability [p]. */
        private fun nfa(n: Int, k: Int, p: Double, logNT: Double): Double {
            val tolerance = 0.1
            if (n == 0 || k == 0) return -logNT
            if (n == k) return -logNT - n.toDouble() * log10(p)

            val pTerm = p / (1.0 - p)
            val log1term = logGamma(n.toDouble() + 1.0) - logGamma(k.toDouble() + 1.0) -
                logGamma((n - k).toDouble() + 1.0) + k.toDouble() * ln(p) + (n - k).toDouble() * ln(1.0 - p)
            var term = exp(log1term)

            if (doubleEqual(term, 0.0)) {
                return if (k.toDouble() > n.toDouble() * p) -log1term / M_LN10 - logNT else -logNT
            }

            var binTail = term
            for (i in k + 1..n) {
                val binTerm = (n - i + 1).toDouble() * (1.0 / i.toDouble())
                val multTerm = binTerm * pTerm
                term *= multTerm
                binTail += term
                if (binTerm < 1.0) {
                    val err = term * ((1.0 - multTerm.pow((n - i + 1).toDouble())) / (1.0 - multTerm) - 1.0)
                    if (err < tolerance * abs(-log10(binTail) - logNT) * binTail) break
                }
            }
            return -log10(binTail) - logNT
        }

        private fun interLow(x: Double, x1: Double, y1: Double, x2: Double, y2: Double): Double {
            if (doubleEqual(x1, x2) && y1 < y2) return y1
            if (doubleEqual(x1, x2) && y1 > y2) return y2
            return y1 + (x - x1) * (y2 - y1) / (x2 - x1)
        }

        private fun interHi(x: Double, x1: Double, y1: Double, x2: Double, y2: Double): Double {
            if (doubleEqual(x1, x2) && y1 < y2) return y2
            if (doubleEqual(x1, x2) && y1 > y2) return y1
            return y1 + (x - x1) * (y2 - y1) / (x2 - x1)
        }
    }
}

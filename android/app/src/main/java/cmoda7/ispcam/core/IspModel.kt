// SPDX-License-Identifier: MIT
package cmoda7.ispcam.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Settings of one frame; the names follow model/isp_model.py. */
data class IspConfig(
    val width: Int = 640,
    val height: Int = 480,
    val bayer: Int = 0,                                 // 0 RGGB, 1 GRBG, 2 GBRG, 3 BGGR
    val blc: List<Int> = listOf(0, 0, 0, 0),            // R, Gr, Gb, B
    val dpcEn: Boolean = true,
    val dpcThr: Int = 48,
    val awbEn: Boolean = false,
    val gain: List<Int> = listOf(256, 256, 256),        // R, G, B (U4.8)
    val ccmEn: Boolean = true,
    val ccm: List<Int> = IDENTITY_CCM,                  // S3.8, row-major
    val gammaEn: Boolean = true,
    val cscEn: Boolean = false,
) {
    val pixels get() = width * height

    val ctrl
        get() = bayer or (dpcEn.bit shl 2) or (awbEn.bit shl 3) or (ccmEn.bit shl 4) or
            (gammaEn.bit shl 5) or (cscEn.bit shl 6)

    companion object {
        const val MIN_SIZE = 4
        const val MAX_WIDTH = 1024
        const val MAX_HEIGHT = 4095
        val IDENTITY_CCM = listOf(256, 0, 0, 0, 256, 0, 0, 0, 256)
        private val Boolean.bit get() = if (this) 1 else 0
    }
}

/** Largest sample value: the ISP works on 10 bits. */
const val RAW_MAX = 1023

/** CFA site of pixel (x, y): 0 red, 1 green in a red row, 2 green in a blue row, 3 blue. */
fun cfaSite(x: Int, y: Int, bayer: Int) =
    (((y xor (bayer shr 1)) and 1) shl 1) or ((x xor bayer) and 1)

/** The gamma table the board powers up with (rtl/gamma_srgb.vh). */
fun srgbLut() = ByteArray(RAW_MAX + 1) { i ->
    val x = i.toDouble() / RAW_MAX
    val y = if (x <= 0.0031308) 12.92 * x else 1.055 * x.pow(1 / 2.4) - 0.055
    Math.round(255 * y).toInt().toByte()
}

/**
 * Bit-exact Kotlin port of model/isp_model.py, and therefore of the RTL.
 * IspModelTest compares it with vectors written by the Python model.
 * Stateful because of the AWB loop: call [process] once per frame, in order.
 */
class IspModel(var cfg: IspConfig, private val lut: ByteArray = srgbLut()) {
    /** Red and blue gain registers. */
    var awbGain = Pair(cfg.gain[0], cfg.gain[2])
        private set

    /** Red, green and blue sums of the last frame, after white balance. */
    var sums = longArrayOf(0, 0, 0)
        private set
    private var pending: LongArray? = null

    /** [raw] holds width * height samples; returns R, G, B (or Y, Cb, Cr) bytes. */
    fun process(raw: ShortArray): ByteArray {
        require(raw.size == cfg.pixels) { "frame has ${raw.size} samples, expected ${cfg.pixels}" }
        if (!cfg.awbEn) awbGain = Pair(cfg.gain[0], cfg.gain[2])
        val (gainR, gainB) = awbGain                    // latched at the start of this frame
        pending?.let { if (cfg.awbEn) awbGain = awbUpdate(awbGain, it) }
        val x = whiteBalance(defects(blackLevel(raw)), gainR, gainB)
        sums = sumsOf(x)
        pending = sums
        return colour(x)
    }

    private fun blackLevel(raw: ShortArray): IntArray {
        val w = cfg.width
        return IntArray(raw.size) { i ->
            max(raw[i] - cfg.blc[cfaSite(i % w, i / w, cfg.bayer)], 0)
        }
    }

    private fun defects(img: IntArray): IntArray {
        if (!cfg.dpcEn) return img
        val w = cfg.width
        val thr = cfg.dpcThr
        val at = Mirrored(img, w, cfg.height)
        return IntArray(img.size) { i ->
            val x = i % w
            val y = i / w
            val p = img[i]
            val ul = at[x - 2, y - 2]; val u = at[x, y - 2]; val ur = at[x + 2, y - 2]
            val l = at[x - 2, y]; val r = at[x + 2, y]
            val dl = at[x - 2, y + 2]; val d = at[x, y + 2]; val dr = at[x + 2, y + 2]
            val hi = max(max(max(ul, u), max(ur, l)), max(max(r, dl), max(d, dr)))
            val lo = min(min(min(ul, u), min(ur, l)), min(min(r, dl), min(d, dr)))
            if (p <= hi + thr && p + thr >= lo) return@IntArray p
            // replace along the direction of least gradient; the first pair wins a tie
            var a = u; var b = d
            if (abs(l - r) < abs(a - b)) { a = l; b = r }
            if (abs(ul - dr) < abs(a - b)) { a = ul; b = dr }
            if (abs(ur - dl) < abs(a - b)) { a = ur; b = dl }
            (a + b + 1) shr 1
        }
    }

    private fun whiteBalance(img: IntArray, gainR: Int, gainB: Int): IntArray {
        val w = cfg.width
        val gains = intArrayOf(gainR, cfg.gain[1], cfg.gain[1], gainB)
        return IntArray(img.size) { i ->
            min((img[i] * gains[cfaSite(i % w, i / w, cfg.bayer)] + 128) shr 8, RAW_MAX)
        }
    }

    private fun sumsOf(img: IntArray): LongArray {
        val w = cfg.width
        val bySite = LongArray(4)
        for (i in img.indices) bySite[cfaSite(i % w, i / w, cfg.bayer)] += img[i].toLong()
        return longArrayOf(bySite[0], bySite[1] + bySite[2], bySite[3])
    }

    /** Demosaic, colour matrix, gamma and colour space conversion, pixel by pixel. */
    private fun colour(img: IntArray): ByteArray {
        val w = cfg.width
        val at = Mirrored(img, w, cfg.height)
        val m = cfg.ccm.toIntArray()
        val out = ByteArray(img.size * 3)
        for (y in 0 until cfg.height) for (x in 0 until w) {
            val p = img[y * w + x]
            val ns1 = at[x, y - 1] + at[x, y + 1]
            val ew1 = at[x - 1, y] + at[x + 1, y]
            val diag = at[x - 1, y - 1] + at[x + 1, y - 1] + at[x - 1, y + 1] + at[x + 1, y + 1]
            val ns2 = at[x, y - 2] + at[x, y + 2]
            val ew2 = at[x - 2, y] + at[x + 2, y]
            val kG = clip((8 * p + 4 * (ns1 + ew1) - 2 * (ns2 + ew2) + 8) shr 4)
            val kH = clip((10 * p + 8 * ew1 - 2 * diag - 2 * ew2 + ns2 + 8) shr 4)
            val kV = clip((10 * p + 8 * ns1 - 2 * diag - 2 * ns2 + ew2 + 8) shr 4)
            val kO = clip((12 * p + 4 * diag - 3 * (ns2 + ew2) + 8) shr 4)
            var r: Int
            var g: Int
            var b: Int
            when (cfaSite(x, y, cfg.bayer)) {
                0 -> { r = p; g = kG; b = kO }
                1 -> { r = kH; g = p; b = kV }
                2 -> { r = kV; g = p; b = kH }
                else -> { r = kO; g = kG; b = p }
            }
            if (cfg.ccmEn) {
                val r0 = r
                val g0 = g
                val b0 = b
                r = clip((m[0] * r0 + m[1] * g0 + m[2] * b0 + 128) shr 8)
                g = clip((m[3] * r0 + m[4] * g0 + m[5] * b0 + 128) shr 8)
                b = clip((m[6] * r0 + m[7] * g0 + m[8] * b0 + 128) shr 8)
            }
            if (cfg.gammaEn) {
                r = lut[r].toInt() and 0xff
                g = lut[g].toInt() and 0xff
                b = lut[b].toInt() and 0xff
            } else {
                r = r shr 2
                g = g shr 2
                b = b shr 2
            }
            val o = (y * w + x) * 3
            if (cfg.cscEn) {
                out[o] = clip8((77 * r + 150 * g + 29 * b + 128) shr 8)
                out[o + 1] = clip8(((-43 * r - 85 * g + 128 * b + 128) shr 8) + 128)
                out[o + 2] = clip8(((128 * r - 107 * g - 21 * b + 128) shr 8) + 128)
            } else {
                out[o] = r.toByte()
                out[o + 1] = g.toByte()
                out[o + 2] = b.toByte()
            }
        }
        return out
    }

    /** Pixel access with the borders mirrored around the edge pixels. */
    private class Mirrored(private val a: IntArray, private val w: Int, private val h: Int) {
        operator fun get(x: Int, y: Int) = a[mirror(y, h) * w + mirror(x, w)]
        private fun mirror(i: Int, n: Int) = if (i < 0) -i else if (i >= n) 2 * (n - 1) - i else i
    }

    companion object {
        private fun clip(v: Int) = v.coerceIn(0, RAW_MAX)
        private fun clip8(v: Int) = v.coerceIn(0, 255).toByte()

        /** One step of the RTL control loop. [gain] = (r, b), [sums] = (r, g, b). */
        fun awbUpdate(gain: Pair<Int, Int>, sums: LongArray): Pair<Int, Int> {
            val sg = sums[1] shr 1
            val msb = 63 - sg.countLeadingZeroBits()
            fun step(g: Int, s: Long): Int {
                val err = if (msb < 7) 0 else max((sg - s) shr (msb - 7), -512L).toInt()
                var delta = (g * err) shr 10
                if (delta == 0 && err > 0) delta = 1
                return (g + delta).coerceIn(64, 4095)
            }
            return Pair(step(gain.first, sums[0]), step(gain.second, sums[2]))
        }
    }
}

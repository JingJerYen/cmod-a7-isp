// SPDX-License-Identifier: MIT
package cmoda7.ispcam.core

import java.nio.ByteBuffer

/** A 10-bit Bayer frame the ISP accepts. */
class Mosaic(val width: Int, val height: Int, val bayer: Int, val data: ShortArray) {
    init {
        require(data.size == width * height)
    }
}

/** 16-bit little-endian samples the way Camera2 delivers RAW_SENSOR images. */
class RawPlane(
    val buffer: ByteBuffer, val width: Int, val height: Int,
    val rowStride: Int, val pixelStride: Int, val bayer: Int,
) {
    /** Copies the bytes of [count] samples starting at column [x] of row [y]. */
    fun readRow(x: Int, y: Int, count: Int, into: ByteArray) {
        val b = buffer.duplicate()
        b.position(y * rowStride + x * pixelStride)
        b.get(into, 0, (count - 1) * pixelStride + 2)   // the last row may end without padding
    }
}

/** Which samples of the sensor become which output pixels. */
data class ScalePlan(val left: Int, val top: Int, val k: Int, val width: Int, val height: Int)

/**
 * Shrinks a mosaic by an integer factor and keeps it a mosaic.
 *
 * An output pixel is the mean of the samples of its own CFA site inside its
 * own k x k cell. Averaging over 2k x 2k blocks instead would put the red,
 * green and blue centroids on the same spot, and the demosaicing stage, which
 * expects them one pixel apart, would turn that into colour fringes.
 */
object Downscaler {
    /** A part of the sensor, in samples. */
    data class Region(val left: Int, val top: Int, val width: Int, val height: Int)

    /** The whole region at the smallest factor that fits the ISP. */
    fun planLargest(region: Region) = planWithin(region, IspConfig.MAX_WIDTH, IspConfig.MAX_HEIGHT)

    /** The whole region at the smallest factor that gives at most [maxWidth] x [maxHeight]. */
    fun planWithin(region: Region, maxWidth: Int, maxHeight: Int): ScalePlan {
        val r = evenOrigin(region)
        val k = maxOf(1, ceilDiv(r.width, maxWidth), ceilDiv(r.height, maxHeight))
        return centred(r, k, r.width / k, r.height / k)
    }

    /** [width] x [height], or less on a smaller sensor, showing as much of the region as possible. */
    fun planFor(region: Region, width: Int, height: Int): ScalePlan {
        val r = evenOrigin(region)
        val k = maxOf(1, minOf(r.width / width, r.height / height))
        return centred(r, k, minOf(width, r.width / k), minOf(height, r.height / k))
    }

    private fun ceilDiv(a: Int, b: Int) = (a + b - 1) / b

    /** Only even offsets keep the CFA phase, so an odd first column or row is given up. */
    private fun evenOrigin(r: Region) =
        Region(r.left + (r.left and 1), r.top + (r.top and 1), r.width - (r.left and 1), r.height - (r.top and 1))

    private fun centred(r: Region, k: Int, width: Int, height: Int): ScalePlan {
        val w = width and 1.inv()
        val h = height and 1.inv()
        require(w >= IspConfig.MIN_SIZE && h >= IspConfig.MIN_SIZE) { "region too small: $r" }
        return ScalePlan(
            left = r.left + ((r.width - w * k) / 2 and 1.inv()),
            top = r.top + ((r.height - h * k) / 2 and 1.inv()),
            k = k, width = w, height = h)
    }

    /** Also scales to 10 bits if [whiteLevel] is not 1023. */
    fun run(src: RawPlane, plan: ScalePlan, whiteLevel: Int): Mosaic {
        val (left, top, k, w, h) = plan
        require(left and 1 == 0 && top and 1 == 0) { "odd crop offset ($left, $top) would change the CFA phase" }
        require(w and 1 == 0 && h and 1 == 0) { "output size ${w}x$h is not even" }
        require(k >= 1 && left >= 0 && top >= 0 && left + w * k <= src.width && top + h * k <= src.height) {
            "$plan does not fit into ${src.width}x${src.height}"
        }
        require(whiteLevel > 0) { "white level $whiteLevel" }
        val step = 2 * src.pixelStride
        val row = ByteArray(w * k * src.pixelStride + 2)
        val sums = LongArray(w)
        val out = ShortArray(w * h)
        for (y in 0 until h) {
            sums.fill(0)
            // The offset is even, so a sample's CFA site follows from its position in the
            // crop; those of this output pixel's site start at firstOfSite and lie 2 apart.
            val rows = firstOfSite(y, k) until k step 2
            for (r in rows) {
                src.readRow(left, top + y * k + r, w * k, row)
                for (x in 0 until w) {
                    val first = firstOfSite(x, k)
                    var o = (x * k + first) * src.pixelStride
                    for (c in first until k step 2) {
                        sums[x] += ((row[o].toInt() and 0xff) or ((row[o + 1].toInt() and 0xff) shl 8)).toLong()
                        o += step
                    }
                }
            }
            for (x in 0 until w) {
                val n = rows.count().toLong() * ((k - firstOfSite(x, k) + 1) / 2)
                out[y * w + x] = scaled(sums[x], n * whiteLevel).toShort()
            }
        }
        return Mosaic(w, h, src.bayer, out)
    }

    /** First offset inside cell [i] whose parity in the crop equals that of [i]. */
    internal fun firstOfSite(i: Int, k: Int) = (i * k + i) and 1

    /** [sum] / [full] in units of the ISP's white level, rounded. */
    private fun scaled(sum: Long, full: Long) = minOf((2 * sum * RAW_MAX + full) / (2 * full), RAW_MAX.toLong()).toInt()
}

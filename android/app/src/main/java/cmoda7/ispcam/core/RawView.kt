// SPDX-License-Identifier: MIT
package cmoda7.ispcam.core

/**
 * The RAW preview: the sensor's mosaic as grey dots, with nothing corrected.
 * 0 is black and the white level is white, in a straight line, so the black
 * level shows as a grey veil. Red, green and blue sites stay separate dots.
 */
object RawView {
    /** Screen pixels per dot and direction. A fraction would beat with the CFA pattern and cause moire. */
    const val DOT = 3

    /** The whole [region] with as many dots as fit into a view of the given size. */
    fun plan(region: Downscaler.Region, rotation: Int, viewWidth: Int, viewHeight: Int): ScalePlan {
        val across = viewWidth / DOT
        val down = viewHeight / DOT
        return if (rotation % 180 == 0) Downscaler.planWithin(region, across, down)
            else Downscaler.planWithin(region, down, across)
    }

    /**
     * One pixel per dot, turned clockwise by [rotation] degrees. A dot is a
     * single sample, the first one of its CFA site in its k x k cell. Taking
     * the mean as [Downscaler.run] does is too slow for a live picture.
     */
    fun render(plane: RawPlane, plan: ScalePlan, whiteLevel: Int, rotation: Int): Pixels {
        val (left, top, k, w, h) = plan
        require((left or top or w or h) and 1 == 0) { "$plan would change the CFA phase" }
        val row = ByteArray((w * k - 1) * plane.pixelStride + 2)
        val grey = IntArray(w * h)
        for (y in 0 until h) {
            plane.readRow(left, top + y * k + Downscaler.firstOfSite(y, k), w * k, row)
            for (x in 0 until w) {
                val o = (x * k + Downscaler.firstOfSite(x, k)) * plane.pixelStride
                val sample = (row[o].toInt() and 0xff) or ((row[o + 1].toInt() and 0xff) shl 8)
                grey[y * w + x] = minOf((sample * 255 + whiteLevel / 2) / whiteLevel, 255)
            }
        }
        return turned(w, h, rotation) { grey[it] * 0x010101 }
    }
}

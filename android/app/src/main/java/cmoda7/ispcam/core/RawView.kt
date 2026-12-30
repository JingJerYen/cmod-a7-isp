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

    /** One pixel per dot, turned clockwise by [rotation] degrees. */
    fun render(plane: RawPlane, plan: ScalePlan, whiteLevel: Int, rotation: Int): Pixels {
        val m = Downscaler.run(plane, plan, whiteLevel)
        return turned(m.width, m.height, rotation) { grey(m.data[it].toInt()) * 0x010101 }
    }

    private fun grey(sample: Int) = (sample * 255 + RAW_MAX / 2) / RAW_MAX
}

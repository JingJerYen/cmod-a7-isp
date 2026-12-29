// SPDX-License-Identifier: MIT
package cmoda7.ispcam.core

/** A picture as 0xAARRGGBB values. */
class Pixels(val width: Int, val height: Int, val argb: IntArray)

/** Turns [rgb] ([width] x [height], 3 bytes per pixel) clockwise by [rotation] degrees. */
fun upright(rgb: ByteArray, width: Int, height: Int, rotation: Int): Pixels {
    require(rotation in 0..270 && rotation % 90 == 0) { "rotation $rotation" }
    val swap = rotation % 180 != 0
    val w = if (swap) height else width
    val out = IntArray(width * height)
    for (y in 0 until height) for (x in 0 until width) {
        val o = (y * width + x) * 3
        fun c(i: Int) = rgb[o + i].toInt() and 0xff
        val at = when (rotation) {
            0 -> y * w + x
            90 -> x * w + (height - 1 - y)
            180 -> (height - 1 - y) * w + (width - 1 - x)
            else -> (width - 1 - x) * w + y
        }
        out[at] = (0xff shl 24) or (c(0) shl 16) or (c(1) shl 8) or c(2)
    }
    return Pixels(w, if (swap) width else height, out)
}

// SPDX-License-Identifier: MIT
package cmoda7.ispcam.core

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Like a camera's buffer: padded rows, but no padding behind the last sample. */
fun plane(
    w: Int, h: Int, bayer: Int = 0, pixelStride: Int = 2, padding: Int = 0, sample: (Int, Int) -> Int,
): RawPlane {
    val rowStride = w * pixelStride + padding
    val b = ByteBuffer.allocateDirect((h - 1) * rowStride + (w - 1) * pixelStride + 2)
    while (b.hasRemaining()) b.put(0xee.toByte())
    b.order(ByteOrder.LITTLE_ENDIAN)
    for (y in 0 until h) for (x in 0 until w)
        b.putShort(y * rowStride + x * pixelStride, sample(x, y).toShort())
    b.rewind()
    return RawPlane(b, w, h, rowStride, pixelStride, bayer)
}

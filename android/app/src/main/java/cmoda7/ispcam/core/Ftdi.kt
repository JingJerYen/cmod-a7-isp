// SPDX-License-Identifier: MIT
package cmoda7.ispcam.core

/** What has to be known about the FT2232H on the board, free of Android classes. */
object Ftdi {
    const val VENDOR_ID = 0x0403
    const val PRODUCT_ID = 0x6010

    /** Interface 0 is JTAG and is never touched; interface 1 (FTDI port B) is the UART. */
    const val UART_INTERFACE = 1
    const val UART_PORT = 2

    const val REQUEST_TYPE_OUT = 0x40                   // vendor request to the device
    const val SIO_RESET = 0
    const val SIO_SET_FLOW = 2
    const val SIO_SET_BAUD = 3
    const val SIO_SET_DATA = 4
    const val SIO_SET_LATENCY = 9
    const val RESET_ALL = 0
    const val RESET_PURGE_RX = 1
    const val RESET_PURGE_TX = 2

    /** 8 data bits, no parity, one stop bit (bits 12:11 are 0; 2 there would mean two). */
    const val DATA_8N1 = 8

    /**
     * At 1.2 MB/s a 512-byte packet fills in 0.43 ms. With the latency timer above
     * that, packets leave full and do not end a USB transfer early, so every
     * queued transfer holds as much as it can. Short answers wait this long.
     */
    const val LATENCY_MS = 4

    const val STATUS_BYTES = 2

    /** Baud rate divisor of the high-speed chips, as in the Linux ftdi_sio driver. */
    fun divisor(baud: Int): Int {
        val d3 = Math.round(8 * 12e6 / baud).toInt()
        val frac = intArrayOf(0, 3, 2, 4, 1, 5, 6, 7)[d3 and 7]
        val div = when (val d = (d3 shr 3) or (frac shl 14)) {
            1 -> 0
            0x4001 -> 1
            else -> d
        }
        return div or 0x20000                           // 12 MHz base clock
    }

    class ControlOut(val request: Int, val value: Int, val index: Int)

    /** Control transfers that set up the UART port, in order. */
    fun setup(baud: Int): List<ControlOut> {
        val div = divisor(baud)
        return listOf(
            ControlOut(SIO_RESET, RESET_ALL, UART_PORT),
            ControlOut(SIO_SET_BAUD, div and 0xffff, ((div shr 16) shl 8) or UART_PORT),
            ControlOut(SIO_SET_DATA, DATA_8N1, UART_PORT),
            ControlOut(SIO_SET_FLOW, 0, UART_PORT),
            ControlOut(SIO_SET_LATENCY, LATENCY_MS, UART_PORT),
            ControlOut(SIO_RESET, RESET_PURGE_RX, UART_PORT),
            ControlOut(SIO_RESET, RESET_PURGE_TX, UART_PORT),
        )
    }
}

/**
 * Removes the two status bytes in front of every IN packet and keeps count of
 * the errors they report.
 */
class FtdiUnpacker(private val packetSize: Int) {
    init { require(packetSize > Ftdi.STATUS_BYTES) { "bad packet size $packetSize" } }

    var packets = 0L
        private set

    /** Packets whose line status had the overrun bit set: the chip itself lost bytes. */
    var overruns = 0L
        private set

    /** Packets with a parity error, a framing error or a break. */
    var lineErrors = 0L
        private set

    /** [data] holds the first [length] bytes of one USB transfer: whole packets, the last maybe short. */
    fun unpack(data: ByteArray, length: Int): ByteArray {
        val out = ByteArray(length)
        var o = 0
        for (start in 0 until length step packetSize) {
            val end = minOf(start + packetSize, length)
            if (end - start < Ftdi.STATUS_BYTES) break
            packets++
            val line = data[start + 1].toInt()
            if (line and 0x02 != 0) overruns++
            if (line and 0x1c != 0) lineErrors++
            data.copyInto(out, o, start + Ftdi.STATUS_BYTES, end)
            o += end - start - Ftdi.STATUS_BYTES
        }
        return out.copyOf(o)
    }
}

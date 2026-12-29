// SPDX-License-Identifier: MIT
package cmoda7.ispcam.core

/** Register addresses, see docs/registers.md. */
object Reg {
    const val ID = 0x00
    const val VERSION = 0x01
    const val CTRL = 0x02
    const val WIDTH = 0x03
    const val HEIGHT = 0x04
    const val BLC_R = 0x05
    const val DPC_THR = 0x09
    const val GAIN_R = 0x0a
    const val CCM = 0x10
    const val GAMMA_ADDR = 0x20
    const val GAMMA_DATA = 0x21
    const val STATUS = 0x30
    const val AWB_R = 0x31
    const val AWB_B = 0x32
    const val SUM_R = 0x34
    const val RESET = 0x3f
}

/** The commands of boards/cmod_a7/rtl/cmod_a7_uart_top.v. */
object Protocol {
    const val ISP_ID = 0xa715
    const val BAUD = 1_000_000

    /**
     * Two stop bits are mandatory: the board needs 123 clocks to return a byte
     * but receives one in 120 with a single stop bit, so frames above about
     * 28000 pixels would overrun its FIFO.
     */
    const val STOP_BITS = 2
    private const val BITS_PER_BYTE = 1 + 8 + STOP_BITS

    const val CMD_WRITE = 'W'.code.toByte()
    const val CMD_READ = 'R'.code.toByte()
    const val CMD_FRAME = 'F'.code.toByte()
    const val MAX_STREAM_PIXELS = 0xffffff

    /** Padding that pushes the tail of the last frame out. */
    fun flushPixels(width: Int) = 4 * width + 16

    fun encWrite(addr: Int, value: Int) =
        byteArrayOf(CMD_WRITE, addr.toByte(), value.toByte(), (value shr 8).toByte())

    fun encRead(addr: Int) = byteArrayOf(CMD_READ, addr.toByte())

    fun encConfig(cfg: IspConfig): ByteArray {
        val regs = buildList {
            add(Reg.CTRL to cfg.ctrl)
            add(Reg.WIDTH to cfg.width)
            add(Reg.HEIGHT to cfg.height)
            cfg.blc.forEachIndexed { i, v -> add(Reg.BLC_R + i to v) }
            add(Reg.DPC_THR to cfg.dpcThr)
            cfg.gain.forEachIndexed { i, v -> add(Reg.GAIN_R + i to v) }
            cfg.ccm.forEachIndexed { i, v -> add(Reg.CCM + i to (v and 0xfff)) }
        }
        return ByteArray(regs.size * 4).also { out ->
            regs.forEachIndexed { i, (a, v) -> encWrite(a, v).copyInto(out, i * 4) }
        }
    }

    /** 'F' command: [frame] sent [repeat] times back to back, then the flush padding. */
    fun encFrames(frame: ShortArray, width: Int, repeat: Int = 1): ByteArray {
        val n = frame.size.toLong() * repeat + flushPixels(width)
        require(n <= MAX_STREAM_PIXELS) { "too many pixels for one command: $n" }
        val out = ByteArray(4 + 3 * n.toInt())
        out[0] = CMD_FRAME
        for (i in 0..2) out[1 + i] = (n shr (8 * i)).toByte()
        var o = 4
        repeat(repeat) {
            out[o + 2] = 1                              // start of frame
            for (v in frame) {
                out[o] = v.toByte()
                out[o + 1] = ((v.toInt() shr 8) and 3).toByte()
                o += 3
            }
        }
        return out
    }

    /** Time the UART needs for [frames] frames; the return path runs alongside. */
    fun transferSeconds(width: Int, height: Int, frames: Int = 1): Double {
        val pixels = width.toLong() * height * frames + flushPixels(width)
        return (4 + 3 * pixels) * BITS_PER_BYTE / BAUD.toDouble()
    }
}

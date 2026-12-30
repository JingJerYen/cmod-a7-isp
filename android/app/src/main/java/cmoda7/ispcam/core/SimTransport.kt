// SPDX-License-Identifier: MIT
package cmoda7.ispcam.core

/** The Kotlin model behind the board's UART protocol, like SimTransport in web/link.js. */
class SimTransport : Transport {
    private val queue = ByteQueue()
    private var rx = ByteArray(1 shl 16)
    private var rxLen = 0
    private val regs = IntArray(256)
    private val lut = srgbLut()
    private var model: IspModel? = null

    init {
        regs[Reg.ID] = Protocol.ISP_ID
        regs[Reg.VERSION] = 0x0100
        setConfig(IspConfig())
    }

    private fun setConfig(c: IspConfig) {
        regs[Reg.CTRL] = c.ctrl
        regs[Reg.WIDTH] = c.width
        regs[Reg.HEIGHT] = c.height
        regs[Reg.DPC_THR] = c.dpcThr
        c.gain.forEachIndexed { i, v -> regs[Reg.GAIN_R + i] = v }
        c.ccm.forEachIndexed { i, v -> regs[Reg.CCM + i] = v and 0xfff }
    }

    private fun config(): IspConfig {
        val c = regs[Reg.CTRL]
        fun on(bit: Int) = c shr bit and 1 == 1
        return IspConfig(
            width = regs[Reg.WIDTH], height = regs[Reg.HEIGHT], bayer = c and 3,
            blc = List(4) { regs[Reg.BLC_R + it] },
            dpcEn = on(2), dpcThr = regs[Reg.DPC_THR], awbEn = on(3),
            gain = List(3) { regs[Reg.GAIN_R + it] },
            ccmEn = on(4), ccm = List(9) { (regs[Reg.CCM + it] xor 0x800) - 0x800 },
            gammaEn = on(5), cscEn = on(6),
        )
    }

    override fun write(data: ByteArray, offset: Int, length: Int) {
        if (rxLen + length > rx.size) rx = rx.copyOf(maxOf(rx.size * 2, rxLen + length))
        data.copyInto(rx, rxLen, offset, offset + length)
        rxLen += length
        var used = 0
        while (true) {
            val n = command(used)
            if (n == 0) break
            used += n
        }
        rx.copyInto(rx, 0, used, rxLen)
        rxLen -= used
    }

    private fun u8(i: Int) = rx[i].toInt() and 0xff

    /** Executes the command at [at]; returns its length, or 0 if it is not complete yet. */
    private fun command(at: Int): Int {
        val have = rxLen - at
        if (have == 0) return 0
        when (rx[at]) {
            Protocol.CMD_WRITE -> {
                if (have < 4) return 0
                writeReg(u8(at + 1), u8(at + 2) or (u8(at + 3) shl 8))
                return 4
            }
            Protocol.CMD_READ -> {
                if (have < 2) return 0
                val v = regs[u8(at + 1)]
                queue.push(byteArrayOf(v.toByte(), (v shr 8).toByte()))
                return 2
            }
            Protocol.CMD_FRAME -> {
                if (have < 4) return 0
                val n = u8(at + 1) or (u8(at + 2) shl 8) or (u8(at + 3) shl 16)
                if (have < 4 + 3 * n) return 0
                stream(at + 4, n)
                return 4 + 3 * n
            }
            else -> return 1                            // not a command: ignored
        }
    }

    private fun writeReg(addr: Int, value: Int) {
        when (addr) {
            Reg.GAMMA_DATA -> {
                val a = regs[Reg.GAMMA_ADDR]
                lut[a] = value.toByte()
                regs[Reg.GAMMA_ADDR] = (a + 1) and RAW_MAX
            }
            Reg.RESET -> model = null
            else -> regs[addr] = value
        }
    }

    private fun stream(body: Int, n: Int) {
        val cfg = config()
        val m = model?.also { it.cfg = cfg } ?: IspModel(cfg, lut).also { model = it }
        var s = 0
        while (s < n) {
            if (u8(body + 3 * s + 2) and 1 == 0) {
                s++
                continue
            }
            // like the hardware, a frame only comes out once 4 lines + 4 pixels have followed it
            if (s + cfg.pixels + 4 * cfg.width + 4 > n) break
            val raw = ShortArray(cfg.pixels) {
                val o = body + 3 * (s + it)
                (u8(o) or ((u8(o + 1) and 3) shl 8)).toShort()
            }
            queue.push(m.process(raw))
            m.sums.forEachIndexed { i, v ->
                regs[Reg.SUM_R + 2 * i] = (v and 0xffff).toInt()
                regs[Reg.SUM_R + 2 * i + 1] = (v shr 16 and 0xffff).toInt()
            }
            regs[Reg.AWB_R] = m.awbGain.first
            regs[Reg.AWB_B] = m.awbGain.second
            s += cfg.pixels
        }
    }

    override fun read(max: Int, timeoutMs: Long) = queue.read(max, timeoutMs)
    override fun drain() = queue.clear()
    override fun close() {}
}

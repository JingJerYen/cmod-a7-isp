// SPDX-License-Identifier: MIT
package cmoda7.ispcam.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class FtdiTest {
    @Test fun `baud rate divisors match the Linux ftdi_sio driver`() {
        assertEquals(0x2000c, Ftdi.divisor(1_000_000))
        assertEquals(0x20004, Ftdi.divisor(3_000_000))
        assertEquals(0x20000, Ftdi.divisor(12_000_000))
        assertEquals(0x2c068, Ftdi.divisor(115_200))
    }

    @Test fun `set-up addresses port B only and asks for one stop bit`() {
        val s = Ftdi.setup(Protocol.BAUD)
        assertEquals(setOf(2), s.map { it.index and 0xff }.toSet())
        val baud = s.single { it.request == Ftdi.SIO_SET_BAUD }
        assertEquals(0x0000, baud.value)                // the fastest the chip can go
        assertEquals(0x0202, baud.index)
        assertEquals(0x0008, s.single { it.request == Ftdi.SIO_SET_DATA }.value)
        assertEquals(0, s.single { it.request == Ftdi.SIO_SET_FLOW }.value)
    }

    /** What the chip would send for [payload], with [line] as line status. */
    private fun packets(payload: ByteArray, size: Int, line: Int = 0x60): ByteArray =
        payload.asList().chunked(size - 2).flatMap { listOf(0x32.toByte(), line.toByte()) + it }.toByteArray()

    @Test fun `status bytes are removed from every packet`() {
        for (size in listOf(64, 512)) for (n in listOf(1, size - 3, size - 2, size - 1, 3 * size, 8000)) {
            val payload = ByteArray(n) { (it * 31).toByte() }
            val usb = packets(payload, size)
            assertArrayEquals("$n bytes, packets of $size", payload, FtdiUnpacker(size).unpack(usb.copyOf(9000), usb.size))
        }
    }

    @Test fun `packets without data yield nothing`() {
        val u = FtdiUnpacker(512)
        assertEquals(0, u.unpack(byteArrayOf(0x32, 0x60), 2).size)
        assertEquals(0, u.unpack(ByteArray(16), 0).size)
        assertEquals(1, u.packets)
    }

    @Test fun `line errors are counted per packet`() {
        val u = FtdiUnpacker(64)
        u.unpack(packets(ByteArray(100), 64, line = 0x62), 104)
        u.unpack(packets(ByteArray(10), 64, line = 0x68), 12)
        assertEquals(3, u.packets)
        assertEquals(2, u.overruns)
        assertEquals(1, u.lineErrors)
    }
}

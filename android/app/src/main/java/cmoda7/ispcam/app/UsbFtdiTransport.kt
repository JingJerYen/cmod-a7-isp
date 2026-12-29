// SPDX-License-Identifier: MIT
package cmoda7.ispcam.app

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbManager
import android.hardware.usb.UsbRequest
import android.os.Process
import cmoda7.ispcam.core.ByteQueue
import cmoda7.ispcam.core.Ftdi
import cmoda7.ispcam.core.FtdiUnpacker
import cmoda7.ispcam.core.Protocol
import cmoda7.ispcam.core.Transport
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.TimeoutException
import kotlin.concurrent.thread

/**
 * Drives the UART half of the board's FT2232H, a port of FtdiTransport in
 * web/link.js. The caller must hold the USB permission for [device].
 */
class UsbFtdiTransport(usb: UsbManager, private val device: UsbDevice) : Transport {
    private val conn: UsbDeviceConnection
    private val epIn: UsbEndpoint
    private val epOut: UsbEndpoint
    private val queue = ByteQueue()
    private val unpacker: FtdiUnpacker
    private val reader: Thread
    @Volatile private var closed = false

    /** Device and configuration descriptors in hex. */
    val descriptors: String

    init {
        val iface = (0 until device.interfaceCount).map(device::getInterface)
            .firstOrNull { it.id == Ftdi.UART_INTERFACE } ?: throw IOException("USB interface 1 is missing")
        fun bulk(direction: Int) = (0 until iface.endpointCount).map(iface::getEndpoint)
            .firstOrNull { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction == direction }
            ?: throw IOException("USB endpoint is missing")
        epIn = bulk(UsbConstants.USB_DIR_IN)
        epOut = bulk(UsbConstants.USB_DIR_OUT)
        unpacker = FtdiUnpacker(epIn.maxPacketSize)
        conn = usb.openDevice(device) ?: throw IOException("the USB device cannot be opened")
        try {
            // "true" takes the interface from a kernel driver, if there is one
            if (!conn.claimInterface(iface, true)) throw IOException("USB interface 1 cannot be claimed")
            for (c in Ftdi.setup(Protocol.BAUD)) {
                val r = conn.controlTransfer(
                    Ftdi.REQUEST_TYPE_OUT, c.request, c.value, c.index, null, 0, CONTROL_TIMEOUT_MS)
                if (r < 0) throw IOException("FTDI request ${c.request} (value 0x%04x) failed".format(c.value))
            }
        } catch (e: IOException) {
            conn.close()
            throw e
        }
        descriptors = conn.rawDescriptors?.joinToString("") { "%02x".format(it) }.orEmpty()
        reader = thread(name = "ftdi-read") { readLoop() }
    }

    /**
     * The chip buffers 4 KB, 45 ms at full speed, and there is no flow control.
     * With [TRANSFERS] requests always queued the kernel keeps collecting for
     * about a second even if this thread gets no CPU time.
     */
    private fun readLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val requests = mutableListOf<UsbRequest>()
        try {
            val bytes = ByteArray(TRANSFER_SIZE)
            repeat(TRANSFERS) {
                val r = UsbRequest()
                if (!r.initialize(conn, epIn)) throw IOException("USB request cannot be initialised")
                requests += r
                val buffer = ByteBuffer.allocateDirect(TRANSFER_SIZE)
                r.clientData = buffer
                if (!r.queue(buffer)) throw IOException("USB request cannot be queued")
            }
            while (!closed) {
                val r = try {
                    conn.requestWait(WAIT_MS)
                } catch (_: TimeoutException) {
                    continue
                } ?: throw IOException("USB read failed")
                val buffer = r.clientData as ByteBuffer
                val n = buffer.position()
                buffer.flip()
                buffer.get(bytes, 0, n)
                buffer.clear()
                // hand the request back before spending time on the data
                if (!r.queue(buffer)) throw IOException("USB request cannot be queued")
                queue.push(unpacker.unpack(bytes, n))
            }
        } catch (e: Exception) {                        // also what UsbRequest throws when the device is gone
            if (!closed) queue.fail(e as? IOException ?: IOException(e))
        } finally {
            requests.forEach { it.cancel() }
            requests.forEach { it.close() }
        }
    }

    override fun write(data: ByteArray, offset: Int, length: Int) {
        var o = offset
        val end = offset + length
        while (o < end) {
            if (closed) throw IOException("the USB connection is closed")
            val n = conn.bulkTransfer(epOut, data, o, minOf(WRITE_SIZE, end - o), WRITE_TIMEOUT_MS)
            if (n <= 0) throw IOException("USB write failed ($n)")
            o += n
        }
    }

    override fun read(max: Int, timeoutMs: Long) = queue.read(max, timeoutMs)
    override fun drain() = queue.clear()

    /** Called when the cable was pulled: wakes up whoever is waiting for data. */
    fun detached(d: UsbDevice) {
        if (d.deviceName == device.deviceName) queue.fail(IOException("the board was unplugged"))
    }

    /** For the diagnostics: errors the chip reported in its status bytes. */
    fun statistics() = with(unpacker) { "packets=$packets overrun=$overruns line_errors=$lineErrors" }

    override fun close() {
        if (closed) return
        closed = true
        reader.join()                                   // requestWait returns after WAIT_MS at the latest
        conn.close()
    }

    private companion object {
        const val TRANSFERS = 12
        const val TRANSFER_SIZE = 8192
        const val WRITE_SIZE = 4096
        const val WAIT_MS = 200L
        const val CONTROL_TIMEOUT_MS = 1000
        const val WRITE_TIMEOUT_MS = 2000
    }
}

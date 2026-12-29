// SPDX-License-Identifier: MIT
package cmoda7.ispcam.app

import android.content.Context
import android.graphics.Bitmap
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.SystemClock
import cmoda7.ispcam.R
import cmoda7.ispcam.app.Diagnostics.Section
import cmoda7.ispcam.core.Developed
import cmoda7.ispcam.core.Developer
import cmoda7.ispcam.core.Downscaler
import cmoda7.ispcam.core.IspConfig
import cmoda7.ispcam.core.IspLink
import cmoda7.ispcam.core.LinkException
import cmoda7.ispcam.core.Registers
import cmoda7.ispcam.core.ScalePlan
import cmoda7.ispcam.core.Shot
import cmoda7.ispcam.core.SimTransport
import cmoda7.ispcam.core.TestPattern
import cmoda7.ispcam.core.Transport
import cmoda7.ispcam.core.upright
import java.io.IOException
import java.util.concurrent.CancellationException

enum class PictureSize {
    SMALL, MEDIUM, LARGEST;

    /** What the ISP gets to see of [region]. */
    fun plan(region: Downscaler.Region): ScalePlan = when (this) {
        SMALL -> Downscaler.planFor(region, 320, 240)
        MEDIUM -> Downscaler.planFor(region, 640, 480)
        LARGEST -> Downscaler.planLargest(region)
    }

    companion object {
        /** The test pattern pretends to come from a sensor like the Pixel 6's. */
        val PATTERN_REGION = Downscaler.Region(0, 0, 4080, 3072)
    }
}

/** One picture from the shutter button to the gallery. [run] blocks, so it needs a worker thread. */
class PictureJob(
    private val context: Context,
    private val settings: Settings,
    private val camera: CameraController?,              // null: test pattern
    private val usb: UsbManager,
    private val board: UsbDevice?,                      // null: simulator
    private val ui: Ui,
) {
    class Settings(val size: PictureSize, val check: Boolean, val ispAwb: Boolean)

    /** Called on the worker thread. */
    interface Ui {
        fun onStatus(text: String)
        fun onProgress(received: Int, total: Int, secondsLeft: Int)
        fun onPicture(picture: Bitmap, text: String, good: Boolean)
        fun onFailed(text: String)
    }

    @Volatile private var link: IspLink? = null
    @Volatile private var cancelled = false
    @Volatile private var transport: Transport? = null

    fun cancel() {
        cancelled = true
        link?.cancel()
    }

    fun boardDetached(device: UsbDevice) {
        (transport as? UsbFtdiTransport)?.detached(device)
    }

    private fun say(id: Int, vararg args: Any) = context.getString(id, *args)

    fun run() {
        Diagnostics.set(Section.RUN,
            "source" to if (camera == null) "test pattern" else "camera",
            "target" to if (board == null) "simulator" else "USB board",
            "size" to settings.size, "check" to settings.check, "ISP AWB" to settings.ispAwb)
        try {
            ui.onStatus(say(R.string.connecting))
            val t = if (board == null) SimTransport() else UsbFtdiTransport(usb, board)
            transport = t
            // the simulator answers only when it has computed the whole frame
            val patience = if (board == null) 60_000L else 3_000L
            try {
                develop(IspLink(t, patience).also { link = it })
            } finally {
                t.close()
                if (t is UsbFtdiTransport)
                    Diagnostics.add(Section.RUN, "USB packets" to t.statistics(), "descriptors" to t.descriptors)
            }
        } catch (_: CancellationException) {
            Diagnostics.add(Section.RUN, "error" to "cancelled", "bytes received" to link?.receivedBytes)
            ui.onFailed(say(R.string.cancelled))
        } catch (e: Exception) {
            Diagnostics.add(Section.RUN, "error" to e.stackTraceToString(), "bytes received" to link?.receivedBytes)
            ui.onFailed(explain(e))
        }
    }

    private fun develop(link: IspLink) {
        // The board comes first: if it is missing there is no point in taking a picture.
        val version = link.waitForBoard { ui.onStatus(say(R.string.waiting_for_board)) }
        Diagnostics.add(Section.RUN, "ISP version" to "0x%04x".format(version))
        if (cancelled) throw CancellationException()

        var converged = true
        val shot = if (camera == null) pattern() else {
            ui.onStatus(say(R.string.capturing))
            camera.capture().use { capture ->
                converged = capture.converged
                Diagnostics.setCapture(camera.camera, capture)
                shotOf(camera.camera, capture)
            }
        }

        val started = SystemClock.elapsedRealtime()
        val result = Developer(link).develop(shot, settings.ispAwb, settings.check, Reporter())
        val seconds = (SystemClock.elapsedRealtime() - started) / 1000.0
        report(result, seconds)
        finish(shot, result, seconds, converged)
    }

    private fun pattern(): Shot {
        fun of(p: ScalePlan) = TestPattern.mosaic(p.width, p.height)
        return Shot(
            of(settings.size.plan(PictureSize.PATTERN_REGION)), of(thumbPlan(PictureSize.PATTERN_REGION)),
            TestPattern.tuning, 0)
    }

    private fun shotOf(c: RawCamera, capture: RawCapture): Shot {
        val plane = c.plane(capture.image)
        // the image itself decides, in case it is not the size that was asked for
        val region = c.region!!.takeIf { it.left + it.width <= plane.width && it.top + it.height <= plane.height }
            ?: Downscaler.Region(0, 0, plane.width, plane.height)
        val plan = settings.size.plan(region)
        val white = c.whiteLevelOf(capture.result)
        val tuning = Registers.from(c.colourOf(capture.result))
        Diagnostics.add(Section.CAPTURE,
            "scaling" to plan, "black level from" to tuning.blcSource,
            "gains from" to tuning.gainSource, "matrix from" to tuning.ccmSource)
        return Shot(
            Downscaler.run(plane, plan, white), Downscaler.run(plane, thumbPlan(region), white), tuning, c.orientation)
    }

    private fun thumbPlan(r: Downscaler.Region) =
        Downscaler.planFor(r, Developer.THUMB_WIDTH, Developer.THUMB_HEIGHT)

    private inner class Reporter : Developer.Listener {
        private var firstAt = 0L
        private var shownAt = 0L

        override fun onProgress(received: Int, total: Int) {
            val now = SystemClock.elapsedRealtime()
            if (firstAt == 0L) firstAt = now
            if (now - shownAt < 100 && received < total) return
            shownAt = now
            ui.onStatus(say(R.string.transferring))
            ui.onProgress(received, total, ((now - firstAt) * (total - received) / received / 1000).toInt())
        }

        override fun onChecking() = ui.onStatus(say(R.string.checking))
    }

    private fun report(d: Developed, seconds: Double) {
        val c: IspConfig = d.config
        Diagnostics.add(Section.RUN,
            "registers" to "CTRL 0x%04x, %dx%d, BLC %s, gain %s, CCM %s".format(
                c.ctrl, c.width, c.height, c.blc, c.gain, c.ccm),
            "bytes received" to d.rgb.size, "seconds" to "%.2f".format(seconds),
            "STATUS" to d.statuses, "unexpected bytes" to d.extraBytes,
            "check" to d.check?.let {
                if (it.identical) "${it.compared} bytes identical"
                else "${it.different} of ${it.compared} bytes differ, first at ${it.firstDifferent}"
            })
    }

    private fun finish(shot: Shot, d: Developed, seconds: Double, converged: Boolean) {
        val p = upright(d.rgb, d.config.width, d.config.height, shot.rotation)
        val picture = Bitmap.createBitmap(p.argb, p.width, p.height, Bitmap.Config.ARGB_8888)
        var good = true
        val text = buildList {
            add(if (board == null) say(R.string.done_simulator) else say(R.string.done_board, seconds))
            d.check?.let {
                good = it.identical
                add(if (good) say(R.string.check_same, it.compared)
                    else say(R.string.check_different, it.different, it.compared))
            }
            if (settings.ispAwb) add(say(R.string.awb_gains, d.config.gain[0] / 256.0, d.config.gain[2] / 256.0))
            if (!converged) add(say(R.string.not_converged))
            try {
                add(say(R.string.saved, Gallery.save(context, picture, if (board == null) "simulator" else "board")))
            } catch (e: Exception) {
                Diagnostics.add(Section.RUN, "saving failed" to e.stackTraceToString())
                good = false
                add(say(R.string.not_saved, e.message.orEmpty()))
            }
        }
        ui.onPicture(picture, text.joinToString("\n"), good)
    }

    private fun explain(e: Exception): String = when {
        board != null && usb.deviceList.values.none { it.deviceName == board.deviceName } ->
            say(R.string.error_unplugged)
        e is LinkException -> when (e.kind) {
            LinkException.Kind.NO_ANSWER -> say(R.string.error_no_answer)
            LinkException.Kind.WRONG_ID -> say(R.string.error_wrong_id)
            LinkException.Kind.BYTES_MISSING -> say(R.string.error_bytes_missing, link?.receivedBytes ?: 0)
        }
        e is IOException -> say(R.string.error_other, e.message.orEmpty())
        else -> say(R.string.error_other, e.toString())
    }
}

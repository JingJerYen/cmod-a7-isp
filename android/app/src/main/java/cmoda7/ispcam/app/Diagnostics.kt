// SPDX-License-Identifier: MIT
package cmoda7.ispcam.app

import android.content.Context
import android.hardware.camera2.CameraCharacteristics as CC
import android.hardware.camera2.CaptureResult as CR
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import java.io.File
import java.io.IOException
import java.util.EnumMap

/**
 * What the user copies into a problem report. The titles are for the user, the
 * keys keep the names of the APIs and registers they come from. Nothing here
 * identifies the phone or the board: serial numbers are left out.
 */
object Diagnostics {
    enum class Section(val title: String) {
        APP("App 與手機"), CAMERA("相機"), PREVIEW("即時預覽"), CAPTURE("最近一次拍攝"), USB("USB"),
        RUN("最近一次處理"), CRASH("上次閃退"),
    }

    private val sections = EnumMap<Section, String>(Section::class.java)

    @Synchronized fun set(section: Section, vararg entries: Pair<String, Any?>) {
        sections[section] = lines(*entries)
    }

    @Synchronized fun add(section: Section, vararg entries: Pair<String, Any?>) {
        sections[section] = sections[section].orEmpty() + lines(*entries)
    }

    private fun lines(vararg entries: Pair<String, Any?>) =
        entries.joinToString("") { (k, v) -> "$k: ${v ?: "（無）"}\n" }

    @Synchronized fun text() = Section.entries.joinToString("\n") {
        "【${it.title}】\n" + (sections[it] ?: "（尚無資料）\n")
    }

    fun setApp(context: Context) {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        set(Section.APP,
            "app" to "${info.packageName} ${info.versionName}",
            "phone" to "${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})",
            "android" to "${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT}, ${Build.DISPLAY}")
    }

    fun setCamera(c: RawCamera?, all: List<String>) {
        if (c == null) return set(Section.CAMERA, "cameras" to all, "back camera" to null)
        val t = c.traits
        set(Section.CAMERA,
            "cameras" to all,
            "used" to c.id,
            "usable RAW" to c.supported,
            "RAW_SENSOR sizes" to c.rawSizes.joinToString(),
            "RAW_SENSOR min frame duration" to c.rawFrameDuration?.let { "%.1f ms".format(it / 1e6) },
            "RAW_SENSOR stall duration" to c.rawStallDuration?.let { "%.1f ms".format(it / 1e6) },
            "preview size" to c.previewSize,
            "CFA arrangement" to c.cfa?.let { listOf("RGGB", "GRBG", "GBRG", "BGGR").getOrNull(it) ?: "code $it" },
            "white level" to c.whiteLevel,
            "black level pattern (reading order)" to c.blackPattern,
            "sensor orientation" to c.orientation,
            "pixel array" to t[CC.SENSOR_INFO_PIXEL_ARRAY_SIZE],
            "pre-correction active array" to t[CC.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE],
            "hardware level" to t[CC.INFO_SUPPORTED_HARDWARE_LEVEL],
            "capabilities" to t[CC.REQUEST_AVAILABLE_CAPABILITIES]?.toList(),
            "physical cameras" to t.physicalCameraIds)
    }

    fun setCapture(c: RawCamera, s: RawCapture) {
        val r = s.result
        val p = s.image.planes[0]
        set(Section.CAPTURE,
            "image" to "${s.image.width}x${s.image.height}, rowStride ${p.rowStride}, pixelStride ${p.pixelStride}, " +
                "buffer ${p.buffer.remaining()}",
            "timestamps agree" to (s.image.timestamp == r[CR.SENSOR_TIMESTAMP]),
            "3A converged" to s.converged,
            "AF/AE/AWB state" to listOf(r[CR.CONTROL_AF_STATE], r[CR.CONTROL_AE_STATE], r[CR.CONTROL_AWB_STATE]),
            "physical camera" to r[CR.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID],
            "exposure" to "${(r[CR.SENSOR_EXPOSURE_TIME] ?: 0) / 1000} us, ISO ${r[CR.SENSOR_SENSITIVITY]}, " +
                "post-RAW boost ${r[CR.CONTROL_POST_RAW_SENSITIVITY_BOOST]}",
            "SENSOR_DYNAMIC_WHITE_LEVEL" to r[CR.SENSOR_DYNAMIC_WHITE_LEVEL],
            "SENSOR_DYNAMIC_BLACK_LEVEL" to r[CR.SENSOR_DYNAMIC_BLACK_LEVEL]?.toList(),
            "COLOR_CORRECTION_GAINS (R Ge Go B)" to RawCamera.gainsOf(r),
            "COLOR_CORRECTION_TRANSFORM" to RawCamera.transformOf(r),
            "SENSOR_NEUTRAL_COLOR_POINT" to r[CR.SENSOR_NEUTRAL_COLOR_POINT]?.toList())
    }

    fun setUsb(usb: UsbManager, board: UsbDevice?) {
        set(Section.USB, "devices" to usb.deviceList.values.map { "%04x:%04x".format(it.vendorId, it.productId) })
        if (board == null) return
        add(Section.USB,
            "board" to "${board.manufacturerName} / ${board.productName}, version ${board.version}",
            "permission" to usb.hasPermission(board))
        for (i in 0 until board.interfaceCount) with(board.getInterface(i)) {
            val endpoints = (0 until endpointCount).map(::getEndpoint)
                .joinToString { "0x%02x type %d max %d".format(it.address, it.type, it.maxPacketSize) }
            add(Section.USB, "interface $id" to "class $interfaceClass, $endpoints")
        }
    }

    // A crash ends the process, so its trace waits in a file for the next start.
    private fun crashFile(context: Context) = File(context.filesDir, "last_crash.txt")

    fun watchForCrashes(context: Context) {
        val file = crashFile(context)
        if (file.exists()) set(Section.CRASH, "stack trace" to file.readText())
        val system = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            try {
                file.writeText("${thread.name}\n${e.stackTraceToString()}")
            } catch (_: IOException) {
                // nothing left to do about it
            }
            system?.uncaughtException(thread, e)
        }
    }
}

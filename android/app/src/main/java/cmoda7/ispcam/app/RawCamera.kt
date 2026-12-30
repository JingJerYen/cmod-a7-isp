// SPDX-License-Identifier: MIT
package cmoda7.ispcam.app

import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraCharacteristics as CC
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.CaptureResult as CR
import android.hardware.camera2.TotalCaptureResult
import android.media.Image
import android.graphics.SurfaceTexture
import android.util.Size
import cmoda7.ispcam.core.CaptureColour
import cmoda7.ispcam.core.Downscaler
import cmoda7.ispcam.core.RawPlane
import kotlin.math.abs

/** Everything the app needs to know about a camera, read at run time. */
class RawCamera private constructor(val id: String, val traits: CameraCharacteristics) {
    private val streams = traits[CC.SCALER_STREAM_CONFIGURATION_MAP]
    val rawSizes: List<Size> = streams?.getOutputSizes(ImageFormat.RAW_SENSOR)?.toList().orEmpty()
    val rawSize: Size? = rawSizes.maxByOrNull { it.width.toLong() * it.height }
    /** Shortest time between RAW frames, and what each adds to the frame time of the other streams, in ns. */
    val rawFrameDuration: Long? = rawSize?.let { streams?.getOutputMinFrameDuration(ImageFormat.RAW_SENSOR, it) }
    val rawStallDuration: Long? = rawSize?.let { streams?.getOutputStallDuration(ImageFormat.RAW_SENSOR, it) }
    val orientation = traits[CC.SENSOR_ORIENTATION] ?: 0
    val cfa: Int? = traits[CC.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT]
    val whiteLevel: Int? = traits[CC.SENSOR_INFO_WHITE_LEVEL]

    /** Black levels of the top-left 2x2 block in reading order. */
    val blackPattern: List<Int>? = traits[CC.SENSOR_BLACK_LEVEL_PATTERN]?.let { p ->
        List(4) { p.getOffsetForIndex(it and 1, it shr 1) }
    }

    /** RAW frames of an ordinary Bayer sensor are available. Android numbers the orders as the ISP does. */
    val supported get() = rawSize != null && cfa in 0..3 && whiteLevel != null && hasRaw(traits)

    /** The part of a RAW frame that sees light, for frames that include the masked border. */
    val region: Downscaler.Region? = rawSize?.let { raw ->
        val active = traits[CC.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE]
        val whole = Downscaler.Region(0, 0, raw.width, raw.height)
        if (active == null || raw != traits[CC.SENSOR_INFO_PIXEL_ARRAY_SIZE] ||
            active.right > raw.width || active.bottom > raw.height) whole
        else Downscaler.Region(active.left, active.top, active.width(), active.height())
    }

    val previewSize: Size = run {
        val all = streams?.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()
        val small = all.filter { it.width <= 1440 && it.height <= 1080 }.ifEmpty { all }
        val aspect = rawSize?.let { it.width.toDouble() / it.height } ?: (4.0 / 3)
        small.filter { abs(it.width.toDouble() / it.height - aspect) < 0.05 }.ifEmpty { small }
            .maxByOrNull { it.width * it.height } ?: Size(640, 480)
    }

    fun plane(image: Image): RawPlane {
        val p = image.planes[0]
        return RawPlane(p.buffer, image.width, image.height, p.rowStride, p.pixelStride, cfa!!)
    }

    /** [region], unless the image is not of the size that was asked for. */
    fun regionOf(plane: RawPlane): Downscaler.Region =
        region!!.takeIf { it.left + it.width <= plane.width && it.top + it.height <= plane.height }
            ?: Downscaler.Region(0, 0, plane.width, plane.height)

    fun whiteLevelOf(r: CaptureResult) = r[CR.SENSOR_DYNAMIC_WHITE_LEVEL]?.takeIf { it > 0 } ?: whiteLevel!!

    fun colourOf(r: CaptureResult) = CaptureColour(
        bayer = cfa!!, whiteLevel = whiteLevelOf(r),
        dynamicBlack = r[CR.SENSOR_DYNAMIC_BLACK_LEVEL]?.toList(),
        staticBlack = blackPattern,
        wbGains = gainsOf(r),
        neutralPoint = r[CR.SENSOR_NEUTRAL_COLOR_POINT]?.map { it.toFloat() },
        transform = transformOf(r))

    companion object {
        private fun hasRaw(c: CameraCharacteristics) = c[CC.REQUEST_AVAILABLE_CAPABILITIES]
            ?.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW) == true

        /**
         * The main back camera. Devices list it first; a back camera without
         * RAW is only taken, for the preview, if there is none with it.
         */
        fun main(manager: CameraManager): RawCamera? {
            val back = manager.cameraIdList.map { RawCamera(it, manager.getCameraCharacteristics(it)) }
                .filter { it.traits[CC.LENS_FACING] == CameraMetadata.LENS_FACING_BACK }
            return back.firstOrNull { it.supported } ?: back.firstOrNull()
        }

        fun gainsOf(r: CaptureResult): List<Float>? =
            r[CR.COLOR_CORRECTION_GAINS]?.let { listOf(it.red, it.greenEven, it.greenOdd, it.blue) }

        fun transformOf(r: CaptureResult): List<Float>? = r[CR.COLOR_CORRECTION_TRANSFORM]?.let { t ->
            List(9) { t.getElement(it % 3, it / 3).toFloat() }      // getElement(column, row)
        }
    }
}

/** One RAW image and what the camera reported with it. Close it soon: few buffers exist. */
class RawCapture(val image: Image, val result: TotalCaptureResult, val converged: Boolean) : AutoCloseable {
    override fun close() = image.close()
}

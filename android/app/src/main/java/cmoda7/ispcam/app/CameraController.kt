// SPDX-License-Identifier: MIT
package cmoda7.ispcam.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Preview and RAW capture with plain Camera2. [start] and [stop] belong to the
 * main thread; [capture] blocks and belongs to a worker thread.
 */
class CameraController(context: Context, val camera: RawCamera, private val onError: (String) -> Unit) {
    private val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val thread = HandlerThread("camera").apply { start() }
    private val handler = Handler(thread.looper)

    /** What belongs to one opened camera; only touched on the camera thread, except by [capture]. */
    private class Open(val device: CameraDevice, val preview: Surface, val raw: ImageReader?) {
        @Volatile var session: CameraCaptureSession? = null
        @Volatile var onPreviewResult: ((TotalCaptureResult) -> Unit)? = null

        fun close() {
            session = null
            device.close()
            raw?.close()
            preview.release()
        }
    }

    @Volatile private var open: Open? = null
    @Volatile private var stopped = false

    /** The caller must hold the camera permission. */
    @SuppressLint("MissingPermission")
    fun start(texture: SurfaceTexture) {
        texture.setDefaultBufferSize(camera.previewSize.width, camera.previewSize.height)
        val preview = Surface(texture)
        try {
            manager.openCamera(camera.id, handler::post, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    if (stopped) device.close() else guarded { configure(device, preview) }
                }

                override fun onDisconnected(device: CameraDevice) = lost(device, "disconnected")
                override fun onError(device: CameraDevice, error: Int) = lost(device, "device error $error")
            })
        } catch (e: CameraAccessException) {
            onError("openCamera: ${e.message}")
        }
    }

    private fun lost(device: CameraDevice, reason: String) {
        open?.close() ?: device.close()
        open = null
        onError(reason)
    }

    /** The camera service may refuse any call at any time, e.g. because another app took the camera. */
    private fun guarded(block: () -> Unit) {
        try {
            block()
        } catch (e: CameraAccessException) {
            onError(e.toString())
        } catch (e: IllegalStateException) {
            if (!stopped) onError(e.toString())
        }
    }

    private fun configure(device: CameraDevice, preview: Surface) {
        val raw = camera.rawSize?.takeIf { camera.supported }
            ?.let { ImageReader.newInstance(it.width, it.height, ImageFormat.RAW_SENSOR, 2) }
        val o = Open(device, preview, raw)
        open = o
        val outputs = listOfNotNull(preview, raw?.surface).map(::OutputConfiguration)
        device.createCaptureSession(SessionConfiguration(
            SessionConfiguration.SESSION_REGULAR, outputs, handler::post,
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) = guarded {
                    session.setRepeatingRequest(request(o, CameraDevice.TEMPLATE_PREVIEW, preview).build(), object :
                        CameraCaptureSession.CaptureCallback() {
                        override fun onCaptureCompleted(
                            s: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult,
                        ) { o.onPreviewResult?.invoke(result) }
                    }, handler)
                    o.session = session
                }

                override fun onConfigureFailed(session: CameraCaptureSession) = onError("session refused")
            }))
    }

    private fun request(o: Open, template: Int, target: Surface) = o.device.createCaptureRequest(template).apply {
        addTarget(target)
        set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
        set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)
        if (hasAutofocus) set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
    }

    private val hasAutofocus = camera.traits[android.hardware.camera2.CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES]
        ?.contains(CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE) == true

    /** Lets focus, exposure and white balance settle, then takes one RAW image. */
    fun capture(): RawCapture {
        val o = open
        val session = o?.session
        val raw = o?.raw
        if (session == null || raw == null) throw IOException("the camera is not ready")
        try {
            val converged = converge(o, session)
            return still(o, session, raw, converged).also { release(o, session) }
        } catch (e: CameraAccessException) {
            throw IOException("capture: ${e.message}", e)
        } catch (e: IllegalStateException) {
            throw IOException("capture: ${e.message}", e)
        }
    }

    private fun converge(o: Open, session: CameraCaptureSession): Boolean {
        val settled = CompletableFuture<Unit>()
        var frames = 0
        val trigger = request(o, CameraDevice.TEMPLATE_PREVIEW, o.preview).apply {
            if (hasAutofocus) set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
            set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_START)
        }
        session.capture(trigger.build(), object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(s: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                // Results are delivered in order, so from here on they are newer than
                // the trigger. The first few may still show the state before it.
                o.onPreviewResult = { if (++frames > SKIP_FRAMES && isSettled(it)) settled.complete(Unit) }
            }
        }, handler)
        return try {
            settled.get(CONVERGE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            true
        } catch (_: TimeoutException) {
            false                                       // e.g. too dark to focus: take the picture anyway
        } finally {
            o.onPreviewResult = null
        }
    }

    private fun isSettled(r: CaptureResult): Boolean {
        val af = !hasAutofocus || r[CaptureResult.CONTROL_AF_STATE] in setOf(
            CameraMetadata.CONTROL_AF_STATE_FOCUSED_LOCKED, CameraMetadata.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED)
        val ae = r[CaptureResult.CONTROL_AE_STATE] in setOf(
            null, CameraMetadata.CONTROL_AE_STATE_CONVERGED, CameraMetadata.CONTROL_AE_STATE_FLASH_REQUIRED,
            CameraMetadata.CONTROL_AE_STATE_LOCKED)
        val awb = r[CaptureResult.CONTROL_AWB_STATE] in setOf(
            null, CameraMetadata.CONTROL_AWB_STATE_CONVERGED, CameraMetadata.CONTROL_AWB_STATE_LOCKED)
        return af && ae && awb
    }

    private fun still(o: Open, session: CameraCaptureSession, raw: ImageReader, converged: Boolean): RawCapture {
        while (true) (raw.acquireNextImage() ?: break).close()      // left over from a failed attempt
        val image = CompletableFuture<Image>()
        val result = CompletableFuture<TotalCaptureResult>()
        raw.setOnImageAvailableListener({ r ->
            r.acquireNextImage()?.let { if (!image.complete(it)) it.close() }
        }, handler)
        session.capture(request(o, CameraDevice.TEMPLATE_STILL_CAPTURE, raw.surface).build(), object :
            CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(s: CameraCaptureSession, request: CaptureRequest, r: TotalCaptureResult) {
                result.complete(r)
            }

            override fun onCaptureFailed(s: CameraCaptureSession, request: CaptureRequest, failure: CaptureFailure) {
                result.completeExceptionally(IOException("RAW capture failed, reason ${failure.reason}"))
            }
        }, handler)
        try {
            val r = result.get(STILL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            val i = image.get(STILL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            return RawCapture(i, r, converged)
        } catch (e: TimeoutException) {
            throw IOException("no RAW image within $STILL_TIMEOUT_MS ms", e)
        } catch (e: ExecutionException) {
            throw IOException(e.cause?.message, e)
        } finally {
            // completes the future if it is still open, so that a late image gets closed
            image.cancel(false)
        }
    }

    /** Gives focus and exposure back to the continuous modes. */
    private fun release(o: Open, session: CameraCaptureSession) = guarded {
        session.capture(request(o, CameraDevice.TEMPLATE_PREVIEW, o.preview).apply {
            if (hasAutofocus) set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
            set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_CANCEL)
        }.build(), null, handler)
    }

    /** The controller cannot be started again. */
    fun stop() {
        stopped = true
        handler.post {
            open?.close()
            open = null
        }
        thread.quitSafely()
    }

    private companion object {
        const val SKIP_FRAMES = 4
        const val CONVERGE_TIMEOUT_MS = 4000L
        const val STILL_TIMEOUT_MS = 5000L
    }
}

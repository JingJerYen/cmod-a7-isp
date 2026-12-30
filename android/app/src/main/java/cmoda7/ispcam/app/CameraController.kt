// SPDX-License-Identifier: MIT
package cmoda7.ispcam.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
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
import cmoda7.ispcam.core.FrameGate
import cmoda7.ispcam.core.StillFilter
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Preview and RAW capture with plain Camera2. [start], [setRawPreview] and [stop]
 * belong to the main thread; [capture] blocks and belongs to a worker thread.
 *
 * The camera thread only passes things on. Anything slow on it would hold up
 * the commands that wait behind it, so RAW preview frames are converted on a
 * thread of their own.
 */
class CameraController(
    context: Context, val camera: RawCamera, rawPreview: RawPreviewView, private val report: (String) -> Unit,
) {
    private val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val thread = HandlerThread("camera").apply { start() }
    private val handler = Handler(thread.looper)
    private val converter = Executors.newSingleThreadExecutor { Thread(it, "RAW preview") }

    /** Open while the RAW preview is wanted. */
    private val gate = FrameGate<Image, Bitmap?>(
        converter, { rawPreview.convert(camera, camera.plane(it)) }, rawPreview::show)

    /** What belongs to one opened camera; only touched on the camera thread, except by [capture]. */
    private class Open(val device: CameraDevice, val preview: Surface, val raw: ImageReader?) {
        @Volatile var session: CameraCaptureSession? = null
        @Volatile var onPreviewResult: ((TotalCaptureResult) -> Unit)? = null
        var repeatsRaw: Boolean? = null                 // null: no preview yet; camera thread only
        private var closed = false

        /** Closing the reader frees the pixels of its images, so it waits until nobody reads them. */
        @Synchronized fun close() {
            closed = true
            session = null
            device.close()
            raw?.close()
            preview.release()
        }

        @Synchronized fun <T> read(capture: RawCapture, use: (RawCapture) -> T): T {
            if (closed) throw IOException("the camera was closed")
            return capture.use(use)
        }
    }

    @Volatile private var open: Open? = null
    @Volatile private var stopped = false

    private fun failed(reason: String) {
        if (!stopped) report(reason)
    }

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
            failed("openCamera: ${e.message}")
        }
    }

    private fun lost(device: CameraDevice, reason: String) {
        if (open == null) device.close()
        closeCamera()
        failed(reason)
    }

    /** Closing frees the pixels of all images, so the RAW preview has to let go of its own first. */
    private fun closeCamera() {
        gate.close()
        gate.awaitIdle()
        open?.close()
        open = null
    }

    /** The camera service may refuse any call at any time, e.g. because another app took the camera. */
    private fun guarded(block: () -> Unit) {
        try {
            block()
        } catch (e: CameraAccessException) {
            failed(e.toString())
        } catch (e: IllegalStateException) {
            failed(e.toString())
        }
    }

    private fun configure(device: CameraDevice, preview: Surface) {
        val raw = camera.rawSize?.takeIf { camera.supported }
            ?.let { ImageReader.newInstance(it.width, it.height, ImageFormat.RAW_SENSOR, RAW_IMAGES) }
        val o = Open(device, preview, raw)
        open = o
        val outputs = listOfNotNull(preview, raw?.surface).map(::OutputConfiguration)
        device.createCaptureSession(SessionConfiguration(
            SessionConfiguration.SESSION_REGULAR, outputs, handler::post,
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) = guarded {
                    repeat(o, session)
                    o.session = session
                }

                override fun onConfigureFailed(session: CameraCaptureSession) = failed("session refused")
            }))
    }

    /**
     * Lets the preview run, with RAW frames if they are wanted at this moment.
     * Focus, exposure and white balance are the same with and without.
     */
    private fun repeat(o: Open, session: CameraCaptureSession) {
        val withRaw = gate.isOpen
        if (o.repeatsRaw == withRaw) return
        val raw = o.raw?.takeIf { withRaw }
        raw?.setOnImageAvailableListener({ r -> r.acquireLatestImage()?.let(gate::offer) }, handler)
        val targets = listOfNotNull(o.preview, raw?.surface).toTypedArray()
        session.setRepeatingRequest(request(o, CameraDevice.TEMPLATE_PREVIEW, *targets).build(), object :
            CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(
                s: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult,
            ) { o.onPreviewResult?.invoke(result) }
        }, handler)
        o.repeatsRaw = withRaw
    }

    /** Taking a picture ends the RAW preview; call this again to get it back. */
    fun setRawPreview(on: Boolean) {
        if (on) gate.open() else gate.close()
        handler.post { open?.let { o -> o.session?.let { guarded { repeat(o, it) } } } }
    }

    /** Runs [block] on the camera thread and waits for it. If that takes too long, it does not run later either. */
    private fun onCameraThread(block: () -> Unit) {
        val task = FutureTask(block, Unit)
        if (!handler.post(task)) throw IOException("the camera was closed")
        try {
            task.get(THREAD_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } catch (e: ExecutionException) {
            throw IOException("capture: ${e.cause?.message}", e)
        } catch (e: TimeoutException) {
            task.cancel(false)
            throw IOException("the camera thread does not answer", e)
        }
    }

    private fun request(o: Open, template: Int, vararg to: Surface) = o.device.createCaptureRequest(template).apply {
        to.forEach(::addTarget)
        set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
        set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)
        if (hasAutofocus) set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
    }

    private val hasAutofocus = camera.traits[android.hardware.camera2.CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES]
        ?.contains(CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE) == true

    /**
     * Lets focus, exposure and white balance settle, takes one RAW image and
     * hands it to [use]. The image is gone when this returns.
     */
    fun <T> capture(use: (RawCapture) -> T): T {
        val o = open
        val session = o?.session
        val raw = o?.raw
        if (session == null || raw == null) throw IOException("the camera is not ready")
        try {
            // RAW frames could slow down the convergence now and the USB transfer later.
            gate.close()
            onCameraThread { repeat(o, session) }
            val converged = converge(o, session)
            val capture = still(o, session, raw, converged)
            release(o, session)
            return o.read(capture, use)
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
        val image = CompletableFuture<Image>()
        val result = CompletableFuture<TotalCaptureResult>()
        val filter = StillFilter(Image::getTimestamp, image::complete)     // camera thread only
        onCameraThread {
            raw.setOnImageAvailableListener({ r ->
                while (true) filter.onImage(r.acquireNextImage() ?: break)
            }, handler)
        }
        session.capture(request(o, CameraDevice.TEMPLATE_STILL_CAPTURE, raw.surface).build(), object :
            CameraCaptureSession.CaptureCallback() {
            override fun onCaptureStarted(s: CameraCaptureSession, request: CaptureRequest, time: Long, frame: Long) =
                filter.onStarted(time)

            override fun onCaptureCompleted(s: CameraCaptureSession, request: CaptureRequest, r: TotalCaptureResult) {
                result.complete(r)
            }

            override fun onCaptureFailed(s: CameraCaptureSession, request: CaptureRequest, failure: CaptureFailure) {
                result.completeExceptionally(IOException("RAW capture failed, reason ${failure.reason}"))
            }
        }, handler)
        var delivered = false
        try {
            val r = result.get(STILL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            val i = image.get(STILL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            delivered = true
            return RawCapture(i, r, converged)
        } catch (e: TimeoutException) {
            throw IOException("no RAW image within $STILL_TIMEOUT_MS ms", e)
        } catch (e: ExecutionException) {
            throw IOException(e.cause?.message, e)
        } finally {
            // After a failure the image is closed here or, if it is still to come, by the filter.
            if (!delivered) {
                if (!image.cancel(false)) image.getNow(null)?.close()
                handler.post(filter::giveUp)
            }
        }
    }

    /** Gives focus and exposure back to the continuous modes. */
    private fun release(o: Open, session: CameraCaptureSession) = guarded {
        session.capture(request(o, CameraDevice.TEMPLATE_PREVIEW, o.preview).apply {
            if (hasAutofocus) set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
            set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_CANCEL)
        }.build(), null, handler)
    }

    /**
     * Returns when the camera is closed, because the next controller uses the
     * same preview surface. This one cannot be started again.
     */
    fun stop() {
        stopped = true
        gate.close()
        handler.post(::closeCamera)
        thread.quitSafely()
        thread.join(THREAD_TIMEOUT_MS)
        converter.shutdown()
    }

    private companion object {
        /** One in conversion for the preview, and two in the hands of acquireLatestImage or [StillFilter]. */
        const val RAW_IMAGES = 3
        const val SKIP_FRAMES = 4
        const val CONVERGE_TIMEOUT_MS = 4000L
        const val STILL_TIMEOUT_MS = 10_000L
        const val THREAD_TIMEOUT_MS = 2000L
    }
}

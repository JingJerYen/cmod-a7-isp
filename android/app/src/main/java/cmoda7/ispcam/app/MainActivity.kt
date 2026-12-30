// SPDX-License-Identifier: MIT
package cmoda7.ispcam.app

import android.Manifest.permission.CAMERA
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraManager
import android.hardware.usb.UsbDevice
import android.os.Bundle
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Switch
import android.widget.TextView
import cmoda7.ispcam.R
import cmoda7.ispcam.core.Developer
import java.util.concurrent.Executors
import kotlin.math.ceil

/** The only screen of note: preview or result on top, options and the shutter button below. */
class MainActivity : Activity(), BoardFinder.Listener, PictureJob.Ui, TextureView.SurfaceTextureListener {
    private lateinit var finder: BoardFinder
    private val worker = Executors.newSingleThreadExecutor()

    private var rawCamera: RawCamera? = null
    private var controller: CameraController? = null
    private var job: PictureJob? = null
    private var resumed = false
    private var askedForCamera = false
    private var askedForBoard: String? = null           // device name: a new connection gets a new one

    private val preview by lazy { findViewById<PreviewView>(R.id.preview) }
    private val rawPreview by lazy { findViewById<RawPreviewView>(R.id.rawPreview) }
    private val rawHint by lazy { findViewById<TextView>(R.id.rawHint) }
    private val picture by lazy { findViewById<ImageView>(R.id.picture) }
    private val hint by lazy { findViewById<TextView>(R.id.hint) }
    private val status by lazy { findViewById<TextView>(R.id.status) }
    private val progress by lazy { findViewById<ProgressBar>(R.id.progress) }
    private val boardState by lazy { findViewById<TextView>(R.id.boardState) }
    private val source by lazy { findViewById<RadioGroup>(R.id.source) }
    private val previewMode by lazy { findViewById<RadioGroup>(R.id.previewMode) }
    private val target by lazy { findViewById<RadioGroup>(R.id.target) }
    private val size by lazy { findViewById<RadioGroup>(R.id.size) }
    private val check by lazy { findViewById<Switch>(R.id.check) }
    private val ispAwb by lazy { findViewById<Switch>(R.id.ispAwb) }
    private val estimate by lazy { findViewById<TextView>(R.id.estimate) }
    private val shutter by lazy { findViewById<Button>(R.id.shutter) }
    private val back by lazy { findViewById<Button>(R.id.back) }

    private val usePattern get() = source.checkedRadioButtonId == R.id.sourcePattern
    private val showRaw get() =
        !usePattern && rawCamera?.supported == true && previewMode.checkedRadioButtonId == R.id.previewRaw
    private val useSimulator get() = target.checkedRadioButtonId == R.id.targetSimulator
    private val mayUseCamera get() = checkSelfPermission(CAMERA) == PERMISSION_GRANTED
    private val chosenSize get() = when (size.checkedRadioButtonId) {
        R.id.sizeSmall -> PictureSize.SMALL
        R.id.sizeMedium -> PictureSize.MEDIUM
        else -> PictureSize.LARGEST
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        findViewById<View>(R.id.root).keepClearOfSystemBars()
        Diagnostics.setApp(this)
        Diagnostics.watchForCrashes(this)
        finder = BoardFinder(this, this)
        finder.start()
        findCamera()

        preview.surfaceTextureListener = this
        source.setOnCheckedChangeListener { _, _ ->
            showPreview()
            updateCamera()
        }
        previewMode.setOnCheckedChangeListener { _, _ ->
            rawPreview.clear()                          // the colour preview shows until the first frame is there
            showPreview()
        }
        target.setOnCheckedChangeListener { _, _ ->
            askForPermissions()
            refresh()
        }
        size.setOnCheckedChangeListener { _, _ -> refresh() }
        ispAwb.setOnCheckedChangeListener { _, _ -> refresh() }
        shutter.setOnClickListener { job?.cancel() ?: takePicture() }
        back.setOnClickListener { showPreview() }
        findViewById<Button>(R.id.diagnostics).setOnClickListener {
            Diagnostics.setUsb(finder.usb, finder.board)
            Diagnostics.set(Diagnostics.Section.PREVIEW,
                "preview" to if (showRaw) "RAW" else "colour", "RAW preview" to rawPreview.statistics)
            startActivity(Intent(this, DiagnosticsActivity::class.java))
        }
        showPreview()
    }

    private fun findCamera() {
        val manager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        try {
            rawCamera = RawCamera.main(manager)
            Diagnostics.setCamera(rawCamera, manager.cameraIdList.toList())
        } catch (e: CameraAccessException) {
            Diagnostics.set(Diagnostics.Section.CAMERA, "error" to e)
        }
        rawCamera?.let { preview.setShape(it.previewSize.width, it.previewSize.height, it.orientation) }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        askForPermissions()
        updateCamera()
    }

    override fun onPause() {
        resumed = false
        updateCamera()
        super.onPause()
    }

    override fun onDestroy() {
        job?.cancel()
        worker.shutdown()
        finder.stop()
        super.onDestroy()
    }

    // --------------------------------------------------------- permissions
    /** Asks once by itself; after a refusal only the shutter button asks again. */
    private fun askForPermissions() {
        if (!resumed) return
        if (!usePattern && !mayUseCamera && !askedForCamera) {
            askedForCamera = true
            requestPermissions(arrayOf(CAMERA), 0)
            return                                      // one dialog at a time; onResume comes back here
        }
        val board = finder.board ?: return
        if (!useSimulator && !finder.mayUse(board) && askedForBoard != board.deviceName) {
            askedForBoard = board.deviceName
            finder.requestPermission(board)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        askForPermissions()
        updateCamera()
    }

    // ---------------------------------------------------------- USB events
    override fun onBoardChanged() {
        askForPermissions()
        refresh()
    }

    /** Android itself now offers to open the app, permission included, so the app must not ask as well. */
    override fun onBoardAttached(device: UsbDevice) {
        askedForBoard = device.deviceName
    }

    override fun onBoardDetached(device: UsbDevice) {
        job?.boardDetached(device)
    }

    // -------------------------------------------------------------- camera
    /** Runs the camera exactly while it is wanted and possible. */
    private fun updateCamera() {
        val texture = preview.surfaceTexture
        val camera = rawCamera
        val wanted = resumed && !usePattern && mayUseCamera
        if (!wanted) {
            controller?.stop()
            controller = null
            rawPreview.clear()
        } else if (controller == null && texture != null && camera != null) {
            controller = CameraController(this, camera, { rawPreview.show(camera, it) }) { message ->
                Diagnostics.add(Diagnostics.Section.CAMERA, "error" to message)
                runOnUiThread { if (job == null) status.text = getString(R.string.camera_error, message) }
            }.also { it.start(texture) }
        }
        refresh()
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) = updateCamera()
    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {}
    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        controller?.stop()
        controller = null
        return true
    }

    // ------------------------------------------------------------- picture
    private fun takePicture() {
        val board = if (useSimulator) null else finder.board
        val problem = when {
            !usePattern && !mayUseCamera -> {
                requestPermissions(arrayOf(CAMERA), 0)
                R.string.no_camera_permission
            }
            !usePattern && rawCamera?.supported != true -> R.string.no_raw_camera
            !usePattern && controller == null -> R.string.camera_not_ready
            !useSimulator && board == null -> R.string.need_board
            board != null && !finder.mayUse(board) -> {
                finder.requestPermission(board)
                R.string.need_board_permission
            }
            else -> null
        }
        if (problem != null) {
            showStatus(getString(problem), bad = true)
            return
        }
        showPreview()
        val j = PictureJob(
            applicationContext, PictureJob.Settings(chosenSize, check.isChecked, ispAwb.isChecked),
            if (usePattern) null else controller, finder.usb, board, this)
        job = j
        refresh()
        worker.execute(j::run)
    }

    override fun onStatus(text: String) = runOnUiThread { showStatus(text) }

    override fun onProgress(received: Int, total: Int, secondsLeft: Int) = runOnUiThread {
        progress.progress = (received.toLong() * progress.max / total).toInt()
        status.append("\n" + getString(R.string.progress, received, total, secondsLeft))
    }

    override fun onPicture(picture: Bitmap, text: String, good: Boolean) = runOnUiThread {
        job = null
        this.picture.setImageBitmap(picture)
        this.picture.visibility = View.VISIBLE
        rawPreview.clear()                              // the next view through the finder starts afresh
        back.visibility = View.VISIBLE
        refresh()
        showStatus(text, bad = !good)
    }

    override fun onFailed(text: String) = runOnUiThread {
        job = null
        refresh()
        showStatus(text, bad = true)
    }

    // ------------------------------------------------------------- display
    private fun showStatus(text: String, bad: Boolean = false) {
        status.text = text
        status.setTextColor(getColor(if (bad) R.color.error else R.color.text))
    }

    private fun showPreview() {
        picture.visibility = View.GONE
        picture.setImageDrawable(null)
        back.visibility = View.INVISIBLE
        showStatus(getString(
            if (!usePattern && rawCamera?.supported != true) R.string.no_raw_camera else R.string.ready))
        refresh()
    }

    /** Brings everything but the status line in step with the state of the app. */
    private fun refresh() {
        val running = job != null
        for (group in listOf(source, target, size))
            for (i in 0 until group.childCount) group.getChildAt(i).isEnabled = !running
        for (v in listOf(check, ispAwb, back)) v.isEnabled = !running
        val choice = !running && !usePattern && rawCamera?.supported == true
        for (i in 0 until previewMode.childCount) previewMode.getChildAt(i).isEnabled = choice
        rawPreview.visibility = if (showRaw) View.VISIBLE else View.GONE
        val aiming = picture.visibility != View.VISIBLE
        rawHint.visibility = if (showRaw && mayUseCamera && aiming) View.VISIBLE else View.GONE
        // While a picture is made the controller itself ends the RAW preview when it has to.
        if (!running) controller?.setRawPreview(showRaw && aiming)
        progress.visibility = if (running) View.VISIBLE else View.INVISIBLE
        if (!running) progress.progress = 0
        shutter.setText(when {
            running -> R.string.cancel
            usePattern -> R.string.shutter_pattern
            else -> R.string.shutter
        })
        if (running) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        hint.visibility = if (usePattern || !mayUseCamera) View.VISIBLE else View.GONE
        hint.setText(if (usePattern) R.string.pattern_hint else R.string.no_camera_permission)

        val region = rawCamera?.region?.takeUnless { usePattern } ?: PictureSize.PATTERN_REGION
        for ((id, s) in listOf(R.id.sizeSmall to PictureSize.SMALL, R.id.sizeMedium to PictureSize.MEDIUM,
            R.id.sizeLargest to PictureSize.LARGEST)) {
            val p = s.plan(region)
            findViewById<RadioButton>(id).text = getString(
                if (s == PictureSize.LARGEST) R.string.size_largest else R.string.size_value, p.width, p.height)
        }
        val p = chosenSize.plan(region)
        estimate.text = if (useSimulator) getString(R.string.estimate_simulator)
            else getString(R.string.estimate, ceil(Developer.seconds(p.width, p.height, ispAwb.isChecked)).toInt())

        val board = finder.board
        boardState.setText(when {
            board == null -> R.string.board_none
            finder.mayUse(board) -> R.string.board_ready
            else -> R.string.board_no_permission
        })
    }
}

// SPDX-License-Identifier: MIT
package cmoda7.ispcam.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import cmoda7.ispcam.core.RawPlane
import cmoda7.ispcam.core.RawView

/** Shows RAW frames as they are, see [RawView]. Without a frame it is transparent. */
class RawPreviewView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val paint = Paint().apply { isFilterBitmap = false }
    private val place = Rect()
    @Volatile private var frame: Bitmap? = null

    /** Frame rate and cost over the last second or so of RAW preview. */
    @Volatile var statistics: String? = null
        private set
    private var last = 0L
    private var since = 0L
    private var frames = 0
    private var busy = 0L

    /** Takes its time, so not for the main thread. Always call it on the same one. */
    fun convert(camera: RawCamera, plane: RawPlane): Bitmap? {
        val begin = SystemClock.elapsedRealtimeNanos()
        val w = width
        val h = height
        if (w < MIN_SIZE || h < MIN_SIZE) return null               // not laid out yet
        val plan = RawView.plan(camera.regionOf(plane), camera.orientation, w, h)
        val p = RawView.render(plane, plan, camera.whiteLevel!!, camera.orientation)
        val bitmap = Bitmap.createBitmap(p.argb, p.width, p.height, Bitmap.Config.ARGB_8888)
        count(begin, "${p.width}x${p.height} dots, one per ${plan.k}x${plan.k} samples, ${RawView.DOT} px each")
        return bitmap
    }

    /** From any thread. */
    fun show(bitmap: Bitmap?) {
        frame = bitmap ?: return
        postInvalidate()
    }

    private fun count(begin: Long, what: String) {
        val now = SystemClock.elapsedRealtimeNanos()
        val afterBreak = begin - last > SECOND
        last = begin
        if (!afterBreak) {
            frames++
            busy += now - begin
            if (begin - since < SECOND) return
            statistics = "%.1f frames/s, %.1f ms to convert one, %s".format(
                frames * 1e9 / (begin - since), busy / 1e6 / frames, what)
        }
        since = begin
        frames = 0
        busy = 0
    }

    fun clear() {
        frame = null
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val f = frame ?: return
        val w = f.width * RawView.DOT
        val h = f.height * RawView.DOT
        canvas.drawColor(android.graphics.Color.BLACK)
        place.set(0, 0, w, h)
        place.offset((width - w) / 2, (height - h) / 2)
        canvas.drawBitmap(f, null, place, paint)
    }

    private companion object {
        const val MIN_SIZE = 100
        const val SECOND = 1_000_000_000L
    }
}

// SPDX-License-Identifier: MIT
package cmoda7.ispcam.app

import android.content.Context
import android.util.AttributeSet
import android.view.TextureView

/** The largest camera preview of the right shape that fits. The activity is always upright. */
class PreviewView(context: Context, attrs: AttributeSet?) : TextureView(context, attrs) {
    private var ratio = 3f / 4                          // width / height on the screen

    fun setShape(width: Int, height: Int, sensorOrientation: Int) {
        ratio = if (sensorOrientation % 180 == 0) width.toFloat() / height else height.toFloat() / width
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        if (w < h * ratio) setMeasuredDimension(w, (w / ratio).toInt())
        else setMeasuredDimension((h * ratio).toInt(), h)
    }
}

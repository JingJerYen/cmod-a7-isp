// SPDX-License-Identifier: MIT
package cmoda7.ispcam.app

import android.os.Build
import android.view.View
import android.view.WindowInsets

/** Android 15 draws apps behind the system bars; this keeps the content out from under them. */
fun View.keepClearOfSystemBars() = setOnApplyWindowInsetsListener { v, insets ->
    if (Build.VERSION.SDK_INT >= 30) {
        val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        v.setPadding(i.left, i.top, i.right, i.bottom)
    } else {
        @Suppress("DEPRECATION")
        v.setPadding(
            insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
            insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
    }
    insets
}

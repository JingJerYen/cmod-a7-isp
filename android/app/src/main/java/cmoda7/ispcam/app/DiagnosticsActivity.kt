// SPDX-License-Identifier: MIT
package cmoda7.ispcam.app

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import cmoda7.ispcam.R

class DiagnosticsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_diagnostics)
        findViewById<android.view.View>(R.id.root).keepClearOfSystemBars()
        val text = Diagnostics.text()
        findViewById<TextView>(R.id.text).text = text
        findViewById<Button>(R.id.close).setOnClickListener { finish() }
        findViewById<Button>(R.id.copy).setOnClickListener {
            getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText(getString(R.string.diagnostics), text))
            // Android 13 and later show a note of their own
            if (Build.VERSION.SDK_INT < 33) Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
        }
    }
}

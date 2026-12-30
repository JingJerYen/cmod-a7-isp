// SPDX-License-Identifier: MIT
package cmoda7.ispcam.app

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.os.Environment
import android.provider.MediaStore.Images.Media
import android.provider.MediaStore.MediaColumns
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

object Gallery {
    private val FOLDER = Environment.DIRECTORY_PICTURES + "/CmodA7"

    /** Saves as PNG, so the file holds exactly what the ISP returned. Returns the path shown to the user. */
    fun save(context: Context, picture: Bitmap, source: String): String {
        val time = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))
        val name = "ISP_${time}_$source.png"
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaColumns.DISPLAY_NAME, name)
            put(MediaColumns.MIME_TYPE, "image/png")
            put(MediaColumns.RELATIVE_PATH, FOLDER)
            put(MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(Media.EXTERNAL_CONTENT_URI, values) ?: throw IOException("MediaStore refused $name")
        try {
            val written = resolver.openOutputStream(uri)?.use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
            if (written != true) throw IOException("$name could not be written")
            resolver.update(uri, ContentValues().apply { put(MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: IOException) {
            resolver.delete(uri, null, null)
            throw e
        }
        return "$FOLDER/$name"
    }
}

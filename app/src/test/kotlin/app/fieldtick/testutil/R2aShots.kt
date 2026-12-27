package app.fieldtick.testutil

import android.graphics.Bitmap
import java.io.File

/** Saves a render as PNG into the directory named by the FT_SHOT_DIR environment variable (no-op when unset). */
object R2aShots {
    fun save(bitmap: Bitmap, name: String) {
        val dir = System.getenv("FT_SHOT_DIR")?.takeIf { it.isNotBlank() } ?: return
        File(dir).mkdirs()
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}

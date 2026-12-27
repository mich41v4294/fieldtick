package app.fieldtick.calibration

import app.fieldtick.detector.calibration.CalibrationStorage
import java.io.File

/** The calibration book as one JSON file in app storage, replaced atomically (temp file + rename). */
class FileCalibrationStorage(private val file: File) : CalibrationStorage {
    /** The file, or the finished temp file of a replace that was interrupted between delete and rename. */
    override fun read(): String? =
        file.takeIf { it.isFile }?.readText() ?: File(file.parentFile, file.name + ".tmp").takeIf { it.isFile }?.readText()

    override fun write(text: String) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        // Flushed to the storage before the rename: the file holds the only backup of the detector's original
        // coefficients, and a rename of unsynced data can leave an empty file after a power loss.
        java.io.FileOutputStream(tmp).use { out ->
            out.write(text.toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
        if (!tmp.renameTo(file)) {
            file.delete()
            check(tmp.renameTo(file)) { "could not replace ${file.name}" }
        }
    }

    /** Sets an unreadable file aside (kept as `.unreadable`) so it is not overwritten by the next save. */
    fun setAside() {
        if (file.isFile) file.renameTo(File(file.parentFile, file.name + ".unreadable"))
    }
}

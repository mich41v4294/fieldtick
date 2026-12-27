package app.fieldtick.data.backup

import app.fieldtick.detector.calibration.CalibrationBook
import app.fieldtick.detector.calibration.CalibrationJson
import app.fieldtick.detector.calibration.CalibrationRecord
import app.fieldtick.detector.calibration.DeviceCalibration
import java.io.File
import java.io.FileOutputStream

/**
 * The in-app energy calibrations (`energy-calibration.json` in app storage, one history per detector) as part of a
 * backup: written into the archive as `energy-calibration.json` and, on restore, **merged** into the file of the
 * running device rather than replacing it.
 *
 * Merge rules (per detector, by record id; records are immutable):
 * - The history is the union: records only the archive has are added (renumbered when their version number is already
 *   taken by another record); a record on both sides is kept once.
 * - The device's current choice is never changed: the active calibration (and undo stack) stay as they are now, so a
 *   restore cannot silently change what the spectra of this phone are calibrated with. The restored records are in the
 *   history, one tap away in the calibration wizard.
 * - The detector's own original coefficients stay if the device has them; otherwise the archive's are adopted (only for
 *   a detector this device has no history for).
 * - Drift readings are unioned by time (newest 200 kept). A detector only the archive knows is taken as it is.
 */
object EnergyCalibrationBackup {
    /** Name of the file in app storage and of the entry in the archive. */
    const val FILE_NAME = "energy-calibration.json"

    private const val KEEP_DRIFT = 200

    /** The current calibration file's text (or the finished temp file of an interrupted replace), or null. */
    fun read(file: File): String? =
        file.takeIf { it.isFile }?.readText() ?: File(file.parentFile, file.name + ".tmp").takeIf { it.isFile }?.readText()

    /** Detectors in [text], or null if it is not a calibration file; for the manifest. */
    fun deviceCount(text: String): Int? = CalibrationJson.decode(text)?.devices?.size

    /**
     * Merges the archive's file [incoming] into [current] (see the class comment) and writes the result atomically.
     * Returns false when [incoming] is not a calibration file or the write failed; [current] is then untouched.
     */
    fun mergeInto(current: File, incoming: File): Boolean = runCatching {
        val theirs = CalibrationJson.decode(incoming.readText()) ?: return false
        val mine = read(current)?.let { CalibrationJson.decode(it) } ?: CalibrationBook()
        val merged = merge(mine, theirs)
        if (merged == mine) return true
        write(current, CalibrationJson.encode(merged))
        true
    }.getOrDefault(false)

    fun merge(mine: CalibrationBook, theirs: CalibrationBook): CalibrationBook {
        var out = mine
        for ((key, incoming) in theirs.devices) {
            val here = mine.devices[key]
            out = out.with(if (here == null) incoming else mergeDevice(here, incoming))
        }
        return out
    }

    private fun mergeDevice(here: DeviceCalibration, there: DeviceCalibration): DeviceCalibration {
        val known = here.history.mapTo(HashSet()) { it.id }
        val usedVersions = here.history.mapTo(HashSet()) { it.version }
        var next = here.nextVersion
        val added = ArrayList<CalibrationRecord>()
        for (r in there.history.sortedBy { it.createdWallMs }) {
            if (r.id in known) continue
            known += r.id
            val version = if (r.version in usedVersions) next++ else r.version
            usedVersions += version
            if (version >= next) next = version + 1
            added += if (version == r.version) r else r.copy(version = version)
        }
        val adoptOriginal = here.deviceOriginal == null && here.history.isEmpty() && there.deviceOriginal != null
        val drift = (here.drift + there.drift).distinctBy { it.wallMs }.sortedBy { it.wallMs }.takeLast(KEEP_DRIFT)
        return here.copy(
            history = here.history + added,
            deviceOriginal = if (adoptOriginal) there.deviceOriginal else here.deviceOriginal,
            deviceOriginalWallMs = if (adoptOriginal) there.deviceOriginalWallMs else here.deviceOriginalWallMs,
            drift = drift,
        )
    }

    private fun write(file: File, text: String) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        FileOutputStream(tmp).use { out ->
            out.write(text.toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
        if (!tmp.renameTo(file)) {
            file.delete()
            check(tmp.renameTo(file)) { "could not replace ${file.name}" }
        }
    }
}

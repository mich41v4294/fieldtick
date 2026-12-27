package app.fieldtick.detector.calibration

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Where the calibration file lives (production: a file in app storage; tests: memory). */
interface CalibrationStorage {
    fun read(): String?
    fun write(text: String)
}

/** Outcome of [CalibrationStore.backupDeviceOriginal]. */
enum class BackupResult {
    /** Saved now (a write that then fails may drop it again with [CalibrationStore.dropDeviceOriginal]). */
    CREATED,
    /** An original from an earlier write is kept (and saved); it stays the backup. */
    ALREADY_KEPT,
    /** The calibration file could not be written: there is no durable backup, so nothing may be written to the detector. */
    NOT_SAVED,
}

/** What the survey engine asks for when it reads a spectrum. */
fun interface SpectrumCalibrationSource {
    /**
     * The coefficients (a0, a1, a2 …, stored lower-edge convention) to show spectra of [deviceKey] with, or null for
     * the detector's own.
     */
    fun override(deviceKey: String, channels: Int): List<Double>?

    /** The in-app calibration record behind [override] (for the provenance of saved spectra), or null. */
    fun activeRecord(deviceKey: String, channels: Int): CalibrationRecord? = null

    companion object { val None = SpectrumCalibrationSource { _, _ -> null } }
}

/**
 * Whether two coefficient lists describe the same calibration: equal within 1e-6 relative per term (detectors keep
 * float32, which rounds at ≤ 6e-8 relative), missing terms counting as 0.
 */
fun sameCalibrationCoefficients(a: List<Double>, b: List<Double>): Boolean {
    val n = maxOf(a.size, b.size)
    return (0 until n).all { i ->
        val x = a.getOrElse(i) { 0.0 }
        val y = b.getOrElse(i) { 0.0 }
        kotlin.math.abs(x - y) <= 1e-6 * maxOf(kotlin.math.abs(x), kotlin.math.abs(y), 1e-12)
    }
}

/**
 * Whether [record] (made while the detector reported its [CalibrationRecord.deviceCoefficients]) is stale: the detector
 * now reports [currentDevice], something else. False when either is unknown.
 */
fun isStale(record: CalibrationRecord, currentDevice: List<Double>?): Boolean {
    val made = record.deviceCoefficients ?: return false
    val now = currentDevice ?: return false
    return !sameCalibrationCoefficients(made, now)
}

/**
 * Persistent, versioned in-app energy calibrations per detector, with undo. State is kept in memory and written
 * through [storage] after every change; a file that cannot be read starts an empty book ([loadFailed] is set and the
 * unreadable text kept in [unreadableText] so the caller can set it aside rather than overwrite it silently).
 */
class CalibrationStore(
    private val storage: CalibrationStorage,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { java.util.UUID.randomUUID().toString() },
) : SpectrumCalibrationSource {
    private val lock = Any()
    private val _book = MutableStateFlow(CalibrationBook())
    val book: StateFlow<CalibrationBook> = _book.asStateFlow()

    @Volatile var loadFailed: Boolean = false
        private set
    @Volatile var unreadableText: String? = null
        private set

    /**
     * The last save of the calibration file failed: the in-memory state is ahead of the file, so an applied or undone
     * calibration lasts only until the app is closed. The UI shows it with a retry ([retrySave]).
     */
    private val _saveFailed = MutableStateFlow(false)
    val saveFailed: StateFlow<Boolean> = _saveFailed.asStateFlow()

    init {
        val text = runCatching { storage.read() }.getOrNull()
        if (!text.isNullOrBlank()) {
            val parsed = CalibrationJson.decode(text)
            if (parsed != null) _book.value = parsed else { loadFailed = true; unreadableText = text }
        }
    }

    fun of(deviceKey: String): DeviceCalibration = _book.value[deviceKey]

    override fun override(deviceKey: String, channels: Int): List<Double>? = activeRecord(deviceKey, channels)?.coefficients

    override fun activeRecord(deviceKey: String, channels: Int): CalibrationRecord? =
        _book.value[deviceKey].active?.takeIf { it.channels == channels }

    /** Writes the current state again after a failed save; true when it is now saved. */
    fun retrySave(): Boolean = synchronized(lock) { persist() }

    /** Builds the next numbered record for [deviceKey]. */
    fun newRecord(deviceKey: String, template: CalibrationRecord): CalibrationRecord =
        template.copy(id = newId(), version = of(deviceKey).nextVersion, createdWallMs = clock())

    /** Saves [record] (from [newRecord]) as the active in-app calibration. */
    fun apply(deviceKey: String, record: CalibrationRecord): DeviceCalibration = update(deviceKey) { it.apply(record) }

    fun undo(deviceKey: String): DeviceCalibration = update(deviceKey) { it.undo() }

    fun reactivate(deviceKey: String, id: String): DeviceCalibration = update(deviceKey) { it.reactivate(id) }

    fun useDeviceCalibration(deviceKey: String): DeviceCalibration = update(deviceKey) { it.useDeviceCalibration() }

    /**
     * Saves the detector's own coefficients before a write, durably: [BackupResult.NOT_SAVED] (and no change in
     * memory) when the file cannot be written, so the caller must not write to the detector.
     */
    fun backupDeviceOriginal(deviceKey: String, coefficients: List<Double>): BackupResult = synchronized(lock) {
        val before = _book.value
        val existing = before[deviceKey].deviceOriginal != null
        if (!existing) _book.value = before.with(before[deviceKey].withOriginal(coefficients, clock()))
        if (persist()) {
            if (existing) BackupResult.ALREADY_KEPT else BackupResult.CREATED
        } else {
            _book.value = before
            BackupResult.NOT_SAVED
        }
    }

    fun dropDeviceOriginal(deviceKey: String): DeviceCalibration = update(deviceKey) { it.withoutOriginal() }

    fun recordDeviceWrite(deviceKey: String, record: CalibrationRecord, before: List<Double>): DeviceCalibration =
        update(deviceKey) { it.recordDeviceWrite(record, before, clock()) }

    fun recordDeviceRestore(deviceKey: String, record: CalibrationRecord): DeviceCalibration =
        update(deviceKey) { it.recordDeviceRestore(record) }

    fun addDrift(deviceKey: String, entry: DriftEntry): DeviceCalibration = update(deviceKey) { it.addDrift(entry) }

    /** Forgets everything stored for [deviceKey]. */
    fun clear(deviceKey: String) {
        synchronized(lock) {
            _book.value = CalibrationBook(_book.value.devices - deviceKey)
            persist()
        }
    }

    private fun update(deviceKey: String, change: (DeviceCalibration) -> DeviceCalibration): DeviceCalibration = synchronized(lock) {
        val next = change(_book.value[deviceKey])
        _book.value = _book.value.with(next)
        persist()
        next
    }

    /** Writes the book; false (and [saveFailed]) when the storage throws. */
    private fun persist(): Boolean {
        val ok = runCatching { storage.write(CalibrationJson.encode(_book.value)) }.isSuccess
        _saveFailed.value = !ok
        return ok
    }
}

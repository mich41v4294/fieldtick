package app.fieldtick.ui.connect

import android.content.res.Resources
import androidx.annotation.StringRes
import app.fieldtick.ble.FoundDevice
import app.fieldtick.settings.FoundDetector
import app.fieldtick.settings.ScanUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Localised text for ViewModels (tests pass a fake; the app passes the application's resources). */
fun interface TextResolver {
    fun get(@StringRes id: Int, vararg args: Any): String

    companion object {
        fun of(resources: Resources): TextResolver = TextResolver { id, args -> resources.getString(id, *args) }
    }
}

/**
 * One BLE scan for detectors (every registered driver) at a time (shared by the Connect sheet, the Detector screen and the
 * debug screen). Android throttles apps that start more than ~5 scans per 30 s, so a new scan from any
 * owner cancels the one already running instead of adding a second.
 *
 * @param source the scan flow (`SurveyCommands.scan()`); it may fail (Bluetooth off, scan failure).
 * @param describeError localised text for a failure.
 */
class ScanController(
    private val source: () -> Flow<FoundDevice>,
    private val scope: CoroutineScope,
    private val describeError: (Throwable) -> String = { it.message ?: it.javaClass.simpleName },
    private val timeoutMs: Long = SCAN_TIMEOUT_MS,
) {
    private val _state = MutableStateFlow(ScanUiState())
    val state: StateFlow<ScanUiState> = _state.asStateFlow()

    private var job: Job? = null

    /** Last RSSI seen per address (kept across scans: the Detector screen shows it for the connected one). */
    private val rssi = HashMap<String, Int>()

    val scanning: Boolean get() = _state.value.scanning

    /** Starts a fresh scan (stops after [timeoutMs]); the list is cleared. */
    fun start() {
        job?.cancel()
        _state.update { it.copy(scanning = true, devices = emptyList(), error = null) }
        val j = scope.launch {
            try {
                withTimeoutOrNull(timeoutMs) {
                    source().collect { d -> onFound(d) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(error = describeError(e)) }
            } finally {
                _state.update { it.copy(scanning = false) }
            }
        }
        job = j
        claim(this)
    }

    fun stop() {
        job?.cancel()
        job = null
        release(this)
        _state.update { it.copy(scanning = false) }
    }

    /** Marks [address] as being connected to (disables the other rows); null clears it. */
    fun setConnecting(address: String?) {
        _state.update { it.copy(connectingAddress = address) }
    }

    fun clearError() = _state.update { it.copy(error = null) }

    fun lastRssi(address: String?): Int? = address?.let { a -> synchronized(rssi) { rssi[a.uppercase()] } }

    /** The name a scan reported for [address] (for connect requests that only carry the address). */
    fun nameOf(address: String): String? = _state.value.devices.firstOrNull { it.address.equals(address, true) }?.name

    /** The driver that claimed [address] in the scan. */
    fun driverOf(address: String): String? = _state.value.devices.firstOrNull { it.address.equals(address, true) }?.driverId

    /** Match confidence per address (most confident first in the list, then the strongest signal). */
    private val confidence = HashMap<String, Int>()

    private fun onFound(d: FoundDevice) {
        synchronized(rssi) { rssi[d.address.uppercase()] = d.rssi }
        _state.update { s ->
            val key = d.address.uppercase()
            confidence[key] = d.confidence.ordinal
            val found = FoundDetector(d.address, d.name, d.rssi, d.vendorLabel, d.driverId, d.experimental)
            val i = s.devices.indexOfFirst { it.address.equals(d.address, ignoreCase = true) }
            val list = if (i >= 0) s.devices.toMutableList().also { it[i] = found } else s.devices + found
            s.copy(devices = list.sortedWith(compareByDescending<FoundDetector> { confidence[it.address.uppercase()] ?: 0 }.thenByDescending { it.rssiDbm ?: -127 }))
        }
    }

    companion object {
        const val SCAN_TIMEOUT_MS = 15_000L

        private var active: ScanController? = null

        /** Makes [c] the only scanning controller in the process. */
        @Synchronized
        private fun claim(c: ScanController) {
            val previous = active
            active = c
            if (previous != null && previous !== c) previous.stop()
        }

        /** Drops the process-wide reference (no leak of a cleared ViewModel's controller). */
        @Synchronized
        private fun release(c: ScanController) {
            if (active === c) active = null
        }
    }
}

package app.fieldtick.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import app.fieldtick.capture.CandidateMapper
import app.fieldtick.capture.DiscoveredCandidate
import app.fieldtick.codec.toHex
import app.fieldtick.detector.Advertisement
import app.fieldtick.detector.DEFAULT_DRIVER
import app.fieldtick.detector.DiscoveredEndpoint
import app.fieldtick.detector.DriverRegistry
import app.fieldtick.detector.MatchConfidence
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/**
 * A detector seen in a scan, already attributed to a driver.
 * [vendorLabel] is the driver's display name (shown as a chip in the Connect sheet).
 */
data class FoundDevice(
    val address: String,
    val name: String,
    val rssi: Int,
    val driverId: String = DEFAULT_DRIVER,
    val vendorLabel: String? = null,
    val confidence: MatchConfidence = MatchConfidence.NAME_AND_SERVICE,
    /** The matched driver is still experimental (badge in the pickers). */
    val experimental: Boolean = false,
)

/** Pure: which driver (if any) claims [ad]. */
fun DriverRegistry.found(ad: Advertisement): FoundDevice? {
    val m = match(ad) ?: return null
    return FoundDevice(ad.address, ad.name?.takeIf { it.isNotBlank() } ?: ad.address, ad.rssi ?: -127, m.driver.id, m.driver.displayName, m.confidence, m.driver.experimental)
}

/**
 * Scans for every detector the [registry] knows (each driver's [app.fieldtick.detector.AdvertisementMatcher]).
 * Requires BLUETOOTH_SCAN. Unfiltered on purpose: not every firmware advertises its service UUID.
 */
class DetectorScanner(private val context: Context, private val registry: () -> DriverRegistry) {

    @SuppressLint("MissingPermission")
    fun scan(): Flow<FoundDevice> = callbackFlow {
        val scanner = context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner
        if (scanner == null) {
            close(IllegalStateException("Bluetooth is off"))
            return@callbackFlow
        }
        val drivers = registry()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                drivers.found(advertisement(result))?.let { trySend(it) }
            }

            override fun onScanFailed(errorCode: Int) {
                close(IllegalStateException("scan failed: $errorCode"))
            }
        }
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner.startScan(null, settings, cb)
        awaitClose { runCatching { scanner.stopScan(cb) } }
    }

    /**
     * Detector request flow: EVERY nearby BLE advertiser, known or not, with its raw advertisement. Same permission
     * (BLUETOOTH_SCAN, neverForLocation) as [scan]; the collector decides when to stop (cancelling stops the scan).
     */
    @SuppressLint("MissingPermission")
    fun scanAll(): Flow<DiscoveredCandidate> = callbackFlow {
        val scanner = context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner
        if (scanner == null) {
            close(IllegalStateException("Bluetooth is off"))
            return@callbackFlow
        }
        val drivers = registry()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val ad = advertisement(result)
                trySend(CandidateMapper.map(DiscoveredEndpoint.Ble(ad), drivers, System.currentTimeMillis(), result.scanRecord?.bytes?.toHex()))
            }

            override fun onScanFailed(errorCode: Int) {
                close(IllegalStateException("scan failed: $errorCode"))
            }
        }
        scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb)
        awaitClose { runCatching { scanner.stopScan(cb) } }
    }

    @SuppressLint("MissingPermission")
    private fun advertisement(r: ScanResult): Advertisement {
        val rec = r.scanRecord
        val mfr = HashMap<Int, ByteArray>()
        rec?.manufacturerSpecificData?.let { sa -> for (i in 0 until sa.size()) mfr[sa.keyAt(i)] = sa.valueAt(i) }
        return Advertisement(
            address = r.device.address,
            name = rec?.deviceName ?: runCatching { r.device.name }.getOrNull(),
            serviceUuids = rec?.serviceUuids?.map { it.uuid }.orEmpty(),
            manufacturerData = mfr,
            serviceData = rec?.serviceData?.mapKeys { it.key.uuid }.orEmpty(),
            rssi = r.rssi,
        )
    }
}

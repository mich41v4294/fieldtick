package app.fieldtick.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import app.fieldtick.protocol.RadiacodeGatt
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

data class FoundDevice(val address: String, val name: String, val rssi: Int)

/** Scans for RadiaCode detectors (by service UUID or name prefix). Requires BLUETOOTH_SCAN. */
class RadiacodeScanner(private val context: Context) {

    @SuppressLint("MissingPermission")
    fun scan(): Flow<FoundDevice> = callbackFlow {
        val scanner = context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner
        if (scanner == null) {
            close(IllegalStateException("Bluetooth is off"))
            return@callbackFlow
        }
        val service = ParcelUuid(RadiacodeGatt.SERVICE)
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val name = result.scanRecord?.deviceName ?: result.device.name ?: ""
                val byService = result.scanRecord?.serviceUuids?.contains(service) == true
                val byName = RadiacodeGatt.NAME_PREFIXES.any { name.startsWith(it, ignoreCase = true) }
                if (byService || byName) {
                    trySend(FoundDevice(result.device.address, name.ifEmpty { result.device.address }, result.rssi))
                }
            }

            override fun onScanFailed(errorCode: Int) {
                close(IllegalStateException("scan failed: $errorCode"))
            }
        }
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        // Unfiltered on purpose: not every firmware advertises the service UUID.
        scanner.startScan(null, settings, cb)
        awaitClose { runCatching { scanner.stopScan(cb) } }
    }
}

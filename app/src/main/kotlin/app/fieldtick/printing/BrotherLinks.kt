package app.fieldtick.printing

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import app.fieldtick.ble.AndroidRfcommDeviceAdapter
import app.fieldtick.ble.RfcommDeviceAdapter
import app.fieldtick.ble.RfcommSocketAdapter
import app.fieldtick.brother.BrotherException
import app.fieldtick.brother.BrotherFailure
import app.fieldtick.brother.LinkKind
import app.fieldtick.brother.PermissionKind
import app.fieldtick.brother.PrinterLink
import app.fieldtick.brother.StreamPrinterLink
import app.fieldtick.brother.TcpPrinterLink
import app.fieldtick.detector.lan.LanTransportSupport
import app.fieldtick.lan.LocalNetworkPermission
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.UUID

/**
 * Opens a [PrinterLink] to a configured printer: raw TCP port 9100 (Wi-Fi / LAN) or Bluetooth Classic SPP (RFCOMM).
 * Permission and radio problems are reported as [BrotherException]s with a [BrotherFailure] the UI can explain; nothing
 * is contacted before the permission checks pass. This is the only place that talks to a printer.
 */
class BrotherLinks(
    private val context: Context,
    /** Android 17 local-network permission check; swapped in tests. */
    private val localNetworkGranted: () -> Boolean = { LocalNetworkPermission.isGranted(context) },
    private val bluetoothConnectGranted: () -> Boolean = { context.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED },
    private val tcpConnect: (host: String, port: Int, timeoutMs: Int) -> PrinterLink = { h, p, t -> TcpPrinterLink.connect(h, p, t) },
    private val rfcomm: (address: String) -> RfcommDeviceAdapter? = { address ->
        adapter(context)?.let { a -> runCatching { a.getRemoteDevice(address) }.getOrNull() }?.let(::AndroidRfcommDeviceAdapter)
    },
    private val bluetoothEnabled: () -> Boolean = { adapter(context)?.isEnabled == true },
    @SuppressLint("MissingPermission") // BLUETOOTH_SCAN/CONNECT checked before use; failures are ignored
    private val cancelDiscovery: () -> Unit = { runCatching { adapter(context)?.cancelDiscovery() } },
) {
    /** Runtime permissions [printer] needs that are not granted yet (empty when ready). */
    fun missingPermissions(printer: BrotherPrinter): List<String> = when (printer.link) {
        LinkKind.WIFI_TCP -> if (localNetworkGranted()) emptyList() else LocalNetworkPermission.requiredRuntimePermissions()
        LinkKind.BLUETOOTH_SPP -> if (bluetoothConnectGranted()) emptyList() else listOf(android.Manifest.permission.BLUETOOTH_CONNECT)
    }

    /** A function that opens a fresh link on every call, retrying a flaky connect once. */
    fun opener(printer: BrotherPrinter): () -> PrinterLink = { open(printer) }

    fun open(printer: BrotherPrinter): PrinterLink = when (printer.link) {
        LinkKind.WIFI_TCP -> openTcp(printer)
        LinkKind.BLUETOOTH_SPP -> openBluetooth(printer)
    }

    private fun openTcp(p: BrotherPrinter): PrinterLink {
        if (!localNetworkGranted()) throw BrotherException(BrotherFailure.PermissionDenied(PermissionKind.LOCAL_NETWORK))
        var last: IOException? = null
        repeat(CONNECT_ATTEMPTS) { attempt ->
            try {
                return tcpConnect(p.host, p.port, CONNECT_TIMEOUT_MS)
            } catch (e: SecurityException) {
                throw BrotherException(BrotherFailure.PermissionDenied(PermissionKind.LOCAL_NETWORK), e)
            } catch (e: IOException) {
                if (LanTransportSupport.isPermissionError(e)) throw BrotherException(BrotherFailure.PermissionDenied(PermissionKind.LOCAL_NETWORK), e)
                last = e
                if (attempt < CONNECT_ATTEMPTS - 1) Thread.sleep(RETRY_DELAY_MS)
            }
        }
        val e = last
        throw BrotherException(
            if (e is SocketTimeoutException) BrotherFailure.Unreachable("timeout") else BrotherFailure.Unreachable(e?.message),
            e,
        )
    }

    private fun openBluetooth(p: BrotherPrinter): PrinterLink {
        if (!bluetoothConnectGranted()) throw BrotherException(BrotherFailure.PermissionDenied(PermissionKind.BLUETOOTH))
        if (!bluetoothEnabled()) throw BrotherException(BrotherFailure.BluetoothOff)
        val device = rfcomm(p.btAddress) ?: throw BrotherException(BrotherFailure.NotPaired)
        if (!device.bonded) throw BrotherException(BrotherFailure.NotPaired)
        cancelDiscovery()
        var last: IOException? = null
        repeat(CONNECT_ATTEMPTS) { attempt ->
            try {
                // Secure first (the printer is paired), then the insecure record as a fallback, like BtSppTransport.
                val socket = try {
                    connected(device.createSecureSocket(SPP_UUID))
                } catch (e: IOException) {
                    connected(device.createInsecureSocket(SPP_UUID))
                }
                return StreamPrinterLink(socket.inputStream, socket.outputStream, onClose = { socket.close() })
            } catch (e: SecurityException) {
                throw BrotherException(BrotherFailure.PermissionDenied(PermissionKind.BLUETOOTH), e)
            } catch (e: IOException) {
                last = e
                if (attempt < CONNECT_ATTEMPTS - 1) Thread.sleep(RETRY_DELAY_MS)
            }
        }
        throw BrotherException(BrotherFailure.Unreachable(last?.message), last)
    }

    /** Connects [socket]; a socket whose connect fails is closed, so a retry or fallback never leaks the RFCOMM channel. */
    private fun connected(socket: RfcommSocketAdapter): RfcommSocketAdapter {
        try {
            socket.connect()
        } catch (e: Throwable) {
            runCatching { socket.close() }
            throw e
        }
        return socket
    }

    companion object {
        const val CONNECT_TIMEOUT_MS = 4_000
        const val CONNECT_ATTEMPTS = 2
        const val RETRY_DELAY_MS = 600L

        /** Standard Serial Port Profile UUID. */
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

        private fun adapter(context: Context): BluetoothAdapter? = context.getSystemService(BluetoothManager::class.java)?.adapter
    }
}

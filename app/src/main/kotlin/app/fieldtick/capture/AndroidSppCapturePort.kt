package app.fieldtick.capture

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import app.fieldtick.detector.LinkProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/** Classic Bluetooth capture: open the standard SPP RFCOMM channel and read. It never writes. */
@SuppressLint("MissingPermission")
class AndroidSppCapturePort(private val device: BluetoothDevice) : ReadOnlySerialPort {
    @Volatile private var socket: BluetoothSocket? = null

    override suspend fun listen(listener: RawDataListener) = withContext(Dispatchers.IO) {
        val s = runCatching { device.createRfcommSocketToServiceRecord(LinkProfile.BtSpp.SPP_UUID) }.getOrNull()
            ?: error("could not open an RFCOMM socket")
        socket = s
        runCatching { android.bluetooth.BluetoothAdapter.getDefaultAdapter()?.cancelDiscovery() }
        s.connect()
        val input = s.inputStream
        val buf = ByteArray(1024)
        while (coroutineContext.isActive) {
            val n = input.read(buf)
            if (n < 0) break
            if (n > 0) listener.onData("stream", buf.copyOf(n))
        }
    }

    override suspend fun close() {
        runCatching { socket?.close() }
        socket = null
    }
}

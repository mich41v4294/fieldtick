package app.fieldtick.capture

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import androidx.core.content.ContextCompat
import app.fieldtick.usb.UsbProbeTables
import com.hoho.android.usbserial.driver.UsbSerialPort
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext

/**
 * USB capture: reads the descriptors and then listens passively.
 *
 * What is sent to the device: nothing but the standard serial line setup (baud, 8N1) that opening a CDC-ACM, FTDI,
 * CH34x or CP210x port requires; those control transfers go to the USB-serial bridge chip, never to the detector's
 * firmware. No DTR/RTS change, no OUT data. Devices that are not serial bridges but have vendor-specific bulk or
 * interrupt IN endpoints are read on those endpoints without sending anything.
 */
class AndroidUsbCapturePort(
    private val context: Context,
    private val manager: UsbManager,
    private val device: UsbDevice,
) : ReadOnlyUsbPort {
    private var connection: UsbDeviceConnection? = null
    private var serial: UsbSerialPort? = null
    override suspend fun describe(): UsbCapture {
        if (!manager.hasPermission(device)) requestPermission()
        val conn = manager.openDevice(device) ?: error("could not open the USB device")
        connection = conn
        val strings = runCatching {
            Triple(device.manufacturerName, device.productName, device.serialNumber)
        }.getOrDefault(Triple(null, null, null))
        val raw = conn.rawDescriptors ?: ByteArray(0)
        val bridge = UsbProbeTables.probeSerial(device) != null
        val setup = if (bridge) {
            "USB-serial bridge: standard line setup (baud 115200, 9600, 57600, 38400, 19200; 8N1) sent to the bridge chip; no DTR/RTS change; no data written to the detector"
        } else {
            "passive reads on bulk/interrupt IN endpoints; nothing sent"
        }
        val base = UsbCapture(device.vendorId, device.productId, manufacturer = strings.first, product = strings.second, serial = strings.third, setup = setup)
        return UsbDescriptors.parse(raw, base)
    }

    override suspend fun listen(listener: RawDataListener) {
        val conn = connection ?: error("describe() first")
        val prober = UsbProbeTables.probeSerial(device)
        if (prober != null) {
            listenSerial(prober.ports.firstOrNull() ?: error("no serial port"), listener)
        } else {
            listenEndpoints(conn, listener)
        }
    }

    /** Standard line setup per baud, a few seconds each, most common first; frames carry the baud in their channel. */
    private suspend fun listenSerial(port: UsbSerialPort, listener: RawDataListener) = withContext(Dispatchers.IO) {
        val conn = connection ?: return@withContext
        serial = port
        port.open(conn)
        val buf = ByteArray(1024)
        while (coroutineContext.isActive) {
            for (baud in BAUDS) {
                port.setParameters(baud, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
                val end = System.currentTimeMillis() + DWELL_MS
                while (coroutineContext.isActive && System.currentTimeMillis() < end) {
                    val n = port.read(buf, 200)
                    if (n > 0) listener.onData("serial@$baud", buf.copyOf(n))
                }
                if (!coroutineContext.isActive) return@withContext
            }
        }
    }

    private suspend fun listenEndpoints(conn: UsbDeviceConnection, listener: RawDataListener) = withContext(Dispatchers.IO) {
        val reads = ArrayList<Pair<UsbInterface, UsbEndpoint>>()
        for (i in 0 until device.interfaceCount) {
            val iface = device.getInterface(i)
            if (iface.interfaceClass !in READABLE_CLASSES) continue
            for (e in 0 until iface.endpointCount) {
                val ep = iface.getEndpoint(e)
                val type = ep.type
                if (ep.direction == UsbConstants.USB_DIR_IN && (type == UsbConstants.USB_ENDPOINT_XFER_BULK || type == UsbConstants.USB_ENDPOINT_XFER_INT)) {
                    reads += iface to ep
                }
            }
        }
        if (reads.isEmpty()) error("no readable IN endpoints")
        reads.map { it.first }.distinctBy { it.id }.forEach { conn.claimInterface(it, true) }
        val buf = ByteArray(1024)
        while (coroutineContext.isActive) {
            var any = false
            for ((_, ep) in reads) {
                val n = conn.bulkTransfer(ep, buf, buf.size, 150)
                if (n > 0) { any = true; listener.onData(DetectorCaptureRecorder.usbChannel(ep.address), buf.copyOf(n)) }
            }
            if (!any) delay(20)
        }
    }

    private suspend fun requestPermission() {
        val granted = CompletableDeferred<Boolean>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                granted.complete(i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false))
            }
        }
        val action = "app.fieldtick.USB_CAPTURE_PERMISSION"
        ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            val pi = PendingIntent.getBroadcast(context, device.deviceId, Intent(action).setPackage(context.packageName), PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            manager.requestPermission(device, pi)
            val ok = withTimeoutOrNull(60_000) { granted.await() } ?: false
            if (!ok) error("USB permission was not granted")
        } finally {
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    override suspend fun close() {
        runCatching { serial?.close() }
        serial = null
        runCatching { connection?.close() }
        connection = null
    }

    private companion object {
        val BAUDS = intArrayOf(115_200, 9_600, 57_600, 38_400, 19_200)
        const val DWELL_MS = 5_000L
        /** Vendor-specific, CDC data and CDC control; HID, mass storage, audio, video, hubs are never touched. */
        val READABLE_CLASSES = setOf(0xFF, 0x0A, 0x02)
    }
}

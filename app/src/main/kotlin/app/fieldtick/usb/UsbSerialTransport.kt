package app.fieldtick.usb

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import app.fieldtick.detector.Channel
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DetectorTransport
import app.fieldtick.detector.InboundPacket
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.Parity
import app.fieldtick.detector.SerialPortConfigurable
import app.fieldtick.detector.TransportEvent
import com.hoho.android.usbserial.driver.UsbSerialPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Android USB OTG serial transport backed by `mik3y/usb-serial-for-android` (MIT).
 *
 * Implements [SerialPortConfigurable] so multi-baud detectors (e.g. GQ GMC 115200 → 57600) can
 * probe baud rates on the open port. Detects detach while locked (`KeyguardManager.isDeviceLocked`)
 * and emits [TransportEvent.BlockedWhileLocked] for GrapheneOS's "Charging-only when locked" default.
 */
class UsbSerialTransport(
    private val context: Context,
    private val usbManager: UsbManager,
    private val device: UsbDevice,
    override val link: LinkProfile.UsbSerial,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit = {},
) : DetectorTransport, SerialPortConfigurable, OpenableTransport {

    // `deviceName` ("/dev/bus/usb/001/002") changes on every replug, so prefer the device's stable
    // serial number for identity (ScintiCore keys saved-detector memory on it). Fall back to deviceName
    // for adapters without a serial number.
    override val peerAddress: String
        get() = runCatching { device.serialNumber }.getOrNull()?.takeIf { it.isNotBlank() } ?: device.deviceName
    override val peerName: String? get() = runCatching { device.productName }.getOrNull() ?: device.deviceName

    private val ioLock = Mutex()
    private val closed = AtomicBoolean(false)
    private val eventReported = AtomicBoolean(false)

    @Volatile private var inbound: (InboundPacket) -> Unit = {}
    @Volatile private var linkListener: (TransportEvent) -> Unit = {}
    @Volatile private var usbConnection: UsbDeviceConnection? = null
    @Volatile private var port: UsbSerialPort? = null
    private var readerJob: Job? = null

    override fun setInboundHandler(handler: (InboundPacket) -> Unit) { inbound = handler }
    override fun setLinkListener(listener: (TransportEvent) -> Unit) { linkListener = listener }

    override suspend fun open() {
        if (!usbManager.hasPermission(device)) {
            val locked = UsbProbeTables.isDeviceLocked(context)
            val ev = if (locked) {
                TransportEvent.BlockedWhileLocked("Unlock phone to reconnect USB")
            } else {
                TransportEvent.PermissionLost("USB permission missing for ${device.deviceName}")
            }
            emitTerminal(ev)
            throw DetectorLinkLostException(
                if (locked) "Unlock phone to reconnect USB" else "USB permission missing",
            )
        }
        val driver = UsbProbeTables.probeSerial(device)
            ?: throw DetectorLinkLostException("No USB serial driver for ${"%04X:%04X".format(device.vendorId, device.productId)}")
        val serialPort = driver.ports.firstOrNull()
            ?: throw DetectorLinkLostException("USB serial device has no ports")
        val conn = usbManager.openDevice(device) ?: run {
            val locked = UsbProbeTables.isDeviceLocked(context)
            emitTerminal(
                if (locked) {
                    TransportEvent.BlockedWhileLocked("Unlock phone to reconnect USB")
                } else {
                    TransportEvent.Detached("Failed to open USB device")
                },
            )
            throw DetectorLinkLostException("Failed to open USB device ${device.deviceName}")
        }
        usbConnection = conn
        port = serialPort
        try {
            serialPort.open(conn)
            serialPort.setParameters(
                link.baud,
                link.dataBits,
                link.stopBits,
                UsbProbeTables.toUsbParity(link.parity),
            )
            link.dtr?.let { runCatching { serialPort.dtr = it } }
            link.rts?.let { runCatching { serialPort.rts = it } }
            if (link.openDelayMs > 0) delay(link.openDelayMs)
            if (link.flushOnOpen) {
                runCatching { serialPort.purgeHwBuffers(true, true) }
            }
        } catch (e: CancellationException) {
            close()
            throw e
        } catch (e: Exception) {
            close()
            throw DetectorLinkLostException("USB serial open failed: ${e.message}", e)
        }
        log("USB serial open: ${peerName} (${"%04X:%04X".format(device.vendorId, device.productId)}) @ ${link.baud}")
        readerJob = scope.launch(Dispatchers.IO) { readLoop(serialPort) }
    }

    private fun readLoop(serialPort: UsbSerialPort) {
        val buf = ByteArray(READ_BUFFER_SIZE)
        while (!closed.get() && scope.isActive) {
            val n = try {
                serialPort.read(buf, READ_TIMEOUT_MS)
            } catch (e: IOException) {
                if (!closed.get()) reportDisconnect("USB serial read failed: ${e.message}")
                break
            } catch (e: Exception) {
                if (!closed.get()) reportDisconnect("USB serial error: ${e.message}")
                break
            }
            if (n > 0) {
                // A throwing inbound handler must not kill the reader thread (or the app).
                runCatching { inbound(InboundPacket(Channel.Stream, buf.copyOf(n))) }
                    .onFailure { log("USB serial inbound handler failed: ${it.message}") }
            }
        }
    }

    override suspend fun write(data: ByteArray, channel: Channel) {
        require(channel is Channel.Stream) { "UsbSerialTransport requires Channel.Stream, got $channel" }
        val p = port ?: throw DetectorLinkLostException("USB serial not open")
        if (closed.get()) throw DetectorLinkLostException("USB serial closed")
        ioLock.withLock {
            try {
                p.write(data, WRITE_TIMEOUT_MS)
            } catch (e: Exception) {
                reportDisconnect("USB serial write failed: ${e.message}")
                throw DetectorLinkLostException("USB serial write failed: ${e.message}", e)
            }
        }
    }

    override suspend fun configureSerial(baud: Int, dataBits: Int, parity: Parity, stopBits: Int) {
        val p = port ?: throw DetectorLinkLostException("USB serial not open")
        ioLock.withLock {
            try {
                p.setParameters(baud, dataBits, stopBits, UsbProbeTables.toUsbParity(parity))
                log("USB serial reconfigured: $baud ${dataBits}${parity.name.first()}$stopBits")
            } catch (e: Exception) {
                throw DetectorLinkLostException("USB serial reconfigure failed: ${e.message}", e)
            }
        }
    }

    override suspend fun flushInput() {
        val p = port ?: return
        runCatching { p.purgeHwBuffers(true, false) }
    }

    private fun reportDisconnect(reason: String) {
        val deviceGone = device.deviceName !in usbManager.deviceList.keys
        val locked = UsbProbeTables.isDeviceLocked(context)
        val ev = when {
            deviceGone && locked -> TransportEvent.BlockedWhileLocked("Unlock phone to reconnect USB")
            deviceGone -> TransportEvent.Detached(reason)
            else -> TransportEvent.Disconnected(reason)
        }
        emitTerminal(ev)
    }

    private fun emitTerminal(event: TransportEvent) {
        if (eventReported.compareAndSet(false, true)) {
            runCatching { linkListener(event) }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        readerJob?.cancel()
        readerJob = null
        runCatching { port?.close() }
        port = null
        runCatching { usbConnection?.close() }
        usbConnection = null
        emitTerminal(TransportEvent.Disconnected("closed"))
    }

    private companion object {
        const val READ_BUFFER_SIZE = 512
        const val READ_TIMEOUT_MS = 200
        const val WRITE_TIMEOUT_MS = 2_000
    }
}

package app.fieldtick.usb

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import app.fieldtick.detector.Channel
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DetectorTransport
import app.fieldtick.detector.InboundPacket
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.TransportEvent
import app.fieldtick.detector.UsbId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Raw Android USB bulk transport for RadiaCode (`0483:F123`, vendor interface class `0xFF`,
 * OUT `0x01`, IN `0x81`, 256-byte reads, drain on open — matching `cdump/radiacode` `transports/usb.py`).
 *
 * Refuses STM32 CDC interfaces and the STM32 DFU bootloader (`0483:DF11`).
 */
class UsbBulkTransport(
    private val context: Context,
    private val usbManager: UsbManager,
    private val device: UsbDevice,
    override val link: LinkProfile.UsbBulk,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit = {},
) : DetectorTransport, OpenableTransport {

    override val maxWrite: Int get() = link.maxPacket
    // Prefer the device's stable serial number over the volatile /dev/bus name (see UsbSerialTransport).
    override val peerAddress: String
        get() = runCatching { device.serialNumber }.getOrNull()?.takeIf { it.isNotBlank() } ?: device.deviceName
    override val peerName: String? get() = runCatching { device.productName }.getOrNull() ?: device.deviceName

    private val writeLock = Mutex()
    private val closed = AtomicBoolean(false)
    private val eventReported = AtomicBoolean(false)

    @Volatile private var inbound: (InboundPacket) -> Unit = {}
    @Volatile private var linkListener: (TransportEvent) -> Unit = {}
    @Volatile private var connection: UsbDeviceConnection? = null
    @Volatile private var claimedInterface: UsbInterface? = null
    @Volatile private var epOut: UsbEndpoint? = null
    @Volatile private var epIn: UsbEndpoint? = null
    private var readerJob: Job? = null

    override fun setInboundHandler(handler: (InboundPacket) -> Unit) { inbound = handler }
    override fun setLinkListener(listener: (TransportEvent) -> Unit) { linkListener = listener }

    override suspend fun open() {
        val matchedId = link.ids.any { id ->
            !id.isAmbiguous &&
                id.interfaceClass == UsbId.CLASS_VENDOR &&
                UsbProbeTables.matchesVendorBulk(device, id)
        }
        if (!matchedId || (device.vendorId to device.productId) in UsbProbeTables.EXCLUDED_BOOTLOADERS) {
            throw DetectorLinkLostException("USB device ${"%04X:%04X".format(device.vendorId, device.productId)} is not a supported vendor bulk endpoint")
        }
        if (!usbManager.hasPermission(device)) {
            val locked = UsbProbeTables.isDeviceLocked(context)
            emitTerminal(
                if (locked) {
                    TransportEvent.BlockedWhileLocked("Unlock phone to reconnect USB")
                } else {
                    TransportEvent.PermissionLost("USB permission missing for ${device.deviceName}")
                },
            )
            throw DetectorLinkLostException(if (locked) "Unlock phone to reconnect USB" else "USB permission missing")
        }

        val (iface, outEp, inEp) = resolveEndpoints(device, link)
            ?: throw DetectorLinkLostException("USB bulk endpoints OUT 0x%02X / IN 0x%02X not found on vendor interface".format(link.epOut, link.epIn))

        val conn = usbManager.openDevice(device) ?: run {
            val locked = UsbProbeTables.isDeviceLocked(context)
            emitTerminal(
                if (locked) {
                    TransportEvent.BlockedWhileLocked("Unlock phone to reconnect USB")
                } else {
                    TransportEvent.Detached("Failed to open USB bulk device")
                },
            )
            throw DetectorLinkLostException("Failed to open USB device ${device.deviceName}")
        }
        if (!conn.claimInterface(iface, true)) {
            runCatching { conn.close() }
            throw DetectorLinkLostException("Failed to claim USB vendor interface ${iface.id}")
        }
        connection = conn
        claimedInterface = iface
        epOut = outEp
        epIn = inEp

        drainInEndpoint(conn, inEp, link.maxPacket)
        log("USB bulk open: $peerName (${"%04X:%04X".format(device.vendorId, device.productId)}), iface=${iface.id}")
        readerJob = scope.launch(Dispatchers.IO) { readLoop(conn, inEp, link.maxPacket) }
    }

    private fun drainInEndpoint(conn: UsbDeviceConnection, inEp: UsbEndpoint, packetSize: Int) {
        val buf = ByteArray(packetSize)
        var drained = 0
        repeat(MAX_DRAIN_READS) {
            val n = runCatching { conn.bulkTransfer(inEp, buf, buf.size, DRAIN_TIMEOUT_MS) }.getOrDefault(-1)
            if (n <= 0) {
                if (drained > 0) log("USB bulk drained $drained stale byte(s) on open")
                return
            }
            drained += n
        }
        if (drained > 0) log("USB bulk drained $drained stale byte(s) on open (limit reached)")
    }

    private fun readLoop(conn: UsbDeviceConnection, inEp: UsbEndpoint, packetSize: Int) {
        val buf = ByteArray(packetSize)
        var consecutiveErrors = 0
        while (!closed.get() && scope.isActive) {
            val startedAt = System.nanoTime()
            val n = conn.bulkTransfer(inEp, buf, buf.size, READ_TIMEOUT_MS)
            when {
                n > 0 -> {
                    consecutiveErrors = 0
                    // A throwing inbound handler must not kill the reader thread (or the app).
                    runCatching { inbound(InboundPacket(Channel.Stream, buf.copyOf(n))) }
                        .onFailure { log("USB bulk inbound handler failed: ${it.message}") }
                }
                n == 0 -> Unit // timeout with no data
                // Android reports a plain read timeout as -1 too; only an immediate failure is a real error,
                // otherwise a quiet but healthy device would be dropped after 50 idle timeouts.
                (System.nanoTime() - startedAt) / 1_000_000 >= READ_TIMEOUT_MS / 2 &&
                    device.deviceName in usbManager.deviceList.keys -> consecutiveErrors = 0
                device.deviceName !in usbManager.deviceList.keys -> {
                    if (!closed.get()) reportDisconnect("USB bulk device detached")
                    break
                }
                else -> {
                    // Android returns -1 both on timeout (older kernels) and on hard stall/error;
                    // tolerate isolated -1s while the device remains attached.
                    consecutiveErrors++
                    if (consecutiveErrors >= MAX_CONSECUTIVE_ERRORS) {
                        if (!closed.get()) reportDisconnect("USB bulk read failed")
                        break
                    }
                }
            }
        }
    }

    override suspend fun write(data: ByteArray, channel: Channel) {
        require(channel is Channel.Stream) { "UsbBulkTransport requires Channel.Stream, got $channel" }
        val conn = connection ?: throw DetectorLinkLostException("USB bulk not open")
        val outEp = epOut ?: throw DetectorLinkLostException("USB bulk OUT endpoint unavailable")
        if (closed.get()) throw DetectorLinkLostException("USB bulk closed")
        writeLock.withLock {
            var offset = 0
            while (offset < data.size) {
                val len = minOf(link.maxPacket, data.size - offset)
                val slice = if (offset == 0 && len == data.size) data else data.copyOfRange(offset, offset + len)
                val written = conn.bulkTransfer(outEp, slice, slice.size, WRITE_TIMEOUT_MS)
                if (written < 0) {
                    reportDisconnect("USB bulk write failed ($written)")
                    throw DetectorLinkLostException("USB bulk write failed ($written)")
                }
                offset += if (written == 0) len else written
            }
        }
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
        val conn = connection
        val iface = claimedInterface
        connection = null
        claimedInterface = null
        epOut = null
        epIn = null
        if (conn != null) {
            if (iface != null) runCatching { conn.releaseInterface(iface) }
            runCatching { conn.close() }
        }
        emitTerminal(TransportEvent.Disconnected("closed"))
    }

    companion object {
        private const val DRAIN_TIMEOUT_MS = 30
        private const val MAX_DRAIN_READS = 32
        private const val READ_TIMEOUT_MS = 200
        private const val WRITE_TIMEOUT_MS = 2_000
        private const val MAX_CONSECUTIVE_ERRORS = 50

        /**
         * Finds the vendor-class (`0xFF`) interface containing bulk OUT [link.epOut] and bulk IN [link.epIn].
         * Prefers interface id [link.iface] when it matches.
         */
        internal fun resolveEndpoints(device: UsbDevice, link: LinkProfile.UsbBulk): Triple<UsbInterface, UsbEndpoint, UsbEndpoint>? {
            val candidates = (0 until device.interfaceCount)
                .map { device.getInterface(it) }
                .filter { it.interfaceClass == UsbId.CLASS_VENDOR }
                .sortedBy { if (it.id == link.iface) 0 else 1 }
            for (iface in candidates) {
                var outEp: UsbEndpoint? = null
                var inEp: UsbEndpoint? = null
                for (i in 0 until iface.endpointCount) {
                    val ep = iface.getEndpoint(i)
                    if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
                    if (ep.address == link.epOut) outEp = ep
                    if (ep.address == link.epIn) inEp = ep
                }
                if (outEp != null && inEp != null) return Triple(iface, outEp, inEp)
            }
            return null
        }
    }
}

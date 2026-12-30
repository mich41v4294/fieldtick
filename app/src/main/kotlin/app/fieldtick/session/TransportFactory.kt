package app.fieldtick.session

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import app.fieldtick.ble.BtSppTransport
import app.fieldtick.ble.GattTransport
import app.fieldtick.detector.DetectorClock
import app.fieldtick.detector.DetectorDriver
import app.fieldtick.detector.DetectorException
import app.fieldtick.detector.DetectorStateException
import app.fieldtick.detector.DetectorTransport
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.SimulatedDetectorDriver
import app.fieldtick.detector.hasUsbLink
import app.fieldtick.detector.lan.HttpPollTransport
import app.fieldtick.detector.lan.TcpTransport
import app.fieldtick.lan.WifiStreamLock
import app.fieldtick.usb.UsbBulkTransport
import app.fieldtick.usb.UsbDeviceMonitor
import app.fieldtick.usb.UsbProbeTables
import app.fieldtick.usb.UsbSerialTransport
import javax.net.SocketFactory
import kotlinx.coroutines.CoroutineScope

/** Lifecycle handle for an active transport (GATT, TCP, HTTP poll, SPP, USB, or audio). */
internal class ManagedLink(
    val open: suspend (scope: CoroutineScope, useAuto: Boolean) -> Unit,
    val close: () -> Unit,
    val isGatt: Boolean = false,
)

internal data class TransportHandle(
    val transport: DetectorTransport,
    val gatt: GattTransport? = null,
    val spp: BtSppTransport? = null,
    val managed: ManagedLink? = null,
)

internal class BluetoothOffException : DetectorException("Bluetooth is off")
internal class UsbBlockedWhileLockedException(message: String) : DetectorException(message)
internal class UsbPermissionDeniedException(message: String) : DetectorException(message)
internal class UsbDetachedException(message: String) : DetectorException(message)

/**
 * Builds the transport for a [Target]: the permission, adapter and locked-phone checks of each link kind, the choice of
 * link profile and the transport object. [DeviceSession] owns the reconnect loop and only asks for a transport per
 * attempt; what the session state should say about Bluetooth and USB is reported through [onBluetoothState] and
 * [onUsbAttached] (the session ignores them for a stale generation).
 */
internal class TransportFactory(
    private val context: Context,
    private val scope: CoroutineScope,
    private val detectorClock: DetectorClock,
    private val log: (String) -> Unit,
    /** Link to a simulated device (tests inject a controllable one); default: the driver's own loopback. */
    private val simulatorTransport: ((SimulatedDetectorDriver) -> DetectorTransport)?,
    private val usbMonitor: UsbDeviceMonitor?,
    private val usbTransportFactory: ((Target.Usb, DetectorDriver) -> DetectorTransport)?,
    private val lanSocketFactory: () -> SocketFactory?,
    private val lanPermissionCheck: () -> Boolean,
    private val audioTransportFactory: (suspend (Target.Audio) -> DetectorTransport)?,
    private val wifiStreamLock: () -> WifiStreamLock,
    /** The simulator driver behind a simulated link was chosen. */
    private val onSimulator: (SimulatedDetectorDriver) -> Unit,
    private val onBluetoothState: (gen: Int, on: Boolean) -> Unit,
    private val onUsbAttached: (gen: Int, attached: Boolean) -> Unit,
) {
    suspend fun create(target: Target, driver: DetectorDriver, useAuto: Boolean, attempt: Int, gen: Int): TransportHandle =
        when (target) {
            is Target.Simulator, is Target.DriverSimulator -> {
                val sim = driver as? SimulatedDetectorDriver ?: throw DetectorStateException("${driver.id} has no simulator")
                onSimulator(sim)
                TransportHandle(simulatorTransport?.invoke(sim) ?: sim.newSimulatorTransport(scope))
            }
            is Target.Audio -> {
                if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    throw DetectorStateException("Microphone permission missing")
                }
                val factory = audioTransportFactory
                    ?: throw DetectorStateException("Audio input transport is not configured")
                log("starting audio input ${target.inputName} (${target.inputKey}), attempt $attempt")
                TransportHandle(factory(target))
            }
            is Target.Ble -> {
                if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                    throw DetectorStateException("Bluetooth permission missing")
                }
                val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
                    ?: throw DetectorStateException("no Bluetooth adapter")
                if (!adapter.isEnabled) {
                    onBluetoothState(gen, false)
                    throw BluetoothOffException()
                }
                onBluetoothState(gen, true)
                val bleProfiles = driver.links.filterIsInstance<LinkProfile.BleGatt>()
                val requestedProfile = target.bleProfileName?.let { name ->
                    bleProfiles.firstOrNull { it.name == name || it.gatt.name == name }
                        ?: throw DetectorStateException("${driver.id} has no BLE profile '$name'")
                }
                val bleProfile = (requestedProfile ?: bleProfiles.firstOrNull())?.gatt
                    ?: throw DetectorStateException("${driver.id} has no BleGatt link profile")
                log("connecting to ${target.name} (${target.address}, ${driver.displayName}), attempt $attempt${if (useAuto) " (background connect)" else ""}")
                val g = GattTransport(context, adapter.getRemoteDevice(target.address), bleProfile, target.name) { log(it) }
                TransportHandle(g, gatt = g)
            }
            is Target.Spp -> {
                if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                    throw DetectorStateException("Bluetooth permission missing")
                }
                val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
                    ?: throw DetectorStateException("no Bluetooth adapter")
                if (!adapter.isEnabled) {
                    onBluetoothState(gen, false)
                    throw BluetoothOffException()
                }
                onBluetoothState(gen, true)
                val sppProfile = driver.links.filterIsInstance<LinkProfile.BtSpp>().firstOrNull()
                    ?: throw DetectorStateException("${driver.id} has no Bluetooth SPP link profile")
                log("connecting to ${target.name} (${target.address}, ${driver.displayName}) over SPP, attempt $attempt")
                val spp = BtSppTransport.fromAndroidDevice(
                    context = context,
                    device = adapter.getRemoteDevice(target.address),
                    sppProfile = sppProfile,
                    advertisedName = target.name,
                    log = { log(it) },
                )
                TransportHandle(spp, spp = spp)
            }
            is Target.Usb -> {
                // Fail fast for a misrouted target: a driver without any USB link (e.g. a BLE-only
                // driver id on a persisted Target.Usb) must never claim a USB transport, even with
                // an injected transport factory (tests).
                if (!driver.hasUsbLink) throw DetectorStateException("${driver.id} has no USB link profile")
                usbTransportFactory?.let { return@create TransportHandle(it(target, driver)) }
                val usbManager = context.getSystemService(UsbManager::class.java)
                    ?: throw UsbDetachedException("USB host not available on this device")
                val monitor = usbMonitor
                val device = monitor?.findDevice(target.deviceId, target.vendorId, target.productId)
                    ?: usbManager.deviceList.values.firstOrNull {
                        it.deviceName == target.deviceId || (it.vendorId == target.vendorId && it.productId == target.productId)
                    }
                    ?: if (UsbProbeTables.isDeviceLocked(context)) {
                        onUsbAttached(gen, false)
                        throw UsbBlockedWhileLockedException("Unlock phone to reconnect USB")
                    } else {
                        onUsbAttached(gen, false)
                        throw UsbDetachedException("USB device not attached")
                    }
                if (UsbProbeTables.isDeviceLocked(context) && !usbManager.hasPermission(device)) {
                    onUsbAttached(gen, false)
                    throw UsbBlockedWhileLockedException("Unlock phone to reconnect USB")
                }
                if (!usbManager.hasPermission(device)) {
                    val granted = monitor?.requestPermission(device) ?: false
                    if (!granted) {
                        if (UsbProbeTables.isDeviceLocked(context)) {
                            throw UsbBlockedWhileLockedException("Unlock phone to reconnect USB")
                        }
                        throw UsbPermissionDeniedException("USB permission denied for ${target.name}")
                    }
                }
                onUsbAttached(gen, true)
                val bulkProfile = driver.links.filterIsInstance<LinkProfile.UsbBulk>().firstOrNull { profile ->
                    profile.ids.any { UsbProbeTables.matchesVendorBulk(device, it) }
                }
                val serialProfile = driver.links.filterIsInstance<LinkProfile.UsbSerial>().firstOrNull()
                val transport: DetectorTransport = when {
                    bulkProfile != null -> {
                        log("connecting USB bulk to ${target.name} (${"%04X:%04X".format(device.vendorId, device.productId)}, ${driver.displayName}), attempt $attempt")
                        UsbBulkTransport(context, usbManager, device, bulkProfile, scope) { log(it) }
                    }
                    serialProfile != null -> {
                        log("connecting USB serial to ${target.name} (${"%04X:%04X".format(device.vendorId, device.productId)}, ${driver.displayName}), attempt $attempt")
                        UsbSerialTransport(context, usbManager, device, serialProfile, scope) { log(it) }
                    }
                    else -> throw DetectorStateException("${driver.id} has no matching USB link profile")
                }
                TransportHandle(transport)
            }
            is Target.Lan -> {
                val tcp = driver.links.filterIsInstance<LinkProfile.Tcp>().firstOrNull()
                val http = driver.links.filterIsInstance<LinkProfile.HttpPoll>().firstOrNull()
                val sf = lanSocketFactory() ?: SocketFactory.getDefault()
                val onStreaming: (Boolean) -> Unit = { active -> wifiStreamLock().setStreaming(active) }
                when {
                    tcp != null -> {
                        val port = if (target.port in 1..65535) target.port else (tcp.defaultPort ?: throw DetectorStateException("${driver.id} has no TCP port"))
                        log("connecting TCP to ${target.name} (${target.host}:$port, ${driver.displayName}), attempt $attempt")
                        val t = TcpTransport(
                            host = target.host,
                            port = port,
                            link = tcp,
                            socketFactory = sf,
                            permissionCheck = lanPermissionCheck,
                            peerName = target.name,
                            onStreamingChanged = onStreaming,
                            log = { log(it) },
                        )
                        TransportHandle(
                            t,
                            managed = ManagedLink(
                                open = { linkScope, _ -> t.open(linkScope) },
                                close = { t.close() },
                            ),
                        )
                    }
                    http != null -> {
                        val url = target.url ?: "http://${target.host}:${target.port}${http.path}"
                        val minPeriod = driver.minPollPeriodMs ?: HttpPollTransport.DEFAULT_MIN_POLL_PERIOD_MS
                        log("connecting HTTP poll to ${target.name} ($url, ${driver.displayName}), attempt $attempt")
                        val t = HttpPollTransport(
                            url = url,
                            link = http,
                            socketFactory = sf,
                            minPollPeriodMs = minPeriod,
                            clock = detectorClock,
                            permissionCheck = lanPermissionCheck,
                            peerName = target.name,
                            onStreamingChanged = onStreaming,
                            log = { log(it) },
                        )
                        TransportHandle(
                            t,
                            managed = ManagedLink(
                                open = { linkScope, _ -> t.open(linkScope) },
                                close = { t.close() },
                            ),
                        )
                    }
                    else -> throw DetectorStateException("${driver.id} has no LAN (Tcp or HttpPoll) link profile")
                }
            }
        }
}

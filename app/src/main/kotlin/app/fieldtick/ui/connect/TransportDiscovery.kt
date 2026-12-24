package app.fieldtick.ui.connect

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import app.fieldtick.audiopulse.android.AudioInputDevices
import app.fieldtick.audiopulse.android.AudioInputInfo
import app.fieldtick.audiopulse.android.InputKind
import app.fieldtick.detector.DiscoveredEndpoint
import app.fieldtick.detector.DriverRegistry
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.UsbId
import app.fieldtick.engine.SurveyCommands
import app.fieldtick.session.Target
import app.fieldtick.detector.UsbInterfaceInfo
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOf

/** Top-level transport tabs in the multi-transport Connect sheet (each reachable in 1 tap). */
enum class ConnectTab { BLUETOOTH, USB, NETWORK, AUDIO, SIMULATOR }

/** Protocol choice for manual LAN/Wi-Fi detector entry. */
enum class LanProtocol(val defaultPort: Int, val label: String) {
    TCP(defaultPort = 7601, label = "TCP"),
    HTTP_POLL(defaultPort = 80, label = "HTTP"),
}

/** One Classic Bluetooth SPP device shown under the Bluetooth tab. */
data class SppEndpointItem(
    val address: String,
    val name: String,
    val bonded: Boolean,
    val matchedDriverName: String? = null,
    val configId: String? = null,
    val configJson: String? = null,
    val configDisplayName: String? = null,
)

/** One attached USB device shown under the USB tab. */
data class UsbEndpointItem(
    val deviceId: String,
    val vendorId: Int,
    val productId: Int,
    val interfaceClasses: Set<Int>,
    val manufacturer: String? = null,
    val product: String? = null,
    val serial: String? = null,
    val matchedDriverId: String? = null,
    val matchedDriverName: String? = null,
    val isAmbiguous: Boolean = UsbId.isAmbiguous(vendorId, productId),
    val permissionGranted: Boolean = false,
) {
    val displayName: String
        get() = listOfNotNull(manufacturer?.trim()?.takeIf { it.isNotEmpty() }, product?.trim()?.takeIf { it.isNotEmpty() })
            .joinToString(" ")
            .ifEmpty { "USB %04X:%04X".format(vendorId, productId) }

    val vidPidLabel: String
        get() = "%04X:%04X".format(vendorId, productId)
}

/** User choice offered in the generic-USB disambiguation dialog for ambiguous chips (e.g. CH340). */
data class UsbDisambiguationChoice(
    val driverId: String,
    val label: String,
    val summary: String,
)

/** One network detector discovered via mDNS/NSD or entered manually. */
data class LanEndpointItem(
    val host: String,
    val port: Int,
    val name: String,
    val protocol: LanProtocol = LanProtocol.TCP,
    val serviceType: String? = null,
    val matchedDriverName: String? = null,
) {
    val addressLabel: String get() = "$host:$port"
}

/** One audio input device shown under the Audio tab. */
data class AudioEndpointItem(
    val id: Int,
    val key: String,
    val name: String,
    val kind: InputKind,
    val sampleRatesHz: List<Int> = emptyList(),
) {
    val isExternal: Boolean get() = kind != InputKind.BUILT_IN_MIC
}

// -------------------------------------------------------------------------------------------------
// Discovery provider interfaces (safe defaults/fakes until WP-B/C/D Android transports land)
// -------------------------------------------------------------------------------------------------

/** Classic Bluetooth SPP discovery provider (WP-C plugs in here). */
interface SppDiscoverySource {
    val supported: Boolean
    val devices: Flow<List<SppEndpointItem>>
    fun refresh() {}
}

/** USB OTG discovery provider (WP-B plugs in here). Never requests permission until [requestPermission]. */
interface UsbDiscoverySource {
    val devices: Flow<List<UsbEndpointItem>>
    val deviceLocked: Flow<Boolean>
    val transportAvailable: Boolean get() = false
    fun requestPermission(deviceId: String) {}
    fun refresh() {}
}

/** LAN / mDNS discovery provider (WP-D plugs in here). */
interface NetworkDiscoverySource {
    /** True when Android's permissionless NSD picker (`DiscoveryRequest.FLAG_SHOW_PICKER`, API 37+) is available. */
    val pickerAvailable: Boolean get() = false
    /** True when direct LAN/mDNS sockets are allowed (always true on API <= 36). */
    val permissionGranted: Flow<Boolean>
    val scanning: Flow<Boolean>
    val devices: Flow<List<LanEndpointItem>>
    val transportAvailable: Boolean get() = false
    fun startDiscovery() {}
    fun stopDiscovery() {}
    fun refreshPermission() {}
}

/** Audio input discovery provider (wired directly to WP-G's [AudioInputDevices]). */
interface AudioDiscoverySource {
    val devices: Flow<List<AudioEndpointItem>>
}

/**
 * Connect hooks for transports whose Android drivers land in WP-B/C/D.
 * Returning a non-null message surfaces a clear, non-crashing notice in the sheet.
 */
interface MultiTransportConnector {
    fun connectSpp(item: SppEndpointItem): ConnectAttemptResult = ConnectAttemptResult.Unavailable
    fun connectUsb(item: UsbEndpointItem, chosenDriverId: String? = null): ConnectAttemptResult = ConnectAttemptResult.Unavailable
    fun connectLan(item: LanEndpointItem): ConnectAttemptResult = ConnectAttemptResult.Unavailable
}

sealed interface ConnectAttemptResult {
    data object Started : ConnectAttemptResult
    data object Unavailable : ConnectAttemptResult
    data class Failed(val message: String) : ConnectAttemptResult
}

object DefaultMultiTransportConnector : MultiTransportConnector

/** Starts real session targets for the Android discovery implementations above. */
class AndroidMultiTransportConnector(
    private val commands: SurveyCommands,
    private val drivers: () -> DriverRegistry,
) : MultiTransportConnector {
    override fun connectSpp(item: SppEndpointItem): ConnectAttemptResult {
        val driver = drivers().match(DiscoveredEndpoint.Spp(item.address, item.name, item.bonded))?.driver
            ?: drivers().scannable.firstOrNull { candidate ->
                candidate.links.any { it is LinkProfile.BtSpp }
            } ?: return ConnectAttemptResult.Unavailable
        return start(
            Target.Spp(
                address = item.address,
                name = item.name,
                driverId = driver.id,
                configId = item.configId,
                configJson = item.configJson,
                configDisplayName = item.configDisplayName,
            ),
        )
    }

    override fun connectUsb(item: UsbEndpointItem, chosenDriverId: String?): ConnectAttemptResult {
        val driverId = chosenDriverId ?: item.matchedDriverId ?: return ConnectAttemptResult.Unavailable
        if (drivers().byId(driverId) == null) return ConnectAttemptResult.Unavailable
        return start(
            Target.Usb(
                deviceId = item.deviceId,
                name = item.displayName,
                vendorId = item.vendorId,
                productId = item.productId,
                driverId = driverId,
            ),
        )
    }

    override fun connectLan(item: LanEndpointItem): ConnectAttemptResult {
        val endpoint = DiscoveredEndpoint.Lan(
            host = item.host,
            port = item.port,
            serviceType = item.serviceType,
            serviceName = item.name,
        )
        val driver = drivers().match(endpoint)?.driver
            ?: drivers().scannable.firstOrNull { candidate ->
                candidate.links.any { link ->
                    when (item.protocol) {
                        LanProtocol.TCP -> link is LinkProfile.Tcp
                        LanProtocol.HTTP_POLL -> link is LinkProfile.HttpPoll
                    }
                }
            } ?: return ConnectAttemptResult.Unavailable
        return start(
            Target.Lan(
                host = item.host,
                port = item.port,
                name = item.name,
                driverId = driver.id,
            ),
        )
    }

    private fun start(target: Target): ConnectAttemptResult = try {
        commands.start(target)
        ConnectAttemptResult.Started
    } catch (e: Exception) {
        ConnectAttemptResult.Failed(e.message ?: e.javaClass.simpleName)
    }
}

// -------------------------------------------------------------------------------------------------
// Default safe Android implementations
// -------------------------------------------------------------------------------------------------

/** Passive bonded Classic SPP list (reads `bondedDevices` only when `BLUETOOTH_CONNECT` is granted). */
class AndroidSppDiscoverySource(
    private val context: Context,
    private val drivers: () -> DriverRegistry,
) : SppDiscoverySource {
    private val adapter get() = runCatching { context.getSystemService(BluetoothManager::class.java)?.adapter }.getOrNull()
    private val _devices = MutableStateFlow<List<SppEndpointItem>>(emptyList())

    override val supported: Boolean get() = adapter != null
    override val devices: Flow<List<SppEndpointItem>> = _devices

    @SuppressLint("MissingPermission")
    override fun refresh() {
        if (!SurveyPermissions.granted(context, Manifest.permission.BLUETOOTH_CONNECT)) {
            _devices.value = emptyList()
            return
        }
        val registry = drivers()
        val bonded = runCatching { adapter?.bondedDevices.orEmpty() }.getOrDefault(emptySet())
        _devices.value = bonded.map { dev ->
            val name = runCatching { dev.name }.getOrNull().orEmpty().ifBlank { dev.address }
            val match = registry.match(DiscoveredEndpoint.Spp(dev.address, name, bonded = true))
            SppEndpointItem(
                address = dev.address,
                name = name,
                bonded = true,
                matchedDriverName = match?.driver?.displayName,
            )
        }.sortedBy { it.name.lowercase() }
    }
}

/**
 * Live USB attach/detach watcher using Android's `UsbManager`.
 * Never calls `requestPermission()` automatically — only when the user explicitly taps a device.
 */
class AndroidUsbDiscoverySource(
    private val context: Context,
    private val drivers: () -> DriverRegistry,
) : UsbDiscoverySource {
    private val usbManager get() = runCatching { context.getSystemService(UsbManager::class.java) }.getOrNull()
    private val keyguard get() = runCatching { context.getSystemService(KeyguardManager::class.java) }.getOrNull()
    private val _locked = MutableStateFlow(keyguard?.isDeviceLocked == true)
    private val _refreshTick = MutableStateFlow(0)

    override val deviceLocked: Flow<Boolean> = _locked

    override val devices: Flow<List<UsbEndpointItem>> = callbackFlow {
        fun emitNow() {
            _locked.value = runCatching { keyguard?.isDeviceLocked == true }.getOrDefault(false)
            trySend(snapshot())
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                emitNow()
            }
        }
        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        runCatching { ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED) }
        emitNow()
        awaitClose { runCatching { context.unregisterReceiver(receiver) } }
    }

    override fun refresh() {
        _locked.value = runCatching { keyguard?.isDeviceLocked == true }.getOrDefault(false)
        _refreshTick.value++
    }

    override fun requestPermission(deviceId: String) {
        val mgr = usbManager ?: return
        val device = mgr.deviceList.values.firstOrNull { it.deviceName == deviceId } ?: return
        if (mgr.hasPermission(device)) return
        val flags = PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val intent = Intent(ACTION_USB_PERMISSION).setPackage(context.packageName)
        val pi = PendingIntent.getBroadcast(context, device.deviceId, intent, flags)
        runCatching { mgr.requestPermission(device, pi) }
    }

    private fun snapshot(): List<UsbEndpointItem> {
        val mgr = usbManager ?: return emptyList()
        val registry = drivers()
        return mgr.deviceList.values.map { d -> d.toItem(mgr, registry) }.sortedBy { it.displayName.lowercase() }
    }

    private fun UsbDevice.toItem(mgr: UsbManager, registry: DriverRegistry): UsbEndpointItem {
        val ifaceInfos = (0 until interfaceCount).map { i ->
            val info = getInterface(i)
            UsbInterfaceInfo(info.id, info.interfaceClass, info.interfaceSubclass, info.interfaceProtocol)
        }
        val classes = ifaceInfos.mapTo(LinkedHashSet()) { it.interfaceClass }
        val endpoint = DiscoveredEndpoint.Usb(
            deviceId = deviceName,
            vendorId = vendorId,
            productId = productId,
            interfaceClasses = classes,
            manufacturer = runCatching { manufacturerName }.getOrNull(),
            product = runCatching { productName }.getOrNull(),
            serial = runCatching { serialNumber }.getOrNull(),
            interfaces = ifaceInfos,
        )
        val match = registry.match(endpoint)
        return UsbEndpointItem(
            deviceId = deviceName,
            vendorId = vendorId,
            productId = productId,
            interfaceClasses = classes,
            manufacturer = endpoint.manufacturer,
            product = endpoint.product,
            serial = endpoint.serial,
            matchedDriverId = match?.driver?.id,
            matchedDriverName = match?.driver?.displayName,
            isAmbiguous = UsbId.isAmbiguous(vendorId, productId),
            permissionGranted = runCatching { mgr.hasPermission(this) }.getOrDefault(false),
        )
    }

    companion object {
        const val ACTION_USB_PERMISSION = "app.fieldtick.USB_PERMISSION"
    }
}

/**
 * Default LAN discovery stub for before WP-D merges.
 * Reports API 37+ `ACCESS_LOCAL_NETWORK` permission state accurately without ever requesting it.
 */
class DefaultNetworkDiscoverySource(
    private val context: Context,
) : NetworkDiscoverySource {
    override val pickerAvailable: Boolean get() = Build.VERSION.SDK_INT >= 37
    private val _granted = MutableStateFlow(checkGranted())
    private val _scanning = MutableStateFlow(false)
    private val _devices = MutableStateFlow<List<LanEndpointItem>>(emptyList())

    override val permissionGranted: Flow<Boolean> = _granted
    override val scanning: Flow<Boolean> = _scanning
    override val devices: Flow<List<LanEndpointItem>> = _devices

    override fun refreshPermission() {
        _granted.value = checkGranted()
    }

    private fun checkGranted(): Boolean =
        if (Build.VERSION.SDK_INT >= 37) SurveyPermissions.granted(context, Manifest.permission.ACCESS_LOCAL_NETWORK)
        else true
}

/** Live audio input discovery backed by WP-G's [AudioInputDevices]. */
class AndroidAudioDiscoverySource(
    private val audioInputDevices: AudioInputDevices,
) : AudioDiscoverySource {
    override val devices: Flow<List<AudioEndpointItem>> = callbackFlow {
        audioInputDevices.changes().collect { list ->
            trySend(list.map(AudioInputInfo::toEndpoint))
        }
        awaitClose { }
    }
}

private fun AudioInputInfo.toEndpoint() = AudioEndpointItem(
    id = id,
    key = kind.key,
    name = name,
    kind = kind,
    sampleRatesHz = sampleRates,
)

/** Safe empty discovery sources for unit/UI tests and previews. */
object EmptySppDiscoverySource : SppDiscoverySource {
    override val supported: Boolean = true
    override val devices: Flow<List<SppEndpointItem>> = flowOf(emptyList())
}

object EmptyUsbDiscoverySource : UsbDiscoverySource {
    override val devices: Flow<List<UsbEndpointItem>> = flowOf(emptyList())
    override val deviceLocked: Flow<Boolean> = flowOf(false)
}

object EmptyNetworkDiscoverySource : NetworkDiscoverySource {
    override val permissionGranted: Flow<Boolean> = flowOf(true)
    override val scanning: Flow<Boolean> = flowOf(false)
    override val devices: Flow<List<LanEndpointItem>> = flowOf(emptyList())
}

object EmptyAudioDiscoverySource : AudioDiscoverySource {
    override val devices: Flow<List<AudioEndpointItem>> = flowOf(emptyList())
}

/** Default disambiguation candidates offered when a generic USB-serial chip (e.g. CH340) is attached. */
val DEFAULT_USB_DISAMBIGUATION_CHOICES: List<UsbDisambiguationChoice> = listOf(
    UsbDisambiguationChoice(driverId = "radpro", label = "Rad Pro", summary = "FNIRSI GC-01/GC-03, Bosean FS, GMC-800 (115200 8N1)"),
    UsbDisambiguationChoice(driverId = "gqgmc", label = "GQ GMC", summary = "GMC-300/320/500/600 stock firmware (57600/115200)"),
    UsbDisambiguationChoice(driverId = "line-geiger", label = "Generic text-line Geiger", summary = "MightyOhm, CPS=/CPM= lines, custom regex"),
)

/** Validates a manual host/IP + port input for the Network tab. */
fun validateLanManualEntry(host: String, portText: String, protocol: LanProtocol): LanEndpointItem? {
    val cleanHost = host.trim()
    if (cleanHost.isEmpty() || cleanHost.any { it.isWhitespace() }) return null
    val port = if (portText.isBlank()) protocol.defaultPort else portText.trim().toIntOrNull() ?: return null
    if (port !in 1..65535) return null
    return LanEndpointItem(host = cleanHost, port = port, name = cleanHost, protocol = protocol)
}

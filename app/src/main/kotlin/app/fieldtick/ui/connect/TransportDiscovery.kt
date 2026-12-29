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
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import app.fieldtick.R
import app.fieldtick.audiopulse.android.AudioInputDevices
import app.fieldtick.audiopulse.android.AudioInputInfo
import app.fieldtick.audiopulse.android.InputKind
import app.fieldtick.detector.DiscoveredEndpoint
import app.fieldtick.detector.DetectorDriver
import app.fieldtick.detector.DriverRegistry
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.UsbId
import app.fieldtick.detector.hasUsbLink
import app.fieldtick.engine.SurveyCommands
import app.fieldtick.lan.LocalNetworkPermission
import app.fieldtick.lan.NsdDiscoveryHelper
import app.fieldtick.detector.lan.GenericJsonHttpConfig
import app.fieldtick.detector.lan.GenericJsonHttpDriver
import app.fieldtick.session.Target
import app.fieldtick.detector.UsbInterfaceInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Top-level transport tabs in the multi-transport Connect sheet (each reachable in 1 tap). */
enum class ConnectTab { BLUETOOTH, USB, NETWORK, AUDIO, SIMULATOR }

/** Protocol choice for manual LAN/Wi-Fi detector entry. */
enum class LanProtocol(val defaultPort: Int, val label: String) {
    TCP(defaultPort = 7601, label = "TCP"),
    HTTP_POLL(defaultPort = 80, label = "HTTP"),
}

/** A registered driver that can be explicitly selected for a manual/discovered LAN target. */
data class LanDriverChoice(
    val driverId: String,
    val label: String,
    val protocols: Set<LanProtocol> = emptySet(),
    /** The driver is still experimental: its chip carries an "Experimental" badge. */
    val experimental: Boolean = false,
)

/** One Classic Bluetooth SPP device shown under the Bluetooth tab. */
data class SppEndpointItem(
    val address: String,
    val name: String,
    val bonded: Boolean,
    val matchedDriverName: String? = null,
    /** The matched driver is still experimental (badge on the row). */
    val matchedDriverExperimental: Boolean = false,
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
    /** The matched driver is still experimental (badge on the row). */
    val matchedDriverExperimental: Boolean = false,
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
    /** Localised overrides for the built-in choices; model names stay verbatim inside the strings. */
    @StringRes val labelRes: Int? = null,
    @StringRes val summaryRes: Int? = null,
    /** The driver is still experimental: its choice carries an "Experimental" badge. */
    val experimental: Boolean = false,
)

/** One network detector discovered via mDNS/NSD or entered manually. */
data class LanEndpointItem(
    val host: String,
    val port: Int,
    val name: String,
    val protocol: LanProtocol = LanProtocol.TCP,
    val serviceType: String? = null,
    val matchedDriverName: String? = null,
    /** The matched driver is still experimental (badge on the row). */
    val matchedDriverExperimental: Boolean = false,
    val matchedDriverId: String? = null,
    /** Optional explicit selection; [matchedDriverId] is retained for discovery/UI compatibility. */
    val driverId: String? = null,
    /** Complete HTTP(S) URL, including scheme, path and query. Null for TCP. */
    val url: String? = null,
    val configId: String? = null,
    val configJson: String? = null,
    val configDisplayName: String? = null,
) {
    val addressLabel: String get() = "$host:$port"
    val selectedDriverId: String? get() = driverId ?: matchedDriverId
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
        // The chosen driver must exist *and* actually speak USB: a BLE-only driver id (stale
        // matched id, hand-edited target) must never start a Target.Usb session.
        val driver = drivers().byId(driverId)?.takeIf { it.hasUsbLink } ?: return ConnectAttemptResult.Unavailable
        return start(
            Target.Usb(
                deviceId = item.deviceId,
                name = item.displayName,
                vendorId = item.vendorId,
                productId = item.productId,
                driverId = driver.id,
            ),
        )
    }

    override fun connectLan(item: LanEndpointItem): ConnectAttemptResult {
        val registry = drivers()
        val endpoint = DiscoveredEndpoint.Lan(
            host = item.host,
            port = item.port,
            serviceType = item.serviceType,
            serviceName = item.name,
            txt = item.configJson?.let { mapOf("configJson" to it) }.orEmpty(),
        )
        val driver = item.selectedDriverId?.let { id ->
            registry.byId(id)?.takeIf { supportsLanProtocol(it, item.protocol) }
        } ?: registry.match(endpoint)?.driver?.takeIf { supportsLanProtocol(it, item.protocol) }
            ?: registry.scannable.firstOrNull { supportsLanProtocol(it, item.protocol) }
            ?: return ConnectAttemptResult.Unavailable
        return start(
            Target.Lan(
                host = item.host,
                port = item.port,
                name = item.name,
                driverId = driver.id,
                url = if (item.protocol == LanProtocol.HTTP_POLL) lanUrlFor(item, driver) else null,
                configId = item.configId,
                configJson = item.configJson,
                configDisplayName = item.configDisplayName,
            ),
        )
    }

    private fun start(target: Target): ConnectAttemptResult = try {
        commands.start(target)
        ConnectAttemptResult.Started
    } catch (e: CancellationException) {
        throw e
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
                matchedDriverExperimental = match?.driver?.experimental == true,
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
        // Re-snapshot on explicit refresh() (Connect tab open, pull-to-refresh) so the list is never stale.
        val refreshJob = launch { _refreshTick.collect { emitNow() } }
        emitNow()
        awaitClose {
            refreshJob.cancel()
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    override fun refresh() {
        _locked.value = runCatching { keyguard?.isDeviceLocked == true }.getOrDefault(false)
        _refreshTick.value++
    }

    /** True when this device exposes a host USB stack (always true on API 31+ phones with OTG). */
    override val transportAvailable: Boolean get() = usbManager != null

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
            matchedDriverExperimental = match?.driver?.experimental == true,
            isAmbiguous = UsbId.isAmbiguous(vendorId, productId),
            permissionGranted = runCatching { mgr.hasPermission(this) }.getOrDefault(false),
        )
    }

    companion object {
        const val ACTION_USB_PERMISSION = "app.fieldtick.USB_PERMISSION"
    }
}

/**
 * Production LAN discovery backed by [NsdDiscoveryHelper]. Service resolution and driver matching
 * happen before an endpoint reaches the Connect sheet, so selecting a row starts the same driver
 * and complete URL that discovery advertised.
 */
class DefaultNetworkDiscoverySource(
    private val context: Context,
    private val drivers: () -> DriverRegistry = { DriverRegistry(emptyList()) },
    private val helper: NsdDiscoveryHelper? = NsdDiscoveryHelper.fromContext(context),
    private val sdkInt: Int = Build.VERSION.SDK_INT,
) : NetworkDiscoverySource {
    override val pickerAvailable: Boolean get() = sdkInt >= Build.VERSION_CODES.CINNAMON_BUN
    override val transportAvailable: Boolean get() = helper != null
    private val _granted = MutableStateFlow(checkGranted())
    private val _scanning = MutableStateFlow(false)
    private val _devices = MutableStateFlow<List<LanEndpointItem>>(emptyList())
    private val lock = Any()
    private val listeners = HashMap<String, NsdManager.DiscoveryListener>()
    private val endpoints = HashMap<String, LanEndpointItem>()

    override val permissionGranted: Flow<Boolean> = _granted
    override val scanning: Flow<Boolean> = _scanning
    override val devices: Flow<List<LanEndpointItem>> = _devices

    override fun refreshPermission() {
        _granted.value = checkGranted()
    }

    override fun startDiscovery() {
        val nsd = helper ?: return
        if (_scanning.value || (!pickerAvailable && !_granted.value)) return
        val serviceTypes = drivers().scannable.flatMap { driver ->
            driver.links.mapNotNull { link ->
                when (link) {
                    is LinkProfile.Tcp -> link.nsdServiceType
                    is LinkProfile.HttpPoll -> link.nsdServiceType
                    else -> null
                }
            }
        }.distinct()
        if (serviceTypes.isEmpty()) return
        _scanning.value = true
        serviceTypes.forEach { type -> startFor(nsd, type) }
    }

    private fun startFor(nsd: NsdDiscoveryHelper, serviceType: String) {
        val listener = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) = finished(serviceType)
            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) = Unit
            override fun onDiscoveryStarted(serviceType: String?) = Unit
            override fun onDiscoveryStopped(serviceType: String?) = finished(serviceType)
            override fun onServiceFound(serviceInfo: NsdServiceInfo?) {
                if (serviceInfo != null) resolve(serviceInfo, serviceType)
            }
            override fun onServiceLost(serviceInfo: NsdServiceInfo?) {
                if (serviceInfo == null) return
                val key = endpointKey(serviceInfo)
                synchronized(lock) { endpoints.remove(key) }
                publish()
            }
        }
        synchronized(lock) { listeners[serviceType] = listener }
        try {
            nsd.startDiscovery(serviceType, listener)
        } catch (e: RuntimeException) {
            finished(serviceType)
        }
    }

    private fun resolve(info: NsdServiceInfo, serviceType: String) {
        val nsd = helper ?: return
        nsd.resolveService(info, object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) {
                // Some NSD backends already include the resolved host in onServiceFound.
                serviceInfo?.let { addEndpoint(it, serviceType) }
            }

            override fun onServiceResolved(serviceInfo: NsdServiceInfo?) {
                serviceInfo?.let { addEndpoint(it, serviceType) }
            }
        })
    }

    private fun addEndpoint(info: NsdServiceInfo, fallbackServiceType: String) {
        val endpoint = NsdDiscoveryHelper.toEndpoint(info) ?: return
        val serviceType = endpoint.serviceType ?: fallbackServiceType
        val protocol = if (serviceType.contains("_http", ignoreCase = true)) LanProtocol.HTTP_POLL else LanProtocol.TCP
        val registry = drivers()
        val discovered = DiscoveredEndpoint.Lan(
            host = endpoint.host,
            port = endpoint.port,
            serviceType = serviceType,
            serviceName = endpoint.serviceName,
            txt = endpoint.txt,
        )
        val driver = registry.match(discovered)?.driver?.takeIf { supportsLanProtocol(it, protocol) }
            ?: registry.scannable.firstOrNull { candidate ->
                supportsLanProtocol(candidate, protocol) && candidate.links.any { link ->
                    when (link) {
                        is LinkProfile.Tcp -> link.nsdServiceType == serviceType
                        is LinkProfile.HttpPoll -> link.nsdServiceType == serviceType
                        else -> false
                    }
                }
            }
        val base = LanEndpointItem(
            host = endpoint.host,
            port = endpoint.port,
            name = endpoint.serviceName?.takeIf { it.isNotBlank() } ?: endpoint.host,
            protocol = protocol,
            serviceType = serviceType,
            matchedDriverName = driver?.displayName,
            matchedDriverExperimental = driver?.experimental == true,
            matchedDriverId = driver?.id,
            driverId = driver?.id,
            url = endpoint.txt["url"],
            configId = endpoint.txt["configId"],
            configJson = endpoint.txt["configJson"] ?: endpoint.txt["config"],
            configDisplayName = endpoint.txt["configDisplayName"],
        )
        val item = if (protocol == LanProtocol.HTTP_POLL) base.copy(url = lanUrlFor(base, driver)) else base
        val key = endpointKey(info)
        synchronized(lock) { endpoints[key] = item }
        publish()
    }

    private fun publish() {
        val snapshot = synchronized(lock) { endpoints.values.toList() }
            .sortedWith(compareBy<LanEndpointItem> { it.name.lowercase() }.thenBy { it.addressLabel })
        _devices.value = snapshot
    }

    private fun finished(serviceType: String?) {
        val type = serviceType ?: return
        val empty = synchronized(lock) {
            listeners.remove(type)
            listeners.isEmpty()
        }
        if (empty) _scanning.value = false
    }

    override fun stopDiscovery() {
        val active = synchronized(lock) {
            listeners.values.toList().also { listeners.clear() }
        }
        active.forEach { helper?.stopDiscovery(it) }
        _scanning.value = false
    }

    private fun checkGranted(): Boolean = LocalNetworkPermission.isGranted(context, sdkInt)

    private fun endpointKey(info: NsdServiceInfo): String {
        // NSD may omit host/port in onServiceLost. The service type + name identify the same
        // endpoint before and after resolution, so a lost service still removes its row.
        val service = listOfNotNull(info.serviceType, info.serviceName).joinToString(":")
        return service.ifBlank { "${info.host?.hostAddress}:${info.port}" }
    }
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
    key = deviceKey,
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

/** True when [driver] exposes the requested LAN link type. */
fun supportsLanProtocol(driver: DetectorDriver, protocol: LanProtocol): Boolean = driver.links.any { link ->
    when (protocol) {
        LanProtocol.TCP -> link is LinkProfile.Tcp
        LanProtocol.HTTP_POLL -> link is LinkProfile.HttpPoll
    }
}

/** Registered LAN drivers offered for explicit manual selection. */
fun lanDriverChoices(registry: DriverRegistry): List<LanDriverChoice> = registry.scannable
    .filter { driver -> LanProtocol.entries.any { supportsLanProtocol(driver, it) } }
    .map { driver ->
        LanDriverChoice(
            driverId = driver.id,
            label = driver.displayName,
            protocols = LanProtocol.entries.filter { supportsLanProtocol(driver, it) }.toSet(),
            experimental = driver.experimental,
        )
    }
    .distinctBy { it.driverId }

/** Registered USB drivers offered when a device needs an explicit protocol choice. */
fun usbDisambiguationChoices(registry: DriverRegistry): List<UsbDisambiguationChoice> = registry.scannable.mapNotNull { driver ->
    val links = driver.links.filter { it is LinkProfile.UsbSerial || it is LinkProfile.UsbBulk }
    if (links.isEmpty()) return@mapNotNull null
    val ids = links.flatMap { link ->
        when (link) {
            is LinkProfile.UsbSerial -> link.ids
            is LinkProfile.UsbBulk -> link.ids
            else -> emptyList()
        }
    }.map { "%04X:%04X".format(it.vid, it.pid) }.distinct()
    val summary = buildString {
        append(links.joinToString("; ") { it.name })
        if (ids.isNotEmpty()) append(" · ").append(ids.joinToString(", "))
    }
    UsbDisambiguationChoice(driver.id, driver.displayName, summary, experimental = driver.experimental)
}.distinctBy { it.driverId }

/** Builds the complete HTTP URL used by both manual and NSD-discovered targets. */
fun lanUrlFor(item: LanEndpointItem, driver: DetectorDriver?): String? {
    if (item.protocol != LanProtocol.HTTP_POLL) return null
    item.url?.let { return it }
    val http = driver?.links?.filterIsInstance<LinkProfile.HttpPoll>()?.firstOrNull() ?: return null
    val configuredUrl = item.configJson?.let(GenericJsonHttpConfig::parseOrNull)?.url
        ?: (driver as? GenericJsonHttpDriver)?.config?.url
    val parsed = configuredUrl?.toHttpUrlOrNull()
    val scheme = parsed?.scheme ?: "http"
    val pathAndQuery = parsed?.let { url ->
        buildString {
            append(url.encodedPath.ifBlank { "/" })
            url.encodedQuery?.let { append('?').append(it) }
        }
    } ?: http.path
    val host = item.host.removePrefix("[").removeSuffix("]")
    val authority = if (host.contains(':')) "[$host]" else host
    val path = if (pathAndQuery.startsWith('/')) pathAndQuery else "/$pathAndQuery"
    val defaultPort = if (scheme == "https") 443 else 80
    val portSuffix = if (item.port == defaultPort) "" else ":${item.port}"
    return "$scheme://$authority$portSuffix$path"
}

/** Default disambiguation candidates offered when a generic USB-serial chip (e.g. CH340) is attached. */
val DEFAULT_USB_DISAMBIGUATION_CHOICES: List<UsbDisambiguationChoice> = listOf(
    UsbDisambiguationChoice(driverId = "radpro", label = "Rad Pro", summary = "FNIRSI GC-01/GC-03, Bosean FS, GMC-800 (115200 8N1)", summaryRes = R.string.ft_connect_usb_choice_radpro_summary),
    UsbDisambiguationChoice(driverId = "gqgmc", label = "GQ GMC", summary = "GMC-300/320/500/600 stock firmware (57600/115200)", summaryRes = R.string.ft_connect_usb_choice_gqgmc_summary),
    UsbDisambiguationChoice(driverId = "line-geiger", label = "Generic text-line Geiger counter", summary = "MightyOhm, CPS=/CPM= text lines, custom regex", labelRes = R.string.ft_connect_usb_choice_line_geiger_label, summaryRes = R.string.ft_connect_usb_choice_line_geiger_summary),
)

/** Validates a manual host/IP + port input for the Network tab. */
fun validateLanManualEntry(
    host: String,
    portText: String,
    protocol: LanProtocol,
    driverId: String? = null,
    url: String? = null,
): LanEndpointItem? {
    val cleanHost = host.trim()
    if (cleanHost.isEmpty() || cleanHost.any { it.isWhitespace() }) return null
    val explicitUrl = url?.trim()?.takeIf { it.isNotEmpty() }
        ?: cleanHost.takeIf { protocol == LanProtocol.HTTP_POLL && it.contains("://") }
    if (explicitUrl != null) {
        val parsed = explicitUrl.toHttpUrlOrNull() ?: return null
        if (parsed.scheme != "http" && parsed.scheme != "https") return null
        val port = when {
            portText.isNotBlank() -> portText.trim().toIntOrNull() ?: return null
            parsed.port >= 0 -> parsed.port
            parsed.scheme == "https" -> 443
            else -> 80
        }
        if (port !in 1..65535) return null
        val fullUrl = parsed.newBuilder().port(port).build().toString()
        return LanEndpointItem(
            host = parsed.host,
            port = port,
            name = parsed.host,
            protocol = LanProtocol.HTTP_POLL,
            url = fullUrl,
            driverId = driverId,
            matchedDriverId = driverId,
        )
    }
    val port = if (portText.isBlank()) protocol.defaultPort else portText.trim().toIntOrNull() ?: return null
    if (port !in 1..65535) return null
    return LanEndpointItem(
        host = cleanHost,
        port = port,
        name = cleanHost,
        protocol = protocol,
        driverId = driverId,
        matchedDriverId = driverId,
    )
}

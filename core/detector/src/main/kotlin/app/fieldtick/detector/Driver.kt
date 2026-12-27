package app.fieldtick.detector

/**
 * Factory and descriptor of one detector family. Registered in a [DriverRegistry]; the app never
 * branches on [id] for features (use [Capabilities]), only for persistence keys and display.
 */
interface DetectorDriver {
    /** Stable, lower-case id stored with sessions/devices: "radiacode", "simulator", "scinticore". */
    val id: String
    val displayName: String
    val vendor: String

    /** Link profiles this driver supports (BLE GATT, USB serial/bulk, Classic SPP, TCP/HTTP, Audio). */
    val links: List<LinkProfile>
        get() = listOf(LinkProfile.BleGatt(gattProfile))

    /**
     * Legacy BLE GATT layout getter kept for one release while callers migrate to [links].
     * Drivers implementing non-BLE links should override [links] instead.
     */
    @Deprecated("Use links instead", ReplaceWith("links.filterIsInstance<LinkProfile.BleGatt>().first().gatt"))
    val gattProfile: GattProfile
        get() = links.filterIsInstance<LinkProfile.BleGatt>().firstOrNull()?.gatt
            ?: throw UnsupportedOperationException("Driver $id does not define a BleGatt link profile")

    /** BLE scan-result recognition; [AdvertisementMatcher.NONE] for simulators or non-BLE drivers. */
    val matcher: AdvertisementMatcher get() = AdvertisementMatcher.NONE

    /** USB endpoint recognition; [UsbMatcher.NONE] when the driver does not auto-match USB devices. */
    val usbMatcher: UsbMatcher get() = UsbMatcher.NONE

    /** Classic Bluetooth SPP recognition; [SppMatcher.NONE] when the driver does not auto-match SPP devices. */
    val sppMatcher: SppMatcher get() = SppMatcher.NONE

    /** LAN/mDNS service recognition; [NsdMatcher.NONE] when the driver does not auto-match LAN services. */
    val nsdMatcher: NsdMatcher get() = NsdMatcher.NONE

    /** True for built-in simulators (not offered in scans). */
    val isSimulator: Boolean get() = false

    /**
     * Not ready for users (spec incomplete, placeholder protocol, no second source): still offered, labelled
     * "Experimental" in every picker, unless the user switches off Settings → Diagnostics → Experimental
     * detectors. Experimental simulators additionally need developer mode.
     */
    val experimental: Boolean get() = false

    /**
     * Release/hand-off behaviour: after the user hands the device to another app (official vendor
     * app for a firmware update), the session must disconnect and not auto-reconnect until
     * [HandOffPolicy.resumeOnReturn]. Drivers of single-connection devices set
     * [HandOffPolicy.exclusiveLink].
     */
    val handOffPolicy: HandOffPolicy get() = HandOffPolicy()

    /** Creates a connection over an already connected and subscribed [transport]. */
    fun create(transport: DetectorTransport, env: DriverEnvironment): DetectorConnection

    /** Per-device persistence key; must be unique across drivers. Default `"$id:$serial"`. */
    fun storageKey(serial: String): String = "$id:$serial"
}

/**
 * True when this driver exposes at least one USB link ([LinkProfile.UsbSerial] or [LinkProfile.UsbBulk]).
 * BLE-only drivers must never be offered — or started — as USB-capable: the Connect sheet's USB
 * disambiguation choices, the multi-transport connector and the device session all enforce this.
 */
val DetectorDriver.hasUsbLink: Boolean
    get() = links.any { it is LinkProfile.UsbSerial || it is LinkProfile.UsbBulk }

/**
 * A driver whose devices can be simulated in-process (demo mode, developer mode, tests): the session
 * connects to [newSimulatorTransport] instead of a live hardware link.
 */
interface SimulatedDetectorDriver : DetectorDriver {
    override val isSimulator: Boolean get() = true

    /** A fresh loopback link to a new simulated device. Push simulators tick in [scope]. */
    fun newSimulatorTransport(scope: kotlinx.coroutines.CoroutineScope): DetectorTransport

    /**
     * Quiet mode of the most recently created simulated device: hold its field at plain background (no demo
     * hotspots) while a background capture runs. Returns false (and does nothing) for simulators without such
     * a field or before any simulated device exists.
     */
    fun setSimulatorQuiet(quiet: Boolean): Boolean = false

    /**
     * Link-loss test (developer tool): the most recent simulated device stops sending readings while [silent]
     * (the connection itself stays up), so the no-data watchdog and recovery can be exercised. False when unsupported.
     */
    fun setSimulatorSilent(silent: Boolean): Boolean = false

    /**
     * Alarm test (developer tool): the most recent simulated device reports [factor] times its field's count rate for
     * [durationS] seconds, so the level alarms can be reached on demand. False when unsupported.
     */
    fun injectSimulatorSpike(factor: Double, durationS: Double): Boolean = false
}

/**
 * How the session behaves around handing the detector to another app (e.g. the vendor's for a
 * firmware update). Phase 2: `DeviceSession.release(pauseAutoReconnect = true)` and a "resume"
 * when FieldTick returns to the foreground, followed by a fresh handshake that re-reads versions.
 */
data class HandOffPolicy(
    /** The device accepts only one central: FieldTick must disconnect first. */
    val exclusiveLink: Boolean = true,
    /** Pause auto-reconnect (CompanionDeviceManager presence, backoff) while handed off. */
    val pauseAutoReconnect: Boolean = true,
    /** On return: reconnect, re-read firmware info and compare with the pre-hand-off snapshot. */
    val resumeOnReturn: Boolean = true,
)

/** All known drivers, in priority order (first wins a tie). */
class DriverRegistry(val drivers: List<DetectorDriver>) {
    init {
        require(drivers.map { it.id }.toSet().size == drivers.size) { "duplicate driver ids" }
    }

    fun byId(id: String): DetectorDriver? = drivers.firstOrNull { it.id == id }

    /** Drivers that can be discovered on real links (everything except built-in simulators). */
    val scannable: List<DetectorDriver> get() = drivers.filter { !it.isSimulator }

    /** Built-in simulators. */
    val simulators: List<SimulatedDetectorDriver> get() = drivers.filterIsInstance<SimulatedDetectorDriver>()

    /** This registry without [DetectorDriver.experimental] drivers (what users see with "Experimental detectors" off). */
    fun withoutExperimental(): DriverRegistry = DriverRegistry(drivers.filter { !it.experimental })

    /** Service UUIDs worth filtering a BLE scan on (scans should still run unfiltered as a fallback). */
    val scanServiceUuids: Set<java.util.UUID> get() = scannable.flatMapTo(LinkedHashSet()) { it.matcher.serviceUuids }

    data class Match(val driver: DetectorDriver, val confidence: MatchConfidence)

    /** The most confident driver for [ad], or null when none claims it. */
    fun match(ad: Advertisement): Match? = match(DiscoveredEndpoint.Ble(ad))

    /**
     * The most confident driver for [endpoint], or null when none claims it.
     *
     * Ambiguous USB IDs ([UsbId.AMBIGUOUS_USB_IDS], such as CH340 `1A86:7523` or STM32 DFU
     * `0483:DF11`) and audio input devices are never auto-claimed.
     */
    fun match(endpoint: DiscoveredEndpoint): Match? {
        if (endpoint is DiscoveredEndpoint.Usb && UsbId.isAmbiguous(endpoint.vendorId, endpoint.productId)) {
            return null
        }
        return scannable
            .map { driver ->
                val confidence = when (endpoint) {
                    is DiscoveredEndpoint.Ble -> driver.matcher.match(endpoint.advertisement)
                    is DiscoveredEndpoint.Usb -> driver.usbMatcher.match(endpoint)
                    is DiscoveredEndpoint.Spp -> driver.sppMatcher.match(endpoint)
                    is DiscoveredEndpoint.Lan -> driver.nsdMatcher.match(endpoint)
                    is DiscoveredEndpoint.Audio -> MatchConfidence.NONE
                }
                Match(driver, confidence)
            }
            .filter { it.confidence != MatchConfidence.NONE }
            .maxWithOrNull(compareBy<Match> { it.confidence }.thenBy { -scannable.indexOf(it.driver) })
    }
}

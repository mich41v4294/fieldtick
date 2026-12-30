package app.fieldtick.detector

import app.fieldtick.model.TransportKind

/**
 * Driver id of the detector assumed when nothing says otherwise (rows and settings stored before drivers existed
 * are RadiaCode). The one declaration; persistence defaults and UI fallbacks refer to it.
 */
const val DEFAULT_DRIVER: String = "radiacode"

/** Sensor physics of a detector family. Metadata of a driver; the integration wire enum is mapped from it. */
enum class DetectorSensorKind { GEIGER, SCINTILLATOR, SEMICONDUCTOR, UNKNOWN }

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

    /** Sensor physics of this detector family ([DetectorSensorKind.UNKNOWN] only when it genuinely varies per unit). */
    val sensorKind: DetectorSensorKind

    /**
     * Sensor physics of the connected unit when it depends on the model or configuration (Atom models, text-line
     * presets); the driver default [sensorKind] otherwise. Everything that reports the sensor of a connected detector
     * (integration payloads) goes through this.
     */
    fun sensorKindFor(identity: DetectorIdentity): DetectorSensorKind = sensorKind

    /**
     * The link family badge shown for sessions that did not record their actual transport: the family of the
     * first entry of [links] ([TransportKind.SIMULATOR] for simulators). Override when another link is the usual one.
     */
    val defaultTransportKind: TransportKind?
        get() = if (isSimulator) TransportKind.SIMULATOR else links.firstOrNull()?.transportKind

    /** Minimum interval between two polls for HTTP-poll drivers whose device must not be polled faster; null: transport default. */
    val minPollPeriodMs: Long? get() = null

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

/** The badge family of this link. */
val LinkProfile.transportKind: TransportKind
    get() = when (this) {
        is LinkProfile.BleGatt -> TransportKind.BLE
        is LinkProfile.UsbSerial, is LinkProfile.UsbBulk -> TransportKind.USB
        is LinkProfile.BtSpp -> TransportKind.SPP
        is LinkProfile.Tcp, is LinkProfile.HttpPoll -> TransportKind.LAN
        is LinkProfile.AudioInput -> TransportKind.AUDIO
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

/**
 * The driver registry of the running app, for code that only holds a stored driver id (session history, integration
 * payloads) and cannot be handed a registry: reads the metadata of [DetectorDriver] instead of keeping its own table of
 * driver ids. The app installs its registry once at start-up; until then (and in tests that do not) nothing is known.
 */
object InstalledDrivers {
    @Volatile private var installed: DriverRegistry = DriverRegistry(emptyList())

    fun install(registry: DriverRegistry) {
        installed = registry
    }

    fun byId(id: String?): DetectorDriver? = id?.let { installed.byId(it.lowercase()) }

    /**
     * Link-family badge for a session of [driverId] that recorded no transport. The installed driver decides; for a
     * driver that is not installed (a stored session of a driver this build no longer ships, or before [install])
     * [STORED_HISTORY_TRANSPORTS] holds the families of the drivers shipped so far.
     */
    fun transportKindOf(driverId: String?): TransportKind? {
        val id = driverId?.lowercase() ?: return null
        return byId(id)?.defaultTransportKind ?: STORED_HISTORY_TRANSPORTS[id]
    }

    /**
     * The one static table of driver id to link family, only for stored-history inference when the driver is not
     * installed. A test in `:app` keeps it equal to the metadata of the drivers the app registers.
     */
    val STORED_HISTORY_TRANSPORTS: Map<String, TransportKind> = mapOf(
        "radiacode" to TransportKind.BLE,
        "raysid" to TransportKind.BLE,
        "atom" to TransportKind.BLE,
        "bgeigie" to TransportKind.BLE,
        "multigeiger" to TransportKind.BLE,
        "kc761" to TransportKind.BLE,
        "scinticore" to TransportKind.BLE,
        "radpro" to TransportKind.USB,
        "gqgmc" to TransportKind.USB,
        "opengamma" to TransportKind.USB,
        "shproto" to TransportKind.USB,
        "line-geiger" to TransportKind.SPP,
        "uradmonitor" to TransportKind.LAN,
        "json-http" to TransportKind.LAN,
        "audio-input" to TransportKind.AUDIO,
        "simulator" to TransportKind.SIMULATOR,
        "scinticore-sim" to TransportKind.SIMULATOR,
    )

    fun sensorKindOf(driverId: String?): DetectorSensorKind = byId(driverId)?.sensorKind ?: DetectorSensorKind.UNKNOWN

    /** Sensor physics of the connected unit [identity] (the driver's per-model/preset answer). */
    fun sensorKindOf(identity: DetectorIdentity): DetectorSensorKind =
        byId(identity.driverId)?.sensorKindFor(identity) ?: DetectorSensorKind.UNKNOWN
}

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

    /** GATT layout the Android transport uses. */
    val gattProfile: GattProfile

    /** Scan-result recognition; [AdvertisementMatcher.NONE] for simulators. */
    val matcher: AdvertisementMatcher

    /** True for built-in simulators (not offered in BLE scans). */
    val isSimulator: Boolean get() = false

    /**
     * Not ready for users (spec incomplete, placeholder protocol): offered in scans and as a simulator
     * only in developer mode.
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
 * A driver whose devices can be simulated in-process (demo mode, developer mode, tests): the session
 * connects to [newSimulatorTransport] instead of a GATT link.
 */
interface SimulatedDetectorDriver : DetectorDriver {
    override val isSimulator: Boolean get() = true

    /** A fresh loopback link to a new simulated device. Push simulators tick in [scope]. */
    fun newSimulatorTransport(scope: kotlinx.coroutines.CoroutineScope): DetectorTransport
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

    /** Drivers that can be found by a BLE scan. */
    val scannable: List<DetectorDriver> get() = drivers.filter { !it.isSimulator }

    /** Built-in simulators. */
    val simulators: List<SimulatedDetectorDriver> get() = drivers.filterIsInstance<SimulatedDetectorDriver>()

    /** This registry without [DetectorDriver.experimental] drivers (what users see outside developer mode). */
    fun withoutExperimental(): DriverRegistry = DriverRegistry(drivers.filter { !it.experimental })

    /** Service UUIDs worth filtering a scan on (scans should still run unfiltered as a fallback). */
    val scanServiceUuids: Set<java.util.UUID> get() = scannable.flatMapTo(LinkedHashSet()) { it.matcher.serviceUuids }

    data class Match(val driver: DetectorDriver, val confidence: MatchConfidence)

    /** The most confident driver for [ad], or null when none claims it. */
    fun match(ad: Advertisement): Match? = scannable
        .map { Match(it, it.matcher.match(ad)) }
        .filter { it.confidence != MatchConfidence.NONE }
        .maxWithOrNull(compareBy<Match> { it.confidence }.thenBy { -scannable.indexOf(it.driver) })
}

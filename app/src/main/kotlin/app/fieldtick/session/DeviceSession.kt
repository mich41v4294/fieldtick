package app.fieldtick.session

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import app.fieldtick.audiopulse.android.AudioInputInfo
import app.fieldtick.audiopulse.android.AudioInputTransport
import app.fieldtick.ble.BtSppTransport
import app.fieldtick.ble.GattTransport
import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.usb.OpenableTransport
import app.fieldtick.usb.UsbBulkTransport
import app.fieldtick.usb.UsbDeviceMonitor
import app.fieldtick.usb.UsbProbeTables
import app.fieldtick.usb.UsbSerialTransport
import app.fieldtick.detector.Capability
import app.fieldtick.detector.Channel as LinkChannel
import app.fieldtick.detector.DetectorClock
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorConnection
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DetectorException
import app.fieldtick.detector.DetectorIdentity
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DetectorStateException
import app.fieldtick.detector.DetectorTimeoutException
import app.fieldtick.detector.DetectorTransport
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.DriverRegistry
import app.fieldtick.detector.HandshakeResult
import app.fieldtick.detector.InboundPacket
import app.fieldtick.detector.LinkDiagnosticKind
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.MtuTooSmallException
import app.fieldtick.detector.RawFrame
import app.fieldtick.detector.SerialPortConfigurable
import app.fieldtick.detector.Parity
import app.fieldtick.detector.SimulatedDetectorDriver
import app.fieldtick.detector.TransportEvent
import app.fieldtick.detector.UnsupportedCapabilityException
import app.fieldtick.detector.hasUsbLink
import app.fieldtick.detector.linegeiger.LineGeigerConfig
import app.fieldtick.detector.linegeiger.LineGeigerDriver
import app.fieldtick.detector.UnsupportedFirmwareException
import app.fieldtick.detector.lan.GenericJsonHttpConfig
import app.fieldtick.detector.lan.GenericJsonHttpDriver
import app.fieldtick.detector.lan.HttpPollTransport
import app.fieldtick.detector.lan.TcpTransport
import app.fieldtick.detector.lan.URadMonitorDriver
import app.fieldtick.detector.lan.URadMonitorProtocol
import app.fieldtick.lan.LocalNetworkPermission
import app.fieldtick.lan.WifiStreamLock
import app.fieldtick.engine.PositionChoice
import app.fieldtick.engine.SurveyClock
import app.fieldtick.engine.SystemSurveyClock
import app.fieldtick.model.GeoFix
import app.fieldtick.model.LinkState
import app.fieldtick.model.Sample
import app.fieldtick.model.TransportKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.net.SocketFactory
import kotlin.math.sqrt

/** What the session connects to. [driverId] picks the driver in the [DriverRegistry]. */
sealed interface Target {
    val driverId: String

    /** A real detector over Bluetooth LE. Missing driver ids (targets remembered before the driver layer) mean RadiaCode. */
    data class Ble(
        val address: String,
        val name: String,
        override val driverId: String = DEFAULT_DRIVER,
        val configId: String? = null,
        val configJson: String? = null,
        val configDisplayName: String? = null,
        /** Optional GATT profile name; null selects the driver's first BLE profile. */
        val bleProfileName: String? = null,
    ) : Target

    /** A real detector connected over USB OTG (serial or raw vendor bulk). */
    data class Usb(
        val deviceId: String,
        val name: String,
        val vendorId: Int,
        val productId: Int,
        override val driverId: String,
    ) : Target

    /** A real detector over Classic Bluetooth SPP, optionally using a saved line-Geiger profile. */
    data class Spp(
        val address: String,
        val name: String,
        override val driverId: String = LineGeigerDriver.ID,
        val configId: String? = null,
        val configJson: String? = null,
        val configDisplayName: String? = null,
    ) : Target

    /** A real detector over LAN/Wi-Fi (TCP stream such as KC761 :7601, or HTTP JSON poll). */
    data class Lan(
        val host: String,
        val port: Int,
        val name: String,
        override val driverId: String,
        /** Explicit URL for [LinkProfile.HttpPoll] drivers; null uses `http://<host>:<port><link.path>`. */
        val url: String? = null,
        val configId: String? = null,
        val configJson: String? = null,
        val configDisplayName: String? = null,
    ) : Target

    /** Pulse counting or sound-card MCA from the phone's audio input (WP-G). */
    data class Audio(
        val inputId: Int,
        val inputKey: String,
        val inputName: String,
        val configId: String? = null,
        val label: String = "",
    ) : Target {
        override val driverId: String get() = AUDIO_DRIVER
    }

    /** The built-in simulated RadiaCode (demo mode). */
    data object Simulator : Target {
        override val driverId: String get() = SIMULATOR_DRIVER
    }

    /** Another driver's built-in simulator (developer mode), e.g. the ScintiCore WIM simulator. */
    data class DriverSimulator(override val driverId: String) : Target

    companion object {
        const val DEFAULT_DRIVER = "radiacode"
        const val AUDIO_DRIVER = "audio-input"
        const val SIMULATOR_DRIVER = "simulator"

        /** The simulator target for a simulator driver id. */
        fun simulatorFor(driverId: String): Target = if (driverId == SIMULATOR_DRIVER) Simulator else DriverSimulator(driverId)
    }
}

/**
 * Whether the detector may be mute on a radio link the phone still holds after a session attempt ended with [e]
 * (null = clean end): this app gave up on it (stall, timeout, driver errors). Not when the link dropped, the firmware or
 * MTU is unusable, or the coroutine was cancelled (user stop / switch). See `GattTransport.closeAndAwaitDisconnect`.
 */
internal fun linkMaybeMute(e: Throwable?): Boolean = when (e) {
    null -> false
    is DetectorLinkLostException, is UnsupportedFirmwareException, is MtuTooSmallException -> false
    is kotlinx.coroutines.TimeoutCancellationException -> true
    is CancellationException -> false
    else -> true
}

/** True for any simulated target. */
val Target.isSimulated: Boolean get() = this is Target.Simulator || this is Target.DriverSimulator

/**
 * Whether this target may auto-resume on cold start or service restart given [developerMode].
 * Driver simulators are only offered by the UI while developer mode is on, so a remembered one
 * must not resurrect after developer mode was turned off. Other targets are never gated this way
 * (the built-in [Target.Simulator] has its own pref and a memory-clearing toggle path).
 */
fun Target.autoResumeAllowed(developerMode: Boolean): Boolean = this !is Target.DriverSimulator || developerMode

/** Link + device telemetry of the current connection target. Readings flow through [DeviceUpdate]s. */
data class SessionState(
    val target: Target? = null,
    val link: LinkState = LinkState.DISCONNECTED,
    /** The last successful handshake of this session (identity, capabilities, physics). */
    val handshake: HandshakeResult? = null,
    /** Monotonic time of the last fresh real-time record (0 = none yet this session). */
    val lastDataElapsed: Long = 0,
    /** When the current session was started (the watchdog ages against this until data arrives). */
    val armedElapsed: Long = 0,
    val batteryPct: Int = -1,
    /** From device charge events / status; null = unknown. */
    val charging: Boolean? = null,
    val temperatureC: Double? = null,
    /** The detector's own accumulated dose since its last dose reset, µSv (not this session's dose). */
    val deviceDoseMicroSv: Double? = null,
    val reconnects: Int = 0,
    /** Connection attempts since the last successful handshake. */
    val attempt: Int = 0,
    /** The current/next attempt uses the stack's background connect (after repeated direct failures). */
    val autoConnect: Boolean = false,
    val bluetoothOn: Boolean = true,
    /** Whether LAN/Wi-Fi connectivity is available (used by LAN pause-on-network-loss reconnect policy). */
    val networkAvailable: Boolean = true,
    /** Whether a USB detector is currently attached (used by USB attach-wait reconnect policy). */
    val usbAttached: Boolean = true,
    /** Whether the selected audio input is currently present (used by audio reconnect policy). */
    val audioAttached: Boolean = true,
    val lastError: String? = null,
    /** Events received per kind ("Reading", "Status", "DeviceAlarm" …) this session. */
    val recordCounts: Map<String, Int> = emptyMap(),
    val incompleteBuffers: Int = 0,
    /** Why connecting can't work on this phone/detector right now (shown to the user); null = none known. */
    val problem: LinkProblem? = null,
    /**
     * The BLE detector is paired in Android's Bluetooth settings although it uses no pairing: Android drops the link
     * every 30 s (failed encryption, then an unanswered pairing request). The user has to remove the pairing.
     */
    val unneededPairing: Boolean = false,
    /** The user turned the detector off from the app: the session ended on purpose and won't reconnect. */
    val poweredOff: Boolean = false,
    /** Active transport family (BLE / USB / SPP / LAN / Audio / SIM). */
    val transport: TransportKind? = null,
) {
    val identity: DetectorIdentity? get() = handshake?.identity
}

/** High-level transport family for reconnect policies and UI status. */
typealias LinkKind = TransportKind

/**
 * Per-link reconnect policy used by [DeviceSession]:
 * - [BleCdm]: existing BLE backoff (1 → 15 s) with CompanionDeviceManager `autoConnect` fallback;
 * - [UsbAttachWait]: no backoff loop; wait for USB attach (and show an unlock hint on GrapheneOS);
 * - [SppBackoff]: Classic BT SPP socket reopen backoff (2 → 30 s);
 * - [LanPauseOnLoss]: backoff while the network is up, pause while Wi-Fi/LAN is unavailable;
 * - [Simulator]: fast in-memory backoff (1 → 15 s).
 */
sealed interface LinkReconnectPolicy {
    data class BleCdm(
        val directFailuresBeforeAutoConnect: Int = DeviceSession.DIRECT_FAILURES_BEFORE_AUTOCONNECT,
        val minBackoffMs: Long = 1_000L,
        val maxBackoffMs: Long = 15_000L,
    ) : LinkReconnectPolicy

    data object UsbAttachWait : LinkReconnectPolicy

    data class SppBackoff(
        val minBackoffMs: Long = 2_000L,
        val maxBackoffMs: Long = 30_000L,
    ) : LinkReconnectPolicy

    data class LanPauseOnLoss(
        val minBackoffMs: Long = 1_000L,
        val maxBackoffMs: Long = 15_000L,
    ) : LinkReconnectPolicy

    /** Audio inputs retry with their own backoff; USB attach and Bluetooth state do not gate them. */
    data class AudioBackoff(
        val minBackoffMs: Long = 2_000L,
        val maxBackoffMs: Long = 30_000L,
    ) : LinkReconnectPolicy

    data class Simulator(
        val minBackoffMs: Long = 1_000L,
        val maxBackoffMs: Long = 15_000L,
    ) : LinkReconnectPolicy
}

/** Maps a [Target] and its active [LinkProfile] to the appropriate [LinkReconnectPolicy]. */
fun reconnectPolicyFor(target: Target, link: LinkProfile?): LinkReconnectPolicy = when {
    target.isSimulated -> LinkReconnectPolicy.Simulator()
    target is Target.Usb -> LinkReconnectPolicy.UsbAttachWait
    target is Target.Audio -> LinkReconnectPolicy.AudioBackoff()
    target is Target.Lan -> LinkReconnectPolicy.LanPauseOnLoss()
    link is LinkProfile.UsbSerial || link is LinkProfile.UsbBulk -> LinkReconnectPolicy.UsbAttachWait
    link is LinkProfile.BtSpp -> LinkReconnectPolicy.SppBackoff()
    link is LinkProfile.Tcp || link is LinkProfile.HttpPoll -> LinkReconnectPolicy.LanPauseOnLoss()
    link is LinkProfile.AudioInput -> LinkReconnectPolicy.AudioBackoff()
    else -> LinkReconnectPolicy.BleCdm()
}

/** A connection problem retrying can't fix, for a specific message instead of "reconnecting…". */
sealed interface LinkProblem {
    /** The phone's Bluetooth stack negotiated a smaller MTU than the detector needs (KC761: 185). */
    data class MtuTooSmall(val detector: String, val required: Int, val actual: Int) : LinkProblem

    /** Required transport permission was revoked or denied (USB, LAN ACCESS_LOCAL_NETWORK, audio). */
    data class PermissionDenied(val link: LinkKind, val reason: String) : LinkProblem

    /** GrapheneOS blocked USB reconnect while the phone is locked. */
    data class UnlockRequired(val reason: String) : LinkProblem

    /** Physical USB detector was unplugged. */
    data class Detached(val reason: String) : LinkProblem

    /** LAN/Wi-Fi network is currently unavailable. */
    data object NetworkUnavailable : LinkProblem
}

/** What the session produces, delivered in order on the acquisition coroutine via [DeviceSession.sink]. */
sealed interface DeviceUpdate {
    /** Handshake completed. [reconnect] is false for the first connection of a session. */
    data class Connected(val handshake: HandshakeResult, val reconnect: Boolean) : DeviceUpdate {
        val identity: DetectorIdentity get() = handshake.identity
    }

    /**
     * Real-time readings, oldest first, with strictly increasing receive times. [doseRateDerived]: the
     * detector has no dose rate ([Capability.DOSE_RATE]); µSv/h was derived from cps / sensitivity.
     */
    data class Samples(val samples: List<Sample>, val doseRateDerived: Boolean = false) : DeviceUpdate

    /** The detector's own alarms and notices ([DetectorEvent.DeviceAlarm] / [DetectorEvent.DeviceNotice]). */
    data class DeviceEvents(val events: List<DetectorEvent>, val wallMs: Long) : DeviceUpdate

    /**
     * Readings the detector recorded on its own during the last link gap and replayed after the reconnect
     * ([DetectorEvent.Reading.backfilled]), oldest first, all strictly inside the gap (after the last live sample,
     * before the reconnect) and from the same detector. Past data: record it, count it into the dose, never treat it
     * as live. Delivered after [Connected] and before that connection's first [Samples].
     */
    data class Backfill(val samples: List<Sample>, val doseRateDerived: Boolean = false) : DeviceUpdate

    /** The link dropped (the session keeps reconnecting until stopped). */
    data class LinkLost(val reason: String?) : DeviceUpdate

    /**
     * The detector was turned off from the app ([DeviceSession.expectShutdown] armed, then
     * [DetectorEvent.PoweredOffByUser] or the end of the link). The session has stopped: no reconnect, no
     * link-lost alarm. [acknowledged]: the detector confirmed before going silent (null = unknown).
     */
    data class PoweredOff(val acknowledged: Boolean?) : DeviceUpdate

    /** The detector reported its own GPS fix with a reading ([app.fieldtick.detector.Capability.DEVICE_POSITION]). */
    data class DevicePosition(val fix: GeoFix, val hdop: Double?) : DeviceUpdate
}

/** [SurveyClock] as the drivers' [DetectorClock]. */
private class SessionDetectorClock(private val clock: SurveyClock) : DetectorClock {
    override fun elapsedMs() = clock.elapsedMs()
    override fun wallMs() = clock.wallMs()
}

/**
 * Owns the connection to one detector through its driver ([DriverRegistry]): connect → handshake → collect
 * the driver's events (the driver polls or receives pushes), reconnecting with backoff until [stop].
 *
 * Reliability features:
 * - backoff 1, 2, 4, 8 s capped at 15 s, cut short by [kick] (Bluetooth turned back on, the detector
 *   came into range per CompanionDeviceManager, user tap);
 * - after [DIRECT_FAILURES_BEFORE_AUTOCONNECT] failed direct connects the next attempt uses
 *   `autoConnect = true` (the stack keeps listening for the detector's advertisements);
 * - a data watchdog marks the link [LinkState.NO_DATA] after 5 s and forces a reconnect after
 *   [forceReconnectMs] without accepted readings (a link that works but delivers nothing).
 *
 * Alarms are not raised here: the engine's `AlarmEngine` owns the connection-lost alarm, aged from the
 * last delivered sample. Bulk commands ([DetectorCommand.bulk]) hold the link; [pausedMsSince] lets the
 * engine exclude the time of *successful* bulk transfers from the no-data age (a failed one counts, so a
 * link that dies during a spectrum read still alarms on time).
 */
class DeviceSession(
    private val context: Context,
    private val scope: CoroutineScope,
    private val clock: SurveyClock = SystemSurveyClock,
    /** Every known driver; a [Target] names its driver by id. */
    private val drivers: DriverRegistry,
    /** Link to a simulated device (tests inject a controllable one); default: the driver's own loopback. */
    private val simulatorTransport: ((SimulatedDetectorDriver) -> DetectorTransport)? = null,
    /** Optional USB device monitor for permission requests and attach/detach checks. */
    private val usbMonitor: UsbDeviceMonitor? = null,
    /** Optional factory for USB transports (tests inject loopback transports). */
    private val usbTransportFactory: ((Target.Usb, app.fieldtick.detector.DetectorDriver) -> DetectorTransport)? = null,
    /**
     * Folder of the raw captures (decoder fixtures); returning null disables them. Resolved lazily, first on the
     * IO dispatcher: `getExternalFilesDir` does disk I/O, and the session may be built on the main thread.
     */
    captureDir: () -> File? = { File(context.getExternalFilesDir(null) ?: context.filesDir, "captures") },
    /** Optional socket factory for LAN targets (e.g. `DetectorApConnection.socketFactory`, or fault injection in tests). */
    private val lanSocketFactory: () -> SocketFactory? = { null },
    /** Local-network permission gate for LAN targets (API 37+ `ACCESS_LOCAL_NETWORK`, API ≤ 36 `INTERNET`). */
    private val lanPermissionCheck: () -> Boolean = { LocalNetworkPermission.isGranted(context) },
    /** Factory for [Target.Audio] transports (WP-G audio input); null = audio sessions unavailable. */
    private val audioTransportFactory: (suspend (Target.Audio) -> DetectorTransport)? = null,
) {

    private val captureDir: File? by lazy(captureDir)
    private val wifiStreamLock: WifiStreamLock by lazy { WifiStreamLock(context) }

    private val _state = MutableStateFlow(SessionState())
    val state: StateFlow<SessionState> = _state.asStateFlow()

    /** Diagnostics log, kept separate so log lines don't recompose the live UI. */
    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = _log.asStateFlow()

    /** Receives readings and connection events. Called on the acquisition coroutine; must not block. */
    @Volatile var sink: ((DeviceUpdate) -> Unit)? = null

    /**
     * Additional observers for screens such as the detector-addition assistant. Unlike [sink], observers do
     * not replace the engine's consumer. The returned function unregisters the observer.
     */
    private val observers = CopyOnWriteArrayList<(DeviceUpdate) -> Unit>()

    fun addObserver(observer: (DeviceUpdate) -> Unit): () -> Unit {
        observers += observer
        return { observers.remove(observer) }
    }

    private var job: Job? = null
    /** The last cancelled run; the next start waits for it so the old GATT is closed first. */
    private var lastJob: Job? = null
    @Volatile private var generation = 0
    @Volatile private var connection: DetectorConnection? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)
    /** Generation for which a detector shutdown is expected ([expectShutdown]); -1 = none. */
    @Volatile private var shutdownGen = -1
    @Volatile private var lastSampleElapsed: Long? = null
    @Volatile private var capturedLines = 0
    private val detectorClock = SessionDetectorClock(clock)

    private val bulkLock = Any()
    /** Start times of bulk commands in progress. */
    private val activeBulk = ArrayList<Long>()
    /** Completed, successful bulk intervals (most recent last). */
    private val pauses = ArrayDeque<LongArray>()

    /** True while a bulk command (spectrum, configuration) holds the link and acquisition is paused. */
    val bulkActive: Boolean get() = synchronized(bulkLock) { activeBulk.isNotEmpty() }

    /**
     * Milliseconds within `[since, now]` during which polling was paused by bulk commands: successful
     * ones, plus the ones still running — each capped at [BULK_MAX_MS], so a hung bulk read can hold off the
     * no-data watchdogs for at most that long. Overlaps are counted once.
     */
    fun pausedMsSince(since: Long, now: Long = clock.elapsedMs()): Long = synchronized(bulkLock) {
        val iv = ArrayList<LongArray>(pauses.size + activeBulk.size)
        pauses.forEach { p -> iv += longArrayOf(p[0], minOf(p[1], p[0] + BULK_MAX_MS)) }
        activeBulk.forEach { st -> iv += longArrayOf(st, minOf(now, st + BULK_MAX_MS)) }
        var total = 0L
        var curStart = Long.MIN_VALUE
        var curEnd = Long.MIN_VALUE
        for (i in iv.sortedBy { it[0] }) {
            val a = maxOf(i[0], since)
            val b = minOf(i[1], now)
            if (b <= a) continue
            if (a > curEnd) {
                if (curEnd > curStart) total += curEnd - curStart
                curStart = a
                curEnd = b
            } else if (b > curEnd) {
                curEnd = b
            }
        }
        if (curEnd > curStart) total += curEnd - curStart
        total
    }

    /** Write raw frames to [captureDir] (Diagnostics → raw capture; on by default for Phase 0). */
    @Volatile var rawCapture: Boolean = false

    /** Settings › Diagnostics › Experimental detectors (default on, matching UiPrefs); FieldTickApp keeps it in sync. */
    @Volatile var experimentalFeatures: Boolean = true

    /** Folder of the raw captures (Diagnostics lists and shares them). */
    val capturesDir: File? get() = captureDir

    /** The connected detector's capabilities (null while not connected). */
    val capabilities get() = _state.value.handshake?.capabilities

    init {
        // Off the main thread: the session may be created lazily from UI code.
        // `this.`: the constructor parameter (the provider) shadows the property here. First access resolves it on IO.
        scope.launch(Dispatchers.IO) { runCatching { this@DeviceSession.captureDir?.mkdirs() } }
    }

    /** Debuggable build: logcat gets the session log unscrubbed. Read once; a context without app info counts as release. */
    private val logcatUnscrubbed: Boolean by lazy {
        runCatching { context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0 }.getOrDefault(false)
    }

    fun log(msg: String) {
        runCatching { android.util.Log.i(TAG, logcatLine(msg, logcatUnscrubbed)) }
        val line = "${TIME.format(Instant.ofEpochMilli(clock.wallMs()))} $msg"
        _log.update { (it + line).takeLast(300) }
    }

    /** Empties the diagnostics log (Diagnostics → Clear). */
    fun clearLog() {
        _log.value = emptyList()
    }

    @Synchronized
    fun start(target: Target) {
        val gen = ++generation
        val previous = job ?: lastJob
        job?.cancel()
        lastSampleElapsed = null
        linkLostElapsed = null
        backfillWindow = null
        lastBackfillElapsed = null
        wake.tryReceive()
        shutdownGen = -1
        // Phone-wide radio/network availability outlives a restart of the session.
        val previous0 = _state.value
        _state.value = SessionState(
            target = target, link = LinkState.CONNECTING, armedElapsed = clock.elapsedMs(),
            bluetoothOn = previous0.bluetoothOn, networkAvailable = previous0.networkAvailable,
        )
        job = scope.launch {
            // The detector accepts one connection: make sure the previous GATT is fully closed first.
            // NonCancellable: if this run is itself replaced meanwhile, its successor still waits for the old GATT.
            withContext(NonCancellable) { previous?.cancelAndJoin() }
            launch { runWatchdog(gen) }
            runLoop(target, gen)
        }
    }

    /**
     * Arms (or disarms) the "expected disconnect" of a power-off for the current session: while armed, the no-data
     * watchdogs are off, and the end of the event stream or of the link is the intended shutdown — reported as
     * [DeviceUpdate.PoweredOff] instead of [DeviceUpdate.LinkLost], and the session stops instead of reconnecting.
     * Arm *before* sending the power-off command; disarm when the command fails.
     */
    fun expectShutdown(armed: Boolean) {
        shutdownGen = if (armed) generation else -1
        log(if (armed) "expecting the detector to switch off: no reconnect, no link alarm" else "expected shutdown disarmed")
    }

    private fun shutdownExpected(gen: Int) = shutdownGen == gen

    /** Thrown inside the loop when the stream ended because the detector was turned off on purpose. */
    private class ShutDown(val acknowledged: Boolean?) : DetectorException("detector turned off from the app")

    @Synchronized
    fun stop() {
        generation++
        job?.cancel()
        lastJob = job ?: lastJob
        job = null
        connection = null
        _state.update { it.copy(link = LinkState.DISCONNECTED) }
    }

    val isActive: Boolean get() = job?.isActive == true

    /** Skips the current reconnect backoff (Bluetooth back on, detector in range, user request). */
    fun kick() {
        wake.trySend(Unit)
    }

    /** Bluetooth adapter switched on/off (from the system broadcast). Audio and LAN ignore it. */
    fun onBluetoothStateChanged(on: Boolean) {
        val target = _state.value.target
        if (target !is Target.Ble && target !is Target.Spp) return
        _state.update { it.copy(bluetoothOn = on) }
        if (on) {
            log("Bluetooth on: reconnecting now")
            kick()
        } else {
            log("Bluetooth off")
            connection?.abort("Bluetooth turned off")
        }
    }

    /** LAN/Wi-Fi network availability changed (from `ConnectivityManager.NetworkCallback`). */
    fun onNetworkStateChanged(available: Boolean) {
        val target = _state.value.target
        // Keep the last known network state while no target is selected, but never let a LAN
        // callback change another transport's session state or abort its connection.
        if (target != null && target !is Target.Lan) return
        val isLan = target is Target.Lan
        _state.update {
            it.copy(
                networkAvailable = available,
                problem = when {
                    isLan && !available -> LinkProblem.NetworkUnavailable
                    isLan && available && it.problem is LinkProblem.NetworkUnavailable -> null
                    else -> it.problem
                },
            )
        }
        if (!isLan) return
        if (available) {
            log("network available: resuming LAN reconnect")
            kick()
        } else {
            log("network unavailable: pausing LAN reconnect")
            connection?.abort("network lost")
            kick()
        }
    }

    /** USB attach/detach or lock-state update (from USB broadcast receivers). */
    fun onUsbAttachChanged(attached: Boolean, blockedWhileLocked: Boolean = false, device: UsbDevice? = null) {
        val target = _state.value.target as? Target.Usb ?: return
        if (device != null && device.deviceName != target.deviceId &&
            (device.vendorId != target.vendorId || device.productId != target.productId)
        ) return
        _state.update {
            val nextProblem = when {
                attached && (it.problem is LinkProblem.Detached || it.problem is LinkProblem.UnlockRequired) -> null
                !attached && blockedWhileLocked -> LinkProblem.UnlockRequired("Unlock phone to reconnect USB")
                !attached -> LinkProblem.Detached("USB device detached")
                else -> it.problem
            }
            it.copy(usbAttached = attached, problem = nextProblem)
        }
        if (attached) {
            log("USB attached: reconnecting now")
            kick()
        } else if (blockedWhileLocked) {
            log("USB detached while locked: waiting for unlock")
            connection?.abort("unlock phone to reconnect USB")
        } else {
            log("USB detached: waiting for attach")
            connection?.abort("USB device detached")
        }
    }

    /** Audio adapter availability changed; this is independent of USB serial and Bluetooth events. */
    fun onAudioInputChanged(available: Boolean, deviceKey: String? = null) {
        val target = _state.value.target as? Target.Audio ?: return
        if (deviceKey != null && deviceKey != target.inputKey) return
        _state.update {
            it.copy(
                audioAttached = available,
                problem = when {
                    available && it.problem is LinkProblem.Detached -> null
                    !available -> LinkProblem.Detached("Audio input detached: ${target.inputName}")
                    else -> it.problem
                },
            )
        }
        if (available) {
            log("audio input attached: reconnecting now")
            kick()
        } else {
            log("audio input detached: waiting for attach")
            connection?.abort("audio input detached")
            kick()
        }
    }

    /** Applies a complete Android audio-device enumeration to the selected adapter only. */
    fun onAudioInputDevicesChanged(devices: List<AudioInputInfo>) {
        val target = _state.value.target as? Target.Audio ?: return
        val wasPresent = _state.value.audioAttached
        val present = devices.any { info ->
            info.deviceKey == target.inputKey || (info.kind.key == target.inputKey && info.id == target.inputId)
        }
        // Android emits the complete list for every adapter plug/unplug. Do not kick an audio
        // session when an unrelated adapter changes while the selected one stays present.
        if (present != wasPresent) onAudioInputChanged(present, target.inputKey)
    }

    /**
     * Runs [command] on the live connection in the caller's coroutine and returns its result. Bulk commands
     * hold the link; the engine excludes that time from the no-data watchdog. Throws [DetectorStateException]
     * when not connected and [UnsupportedCapabilityException] when the detector lacks a capability (a UI
     * gating bug: logged, never a reason to reconnect).
     */
    suspend fun <R> execute(command: DetectorCommand<R>, name: String = command.name): R {
        val c = connection ?: throw DetectorStateException("$name: not connected")
        val started = clock.elapsedMs()
        if (command.bulk) synchronized(bulkLock) { activeBulk += started }
        var ok = false
        try {
            val r = c.execute(command)
            ok = true
            log("$name: ok")
            return r
        } catch (e: Exception) {
            when (e) {
                is CancellationException -> Unit
                is UnsupportedCapabilityException -> log("$name refused: the detector has no ${e.missing.joinToString()} (UI should not offer it)")
                else -> log("$name failed: ${e.message}")
            }
            throw e
        } finally {
            if (command.bulk) synchronized(bulkLock) {
                activeBulk.remove(started)
                if (ok) {
                    pauses.addLast(longArrayOf(started, clock.elapsedMs()))
                    while (pauses.size > 32) pauses.removeFirst()
                }
            }
        }
    }

    /** Fire-and-forget variant of [execute] (errors are logged). */
    fun executeAsync(command: DetectorCommand<*>, name: String = command.name) {
        val parent = job ?: run { log("$name: not connected"); return }
        if (connection == null) { log("$name: not connected"); return }
        CoroutineScope(scope.coroutineContext + parent).launch { runCatchingCancellable { execute(command, name) } }
    }

    /** Updates state only if [gen] is still the current session (stale runs must not write). */
    private inline fun updateIf(gen: Int, crossinline f: (SessionState) -> SessionState) {
        _state.update { if (gen == generation) f(it) else it }
    }

    private fun emit(gen: Int, u: DeviceUpdate) {
        if (gen != generation) return
        try {
            sink?.invoke(u)
        } catch (e: Exception) {
            log("sink failed: ${e.message}")
        }
        observers.forEach { observer ->
            try {
                observer.invoke(u)
            } catch (e: Exception) {
                log("observer failed: ${e.message}")
            }
        }
    }

    private suspend fun waitOrKick(ms: Long) {
        withTimeoutOrNull(ms) { wake.receive() }
    }

    /** Lifecycle handle for an active transport (GATT, TCP, HTTP poll, SPP, USB, or audio). */
    private class ManagedLink(
        val open: suspend (scope: CoroutineScope, useAuto: Boolean) -> Unit,
        val close: () -> Unit,
        val isGatt: Boolean = false,
    )

    private data class TransportHandle(
        val transport: DetectorTransport,
        val gatt: GattTransport? = null,
        val spp: BtSppTransport? = null,
        val managed: ManagedLink? = null,
    )

    /** The simulator driver behind the current simulated link (null for real detectors). */
    @Volatile private var simulatorDriver: SimulatedDetectorDriver? = null

    /**
     * Holds a simulated detector's field at background level (quiet) or releases it. Simulator-only: a no-op
     * for every real driver (returns false), so a Rock wizard background capture is not contaminated by demo hotspots.
     */
    fun setSimulatorQuiet(quiet: Boolean): Boolean =
        _state.value.target?.isSimulated == true && simulatorDriver?.setSimulatorQuiet(quiet) == true

    /** Developer tool: the simulated detector stops (or resumes) sending readings while the link stays up. */
    fun setSimulatorSilent(silent: Boolean): Boolean =
        _state.value.target?.isSimulated == true && simulatorDriver?.setSimulatorSilent(silent) == true

    /** Developer tool: the simulated detector reports [factor] times its count rate for [durationS] seconds (alarm test). */
    fun injectSimulatorSpike(factor: Double, durationS: Double): Boolean =
        _state.value.target?.isSimulated == true && simulatorDriver?.injectSimulatorSpike(factor, durationS) == true

    private suspend fun transportFor(target: Target, driver: app.fieldtick.detector.DetectorDriver, useAuto: Boolean, attempt: Int, gen: Int): TransportHandle =
        when (target) {
            is Target.Simulator, is Target.DriverSimulator -> {
                val sim = driver as? SimulatedDetectorDriver ?: throw DetectorStateException("${driver.id} has no simulator")
                simulatorDriver = sim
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
                    updateIf(gen) { it.copy(bluetoothOn = false) }
                    throw BluetoothOffException()
                }
                updateIf(gen) { it.copy(bluetoothOn = true) }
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
                    updateIf(gen) { it.copy(bluetoothOn = false) }
                    throw BluetoothOffException()
                }
                updateIf(gen) { it.copy(bluetoothOn = true) }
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
                usbTransportFactory?.let { return@transportFor TransportHandle(it(target, driver)) }
                val usbManager = context.getSystemService(UsbManager::class.java)
                    ?: throw UsbDetachedException("USB host not available on this device")
                val monitor = usbMonitor
                val device = monitor?.findDevice(target.deviceId, target.vendorId, target.productId)
                    ?: usbManager.deviceList.values.firstOrNull {
                        it.deviceName == target.deviceId || (it.vendorId == target.vendorId && it.productId == target.productId)
                    }
                    ?: if (UsbProbeTables.isDeviceLocked(context)) {
                        updateIf(gen) { it.copy(usbAttached = false) }
                        throw UsbBlockedWhileLockedException("Unlock phone to reconnect USB")
                    } else {
                        updateIf(gen) { it.copy(usbAttached = false) }
                        throw UsbDetachedException("USB device not attached")
                    }
                if (UsbProbeTables.isDeviceLocked(context) && !usbManager.hasPermission(device)) {
                    updateIf(gen) { it.copy(usbAttached = false) }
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
                updateIf(gen) { it.copy(usbAttached = true) }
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
                val onStreaming: (Boolean) -> Unit = { active -> wifiStreamLock.setStreaming(active) }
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
                        val minPeriod = if (driver.id == URadMonitorDriver.ID) {
                            URadMonitorProtocol.MIN_POLL_PERIOD_MS
                        } else {
                            HttpPollTransport.DEFAULT_MIN_POLL_PERIOD_MS
                        }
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

    /** Wraps [inner] so session observes link-level events without replacing the driver's listener. */
    private open class ObservingTransport(
        protected val inner: DetectorTransport,
        private val onEvent: (TransportEvent) -> Unit,
    ) : DetectorTransport {
        override val link: LinkProfile get() = inner.link
        override val maxWrite: Int get() = inner.maxWrite
        override val mtu: Int get() = inner.mtu
        override val peerAddress: String? get() = inner.peerAddress
        override val peerName: String? get() = inner.peerName
        override fun setInboundHandler(handler: (InboundPacket) -> Unit) = inner.setInboundHandler(handler)
        override fun setLinkListener(listener: (TransportEvent) -> Unit) = inner.setLinkListener { ev ->
            onEvent(ev)
            listener(ev)
        }
        override suspend fun write(data: ByteArray, channel: LinkChannel) = inner.write(data, channel)
        override suspend fun read(channel: LinkChannel): ByteArray = inner.read(channel)
        override suspend fun readRssi(): Int? = inner.readRssi()
    }

    /** Keeps the optional serial capability visible to drivers such as GQ GMC. */
    private class ObservingSerialTransport(
        inner: DetectorTransport,
        onEvent: (TransportEvent) -> Unit,
    ) : ObservingTransport(inner, onEvent), SerialPortConfigurable {
        override suspend fun configureSerial(
            baud: Int,
            dataBits: Int,
            parity: Parity,
            stopBits: Int,
        ) {
            val serial = inner as? SerialPortConfigurable
                ?: throw UnsupportedOperationException("transport does not support serial configuration")
            serial.configureSerial(baud, dataBits, parity, stopBits)
        }

        override suspend fun flushInput() {
            (inner as? SerialPortConfigurable)?.flushInput()
        }
    }

    private fun linkKindOf(link: LinkProfile?): LinkKind = when (link) {
        is LinkProfile.BleGatt -> LinkKind.BLE
        is LinkProfile.UsbSerial, is LinkProfile.UsbBulk -> LinkKind.USB
        is LinkProfile.BtSpp -> LinkKind.SPP
        is LinkProfile.Tcp, is LinkProfile.HttpPoll -> LinkKind.LAN
        is LinkProfile.AudioInput -> LinkKind.AUDIO
        null -> LinkKind.BLE
    }

    private suspend fun runLoop(target: Target, gen: Int) {
        var backoffMs = 1_000L
        var attempt = 0
        var directFailures = 0
        var everConnected = false
        var activePolicy: LinkReconnectPolicy = reconnectPolicyFor(target, null)
        while (currentCoroutineContext().isActive) {
            if (activePolicy is LinkReconnectPolicy.LanPauseOnLoss && !_state.value.networkAvailable) {
                // Do not open another socket while the network is down. The availability callback
                // kicks this wait when connectivity returns.
                waitOrKick(NETWORK_OFF_RECHECK_MS)
                continue
            }
            if (target is Target.Audio && !_state.value.audioAttached) {
                // Audio adapters have their own attach/kick path; do not retry a missing input.
                waitOrKick(AUDIO_WAIT_RECHECK_MS)
                continue
            }
            attempt++
            var gatt: GattTransport? = null
            var openable: OpenableTransport? = null
            var spp: BtSppTransport? = null
            var managed: ManagedLink? = null
            var c: DetectorConnection? = null
            var handshakeDone = false
            var unsupportedFirmware = false
            var mtuTooSmall = false
            var poweredOff = false
            // The detector may be mute on a link the radio still holds: this app gave up on it, the stack did not report
            // a drop (see GattTransport.closeAndAwaitDisconnect). Not for a session the user stops or switches.
            var linkMaybeMute = false
            var terminalEvent: TransportEvent? = null
            var activeLink: LinkProfile? = null
            var usbPermissionDenied = false
            val useAuto = target is Target.Ble && directFailures >= DIRECT_FAILURES_BEFORE_AUTOCONNECT
            activePolicy = reconnectPolicyFor(target, null)
            try {
                updateIf(gen) {
                    it.copy(
                        link = if (!everConnected && attempt == 1) LinkState.CONNECTING else LinkState.RECONNECTING,
                        attempt = attempt, autoConnect = useAuto,
                    )
                }
                val registeredDriver = drivers.byId(target.driverId)
                    ?: throw DetectorStateException("unknown detector driver '${target.driverId}'")
                val driver = when (target) {
                    is Target.Spp -> if (registeredDriver is LineGeigerDriver) {
                        val config = target.configJson?.let { raw -> LineGeigerConfig.decodeConfigJson(raw) } ?: registeredDriver.config
                        LineGeigerDriver(config, target.configId, target.configDisplayName)
                    } else registeredDriver
                    is Target.Ble -> if (registeredDriver is LineGeigerDriver) {
                        val config = target.configJson?.let { raw -> LineGeigerConfig.decodeConfigJson(raw) } ?: registeredDriver.config
                        LineGeigerDriver(config, target.configId, target.configDisplayName)
                    } else registeredDriver
                    is Target.Lan -> if (registeredDriver is GenericJsonHttpDriver) {
                        val config = target.configJson?.let(GenericJsonHttpConfig::parseOrNull) ?: registeredDriver.config
                        val url = target.url ?: config.url
                        GenericJsonHttpDriver(config.copy(url = url), target.configDisplayName ?: registeredDriver.configDisplayName)
                    } else registeredDriver
                    else -> registeredDriver
                }
                val handle = transportFor(target, driver, useAuto, attempt, gen)
                val rawTransport = handle.transport
                gatt = handle.gatt
                spp = handle.spp
                managed = handle.managed
                openable = rawTransport as? OpenableTransport
                val g = gatt
                activeLink = rawTransport.link
                activePolicy = reconnectPolicyFor(target, activeLink)
                val activeTransportKind = if (target.isSimulated) TransportKind.SIMULATOR else linkKindOf(activeLink)
                updateIf(gen) { it.copy(transport = activeTransportKind) }
                val onTransportEvent: (TransportEvent) -> Unit = { ev ->
                    when (ev) {
                        is TransportEvent.PermissionLost,
                        is TransportEvent.Detached,
                        is TransportEvent.BlockedWhileLocked,
                        -> terminalEvent = ev
                        else -> Unit
                    }
                }
                // AudioInputDriver requires the concrete AudioInputTransport. Add a second listener
                // instead of hiding that type behind the generic decorator; serial wrappers retain
                // SerialPortConfigurable for baud probing.
                val transport = when (rawTransport) {
                    is AudioInputTransport -> rawTransport.also { it.addLinkListener(onTransportEvent) }
                    is SerialPortConfigurable -> ObservingSerialTransport(rawTransport, onTransportEvent)
                    else -> ObservingTransport(rawTransport, onTransportEvent)
                }
                // Before open(): the connection installs its inbound handler and link listener, so a push device's
                // first notification and a drop during setup both reach it.
                val env = DriverEnvironment(
                    detectorClock,
                    experimentalFeatures = experimentalFeatures,
                    log = { log(it) },
                    rawFrames = { capture(it) },
                )
                val conn = driver.create(transport, env)
                c = conn
                if (managed != null) {
                    try {
                        managed.open(scope, useAuto)
                    } catch (e: Exception) {
                        // Two failed direct connects → one background connect → two direct again …
                        if (managed.isGatt && e !is CancellationException && e !is MtuTooSmallException) {
                            directFailures = if (useAuto) 0 else directFailures + 1
                        }
                        throw e
                    }
                } else if (g != null) {
                    try {
                        g.open(timeoutMs = if (useAuto) AUTOCONNECT_TIMEOUT_MS else 20_000, autoConnect = useAuto)
                        val unneeded = g.unneededSystemBond
                        updateIf(gen) { if (it.unneededPairing != unneeded) it.copy(unneededPairing = unneeded) else it }
                    } catch (e: Exception) {
                        // Two failed direct connects → one background connect → two direct again …
                        if (e !is CancellationException && e !is MtuTooSmallException) {
                            directFailures = if (useAuto) 0 else directFailures + 1
                        }
                        throw e
                    }
                } else if (openable != null) {
                    openable.open()
                } else if (spp != null) {
                    spp.open(scope)
                }
                val hs = conn.handshake()
                handshakeDone = true
                val id = hs.identity
                log(
                    "connected: ${id.model} ${id.serial} fw ${id.applicationFirmware?.version ?: "?"}" +
                        (id.applicationFirmware?.build?.let { " ($it)" } ?: "") +
                        (id.extra["layouts"]?.let { "; layouts: $it" } ?: "") + " [${driver.id}]",
                )
                connection = conn
                backoffMs = when (val p = activePolicy) {
                    is LinkReconnectPolicy.SppBackoff -> p.minBackoffMs
                    is LinkReconnectPolicy.BleCdm -> p.minBackoffMs
                    is LinkReconnectPolicy.LanPauseOnLoss -> p.minBackoffMs
                    is LinkReconnectPolicy.AudioBackoff -> p.minBackoffMs
                    is LinkReconnectPolicy.Simulator -> p.minBackoffMs
                    LinkReconnectPolicy.UsbAttachWait -> 1_000L
                }
                directFailures = 0
                val reconnected = everConnected
                everConnected = true
                // Backfill is accepted only for the gap this reconnect closes, and only from the same detector.
                val prevSerial = _state.value.handshake?.identity?.serial
                val gapStart = lastSampleElapsed
                backfillWindow = if (reconnected && gapStart != null && prevSerial == hs.identity.serial) {
                    (gapStart + 1) until clock.elapsedMs()
                } else {
                    null
                }
                backfillAccepted = 0
                backfillRejected = 0
                lastBackfillElapsed = null
                updateIf(gen) {
                    it.copy(
                        link = LinkState.CONNECTED, handshake = hs, lastError = null, problem = null,
                        reconnects = if (reconnected) it.reconnects + 1 else it.reconnects,
                        attempt = 0, autoConnect = false,
                    )
                }
                attempt = 0
                lastConnectedElapsed = clock.elapsedMs()
                linkLostElapsed?.let { lost ->
                    log("reconnected ${secs(lastConnectedElapsed - lost)} s after the link was lost")
                    linkLostElapsed = null
                }
                // A kick that arrived while connecting (CDM presence, Bluetooth on) is spent: it must not cut short the
                // backoff after a later link loss.
                wake.tryReceive()
                emit(gen, DeviceUpdate.Connected(hs, reconnected))
                acquire(conn, hs, gen)
            } catch (e: Throwable) {
                // withTimeout & co. throw CancellationException subclasses: only a real cancel ends the loop.
                if (e is CancellationException && !currentCoroutineContext().isActive) throw e
                if (handshakeDone && (e is ShutDown || shutdownExpected(gen))) {
                    // Turned off from the app: the end of the link is the expected outcome, not a link loss.
                    val ack = (e as? ShutDown)?.acknowledged
                    log("detector switched off from the app${ack?.let { " (acknowledged: $it)" } ?: ""}: session ended, not reconnecting")
                    updateIf(gen) { it.copy(link = LinkState.DISCONNECTED, lastError = null, problem = null, poweredOff = true) }
                    emit(gen, DeviceUpdate.PoweredOff(ack))
                    poweredOff = true
                } else {
                    unsupportedFirmware = e is UnsupportedFirmwareException
                    mtuTooSmall = e is MtuTooSmallException
                    linkMaybeMute = linkMaybeMute(e)
                    if (linkMaybeMute) gatt?.logContextBeforeStall()
                    val msg = if (unsupportedFirmware) "unsupported firmware: ${e.message} — update the detector with its vendor's app" else e.message
                    if (e !is BluetoothOffException) log("link error: ${e.javaClass.simpleName}: $msg")
                    val problem = when (val ev = terminalEvent) {
                        is TransportEvent.PermissionLost -> LinkProblem.PermissionDenied(linkKindOf(activeLink), ev.reason)
                        is TransportEvent.BlockedWhileLocked -> LinkProblem.UnlockRequired(ev.reason)
                        is TransportEvent.Detached -> LinkProblem.Detached(ev.reason)
                        else -> when {
                            e is MtuTooSmallException -> LinkProblem.MtuTooSmall(e.profileName, e.required, e.actual)
                            e is UsbBlockedWhileLockedException -> LinkProblem.UnlockRequired(e.message ?: "Unlock phone to reconnect USB")
                            e is UsbPermissionDeniedException -> LinkProblem.PermissionDenied(LinkKind.USB, e.message ?: "USB permission denied")
                            e is UsbDetachedException -> LinkProblem.Detached(e.message ?: "USB device detached")
                            target is Target.Audio && context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ->
                                LinkProblem.PermissionDenied(LinkKind.AUDIO, e.message ?: "Microphone permission required")
                            activePolicy is LinkReconnectPolicy.LanPauseOnLoss && !_state.value.networkAvailable -> LinkProblem.NetworkUnavailable
                            else -> null
                        }
                    }
                    if (target is Target.Usb && (e is UsbPermissionDeniedException || terminalEvent is TransportEvent.PermissionLost)) {
                        usbPermissionDenied = true
                    }
                    updateIf(gen) { it.copy(lastError = msg, link = LinkState.RECONNECTING, problem = problem) }
                    if (handshakeDone) {
                        logBackfillOnce()
                        val now = clock.elapsedMs()
                        val lastData = _state.value.lastDataElapsed.takeIf { it > 0 }
                        // Which side ended it: a transport drop (status code logged by the transport just before), or
                        // this app (watchdog "no data … forcing reconnect", repeated poll failures, stream end).
                        log(
                            "link lost after ${secs(now - lastConnectedElapsed)} s connected" +
                                (lastData?.let { "; last reading ${secs(now - it)} s ago" } ?: "; no reading yet") +
                                " (" + when (e) {
                                    is DetectorLinkLostException -> "the link dropped"
                                    is DetectorTimeoutException -> "ended by this app: no data / no reply"
                                    else -> "ended by this app after driver errors"
                                } + ")",
                        )
                        if (linkLostElapsed == null) linkLostElapsed = now
                        emit(gen, DeviceUpdate.LinkLost(e.message))
                    }
                }
            } finally {
                if (connection === c) connection = null
                c?.let { conn -> withContext(NonCancellable) { runCatching { conn.close() } } }
                runCatching { openable?.close() }
                // Wait for the link to be really down before the next attempt connects (see closeAndAwaitDisconnect).
                // Only its GATT close is uninterruptible; the radio-link wait aborts at once when the session is stopped,
                // restarted or switched (the job is cancelled), so a quick restart is not held up by it.
                gatt?.let { g -> g.closeAndAwaitDisconnect(awaitRadioLink = linkMaybeMute) }
                spp?.close()
                managed?.close()
            }
            if (poweredOff) return
            when {
                !_state.value.bluetoothOn && (target is Target.Ble || target is Target.Spp) ->
                    // Nothing to do until Bluetooth comes back; the state receiver kicks us.
                    waitOrKick(BT_OFF_RECHECK_MS)
                activePolicy is LinkReconnectPolicy.LanPauseOnLoss && !_state.value.networkAvailable ->
                    // Pause reconnect loop while Wi-Fi/LAN is lost; NetworkCallback kicks us when back.
                    waitOrKick(NETWORK_OFF_RECHECK_MS)
                target is Target.Audio &&
                    (!_state.value.audioAttached || terminalEvent is TransportEvent.Detached ||
                        terminalEvent is TransportEvent.BlockedWhileLocked ||
                        terminalEvent is TransportEvent.PermissionLost) ->
                    // Audio adapters have their own attach/kick path; never wait on USB serial state.
                    waitOrKick(AUDIO_WAIT_RECHECK_MS)
                usbPermissionDenied ->
                    // USB permission was denied for this device: re-requesting on a timer would pop the
                    // system dialog again and again. Suspend until a kick — a fresh attach (replug) or
                    // the user's "Reconnect" tap — and retry the connection exactly once.
                    wake.receive()
                // A USB detector that is still attached (handshake timeout, forced reconnect) retries on the normal
                // backoff below instead of sleeping for a minute.
                (activePolicy is LinkReconnectPolicy.UsbAttachWait && !_state.value.usbAttached) ||
                    (target !is Target.Audio &&
                        (terminalEvent is TransportEvent.Detached ||
                            terminalEvent is TransportEvent.BlockedWhileLocked ||
                            terminalEvent is TransportEvent.PermissionLost)) ->
                    // No backoff loop for USB detach / locked phone / revoked permission: wait for attach/unlock/user kick.
                    waitOrKick(USB_WAIT_RECHECK_MS)
                // Retrying fast cannot help; the user updates the detector (and taps reconnect / it reappears).
                unsupportedFirmware -> waitOrKick(UNSUPPORTED_FIRMWARE_RECHECK_MS)
                // Neither can it here: this phone's stack won't negotiate the MTU the detector needs.
                mtuTooSmall -> waitOrKick(UNSUPPORTED_FIRMWARE_RECHECK_MS)
                else -> {
                    val (minB, maxB) = when (val p = activePolicy) {
                        is LinkReconnectPolicy.SppBackoff -> p.minBackoffMs to p.maxBackoffMs
                        is LinkReconnectPolicy.BleCdm -> p.minBackoffMs to p.maxBackoffMs
                        is LinkReconnectPolicy.LanPauseOnLoss -> p.minBackoffMs to p.maxBackoffMs
                        is LinkReconnectPolicy.AudioBackoff -> p.minBackoffMs to p.maxBackoffMs
                        is LinkReconnectPolicy.Simulator -> p.minBackoffMs to p.maxBackoffMs
                        LinkReconnectPolicy.UsbAttachWait -> 1_000L to 15_000L
                    }
                    val delayMs = backoffMs.coerceIn(minB, maxB)
                    waitOrKick(delayMs)
                    backoffMs = (delayMs * 2).coerceAtMost(maxB)
                }
            }
        }
    }

    @Volatile private var lastConnectedElapsed = 0L
    /** When an established link was lost and not yet re-established (for the "reconnected after" log line). */
    @Volatile private var linkLostElapsed: Long? = null

    /** Without accepted readings for this long on a working link, reconnect (push devices may report only every few s). */
    private fun forceReconnectMs(hs: HandshakeResult) = maxOf(FORCE_RECONNECT_MS, 10 * hs.capabilities.nominalReadingIntervalMs)

    /** Collects the driver's events until the link fails, alongside the forced-reconnect watchdog. */
    private suspend fun acquire(conn: DetectorConnection, hs: HandshakeResult, gen: Int): Unit = coroutineScope {
        val limit = forceReconnectMs(hs)
        val watchdog = launch {
            while (isActive) {
                delay(WATCHDOG_TICK_MS)
                val now = clock.elapsedMs()
                // Readings arrive but none is usable, or nothing arrives at all (device stuck, filter wedged): reconnect.
                val lastData = maxOf(_state.value.lastDataElapsed, lastConnectedElapsed)
                // A power-off is under way: silence is expected, the stream end decides.
                if (shutdownExpected(gen)) continue
                if (now - lastData - pausedMsSince(lastData, now) > limit) {
                    throw DetectorTimeoutException("no data for ${(now - lastData) / 1000} s, forcing reconnect")
                }
            }
        }
        try {
            var off: DetectorEvent.PoweredOffByUser? = null
            conn.events().collect {
                if (it is DetectorEvent.PoweredOffByUser) off = it
                onEvent(it, hs, gen)
            }
            // A stream ends normally only after a power-off. Without one (and not armed) it is a driver/link
            // problem: reconnect as before, never a silent stop of the survey.
            if (off != null || shutdownExpected(gen)) throw ShutDown(off?.acknowledged)
            throw DetectorTimeoutException("event stream ended")
        } finally {
            watchdog.cancel()
        }
    }

    private fun countOf(e: DetectorEvent) = e.javaClass.simpleName

    private fun onEvent(e: DetectorEvent, hs: HandshakeResult, gen: Int) {
        val key = countOf(e)
        when (e) {
            is DetectorEvent.Reading -> onReading(e, hs, gen, key)
            is DetectorEvent.Status -> updateIf(gen) { s ->
                s.copy(
                    batteryPct = e.batteryPct?.coerceIn(0, 100) ?: s.batteryPct,
                    charging = e.charging ?: s.charging,
                    temperatureC = e.temperatureC ?: s.temperatureC,
                    deviceDoseMicroSv = e.accumulatedDoseMicroSv ?: s.deviceDoseMicroSv,
                    recordCounts = s.recordCounts.inc(key),
                )
            }
            is DetectorEvent.DeviceAlarm, is DetectorEvent.DeviceNotice -> {
                updateIf(gen) { it.copy(recordCounts = it.recordCounts.inc(key)) }
                emit(gen, DeviceUpdate.DeviceEvents(listOf(e), e.wallMs))
                log(
                    when (e) {
                        is DetectorEvent.DeviceAlarm -> "device alarm ${e.kind} level ${e.level} (code ${e.vendorCode}) ${e.value ?: ""}"
                        is DetectorEvent.DeviceNotice -> "device event ${e.kind} (code ${e.vendorCode})${e.text?.let { " $it" } ?: ""}"
                        else -> ""
                    },
                )
            }
            is DetectorEvent.LinkDiagnostic -> {
                updateIf(gen) {
                    it.copy(
                        recordCounts = it.recordCounts.inc(key),
                        incompleteBuffers = it.incompleteBuffers + if (e.kind == LinkDiagnosticKind.INCOMPLETE_BUFFER) 1 else 0,
                    )
                }
                log("link: ${e.kind.name.lowercase()}: ${e.message}")
            }
            is DetectorEvent.Pulses -> updateIf(gen) { it.copy(recordCounts = it.recordCounts.inc(key)) }
            is DetectorEvent.PoweredOffByUser -> log("detector switched off from the app (acknowledged: ${e.acknowledged})")
        }
    }

    /** Window (elapsed ms) the current connection's backfilled readings must fall into; null = accept none. */
    @Volatile private var backfillWindow: LongRange? = null
    @Volatile private var backfillAccepted = 0
    @Volatile private var backfillRejected = 0

    private fun onBackfilled(r: DetectorEvent.Reading, hs: HandshakeResult, gen: Int) {
        val window = backfillWindow
        val sample = toSample(r, hs, null)
        val last = lastBackfillElapsed
        if (window == null || sample == null || sample.elapsedMs !in window || (last != null && sample.elapsedMs <= last)) {
            backfillRejected++
            return
        }
        lastBackfillElapsed = sample.elapsedMs
        backfillAccepted++
        emit(gen, DeviceUpdate.Backfill(listOf(sample), doseRateDerived = Capability.DOSE_RATE !in hs.capabilities))
    }

    /** Newest backfilled sample delivered for the current window (de-duplication). */
    @Volatile private var lastBackfillElapsed: Long? = null

    private fun logBackfillOnce() {
        if (backfillAccepted == 0 && backfillRejected == 0) return
        val w = backfillWindow
        log(
            if (backfillAccepted == 0) {
                "detector history not used: $backfillRejected replayed reading(s), none inside a link gap of this survey"
            } else {
                "backfilled $backfillAccepted reading(s) the detector kept during the ${w?.let { secs(it.last - it.first) } ?: "?"} s gap" +
                    if (backfillRejected > 0) " ($backfillRejected outside the gap or duplicates, not used)" else ""
            },
        )
        backfillAccepted = 0
        backfillRejected = 0
    }

    private fun onReading(r: DetectorEvent.Reading, hs: HandshakeResult, gen: Int, key: String) {
        if (r.backfilled) {
            onBackfilled(r, hs, gen)
            return
        }
        logBackfillOnce()
        val sample = toSample(r, hs, lastSampleElapsed)
        val nowElapsed = clock.elapsedMs()
        if (sample != null) lastSampleElapsed = sample.elapsedMs
        // Only a usable count rate is fresh data. Readings without one keep arriving from a wedged detector or a
        // decoder mismatch: counting them would hold off NO_DATA and the forced reconnect.
        val fresh = sample != null
        val wasNoData = fresh && _state.value.link == LinkState.NO_DATA
        if (wasNoData && gen == generation) {
            val since = maxOf(_state.value.lastDataElapsed, lastConnectedElapsed)
            log("data resumed after ${secs(nowElapsed - since)} s without a reading")
        }
        updateIf(gen) { s ->
            s.copy(
                lastDataElapsed = if (fresh) nowElapsed else s.lastDataElapsed,
                link = if (fresh) LinkState.CONNECTED else s.link,
                recordCounts = s.recordCounts.inc(key),
            )
        }
        // Before the sample, so the engine already knows the detector's fix when it records the sample.
        r.position?.let { p ->
            emit(gen, DeviceUpdate.DevicePosition(GeoFix(r.wallMs, nowElapsed, p.latitude, p.longitude, PositionChoice.accuracyOf(p.hdop), p.altitudeM), p.hdop))
        }
        if (sample != null) emit(gen, DeviceUpdate.Samples(listOf(sample), doseRateDerived = Capability.DOSE_RATE !in hs.capabilities))
    }

    /** Marks the link NO_DATA for display; the alarm itself is the engine's. */
    private suspend fun runWatchdog(gen: Int) {
        while (currentCoroutineContext().isActive && gen == generation) {
            delay(1_000)
            val now = clock.elapsedMs()
            var flaggedAge = -1L
            updateIf(gen) { s ->
                val since = maxOf(s.lastDataElapsed, s.armedElapsed, lastConnectedElapsed)
                val age = now - since - pausedMsSince(since, now)
                if (s.link == LinkState.CONNECTED && age > NO_DATA_MS && !shutdownExpected(gen)) {
                    flaggedAge = age
                    s.copy(link = LinkState.NO_DATA)
                } else {
                    s
                }
            }
            // The link itself is still up: this is the app's data watchdog, not a disconnect (logged so a short
            // "no data" flash can be told apart from a real link loss in an exported log).
            if (flaggedAge >= 0) log("no reading for ${secs(flaggedAge)} s on a connected link: showing NO DATA (link still up)")
        }
    }

    /** Raw frames from the driver ([DriverEnvironment.rawFrames]), for building decoder fixtures from real hardware. */
    private fun capture(frame: RawFrame) {
        val dir = captureDir ?: return
        if (!rawCapture) return
        if (frame.whole) {
            val name = "${frame.stream}-${frame.note.replace(Regex("[^A-Za-z0-9._-]"), "_")}.txt"
            scope.launch(Dispatchers.IO) { runCatching { dir.mkdirs(); File(dir, name).writeBytes(frame.bytes) } }
            return
        }
        val interesting = frame.note != "complete"
        if (capturedLines >= MAX_CAPTURES && !interesting) return
        if (capturedLines >= MAX_CAPTURES * 5) return
        capturedLines++
        val line = "${clock.wallMs()}\t${frame.note}\t${frame.bytes.toHex()}\n"
        scope.launch(Dispatchers.IO) {
            runCatching { dir.mkdirs(); File(dir, "${frame.stream}-${LocalDate.now()}.log").appendText(line) }
        }
    }

    private class BluetoothOffException : DetectorException("Bluetooth is off")
    private class UsbBlockedWhileLockedException(message: String) : DetectorException(message)
    private class UsbPermissionDeniedException(message: String) : DetectorException(message)
    private class UsbDetachedException(message: String) : DetectorException(message)

    companion object {
        private const val TAG = "FieldTick"

        /**
         * The logcat copy of a session-log line. Release builds scrub it: the lines name the detector (a RadiaCode's
         * Bluetooth name is its serial), its Bluetooth address and LAN host or URL, and logcat ends up in system bug
         * reports. Debuggable builds keep the line whole. The in-app log (Diagnostics, bug-report ZIP) is not affected;
         * the ZIP redacts it itself.
         */
        internal fun logcatLine(msg: String, debuggable: Boolean): String =
            if (debuggable) msg else app.fieldtick.model.crash.CrashScrubber.text(msg)

        const val NO_DATA_MS = 5_000L
        /** Without accepted readings for this long on a "working" link, reconnect (at least; see [forceReconnectMs]). */
        const val FORCE_RECONNECT_MS = 20_000L
        const val WATCHDOG_TICK_MS = 500L
        const val DIRECT_FAILURES_BEFORE_AUTOCONNECT = 2
        const val AUTOCONNECT_TIMEOUT_MS = 45_000L
        const val BT_OFF_RECHECK_MS = 30_000L
        const val NETWORK_OFF_RECHECK_MS = 30_000L
        const val USB_WAIT_RECHECK_MS = 60_000L
        const val AUDIO_WAIT_RECHECK_MS = 60_000L
        const val UNSUPPORTED_FIRMWARE_RECHECK_MS = 60_000L
        /**
         * A bulk command never pauses the watchdogs for longer than this (running or completed — capping only the
         * running ones would let a slow read that finally succeeds retroactively un-raise a no-data alarm).
         */
        const val BULK_MAX_MS = 10_000L
        const val MAX_CAPTURES = 400
        private val TIME = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault())

        /** Milliseconds as seconds with one decimal, locale-independent (log lines). */
        private fun secs(ms: Long): String = "%.1f".format(java.util.Locale.ROOT, ms / 1000.0)

        private fun Map<String, Int>.inc(key: String): Map<String, Int> = toMutableMap().also { it[key] = (it[key] ?: 0) + 1 }

        private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

        /**
         * A driver reading as a [Sample], or null when it has no usable count rate. Fields the detector doesn't
         * provide are derived, never invented when it does provide them:
         * - dose rate: with [Capability.DOSE_RATE] a missing value stays unknown (NaN, the alarm rules freeze);
         *   without it, cps / Cs-137 sensitivity (flagged as derived by the caller);
         * - relative errors: with [Capability.DEVICE_UNCERTAINTY] missing = NaN; without it the Poisson estimate
         *   `100 / √N` from the interval counts, else from cps × the interval (100 % when nothing was counted).
         * Elapsed times are kept strictly increasing after [prevElapsed] (across reconnects too).
         */
        internal fun toSample(r: DetectorEvent.Reading, hs: HandshakeResult, prevElapsed: Long?): Sample? {
            val cps = r.cps?.takeIf { it.isFinite() && it >= 0.0 } ?: return null
            val caps = hs.capabilities
            val windowS = ((r.intervalMs ?: caps.nominalReadingIntervalMs).coerceAtLeast(1)) / 1000.0
            val poisson = run {
                val n = r.counts?.toDouble() ?: (cps * windowS)
                if (n > 0) 100.0 / sqrt(n) else 100.0
            }
            val deviceErrors = Capability.DEVICE_UNCERTAINTY in caps
            val cpsErr = r.cpsErrPct?.takeIf { it.isFinite() && it >= 0 } ?: if (deviceErrors) Double.NaN else poisson
            val (dose, doseErr) = if (Capability.DOSE_RATE in caps) {
                (r.doseRateMicroSvH?.takeIf { it.isFinite() && it >= 0 } ?: Double.NaN) to
                    (r.doseRateErrPct?.takeIf { it.isFinite() && it >= 0 } ?: if (deviceErrors) Double.NaN else poisson)
            } else {
                cps / hs.profile.cpsPerMicroSvH to cpsErr
            }
            val elapsed = if (prevElapsed != null && r.elapsedMs <= prevElapsed) prevElapsed + 1 else r.elapsedMs
            return Sample(
                elapsedMs = elapsed, wallMs = r.wallMs - (r.elapsedMs - elapsed),
                cps = cps, cpsErrPct = cpsErr, doseRateMicroSvH = dose, doseRateErrPct = doseErr,
            )
        }
    }
}

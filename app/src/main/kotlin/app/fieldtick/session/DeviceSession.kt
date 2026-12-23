package app.fieldtick.session

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import app.fieldtick.ble.GattTransport
import app.fieldtick.engine.SurveyClock
import app.fieldtick.engine.SystemSurveyClock
import app.fieldtick.model.LinkState
import app.fieldtick.model.Sample
import app.fieldtick.protocol.DataRecord
import app.fieldtick.protocol.DeviceEventCode
import app.fieldtick.protocol.DeviceIdentity
import app.fieldtick.protocol.ProtocolException
import app.fieldtick.protocol.RadiacodeClient
import app.fieldtick.protocol.RadiacodeTransport
import app.fieldtick.protocol.Units
import app.fieldtick.protocol.sim.SimulatedRadiacode
import app.fieldtick.protocol.toHex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

sealed interface Target {
    data class Ble(val address: String, val name: String) : Target
    data object Simulator : Target
}

/** Link + device telemetry of the current connection target. Readings flow through [DeviceUpdate]s. */
data class SessionState(
    val target: Target? = null,
    val link: LinkState = LinkState.DISCONNECTED,
    val identity: DeviceIdentity? = null,
    val configSource: String? = null,
    /** Monotonic time of the last fresh real-time record (0 = none yet this session). */
    val lastDataElapsed: Long = 0,
    /** When the current session was started (the watchdog ages against this until data arrives). */
    val armedElapsed: Long = 0,
    val batteryPct: Int = -1,
    /** From device CHARGE_START / CHARGE_STOP events; null = unknown. */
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
    val lastError: String? = null,
    val recordCounts: Map<String, Int> = emptyMap(),
    val incompleteBuffers: Int = 0,
)

/** What the session produces, delivered in order on the polling coroutine via [DeviceSession.sink]. */
sealed interface DeviceUpdate {
    /** Handshake completed. [reconnect] is false for the first connection of a session. */
    data class Connected(val identity: DeviceIdentity, val reconnect: Boolean) : DeviceUpdate

    /** Real-time readings, oldest first, with strictly increasing receive times. */
    data class Samples(val samples: List<Sample>) : DeviceUpdate

    /** The detector's own events (alarms, charging, dose reset …) of one poll. */
    data class Events(val events: List<DataRecord.Event>, val wallMs: Long) : DeviceUpdate

    /** The link dropped (the session keeps reconnecting until stopped). */
    data class LinkLost(val reason: String?) : DeviceUpdate
}

/**
 * Owns the connection to one detector: connect → handshake → poll DATA_BUF every 500 ms, reconnecting
 * with backoff until [stop].
 *
 * Reliability features:
 * - backoff 1, 2, 4, 8 s capped at 15 s, cut short by [kick] (Bluetooth turned back on, the detector
 *   came into range per CompanionDeviceManager, user tap);
 * - after [DIRECT_FAILURES_BEFORE_AUTOCONNECT] failed direct connects the next attempt uses
 *   `autoConnect = true` (the stack keeps listening for the detector's advertisements);
 * - a data watchdog marks the link [LinkState.NO_DATA] after 5 s and forces a reconnect after
 *   [FORCE_RECONNECT_MS] without real-time records (a link that polls fine but delivers nothing).
 *
 * Alarms are not raised here: the engine's `AlarmEngine` owns the connection-lost alarm, aged from the
 * last delivered sample. Bulk commands ([call] with `bulk = true`) block polling; [pausedMsSince] lets
 * the engine exclude the time of *successful* bulk transfers from the no-data age (a failed one counts,
 * so a link that dies during a spectrum read still alarms on time).
 */
class DeviceSession(
    private val context: Context,
    private val scope: CoroutineScope,
    private val clock: SurveyClock = SystemSurveyClock,
    private val simulatorTransport: () -> RadiacodeTransport = { SimulatedRadiacode() },
    /**
     * Folder of the raw DATA_BUF captures (decoder fixtures); returning null disables them. Resolved lazily, first
     * on the IO dispatcher: `getExternalFilesDir` does disk I/O, and the session may be built on the main thread.
     */
    captureDir: () -> File? = { File(context.getExternalFilesDir(null) ?: context.filesDir, "captures") },
    private val pollMs: Long = POLL_MS,
) {

    private val captureDir: File? by lazy(captureDir)

    private val _state = MutableStateFlow(SessionState())
    val state: StateFlow<SessionState> = _state.asStateFlow()

    /** Diagnostics log, kept separate so log lines don't recompose the live UI. */
    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = _log.asStateFlow()

    /** Receives readings and connection events. Called on the polling coroutine; must not block. */
    @Volatile var sink: ((DeviceUpdate) -> Unit)? = null

    private var job: Job? = null
    /** The last cancelled run; the next start waits for it so the old GATT is closed first. */
    private var lastJob: Job? = null
    @Volatile private var generation = 0
    @Volatile private var client: RadiacodeClient? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var lastSampleElapsed: Long? = null
    @Volatile private var capturedLines = 0

    private val bulkLock = Any()
    /** Start times of bulk commands in progress. */
    private val activeBulk = ArrayList<Long>()
    /** Completed, successful bulk intervals (most recent last). */
    private val pauses = ArrayDeque<LongArray>()

    /** True while a bulk command (spectrum, configuration) holds the link and polling is paused. */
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

    /** Write raw DATA_BUF frames to [captureDir] (Diagnostics → raw capture; on by default for Phase 0). */
    @Volatile var rawCapture: Boolean = true

    /** Folder of the raw captures (Diagnostics lists and shares them). */
    val capturesDir: File? get() = captureDir

    init {
        // Off the main thread: the session may be created lazily from UI code.
        // `this.`: the constructor parameter (the provider) shadows the property here. First access resolves it on IO.
        scope.launch(Dispatchers.IO) { runCatching { this@DeviceSession.captureDir?.mkdirs() } }
    }

    fun log(msg: String) {
        runCatching { android.util.Log.i(TAG, msg) }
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
        wake.tryReceive()
        _state.value = SessionState(target = target, link = LinkState.CONNECTING, armedElapsed = clock.elapsedMs())
        job = scope.launch {
            // The detector accepts one connection: make sure the previous GATT is fully closed first.
            // NonCancellable: if this run is itself replaced meanwhile, its successor still waits for the old GATT.
            withContext(NonCancellable) { previous?.cancelAndJoin() }
            launch { runWatchdog(gen) }
            runLoop(target, gen)
        }
    }

    @Synchronized
    fun stop() {
        generation++
        job?.cancel()
        lastJob = job ?: lastJob
        job = null
        client = null
        _state.update { it.copy(link = LinkState.DISCONNECTED) }
    }

    val isActive: Boolean get() = job?.isActive == true

    /** Skips the current reconnect backoff (Bluetooth back on, detector in range, user request). */
    fun kick() {
        wake.trySend(Unit)
    }

    /** Bluetooth adapter switched on/off (from the system broadcast). */
    fun onBluetoothStateChanged(on: Boolean) {
        _state.update { it.copy(bluetoothOn = on) }
        if (on) {
            log("Bluetooth on: reconnecting now")
            kick()
        } else {
            log("Bluetooth off")
            client?.abort("Bluetooth turned off")
        }
    }

    /**
     * Runs [block] against the live client in the caller's coroutine and returns its result.
     * Bulk commands pause polling (the client is serialised); the engine excludes that time from the
     * no-data watchdog. Throws [ProtocolException] when not connected or the command fails.
     */
    suspend fun <T> call(name: String, bulk: Boolean = false, block: suspend (RadiacodeClient) -> T): T {
        val c = client ?: throw ProtocolException("$name: not connected")
        val started = clock.elapsedMs()
        if (bulk) synchronized(bulkLock) { activeBulk += started }
        var ok = false
        try {
            val r = block(c)
            ok = true
            log("$name: ok")
            return r
        } catch (e: Exception) {
            if (e !is CancellationException) log("$name failed: ${e.message}")
            throw e
        } finally {
            if (bulk) synchronized(bulkLock) {
                activeBulk.remove(started)
                if (ok) {
                    pauses.addLast(longArrayOf(started, clock.elapsedMs()))
                    while (pauses.size > 32) pauses.removeFirst()
                }
            }
        }
    }

    /** Fire-and-forget variant of [call] (errors are logged). */
    fun withClient(name: String, bulk: Boolean = false, block: suspend (RadiacodeClient) -> Unit) {
        val parent = job ?: run { log("$name: not connected"); return }
        if (client == null) { log("$name: not connected"); return }
        CoroutineScope(scope.coroutineContext + parent).launch { runCatching { call(name, bulk, block) } }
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
    }

    private suspend fun waitOrKick(ms: Long) {
        withTimeoutOrNull(ms) { wake.receive() }
    }

    private suspend fun runLoop(target: Target, gen: Int) {
        var backoffMs = 1_000L
        var attempt = 0
        var directFailures = 0
        var everConnected = false
        while (currentCoroutineContext().isActive) {
            attempt++
            var gatt: GattTransport? = null
            var c: RadiacodeClient? = null
            var handshakeDone = false
            val useAuto = target is Target.Ble && directFailures >= DIRECT_FAILURES_BEFORE_AUTOCONNECT
            try {
                updateIf(gen) {
                    it.copy(
                        link = if (!everConnected && attempt == 1) LinkState.CONNECTING else LinkState.RECONNECTING,
                        attempt = attempt, autoConnect = useAuto,
                    )
                }
                when (target) {
                    is Target.Simulator -> c = RadiacodeClient(simulatorTransport()) { log(it) }
                    is Target.Ble -> {
                        if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                            throw ProtocolException("Bluetooth permission missing")
                        }
                        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
                            ?: throw ProtocolException("no Bluetooth adapter")
                        if (!adapter.isEnabled) {
                            updateIf(gen) { it.copy(bluetoothOn = false) }
                            throw BluetoothOffException()
                        }
                        updateIf(gen) { it.copy(bluetoothOn = true) }
                        log("connecting to ${target.name} (${target.address}), attempt $attempt${if (useAuto) " (background connect)" else ""}")
                        val g = GattTransport(context, adapter.getRemoteDevice(target.address)) { log(it) }
                        gatt = g
                        val cl = RadiacodeClient(g) { log(it) }
                        c = cl
                        // Fail the in-flight command immediately when the link drops.
                        CoroutineScope(currentCoroutineContext()).launch {
                            val st = g.disconnected.await()
                            cl.abort("GATT disconnected (status $st)")
                        }
                        try {
                            g.open(timeoutMs = if (useAuto) AUTOCONNECT_TIMEOUT_MS else 20_000, autoConnect = useAuto)
                        } catch (e: ProtocolException) {
                            // Two failed direct connects → one background connect → two direct again …
                            directFailures = if (useAuto) 0 else directFailures + 1
                            throw e
                        }
                    }
                }
                val id = c.handshake()
                handshakeDone = true
                log("connected: ${id.serial} fw ${id.firmware.display} (${id.firmware.build}); layouts: ${c.configSource}")
                saveConfig(id, c)
                client = c
                backoffMs = 1_000L
                directFailures = 0
                val reconnected = everConnected
                everConnected = true
                updateIf(gen) {
                    it.copy(
                        link = LinkState.CONNECTED, identity = id, configSource = c.configSource, lastError = null,
                        reconnects = if (reconnected) it.reconnects + 1 else it.reconnects,
                        attempt = 0, autoConnect = false,
                    )
                }
                attempt = 0
                lastConnectedElapsed = clock.elapsedMs()
                emit(gen, DeviceUpdate.Connected(id, reconnected))
                poll(c, gatt, gen)
            } catch (e: Throwable) {
                // withTimeout & co. throw CancellationException subclasses: only a real cancel ends the loop.
                if (e is CancellationException && !currentCoroutineContext().isActive) throw e
                if (e !is BluetoothOffException) log("link error: ${e.javaClass.simpleName}: ${e.message}")
                updateIf(gen) { it.copy(lastError = e.message, link = LinkState.RECONNECTING) }
                if (handshakeDone) emit(gen, DeviceUpdate.LinkLost(e.message))
            } finally {
                if (client === c) client = null
                gatt?.close()
            }
            if (!_state.value.bluetoothOn && target is Target.Ble) {
                // Nothing to do until Bluetooth comes back; the state receiver kicks us.
                waitOrKick(BT_OFF_RECHECK_MS)
            } else {
                waitOrKick(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(15_000L)
            }
        }
    }

    @Volatile private var lastConnectedElapsed = 0L

    private suspend fun poll(c: RadiacodeClient, gatt: GattTransport?, gen: Int) {
        var consecutiveFailures = 0
        while (currentCoroutineContext().isActive) {
            val started = clock.elapsedMs()
            if (gatt?.disconnected?.isCompleted == true) throw ProtocolException("link dropped")
            // Polls succeed but nothing arrives (device stuck, filter wedged): reconnect.
            val lastData = maxOf(_state.value.lastDataElapsed, lastConnectedElapsed)
            if (started - lastData - pausedMsSince(lastData, started) > FORCE_RECONNECT_MS) {
                throw ProtocolException("no data for ${(started - lastData) / 1000} s, forcing reconnect")
            }
            try {
                val raw = c.readDataBufRaw()
                val result = c.decodeDataBuf(raw)
                capture(raw, result.stopReason)
                apply(result.records, result.complete, gen)
                consecutiveFailures = 0
            } catch (e: ProtocolException) {
                consecutiveFailures++
                log("poll failed ($consecutiveFailures): ${e.message}")
                if (consecutiveFailures >= 3 || gatt?.disconnected?.isCompleted == true) throw e
            }
            val wait = (pollMs - (clock.elapsedMs() - started)).coerceAtLeast(50)
            if (gatt != null) {
                // Wake immediately if the link drops while we wait.
                withTimeoutOrNull(wait) { select<Unit> { gatt.disconnected.onAwait { } } }
            } else {
                delay(wait)
            }
        }
    }

    private fun apply(records: List<DataRecord>, complete: Boolean, gen: Int) {
        val nowWall = clock.wallMs()
        val nowElapsed = clock.elapsedMs()
        val events = records.filterIsInstance<DataRecord.Event>()
        val realTimes = records.filterIsInstance<DataRecord.RealTime>()
        val stamps = SampleSpreader.spread(realTimes.size, nowElapsed, nowWall, lastSampleElapsed, pollMs)
        val samples = realTimes.mapIndexed { i, rt ->
            Sample(
                elapsedMs = stamps[i].elapsedMs, wallMs = stamps[i].wallMs,
                cps = rt.countRate, cpsErrPct = rt.countRateErrPct,
                doseRateMicroSvH = Units.doseRateToMicroSvH(rt.doseRate), doseRateErrPct = rt.doseRateErrPct,
            )
        }
        if (samples.isNotEmpty()) lastSampleElapsed = samples.last().elapsedMs
        updateIf(gen) { s ->
            var battery = s.batteryPct
            var temp = s.temperatureC
            var dose = s.deviceDoseMicroSv
            var charging = s.charging
            val counts = s.recordCounts.toMutableMap()
            for (r in records) {
                val key = r.javaClass.simpleName + (if (r is DataRecord.Skipped) ":${r.eid}/${r.gid}" else "")
                counts[key] = (counts[key] ?: 0) + 1
                when (r) {
                    is DataRecord.Rare -> {
                        if (r.chargePct.isFinite()) battery = r.chargePct.toInt().coerceIn(0, 100)
                        if (r.temperatureC.isFinite()) temp = r.temperatureC
                        if (r.dose.isFinite()) dose = Units.doseToMicroSv(r.dose)
                    }
                    is DataRecord.Event -> when (r.kind) {
                        DeviceEventCode.CHARGE_START -> charging = true
                        DeviceEventCode.CHARGE_STOP -> charging = false
                        DeviceEventCode.DOSE_RESET -> dose = 0.0
                        else -> Unit
                    }
                    else -> Unit
                }
            }
            // Only a usable count rate is fresh data. Records with a NaN/negative rate keep arriving from a wedged
            // detector or a decoder mismatch: counting them would hold off NO_DATA and the forced reconnect.
            val fresh = samples.any { it.cps.isFinite() && it.cps >= 0.0 }
            s.copy(
                batteryPct = battery, temperatureC = temp, deviceDoseMicroSv = dose, charging = charging,
                lastDataElapsed = if (fresh) nowElapsed else s.lastDataElapsed,
                link = if (fresh) LinkState.CONNECTED else s.link,
                recordCounts = counts,
                incompleteBuffers = s.incompleteBuffers + if (complete) 0 else 1,
            )
        }
        if (samples.isNotEmpty()) emit(gen, DeviceUpdate.Samples(samples))
        if (events.isNotEmpty()) emit(gen, DeviceUpdate.Events(events, nowWall))
        // Log outside the state update (never nest updates).
        events.forEach { log("device event ${it.kind ?: it.code} mask=${it.channelMask} ${it.values}") }
    }

    /** Marks the link NO_DATA for display; the alarm itself is the engine's. */
    private suspend fun runWatchdog(gen: Int) {
        while (currentCoroutineContext().isActive && gen == generation) {
            delay(1_000)
            val now = clock.elapsedMs()
            updateIf(gen) { s ->
                val since = maxOf(s.lastDataElapsed, s.armedElapsed, lastConnectedElapsed)
                val age = now - since - pausedMsSince(since, now)
                if (s.link == LinkState.CONNECTED && age > NO_DATA_MS) s.copy(link = LinkState.NO_DATA) else s
            }
        }
    }

    /** Phase-0 capture of raw DATA_BUF frames, for building decoder fixtures from real hardware. */
    private fun capture(raw: ByteArray, stopReason: String) {
        val dir = captureDir ?: return
        if (!rawCapture) return
        val interesting = stopReason != "complete"
        if (capturedLines >= MAX_CAPTURES && !interesting) return
        if (capturedLines >= MAX_CAPTURES * 5) return
        capturedLines++
        val line = "${clock.wallMs()}\t$stopReason\t${raw.toHex()}\n"
        scope.launch(Dispatchers.IO) {
            runCatching { dir.mkdirs(); File(dir, "databuf-${LocalDate.now()}.log").appendText(line) }
        }
    }

    private fun saveConfig(id: DeviceIdentity, c: RadiacodeClient) {
        val dir = captureDir ?: return
        val cfg = c.config?.rawText ?: return
        if (c.configSource != "device") return
        scope.launch(Dispatchers.IO) {
            runCatching { File(dir, "config-${id.serial}-${id.firmware.display}.txt").writeText(cfg) }
        }
    }

    private class BluetoothOffException : ProtocolException("Bluetooth is off")

    companion object {
        private const val TAG = "FieldTick"
        const val POLL_MS = 500L
        const val NO_DATA_MS = 5_000L
        /** Without real-time records for this long on a "working" link, reconnect. */
        const val FORCE_RECONNECT_MS = 20_000L
        const val DIRECT_FAILURES_BEFORE_AUTOCONNECT = 2
        const val AUTOCONNECT_TIMEOUT_MS = 45_000L
        const val BT_OFF_RECHECK_MS = 30_000L
        /**
         * A bulk command never pauses the watchdogs for longer than this (running or completed — capping only the
         * running ones would let a slow read that finally succeeds retroactively un-raise a no-data alarm).
         */
        const val BULK_MAX_MS = 10_000L
        const val MAX_CAPTURES = 400
        private val TIME = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault())
    }
}

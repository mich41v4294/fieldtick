package app.fieldtick.session

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import app.fieldtick.ble.GattTransport
import app.fieldtick.protocol.DataRecord
import app.fieldtick.protocol.DeviceIdentity
import app.fieldtick.protocol.ProtocolException
import app.fieldtick.protocol.RadiacodeClient
import app.fieldtick.protocol.Units
import app.fieldtick.protocol.sim.SimulatedRadiacode
import app.fieldtick.protocol.toHex
import app.fieldtick.wearbridge.AlarmLevel
import app.fieldtick.wearbridge.LinkState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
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
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

sealed interface Target {
    data class Ble(val address: String, val name: String) : Target
    data object Simulator : Target
}

data class Reading(
    /** Wall-clock time, for display/recording only. */
    val receivedAtMs: Long,
    val cps: Double,
    val cpsErrPct: Double,
    val doseRateMicroSvH: Double,
    val doseRateErrPct: Double,
)

data class SessionState(
    val target: Target? = null,
    val link: LinkState = LinkState.DISCONNECTED,
    val identity: DeviceIdentity? = null,
    val configSource: String? = null,
    val reading: Reading? = null,
    /** Last ~5 minutes of readings at the device's ~2 Hz. */
    val history: List<Reading> = emptyList(),
    /** [SystemClock.elapsedRealtime] of the last fresh reading (0 = none yet). */
    val lastDataElapsed: Long = 0,
    /** When the current attempt/link started; the watchdog ages against this until data arrives. */
    val armedElapsed: Long = 0,
    val batteryPct: Int = -1,
    val temperatureC: Double? = null,
    val doseMicroSv: Double? = null,
    val alarm: AlarmLevel = AlarmLevel.NONE,
    val reconnects: Int = 0,
    val lastError: String? = null,
    val recordCounts: Map<String, Int> = emptyMap(),
    val incompleteBuffers: Int = 0,
)

/**
 * Owns the connection to one detector: connect → handshake → poll DATA_BUF every 500 ms,
 * reconnecting with backoff until [stop]. A watchdog raises NO_DATA after 5 s and a
 * CONNECTION_LOST alarm after 15 s without fresh readings — including when the first reading
 * never arrives — so a silent link never looks like "all clear".
 */
class DeviceSession(private val context: Context, private val scope: CoroutineScope) {

    private val _state = MutableStateFlow(SessionState())
    val state: StateFlow<SessionState> = _state.asStateFlow()

    /** Diagnostics log, kept separate so log lines don't recompose the live UI. */
    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = _log.asStateFlow()

    private var job: Job? = null
    /** The last cancelled run; the next start waits for it so the old GATT is closed first. */
    private var lastJob: Job? = null
    @Volatile private var generation = 0
    @Volatile private var client: RadiacodeClient? = null
    @Volatile private var userCommandUntil = 0L
    private val alarms = AlarmEvaluator()
    private val captureDir = File(context.getExternalFilesDir(null) ?: context.filesDir, "captures").apply { mkdirs() }
    @Volatile private var capturedLines = 0

    fun log(msg: String) {
        android.util.Log.i(TAG, msg)
        val line = "${LocalTime.now().format(TIME)} $msg"
        _log.update { (it + line).takeLast(300) }
    }

    @Synchronized
    fun start(target: Target) {
        val gen = ++generation
        val previous = job ?: lastJob
        job?.cancel()
        alarms.reset()
        _state.value = SessionState(target = target, link = LinkState.CONNECTING, armedElapsed = SystemClock.elapsedRealtime())
        job = scope.launch {
            // The detector accepts one connection: make sure the previous GATT is fully closed first.
            previous?.cancelAndJoin()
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
        _state.update { it.copy(link = LinkState.DISCONNECTED, alarm = AlarmLevel.NONE) }
    }

    val isActive: Boolean get() = job?.isActive == true

    /** Runs a user command against the live client. Bulk commands pause the no-data watchdog briefly. */
    fun withClient(name: String, bulk: Boolean = false, block: suspend (RadiacodeClient) -> Unit) {
        val c = client ?: run { log("$name: not connected"); return }
        val parent = job ?: return
        if (bulk) userCommandUntil = SystemClock.elapsedRealtime() + 35_000
        scope.launch(parent) {
            try {
                block(c); log("$name: ok")
            } catch (e: Exception) {
                if (e is CancellationException && !currentCoroutineContext().isActive) throw e
                log("$name failed: ${e.message}")
            } finally {
                if (bulk) userCommandUntil = 0
            }
        }
    }

    /** Updates state only if [gen] is still the current session (stale runs must not write). */
    private inline fun updateIf(gen: Int, crossinline f: (SessionState) -> SessionState) {
        _state.update { if (gen == generation) f(it) else it }
    }

    private suspend fun runLoop(target: Target, gen: Int) {
        var backoffMs = 1_000L
        var attempt = 0
        while (currentCoroutineContext().isActive) {
            attempt++
            var gatt: GattTransport? = null
            var c: RadiacodeClient? = null
            try {
                updateIf(gen) {
                    it.copy(
                        link = if (attempt == 1) LinkState.CONNECTING else LinkState.RECONNECTING,
                        armedElapsed = if (it.lastDataElapsed == 0L) it.armedElapsed else it.armedElapsed,
                    )
                }
                when (target) {
                    is Target.Simulator -> c = RadiacodeClient(SimulatedRadiacode()) { log(it) }
                    is Target.Ble -> {
                        if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                            throw ProtocolException("Bluetooth permission missing")
                        }
                        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
                            ?: throw ProtocolException("no Bluetooth adapter")
                        if (!adapter.isEnabled) throw ProtocolException("Bluetooth is off")
                        log("connecting to ${target.name} (${target.address}), attempt $attempt")
                        val g = GattTransport(context, adapter.getRemoteDevice(target.address)) { log(it) }
                        gatt = g
                        val cl = RadiacodeClient(g) { log(it) }
                        c = cl
                        // Fail the in-flight command immediately when the link drops.
                        scope.launch(currentCoroutineContext()[Job]!!) {
                            val st = g.disconnected.await()
                            cl.abort("GATT disconnected (status $st)")
                        }
                        g.open()
                    }
                }
                val id = c.handshake()
                log("connected: ${id.serial} fw ${id.firmware.display} (${id.firmware.build}); layouts: ${c.configSource}")
                saveConfig(id, c)
                client = c
                backoffMs = 1_000L
                val reconnected = attempt > 1
                updateIf(gen) {
                    it.copy(
                        link = LinkState.CONNECTED, identity = id, configSource = c.configSource, lastError = null,
                        reconnects = if (reconnected) it.reconnects + 1 else it.reconnects,
                        // Re-arm the watchdog from the moment the link is usable.
                        armedElapsed = SystemClock.elapsedRealtime(),
                    )
                }
                attempt = 0
                poll(c, gatt, gen)
            } catch (e: Throwable) {
                // withTimeout & co. throw CancellationException subclasses: only a real cancel ends the loop.
                if (e is CancellationException && !currentCoroutineContext().isActive) throw e
                log("link error: ${e.javaClass.simpleName}: ${e.message}")
                updateIf(gen) { it.copy(lastError = e.message, link = LinkState.RECONNECTING) }
            } finally {
                if (client === c) client = null
                gatt?.close()
            }
            delay(backoffMs)
            backoffMs = (backoffMs * 2).coerceAtMost(15_000L)
        }
    }

    private suspend fun poll(c: RadiacodeClient, gatt: GattTransport?, gen: Int) {
        var consecutiveFailures = 0
        while (currentCoroutineContext().isActive) {
            val started = SystemClock.elapsedRealtime()
            if (gatt?.disconnected?.isCompleted == true) throw ProtocolException("link dropped")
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
            val wait = (POLL_MS - (SystemClock.elapsedRealtime() - started)).coerceAtLeast(50)
            if (gatt != null) {
                // Wake immediately if the link drops while we wait.
                withTimeoutOrNull(wait) { select<Unit> { gatt.disconnected.onAwait { } } }
            } else {
                delay(wait)
            }
        }
    }

    private fun apply(records: List<DataRecord>, complete: Boolean, gen: Int) {
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val events = records.filterIsInstance<DataRecord.Event>()
        updateIf(gen) { s ->
            var reading = s.reading
            var history = s.history
            var battery = s.batteryPct
            var temp = s.temperatureC
            var dose = s.doseMicroSv
            val counts = s.recordCounts.toMutableMap()
            val realTimes = records.filterIsInstance<DataRecord.RealTime>()
            for (r in records) {
                val key = r.javaClass.simpleName + (if (r is DataRecord.Skipped) ":${r.eid}/${r.gid}" else "")
                counts[key] = (counts[key] ?: 0) + 1
                if (r is DataRecord.Rare) {
                    battery = r.chargePct.toInt()
                    temp = r.temperatureC
                    dose = Units.doseToMicroSv(r.dose)
                }
            }
            // A batch of buffered real-time records is spread over the poll interval so history keeps its shape.
            realTimes.forEachIndexed { i, rt ->
                val at = nowWall - (realTimes.size - 1 - i) * 500L
                val rd = Reading(at, rt.countRate, rt.countRateErrPct, Units.doseRateToMicroSvH(rt.doseRate), rt.doseRateErrPct)
                reading = rd
                history = (history + rd).takeLast(600)
            }
            val fresh = realTimes.isNotEmpty()
            s.copy(
                reading = reading, history = history, batteryPct = battery, temperatureC = temp, doseMicroSv = dose,
                lastDataElapsed = if (fresh) nowElapsed else s.lastDataElapsed,
                link = if (fresh) LinkState.CONNECTED else s.link,
                alarm = if (fresh) alarms.evaluate(reading!!.doseRateMicroSvH, nowElapsed) else s.alarm,
                recordCounts = counts,
                incompleteBuffers = s.incompleteBuffers + if (complete) 0 else 1,
            )
        }
        // Log outside the state update (never nest updates).
        events.forEach { log("device event ${it.kind ?: it.code} mask=${it.channelMask} ${it.values}") }
    }

    private suspend fun runWatchdog(gen: Int) {
        while (currentCoroutineContext().isActive && gen == generation) {
            delay(1_000)
            val now = SystemClock.elapsedRealtime()
            if (now < userCommandUntil) continue
            var raised = false
            updateIf(gen) { s ->
                if (s.link == LinkState.DISCONNECTED) return@updateIf s
                val since = maxOf(s.lastDataElapsed, s.armedElapsed)
                val age = now - since
                when {
                    age > CONNECTION_LOST_MS && s.alarm != AlarmLevel.CONNECTION_LOST -> {
                        raised = true
                        s.copy(alarm = AlarmLevel.CONNECTION_LOST, link = if (s.link == LinkState.CONNECTED) LinkState.NO_DATA else s.link)
                    }
                    age > NO_DATA_MS && s.link == LinkState.CONNECTED -> s.copy(link = LinkState.NO_DATA)
                    else -> s
                }
            }
            if (raised) log("watchdog: no fresh data → CONNECTION LOST")
        }
    }

    /** Phase-0 capture of raw DATA_BUF frames, for building decoder fixtures from real hardware. */
    private fun capture(raw: ByteArray, stopReason: String) {
        val interesting = stopReason != "complete"
        if (capturedLines >= MAX_CAPTURES && !interesting) return
        if (capturedLines >= MAX_CAPTURES * 5) return
        capturedLines++
        val line = "${System.currentTimeMillis()}\t$stopReason\t${raw.toHex()}\n"
        scope.launch(Dispatchers.IO) {
            runCatching { File(captureDir, "databuf-${LocalDate.now()}.log").appendText(line) }
        }
    }

    private fun saveConfig(id: DeviceIdentity, c: RadiacodeClient) {
        val cfg = c.config?.rawText ?: return
        if (c.configSource != "device") return
        scope.launch(Dispatchers.IO) {
            runCatching { File(captureDir, "config-${id.serial}-${id.firmware.display}.txt").writeText(cfg) }
        }
    }

    companion object {
        private const val TAG = "FieldTick"
        const val POLL_MS = 500L
        const val NO_DATA_MS = 5_000L
        const val CONNECTION_LOST_MS = 15_000L
        const val MAX_CAPTURES = 400
        private val TIME = DateTimeFormatter.ofPattern("HH:mm:ss")
    }
}

/**
 * Dose-rate alarm levels with hysteresis: a level is raised immediately, but only lowered once
 * the rate has stayed below 80 % of that level's threshold for [LOWER_AFTER_MS].
 * Phase-0 thresholds; becomes user-configurable with the alarm engine.
 */
class AlarmEvaluator(
    private val thresholds: List<Pair<AlarmLevel, Double>> = listOf(
        AlarmLevel.DANGER to 100.0, AlarmLevel.WARNING to 10.0, AlarmLevel.NOTICE to 1.0,
    ),
) {
    private var current = AlarmLevel.NONE
    private var belowSince = 0L

    fun reset() { current = AlarmLevel.NONE; belowSince = 0 }

    fun evaluate(uSvH: Double, nowElapsed: Long): AlarmLevel {
        val target = thresholds.firstOrNull { uSvH >= it.second }?.first ?: AlarmLevel.NONE
        if (current == AlarmLevel.CONNECTION_LOST) current = AlarmLevel.NONE
        if (target.ordinal >= current.ordinal) {
            current = target; belowSince = 0
            return current
        }
        val exit = (thresholds.firstOrNull { it.first == current }?.second ?: 0.0) * 0.8
        if (uSvH >= exit) { belowSince = 0; return current }
        if (belowSince == 0L) belowSince = nowElapsed
        if (nowElapsed - belowSince >= LOWER_AFTER_MS) { current = target; belowSince = 0 }
        return current
    }

    companion object { const val LOWER_AFTER_MS = 5_000L }
}

package app.fieldtick.group

import java.util.concurrent.atomic.AtomicLong

/** Per-transport counters for the debug power panel (GROUP_MODE.md 14.3). Durations in ms of wall-clock time since [GroupPowerStats.sinceMs]. */
data class TransportPowerStats(
    val bytesTx: Long = 0, val bytesRx: Long = 0, val framesTx: Long = 0, val framesRx: Long = 0,
    val linksOpened: Long = 0, val linkUpMs: Long = 0,
    /** `start()` calls and duty-mode changes: each one wakes the radio. */
    val wakeups: Long = 0,
    val modeMs: Map<DutyMode, Long> = emptyMap(), val currentMode: DutyMode = DutyMode.IDLE,
)

data class GroupPowerStats(
    val sinceMs: Long = 0,
    val transports: Map<TransportId, TransportPowerStats> = emptyMap(),
    val eventsIn: Long = 0, val eventsOut: Long = 0, val eventsPerSecond: Double = 0.0,
    val signs: Long = 0, val verifies: Long = 0, val aeadOps: Long = 0,
    val blobBytesIn: Long = 0, val blobBytesOut: Long = 0,
)

/** Mutable counters; every method is cheap and safe from any thread. */
internal class PowerCounters(private var startedMs: Long) {
    val signs = AtomicLong(); val verifies = AtomicLong(); val aeadOps = AtomicLong()
    val eventsIn = AtomicLong(); val eventsOut = AtomicLong()
    val blobIn = AtomicLong(); val blobOut = AtomicLong()

    private class T {
        var bytesTx = 0L; var bytesRx = 0L; var framesTx = 0L; var framesRx = 0L; var linksOpened = 0L; var linkUpMs = 0L; var wakeups = 0L
        val modeMs = HashMap<DutyMode, Long>(); var mode = DutyMode.IDLE; var modeSince = 0L; var openLinks = 0; var upSince = 0L
    }
    private val ts = java.util.concurrent.ConcurrentHashMap<TransportId, T>()
    private fun t(id: TransportId) = ts.getOrPut(id) { T() }

    @Synchronized fun tx(id: TransportId, bytes: Int) { val x = t(id); x.bytesTx += bytes; x.framesTx++ }
    @Synchronized fun rx(id: TransportId, bytes: Int) { val x = t(id); x.bytesRx += bytes; x.framesRx++ }
    @Synchronized fun linkUp(id: TransportId, now: Long) { val x = t(id); x.linksOpened++; if (x.openLinks++ == 0) x.upSince = now }
    @Synchronized fun linkDown(id: TransportId, now: Long) { val x = t(id); if (x.openLinks > 0 && --x.openLinks == 0) x.linkUpMs += now - x.upSince }

    /** Called whenever the core (re)starts a transport or changes its duty mode. */
    @Synchronized fun mode(id: TransportId, mode: DutyMode, now: Long, restart: Boolean) {
        val x = t(id)
        if (x.modeSince == 0L) x.modeSince = now
        x.modeMs.merge(x.mode, now - x.modeSince) { a, b -> a + b }
        x.modeSince = now
        if (restart || x.mode != mode) x.wakeups++
        x.mode = mode
    }

    private var lastEvents = 0L; private var lastAt = 0L; private var ema = 0.0

    @Synchronized fun snapshot(now: Long): GroupPowerStats {
        val dt = now - lastAt
        if (lastAt != 0L && dt > 0) {
            val inst = (eventsIn.get() + eventsOut.get() - lastEvents) * 1000.0 / dt
            val alpha = minOf(1.0, dt / 60_000.0)
            ema += alpha * (inst - ema)
        }
        lastAt = now; lastEvents = eventsIn.get() + eventsOut.get()
        return GroupPowerStats(
            startedMs,
            ts.mapValues { (_, x) ->
                TransportPowerStats(
                    x.bytesTx, x.bytesRx, x.framesTx, x.framesRx, x.linksOpened,
                    x.linkUpMs + if (x.openLinks > 0) now - x.upSince else 0L, x.wakeups,
                    x.modeMs + (x.mode to ((x.modeMs[x.mode] ?: 0L) + if (x.modeSince > 0) now - x.modeSince else 0L)), x.mode,
                )
            },
            eventsIn.get(), eventsOut.get(), ema, signs.get(), verifies.get(), aeadOps.get(), blobIn.get(), blobOut.get(),
        )
    }

    @Synchronized fun reset(now: Long) {
        startedMs = now
        signs.set(0); verifies.set(0); aeadOps.set(0); eventsIn.set(0); eventsOut.set(0); blobIn.set(0); blobOut.set(0)
        for (x in ts.values) { x.bytesTx = 0; x.bytesRx = 0; x.framesTx = 0; x.framesRx = 0; x.linksOpened = 0; x.linkUpMs = 0; x.wakeups = 0; x.modeMs.clear(); x.modeSince = now; x.upSince = now }
        lastEvents = 0; lastAt = 0; ema = 0.0
    }
}

/** Counts the expensive primitives, delegating everything. */
internal class CountingCrypto(private val d: GroupCrypto, private val c: PowerCounters) : GroupCrypto by d {
    override fun sign(data: ByteArray): ByteArray { c.signs.incrementAndGet(); return d.sign(data) }
    override fun verify(pub: ByteArray, data: ByteArray, sig: ByteArray): Boolean { c.verifies.incrementAndGet(); return d.verify(pub, data, sig) }
    override fun seal(key: ByteArray, nonce: ByteArray, aad: ByteArray, plain: ByteArray): ByteArray { c.aeadOps.incrementAndGet(); return d.seal(key, nonce, aad, plain) }
    override fun open(key: ByteArray, nonce: ByteArray, aad: ByteArray, cipher: ByteArray): ByteArray? { c.aeadOps.incrementAndGet(); return d.open(key, nonce, aad, cipher) }
}

package app.fieldtick.ui.group

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import app.fieldtick.model.UnitFormat
import java.util.Locale

/** Counters of one transport since the stats were reset (GROUP_MODE.md 14.3), as plain numbers for the developer panel. */
data class TransportPowerUi(
    val name: String,
    val bytesTx: Long = 0, val bytesRx: Long = 0,
    val framesTx: Long = 0, val framesRx: Long = 0,
    val linksOpened: Long = 0,
    /** Total time at least one link was up. */
    val linkUpMs: Long = 0,
    /** `start()` calls and duty-cycle transitions: each one wakes the radio. */
    val wakeups: Long = 0,
    /** Time spent per duty mode (FULL / BURST / DUTY / ALONE ...), milliseconds. */
    val modeMs: Map<String, Long> = emptyMap(),
)

data class GroupPowerUi(
    val sinceMs: Long = 0,
    val transports: List<TransportPowerUi> = emptyList(),
    val eventsIn: Long = 0, val eventsOut: Long = 0,
    val eventsPerSecond: Double = 0.0,
    val signs: Long = 0, val verifies: Long = 0, val aeadOps: Long = 0,
    val blobBytesIn: Long = 0, val blobBytesOut: Long = 0,
)

/** What the developer panel needs; `CoreGroupPower` adapts `GroupRepository.powerStats` / `resetPowerStats`. */
interface GroupPowerPort {
    val stats: Flow<GroupPowerUi?>
    fun reset()
}

object NoGroupPower : GroupPowerPort {
    override val stats: Flow<GroupPowerUi?> = flowOf(null)
    override fun reset() {}
}

/** Adapter over `GroupRepository.powerStats` (GROUP_MODE.md 14.3). */
class CoreGroupPower(private val core: () -> app.fieldtick.group.GroupRepository?) : GroupPowerPort {
    override val stats: Flow<GroupPowerUi?> = flow {
        val c = core() ?: return@flow emit(null)
        emitAll(c.powerStats.map { toUi(it) })
    }
    override fun reset() { core()?.resetPowerStats() }

    companion object {
        fun toUi(s: app.fieldtick.group.GroupPowerStats) = GroupPowerUi(
            sinceMs = s.sinceMs,
            transports = s.transports.map { (id, t) ->
                TransportPowerUi(
                    id.name, t.bytesTx, t.bytesRx, t.framesTx, t.framesRx, t.linksOpened, t.linkUpMs, t.wakeups,
                    t.modeMs.mapKeys { it.key.name },
                )
            },
            eventsIn = s.eventsIn, eventsOut = s.eventsOut, eventsPerSecond = s.eventsPerSecond,
            signs = s.signs, verifies = s.verifies, aeadOps = s.aeadOps, blobBytesIn = s.blobBytesIn, blobBytesOut = s.blobBytesOut,
        )
    }
}

/** Text of the panel, one line per fact, so it can also be copied into a test log. */
object GroupPowerFormat {
    fun bytes(n: Long): String = UnitFormat.bytes(n, Locale.ROOT)

    fun duration(ms: Long): String = UnitFormat.clock(ms)

    fun transportLines(t: TransportPowerUi): List<String> = buildList {
        add("${t.name}: tx ${bytes(t.bytesTx)} (${t.framesTx} frames), rx ${bytes(t.bytesRx)} (${t.framesRx} frames)")
        add("links ${t.linksOpened}, link up ${duration(t.linkUpMs)}, wakeups ${t.wakeups}")
        if (t.modeMs.isNotEmpty()) add("modes: " + t.modeMs.entries.joinToString(", ") { "${it.key} ${duration(it.value)}" })
    }

    fun totalsLine(s: GroupPowerUi): String = String.format(
        Locale.ROOT, "events in %d, out %d, %.2f/s; signs %d, verifies %d, AEAD %d; blobs in %s, out %s",
        s.eventsIn, s.eventsOut, s.eventsPerSecond, s.signs, s.verifies, s.aeadOps, bytes(s.blobBytesIn), bytes(s.blobBytesOut),
    )

    /** Everything as plain text (for "Copy"). */
    fun text(s: GroupPowerUi, nowMs: Long): String = buildList {
        add("Group power stats over ${duration((nowMs - s.sinceMs).coerceAtLeast(0))}")
        s.transports.forEach { addAll(transportLines(it)) }
        add(totalsLine(s))
    }.joinToString("\n")
}

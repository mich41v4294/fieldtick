package app.fieldtick.sessions.playback

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import app.fieldtick.model.AlarmLevel
import app.fieldtick.sessions.model.FindItem
import app.fieldtick.sessions.model.TimelineEvent
import app.fieldtick.sessions.model.TimelineKind
import app.fieldtick.sessions.ui.SessionChartSelection

/** What a mark on the scrubber stands for. */
enum class PlaybackTickKind { ALARM, FIND }

/** A find or an alarm on the scrubber. [findId] opens nothing here; it only identifies the find for de-duplication. */
@Immutable
data class PlaybackTick(
    val timeMs: Long,
    val kind: PlaybackTickKind,
    val level: AlarmLevel = AlarmLevel.NONE,
    val findId: Long? = null,
)

/** Event marks of a session and moving between them. */
object PlaybackTicks {
    /**
     * Alarm (and hotspot) events plus finds, sorted by time, inside [startMs]..[endMs]. A find that is also a timeline
     * event (same [TimelineEvent.findId]) is listed once.
     */
    fun build(events: List<TimelineEvent>, finds: List<FindItem>, startMs: Long, endMs: Long): List<PlaybackTick> {
        val out = ArrayList<PlaybackTick>()
        val seenFinds = HashSet<Long>()
        for (e in events) {
            when (e.kind) {
                TimelineKind.ALARM, TimelineKind.HOTSPOT -> out += PlaybackTick(e.wallMs, PlaybackTickKind.ALARM, e.level)
                TimelineKind.FIND -> {
                    out += PlaybackTick(e.wallMs, PlaybackTickKind.FIND, findId = e.findId)
                    e.findId?.let(seenFinds::add)
                }
                else -> Unit
            }
        }
        for (f in finds) if (f.id !in seenFinds) out += PlaybackTick(f.wallMs, PlaybackTickKind.FIND, f.level, f.id)
        return out.filter { it.timeMs in startMs..endMs }.sortedWith(compareBy({ it.timeMs }, { it.kind }))
    }

    /** The next tick strictly after [fromMs] (or the closest before it with [forward] false); null when none. */
    fun step(ticks: List<PlaybackTick>, fromMs: Long, forward: Boolean): PlaybackTick? =
        if (forward) ticks.firstOrNull { it.timeMs > fromMs } else ticks.lastOrNull { it.timeMs < fromMs }

    /**
     * Groups ticks that would sit closer than [minGapPx] on a track [widthPx] wide into one cluster, so every mark can
     * be tapped on its own. Greedy from the left: a tick joins the open cluster while it is within [minGapPx] of the
     * cluster's first tick.
     */
    fun cluster(ticks: List<PlaybackTick>, startMs: Long, endMs: Long, widthPx: Float, minGapPx: Float): List<TickCluster> {
        if (ticks.isEmpty()) return emptyList()
        val out = ArrayList<TickCluster>()
        var members = ArrayList<PlaybackTick>()
        var firstX = 0f
        for (t in ticks) {
            val x = PlaybackMath.fraction(t.timeMs, startMs, endMs) * widthPx
            if (members.isNotEmpty() && x - firstX > minGapPx) {
                out += TickCluster(members); members = ArrayList()
            }
            if (members.isEmpty()) firstX = x
            members += t
        }
        out += TickCluster(members)
        return out
    }

    /**
     * The smallest centre-to-centre distance two marks may have. Never below [baseGapPx], and never below the
     * widest count badge ([badgeWidthPx], measured at the current font scale), so neighbouring badges cannot overlap.
     */
    fun minGapPx(baseGapPx: Float, badgeWidthPx: Float): Float = maxOf(baseGapPx, badgeWidthPx + 2f)

    /** Keeps a mark of [markWidthPx] fully inside a track that spans [0, [widthPx]] by clamping its centre. */
    fun clampCentre(x: Float, markWidthPx: Float, widthPx: Float): Float {
        val half = markWidthPx / 2f
        return if (widthPx <= markWidthPx) widthPx / 2f else x.coerceIn(half, widthPx - half)
    }

    /** The tick nearest to [timeMs] within [toleranceMs], else null. */
    fun nearest(ticks: List<PlaybackTick>, timeMs: Long, toleranceMs: Long): PlaybackTick? =
        ticks.minByOrNull { kotlin.math.abs(it.timeMs - timeMs) }?.takeIf { kotlin.math.abs(it.timeMs - timeMs) <= toleranceMs }
}

/** Ticks drawn as one mark: a single tick, or several that are too close to tap apart. */
@Immutable
data class TickCluster(val ticks: List<PlaybackTick>) {
    val count: Int get() = ticks.size
    /** Where the mark is drawn: the mean time of its ticks. */
    val timeMs: Long get() = ticks.sumOf { it.timeMs } / ticks.size
    val hasAlarm: Boolean get() = ticks.any { it.kind == PlaybackTickKind.ALARM }
    val worstLevel: AlarmLevel get() = ticks.maxByOrNull { it.level.ordinal }?.level ?: AlarmLevel.NONE

    /** The tick a tap goes to: the next one after [cursorMs] inside the cluster, wrapping to the first. */
    fun tapTarget(cursorMs: Long?): PlaybackTick =
        if (cursorMs == null) ticks.first() else ticks.firstOrNull { it.timeMs > cursorMs } ?: ticks.first()
}

/** Playback speeds. [FIT_30S] plays the whole walk in 30 seconds whatever its length. */
enum class PlaybackSpeed(private val fixed: Double?) {
    X1(1.0), X10(10.0), X60(60.0), FIT_30S(null);

    /** Session seconds played per real second for a walk of [durationMs]. */
    fun factor(durationMs: Long): Double = fixed ?: (durationMs.coerceAtLeast(1L) / FIT_SECONDS_MS)

    private companion object { const val FIT_SECONDS_MS = 30_000.0 }
}

/** Data a playback runs over; rebuilt when the session's samples change. */
@Immutable
data class PlaybackData(
    val index: PlaybackIndex,
    val ticks: List<PlaybackTick>,
    val startMs: Long,
    val endMs: Long,
    val alarms: app.fieldtick.model.AlarmConfig = app.fieldtick.model.AlarmConfig(),
    val backgroundMicroSvH: Double? = null,
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0)
    val isUsable: Boolean get() = endMs > startMs && !index.isEmpty

    companion object { val EMPTY = PlaybackData(PlaybackIndex.EMPTY, emptyList(), 0, 0) }
}

/**
 * The playback cursor shared by the dose chart, the scrubber, the readout and the map: one source of truth, so moving
 * any of them moves the rest. The cursor, the speed and "follow" survive rotation and process death ([rememberSessionPlayback]);
 * a running playback is paused by those (it would otherwise restart unexpectedly).
 */
@Stable
class SessionPlayback internal constructor(initialCursorMs: Long?, initialSpeed: PlaybackSpeed) {
    var data: PlaybackData by mutableStateOf(PlaybackData.EMPTY)
        internal set

    /** Cursor time, epoch-ms; null until the user touches the chart, the scrubber, the map or presses play. */
    var cursorMs: Long? by mutableStateOf(initialCursorMs)
        private set
    var playing: Boolean by mutableStateOf(false)
        private set
    var speed: PlaybackSpeed by mutableStateOf(initialSpeed)
        private set

    /** True while a finger is on the chart or the scrubber (the readout is announced when this ends). */
    var scrubbing: Boolean by mutableStateOf(false)
        internal set

    /** The full-screen map re-centres on the marker while this is on; a pan turns it off, "Follow" turns it back on. */
    var followMap: Boolean by mutableStateOf(true)

    /**
     * The cursor as the map sees it: immediate while paused or scrubbing, ~5 Hz while playing (so the marker and camera
     * are updated a few times a second instead of every frame).
     */
    var mapCursorMs: Long? by mutableStateOf(initialCursorMs)
        private set

    val hasCursor: Boolean get() = cursorMs != null

    /** The reading at the cursor, null without a cursor or data. */
    val reading: PlaybackReading? get() = cursorMs?.let { data.index.readingAt(it) }

    /** The cursor as a chart selection (dose rate average/max are the sample's rate). */
    val selection: SessionChartSelection? get() = selectionAt(cursorMs)
    val mapSelection: SessionChartSelection? get() = selectionAt(mapCursorMs)

    private fun selectionAt(ms: Long?): SessionChartSelection? {
        val t = ms ?: return null
        val r = data.index.readingAt(t) ?: return null
        return SessionChartSelection(t, r.doseMicroSvH, r.doseMicroSvH)
    }

    /** Moves the cursor (clamped to the session). [fromUser] pauses a running playback. */
    fun seek(timeMs: Long?, fromUser: Boolean = true) {
        if (timeMs == null) {
            cursorMs = null
            mapCursorMs = null
            if (fromUser) playing = false
            return
        }
        val d = data
        val t = if (d.endMs > d.startMs) timeMs.coerceIn(d.startMs, d.endMs) else timeMs
        cursorMs = t
        if (!playing) mapCursorMs = t
        if (fromUser) playing = false
    }

    /** Seek that keeps playing (used by tick jumps while playing is not interrupted by the user's intent). */
    fun jumpTo(timeMs: Long) {
        val wasPlaying = playing
        seek(timeMs)
        if (wasPlaying) playing = true
    }

    fun chooseSpeed(s: PlaybackSpeed) { speed = s }

    fun togglePlay() {
        val d = data
        if (playing) { playing = false; return }
        if (!d.isUsable) return
        // Pressing play on the last sample (or with no cursor) starts from the beginning.
        val c = cursorMs
        if (c == null || c >= d.endMs) seek(d.startMs, fromUser = false)
        mapCursorMs = cursorMs
        playing = true
    }

    fun pause() { playing = false }

    /** Moves to the previous/next find or alarm; returns false when there is none. */
    fun stepEvent(forward: Boolean): Boolean {
        val from = cursorMs ?: if (forward) data.startMs - 1 else data.endMs + 1
        val tick = PlaybackTicks.step(data.ticks, from, forward) ?: return false
        jumpTo(tick.timeMs)
        return true
    }

    /** Advances the cursor in step with the display while [playing]; returns when paused or at the end. */
    suspend fun runWhilePlaying() {
        var last = 0L
        var lastMap = 0L
        // The part of a millisecond each frame leaves over (at 1x a 60 Hz frame is 16.67 ms, not 16).
        var carry = 0.0
        while (playing) {
            val now = withFrameNanos { it }
            if (last == 0L) { last = now; lastMap = now; continue }
            val d = data
            val cur = cursorMs ?: d.startMs
            val (stepMs, rest) = PlaybackMath.step(now - last, speed.factor(d.durationMs), carry)
            carry = rest
            val next = (cur + stepMs).coerceAtMost(d.endMs)
            last = now
            cursorMs = next
            if (now - lastMap >= MAP_INTERVAL_NS || next >= d.endMs) { mapCursorMs = next; lastMap = now }
            if (next >= d.endMs) { playing = false }
        }
    }

    internal fun state(): List<Long> = listOf(cursorMs ?: NO_CURSOR, speed.ordinal.toLong())

    companion object {
        private const val MAP_INTERVAL_NS = 200_000_000L
        internal const val NO_CURSOR = Long.MIN_VALUE

        internal val Saver: Saver<SessionPlayback, Any> = listSaver(
            save = { it.state() },
            restore = { l ->
                SessionPlayback(
                    l[0].takeIf { it != NO_CURSOR },
                    PlaybackSpeed.entries.getOrElse(l[1].toInt()) { PlaybackSpeed.X10 },
                )
            },
        )
    }
}

/**
 * The cursor/speed state of the session on screen, kept across rotation and process death; [data] is pushed in whenever
 * the session's samples, events or finds change.
 */
@Composable
fun rememberSessionPlayback(sessionId: Long, data: PlaybackData): SessionPlayback {
    val playback = rememberSaveable(sessionId, saver = SessionPlayback.Saver) { SessionPlayback(null, PlaybackSpeed.X10) }
    SideEffect { if (playback.data != data) playback.data = data }
    // The frame loop that moves the cursor while playing; restarts on every play/pause.
    LaunchedEffect(playback, playback.playing) { if (playback.playing) playback.runWhilePlaying() }
    return playback
}

/**
 * The playback of the session detail screen, for the map slot (the full-screen map shows the transport bar and follows
 * the marker). Null outside the session detail.
 */
val LocalSessionPlayback = staticCompositionLocalOf<SessionPlayback?> { null }

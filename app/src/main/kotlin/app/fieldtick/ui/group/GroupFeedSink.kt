package app.fieldtick.ui.group

import app.fieldtick.alarms.AlarmEventType
import app.fieldtick.alarms.AlarmKind
import app.fieldtick.data.FieldTickData
import app.fieldtick.data.db.FindVisibility
import app.fieldtick.data.db.visibility
import app.fieldtick.engine.FindSummary
import app.fieldtick.engine.IntegrationSink
import app.fieldtick.engine.SurveyState
import app.fieldtick.group.FindSnapshot
import app.fieldtick.group.GroupFeed
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.GeoFix
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Feeds the survey into group mode: positions with dose rate, finds, own alarms and device state. The feed ignores
 * everything unless this phone takes part in an outing, so it is always installed. Never blocks, never throws.
 */
class GroupFeedSink(
    private val feed: () -> GroupFeed?,
    private val data: () -> FieldTickData,
    private val scope: CoroutineScope,
    /** Adds the small photo copies to a shared find; null = no photos are sent. */
    private val photos: GroupPhotoSender? = null,
    /** The first send of a new find waits this long (or until [release]); see [onFind]. */
    private val holdMs: Long = FIRST_SEND_HOLD_MS,
    private val io: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO,
    private val findRow: suspend (Long) -> app.fieldtick.data.db.Find? = { id -> data().finds.get(id) },
) : IntegrationSink {
    private var lastDeviceState: Pair<Int?, Boolean>? = null

    /** New finds whose first send is held back, by find id (see [onFind]). */
    private val held = java.util.concurrent.ConcurrentHashMap<Long, Job>()

    override fun onReading(state: SurveyState, fix: GeoFix?, fixFromDetector: Boolean) {
        val f = feed() ?: return
        runCatching {
            val linked = state.device != null
            val battery = state.device?.batteryPct
            if (lastDeviceState != battery to linked) { lastDeviceState = battery to linked; f.onDeviceState(battery, linked) }
            if (fix != null) f.onFix(fix, state.reading?.doseRateMicroSvH, state.reading?.cps)
        }
    }

    override fun onAlarmEvent(
        state: SurveyState, event: AlarmEventType, kind: AlarmKind, level: AlarmLevel, previousLevel: AlarmLevel,
        active: Boolean, acknowledged: Boolean, message: String, timestampMs: Long, fix: GeoFix?, fixFromDetector: Boolean,
    ) {
        val f = feed() ?: return
        // Only radiation alarms are friends' business (a lost link or a flat battery is not).
        if (kind != AlarmKind.DOSE_RATE && kind != AlarmKind.RELATIVE && kind != AlarmKind.HOTSPOT) return
        runCatching {
            val shown = if (event == AlarmEventType.CLEARED || !active) AlarmLevel.NONE else level
            f.onAlarm(shown, message, state.reading?.doseRateMicroSvH, fix)
        }
    }

    /**
     * A new find is not sent the moment it is marked: the first send waits until the quick-capture panel closes
     * ([release]), the user picks its visibility or renames it (those edits go through [GroupFindSync] and share it at
     * once, a Private choice never does), or [holdMs] pass, whichever comes first. Car mode, the Quick Settings tile and
     * the watch have no panel and get the plain hold. The row is read when the hold ends, so friends get the name typed
     * meanwhile, and a find made Private or undone in the window is never sent. A hold lost to process death is made up
     * by [GroupRuntime]'s sweep of the outing session's unsent finds.
     */
    override fun onFind(state: SurveyState, find: FindSummary, fixFromDetector: Boolean) {
        if (feed() == null) return
        hold(find.id)
    }

    /** Holds the first send of the find [id] (also used for a find placed on the map). */
    fun hold(id: Long) {
        val job = scope.launch(io, start = kotlinx.coroutines.CoroutineStart.LAZY) {
            delay(holdMs)
            if (held.remove(id, coroutineContext[Job]!!)) send(id)
        }
        held.put(id, job)?.cancel()
        job.start()
    }

    /** The quick-capture panel for [id] closed (or switched to another find): send it now if it is still held. */
    fun release(id: Long) {
        val job = held.remove(id) ?: return
        job.cancel()
        scope.launch(io) { send(id) }
    }

    /** True while the first send of [id] is held back. */
    fun isHeld(id: Long): Boolean = held.containsKey(id)

    /** Ends the hold of [id] without sending: an explicit level choice shared it (Group / Public) or keeps it here (Private). */
    fun drop(id: Long) { held.remove(id)?.cancel() }

    private suspend fun send(id: Long) {
        val f = feed() ?: return
        runCatching {
            val row = findRow(id) ?: return
            // Private finds (visibility Private) are never sent; Group and Public finds are (the engine also skips one an
            // edit in the hold window has shared already).
            f.onFind(snapshot(row, photos))
        }
    }

    companion object {
        /** How long a new find waits for the quick-capture panel before its first send to the group. */
        const val FIRST_SEND_HOLD_MS = 10_000L

        /**
         * Of a session's [rows], the finds a lost hold may have kept from the group (see GroupRuntime.sendUnsentFinds): Group
         * level (the level a find gets automatically during an outing; a Public one was an explicit choice, shared when it was
         * made, and one made while automatic sharing was off must not go out because it was switched on later), not a kept
         * friend's find, made during the outing, and older than the hold (a find still held is sent by its own hold).
         */
        fun unsentCandidates(rows: List<app.fieldtick.data.db.Find>, outingStartMs: Long, nowMs: Long): List<app.fieldtick.data.db.Find> =
            rows.filter { row ->
                val snap = snapshot(row)
                !snap.isPrivate && !snap.publishable &&
                    row.originTripUuid?.startsWith(GroupFindKeeper.ORIGIN_PREFIX) != true &&
                    app.fieldtick.group.FindSharing.madeDuringOuting(row.wallMs, outingStartMs) &&
                    row.wallMs <= nowMs - FIRST_SEND_HOLD_MS
            }

        /** The snapshot with photo references (thumbnails are generated here, off the main thread). */
        suspend fun snapshot(row: app.fieldtick.data.db.Find, photos: GroupPhotoSender?): FindSnapshot {
            val base = snapshot(row)
            if (photos == null || base.isPrivate || row.photoPaths.isEmpty()) return base
            return base.copy(photoBlobs = photos.blobsFor(row.photoPaths))
        }

        fun snapshot(row: app.fieldtick.data.db.Find) = FindSnapshot(
            uuid = row.uuid, tMs = row.wallMs, lat = row.lat, lon = row.lon, accM = row.accuracyM ?: 0f,
            name = row.name, note = row.note,
            peakDoseNSvH = Math.round(row.peakDoseRate * 1000.0), peakCps = Math.round(row.peakCps),
            ratio = row.ratio, bandCode = 0, isPrivate = row.visibility == FindVisibility.PRIVATE,
            // Only Public finds may be passed on to public destinations by friends (signed in the event, section 15).
            publishable = row.visibility == FindVisibility.PUBLIC,
        )
    }
}

/**
 * Forwards find edits and deletes made in Records / the find detail to the group (core: FindEdit / FindDelete).
 * Changing a shared find to Private sends a delete (core does this from the snapshot's `isPrivate`); a friend's find
 * that was kept ("group:" origin) is a private copy of someone else's find and is never forwarded.
 */
class GroupFindSync(
    private val feed: () -> GroupFeed?,
    private val find: suspend (Long) -> app.fieldtick.data.db.Find?,
    private val scope: CoroutineScope,
    private val io: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO,
    private val photos: GroupPhotoSender? = null,
    /** The outing this phone takes part in (start and my finds already shared with it), null when none. */
    private val outing: suspend () -> OutingWindow? = { null },
    /** The new find's first send is still held back ([GroupFeedSink.isHeld]). */
    private val held: (Long) -> Boolean = { false },
    /** Ends that hold without sending ([GroupFeedSink.drop]). */
    private val endHold: (Long) -> Unit = {},
) {
    /** What the bulk-share check needs of the running outing. */
    data class OutingWindow(
        val startMs: Long, val sharedUuids: Set<String>,
        /** How far the starter's clock runs ahead of this phone's (0 for my own outing or when unknown); see FindSharing.madeDuringOuting. */
        val starterAheadMs: Long = 0L,
    )

    /**
     * Of [ids], the finds a Group / Public choice would newly send to the running outing although they were made before it
     * started (with exact positions): the bulk change asks before sending them. Empty when not in an outing. Kept friends'
     * finds, finds already shared with the outing and finds of the outing itself are not counted.
     */
    suspend fun findsFromBeforeOuting(ids: Collection<Long>): List<Long> {
        val o = runCatching { outing() }.getOrNull() ?: return emptyList()
        return ids.filter { id ->
            val row = runCatching { find(id) }.getOrNull() ?: return@filter false
            row.originTripUuid?.startsWith(GroupFindKeeper.ORIGIN_PREFIX) != true &&
                row.uuid.take(64) !in o.sharedUuids &&
                !app.fieldtick.group.FindSharing.madeDuringOuting(row.wallMs, o.startMs, o.starterAheadMs)
        }
    }

    /**
     * The find [id] was renamed, re-annotated, got or lost a photo, or changed its visibility. [visibilityChosen]: the user
     * just picked its level (Group / Public / Private), which shares a not yet shared find even with automatic sharing off.
     */
    fun changed(id: Long, visibilityChosen: Boolean = false) = changed(listOf(id), visibilityChosen)

    fun changed(ids: Collection<Long>, visibilityChosen: Boolean = false) {
        val f = feed() ?: return
        scope.launch(io) {
            runCatching {
                for (id in ids) {
                    // G-10: a new find whose first send is held back: a rename or a photo goes out with it when the hold ends (the
                    // edit would otherwise share it at once, before a Private choice); an explicit level choice ends the hold here
                    // (Group / Public share it now, Private never does)
                    if (held(id)) { if (visibilityChosen) endHold(id) else continue }
                    val row = find(id) ?: continue
                    if (row.originTripUuid?.startsWith(GroupFindKeeper.ORIGIN_PREFIX) == true) continue
                    f.onFindEdited(GroupFeedSink.snapshot(row, photos).copy(shareExplicitly = visibilityChosen))
                }
            }
        }
    }

    /** A find was deleted on this phone (call with the uuid read before deleting). */
    fun deleted(uuid: String) {
        val f = feed() ?: return
        runCatching { f.onFindDeleted(uuid) }
    }
}

/** Fans every callback out to several sinks. */
class CompositeIntegrationSink(private val sinks: List<IntegrationSink>) : IntegrationSink {
    override fun onReading(state: SurveyState, fix: GeoFix?, fixFromDetector: Boolean) = sinks.forEach { it.onReading(state, fix, fixFromDetector) }
    override fun onAlarmEvent(
        state: SurveyState, event: AlarmEventType, kind: AlarmKind, level: AlarmLevel, previousLevel: AlarmLevel,
        active: Boolean, acknowledged: Boolean, message: String, timestampMs: Long, fix: GeoFix?, fixFromDetector: Boolean,
    ) = sinks.forEach { it.onAlarmEvent(state, event, kind, level, previousLevel, active, acknowledged, message, timestampMs, fix, fixFromDetector) }
    override fun onAlarmAcknowledged(state: SurveyState, level: AlarmLevel, timestampMs: Long, fix: GeoFix?, fixFromDetector: Boolean) =
        sinks.forEach { it.onAlarmAcknowledged(state, level, timestampMs, fix, fixFromDetector) }
    override fun onSessionEvent(state: SurveyState, event: String, sessionId: Long, startedAtMs: Long?, timestampMs: Long, fix: GeoFix?, fixFromDetector: Boolean) =
        sinks.forEach { it.onSessionEvent(state, event, sessionId, startedAtMs, timestampMs, fix, fixFromDetector) }
    override fun onFind(state: SurveyState, find: FindSummary, fixFromDetector: Boolean) = sinks.forEach { it.onFind(state, find, fixFromDetector) }
}

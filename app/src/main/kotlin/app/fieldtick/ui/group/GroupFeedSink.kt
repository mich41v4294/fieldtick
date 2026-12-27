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
) : IntegrationSink {
    private var lastDeviceState: Pair<Int?, Boolean>? = null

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

    override fun onFind(state: SurveyState, find: FindSummary, fixFromDetector: Boolean) {
        val f = feed() ?: return
        scope.launch(Dispatchers.IO) {
            runCatching {
                val row = data().finds.get(find.id) ?: return@runCatching
                // Private finds (visibility Private) are never sent; Group and Public finds are.
                f.onFind(snapshot(row, photos))
            }
        }
    }

    companion object {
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

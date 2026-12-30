package app.fieldtick.ui.group

import app.fieldtick.prefs.SharedPreferencesKeyValueStore
import app.fieldtick.prefs.PrefsFiles
import app.fieldtick.prefs.KeyValueStore
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.fieldtick.MainActivity
import app.fieldtick.R
import app.fieldtick.group.GroupFind
import app.fieldtick.group.GroupRepository
import app.fieldtick.group.OutingSnapshot
import app.fieldtick.groupui.port.GroupSettingsPort
import app.fieldtick.map.GeoMath
import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.notify.NotificationChannels
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Deep links of the friend-find notifications into the app (extras are untrusted: the find is looked up in the group state). */
object GroupFindIntents {
    const val ACTION = "app.fieldtick.action.OPEN_GROUP_FIND"
    const val EXTRA_UUID = "app.fieldtick.extra.GROUP_FIND_UUID"
    const val EXTRA_NAVIGATE = "app.fieldtick.extra.GROUP_FIND_NAVIGATE"
    private val UUID_RE = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

    /** [navigate] = "Navigate" (guidance card), else "Show on map" (the find's callout). */
    fun intent(context: Context, uuid: String, navigate: Boolean): Intent =
        Intent(context, MainActivity::class.java)
            .setAction(ACTION)
            // The data makes the three PendingIntents of one find (tap, show, navigate) distinct.
            .setData(Uri.parse("fieldtick-internal://group-find/$uuid/${if (navigate) "navigate" else "show"}"))
            .putExtra(EXTRA_UUID, uuid).putExtra(EXTRA_NAVIGATE, navigate)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)

    /** (uuid, navigate) of a valid group-find intent, else null. */
    fun parse(intent: Intent?): Pair<String, Boolean>? {
        if (intent?.action != ACTION) return null
        val uuid = intent.getStringExtra(EXTRA_UUID)?.lowercase()?.takeIf { UUID_RE.matches(it) } ?: return null
        return uuid to intent.getBooleanExtra(EXTRA_NAVIGATE, false)
    }
}

/**
 * "Jana found something": a notification on the Group finds channel when a friend logs a find while an outing this phone
 * takes part in is running. Rules in [FriendFindPolicy]; text is the find name, its dose rate and the distance and direction
 * from me; lock screen shows a public version without names or places; a thumbnail is attached when it is already on
 * the phone. Honors the channel and app switches: when blocked nothing is posted (the strip and map show the find).
 */
class FriendFindNotifier(
    private val context: Context,
    private val core: GroupRepository,
    private val settings: GroupSettingsPort,
    private val now: () -> Long = System::currentTimeMillis,
    /** The user's chosen dose-rate unit (the same one Live shows). */
    private val doseUnit: () -> app.fieldtick.model.DoseRateUnit = { app.fieldtick.model.DoseRateUnit.MICRO_SV_H },
) {
    private val nm = context.getSystemService(NotificationManager::class.java)
    private val prefs: KeyValueStore = SharedPreferencesKeyValueStore.open(context, PrefsFiles.GROUP_FIND_NOTIFIED)
    private val budget = AlertBudget()
    private val perMember = MemberRateLimiter()

    /** Finds counted in the catch-up notification still showing (each catch-up adds to it instead of replacing the count). */
    private var catchUpShown = 0

    @OptIn(ExperimentalCoroutinesApi::class)
    fun start(scope: CoroutineScope) {
        scope.launch {
            // Right after a process start the engine has not loaded its groups yet and reports "no outing": that is not the
            // end of an outing, so only a change from an outing to none withdraws the notifications and forgets what was seen.
            var current: String? = null
            core.activeOuting.map { o -> o?.takeIf { it.participating }?.id?.hex }.distinctUntilChanged().flatMapLatest { id ->
                val ended = current != null && id == null
                current = id
                if (id == null) { if (ended) clearAll(); emptyFlow<OutingSnapshot>() } else core.outing(app.fieldtick.group.OutingId(id))
            }.collect { snap -> runCatchingCancellable { onSnapshot(snap) } }
        }
    }

    private suspend fun onSnapshot(snap: OutingSnapshot) {
        val key = snap.outing.id.hex
        val me = core.groups.value.firstOrNull { it.group.id == snap.outing.group }?.group?.me ?: return
        val seeding = !prefs.contains(key)
        // A new outing: notifications still showing from an earlier one (it ended while the app was not running) go away.
        if (seeding && prefs.all().keys.any { it != key }) cancelFindNotifications()
        val seen = prefs.getStringSet(key)
        val offsets = snap.members.associate { it.id to it.clockOffsetMs }
        val plan = FriendFindPolicy.plan(snap.finds, me, { offsets[it] ?: 0L }, seen, seeding, now())
        if (!seeding && plan.isEmpty && plan.seen == seen) return
        // Keep only this outing's record (an ended outing's finds are never announced again).
        val stale = prefs.all().keys.filter { it != key }
        prefs.edit {
            stale.forEach { remove(it) }
            putStringSet(key, plan.seen.toList().takeLast(MAX_REMEMBERED).toSet())
        }
        plan.withdrawn.forEach { NotificationManagerCompat.from(context).cancel(it, FIND_ID) }
        if (plan.individual.isEmpty() && plan.summaryCount == 0) { refreshGroupSummary(); return }
        if (!NotificationChannels.canPost(context, NotificationChannels.GROUP_FINDS)) return
        val cfg = settings.settings.first()
        val byId = snap.members.associateBy { it.id }
        val mine = snap.presence[me]
        // Per member at most a few finds of their own a minute (one member must not flood the shade or the watch): the rest go
        // into the silent catch-up summary.
        val (own, over) = plan.individual.partition { perMember.admit(it.member.hex, now()) }
        for (f in own) postFind(f, byId[f.member]?.name.orEmpty(), mine, alert = budget.tryAlert(now()), mirror = cfg.mirrorToWatch)
        val catchUp = plan.summaryCount + over.size
        if (catchUp > 0) postCatchUp(catchUp, cfg.mirrorToWatch)
        refreshGroupSummary(cfg.mirrorToWatch)
    }

    private suspend fun postFind(f: GroupFind, memberName: String, mine: app.fieldtick.group.Presence?, alert: Boolean, mirror: Boolean) {
        val name = memberName.ifBlank { context.getString(R.string.ft_gnotif_someone) }
        val text = findText(f, mine)
        val thumb = f.photoBlobs.firstOrNull()?.let { runCatchingCancellable { core.readBlob(it.blobId) }.getOrNull() }?.let(::decodeThumbnail)
        val b = base(mirror)
            .setContentTitle(context.getString(R.string.ft_gnotif_find_title, name))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setGroup(GROUP_KEY)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setOnlyAlertOnce(true)
            .setSilent(!alert)
            .setWhen(f.tMs).setShowWhen(true)
            .setContentIntent(open(f.findUuid, navigate = false, code = 0))
            .addAction(0, context.getString(R.string.ft_gnotif_show_on_map), open(f.findUuid, navigate = false, code = 1))
            .addAction(0, context.getString(R.string.ft_gnotif_navigate), open(f.findUuid, navigate = true, code = 2))
            .setPublicVersion(publicVersion(mirror))
        if (thumb != null) {
            b.setLargeIcon(thumb)
            b.setStyle(NotificationCompat.BigPictureStyle().bigPicture(thumb).setSummaryText(text))
        }
        notifySafe(f.findUuid, b.build())
    }

    /** One line: find name, dose rate (in the user's chosen unit), distance and direction from me. */
    internal fun findText(f: GroupFind, mine: app.fieldtick.group.Presence?): String {
        val parts = ArrayList<String>(3)
        parts += f.name.ifBlank { context.getString(R.string.ft_gnotif_unnamed_find) }
        if (f.peakDoseNSvH > 0) parts += app.fieldtick.live.LiveFormat.doseRateText(
            f.peakDoseNSvH / 1000.0, doseUnit(), context.resources.configuration.locales[0] ?: java.util.Locale.getDefault(),
        )
        val lat = f.lat; val lon = f.lon
        if (mine != null && lat != null && lon != null) {
            val d = GeoMath.distanceMeters(mine.lat, mine.lon, lat, lon)
            val dist = if (d >= 1000) context.getString(R.string.ft_group_notif_dist_km, d / 1000.0) else context.getString(R.string.ft_group_notif_dist_m, d.roundToInt())
            val dir = context.resources.getStringArray(R.array.ft_gnotif_directions)[GeoMath.cardinalIndex(GeoMath.bearingDeg(mine.lat, mine.lon, lat, lon))]
            parts += "$dist $dir"
        }
        return parts.joinToString(" · ")
    }

    private fun postCatchUp(added: Int, mirror: Boolean) {
        // Still showing (not dismissed, not timed out): the new finds add to its count.
        val showing = runCatching { nm.activeNotifications.any { it.id == FIND_ID && it.tag == CATCHUP_TAG } }.getOrDefault(false)
        val count = (if (showing) catchUpShown else 0) + added
        catchUpShown = count
        val title = context.resources.getQuantityString(R.plurals.ft_gnotif_catchup_title, count, count)
        val b = base(mirror).setContentTitle(title).setContentText(context.getString(R.string.ft_gnotif_catchup_text))
            .setGroup(GROUP_KEY).setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setSilent(true)
            .setContentIntent(open(null, navigate = false, code = 3))
            .setPublicVersion(publicVersion(mirror))
        notifySafe(CATCHUP_TAG, b.build())
    }

    /** The group summary ("3 new finds from friends") over the individual notifications; removed when none is left. */
    private fun refreshGroupSummary(mirror: Boolean = false) {
        val children = nm.activeNotifications.filter { it.id == FIND_ID && it.tag != SUMMARY_TAG && it.notification.group == GROUP_KEY }
        val active = children.size
        if (active == 0) { NotificationManagerCompat.from(context).cancel(SUMMARY_TAG, FIND_ID); return }
        if (active < 2) return
        // Count finds, not notifications: the catch-up line stands for [catchUpShown] finds (it said "4 new finds" over 3 own + 5 folded).
        val finds = children.sumOf { if (it.tag == CATCHUP_TAG) catchUpShown.coerceAtLeast(1) else 1 }
        val title = context.resources.getQuantityString(R.plurals.ft_gnotif_summary_title, finds, finds)
        val b = base(mirror).setContentTitle(title).setGroup(GROUP_KEY).setGroupSummary(true)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN).setSilent(true)
            .setContentIntent(open(null, navigate = false, code = 3))
            .setPublicVersion(publicVersion(mirror))
        notifySafe(SUMMARY_TAG, b.build())
    }

    private fun base(mirror: Boolean) = NotificationCompat.Builder(context, NotificationChannels.GROUP_FINDS)
        .setSmallIcon(R.drawable.ic_stat_radiation)
        .setCategory(NotificationCompat.CATEGORY_SOCIAL)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setAutoCancel(true)
        .setTimeoutAfter(TIMEOUT_MS)
        // The watch gets these only when the user turned the group mirroring on.
        .setLocalOnly(!mirror)

    /** Lock screen: no names, no places, no picture. */
    private fun publicVersion(mirror: Boolean): Notification =
        NotificationCompat.Builder(context, NotificationChannels.GROUP_FINDS)
            .setSmallIcon(R.drawable.ic_stat_radiation)
            .setContentTitle(context.getString(R.string.ft_gnotif_public_title))
            .setLocalOnly(!mirror)
            .build()

    private fun open(uuid: String?, navigate: Boolean, code: Int): PendingIntent {
        val intent = if (uuid != null) GroupFindIntents.intent(context, uuid, navigate) else MainActivity.openLiveIntent(context)
        return PendingIntent.getActivity(context, (uuid?.hashCode() ?: 0) * 4 + code, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    @android.annotation.SuppressLint("MissingPermission") // canPost() checks the app switch, the permission and the channel
    private fun notifySafe(tag: String, n: Notification) {
        if (!NotificationChannels.canPost(context, NotificationChannels.GROUP_FINDS)) return
        runCatching { NotificationManagerCompat.from(context).notify(tag, FIND_ID, n) }
    }

    /** Outing over (or left): withdraw every notification of its finds. */
    private fun clearAll() {
        cancelFindNotifications()
        prefs.clear()
    }

    private fun cancelFindNotifications() {
        runCatching {
            nm.activeNotifications.filter { it.id == FIND_ID && it.notification.group == GROUP_KEY }.forEach { nm.cancel(it.tag, it.id) }
        }
    }

    private fun decodeThumbnail(bytes: ByteArray): Bitmap? = runCatching {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = 1 })
    }.getOrNull()

    companion object {
        const val GROUP_KEY = "app.fieldtick.group.finds"
        private const val FIND_ID = 65_001
        private const val SUMMARY_TAG = "summary"
        private const val CATCHUP_TAG = "catchup"
        private const val TIMEOUT_MS = 2 * 60 * 60_000L
        private const val MAX_REMEMBERED = 500
    }
}

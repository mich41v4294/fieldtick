package app.fieldtick.ui.group

import android.app.PendingIntent
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.fieldtick.MainActivity
import app.fieldtick.R
import app.fieldtick.engine.WatchPort
import app.fieldtick.group.GroupRepository
import app.fieldtick.group.MemberId
import app.fieldtick.group.MemberState
import app.fieldtick.groupui.model.GroupStripUi
import app.fieldtick.groupui.port.GroupSettingsPort
import app.fieldtick.map.GeoMath
import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.notify.NotificationChannels
import app.fieldtick.model.AlarmLevel
import app.fieldtick.wearbridge.AlarmMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Deep link of the "outing started" notification into the group's screen (the extra is validated, never trusted). */
object GroupIntents {
    const val ACTION_OPEN_GROUP = "app.fieldtick.action.OPEN_GROUP"
    const val EXTRA_GROUP_ID = "app.fieldtick.extra.GROUP_ID"
    private val ID_RE = Regex("[0-9a-f]{32}")

    fun openGroup(context: Context, groupId: String): android.content.Intent =
        android.content.Intent(context, MainActivity::class.java).setAction(ACTION_OPEN_GROUP)
            .setData(android.net.Uri.parse("fieldtick-internal://group/$groupId"))
            .putExtra(EXTRA_GROUP_ID, groupId)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP)

    /** The group id of a valid open-group intent, else null. */
    fun parseOpenGroup(intent: android.content.Intent?): String? {
        if (intent?.action != ACTION_OPEN_GROUP) return null
        return intent.getStringExtra(EXTRA_GROUP_ID)?.lowercase()?.takeIf { ID_RE.matches(it) }
    }
}

/** The calm second line of the survey notification: "Group Sunday walkers: 3 of 4 nearby". Null = no outing. */
object GroupNotificationText {
    fun line(context: Context, s: GroupStripUi): String =
        context.getString(R.string.ft_group_notif_line, s.groupName, s.sync.reachableMembers + 1, s.sync.otherMembers + 1)
}

/**
 * Notifications of group mode: "Group activity" (an outing started, a friend left; quiet) and, opt-in
 * (`group.notifyMemberAlarms`), a friend's high alarm on the "Friends' alarms" channel. Friends' finds: [FriendFindNotifier].
 * The watch mirror (`group.mirrorToWatch`, opt-in) sends the same text as a NOTICE only, so a friend's alarm is
 * never confused with your own. Never starts a service (location FGS cannot start from a background receiver):
 * tapping a notification opens the activity.
 */
class GroupNotifier(
    private val context: Context,
    private val core: GroupRepository,
    private val settings: GroupSettingsPort,
    private val watch: WatchPort?,
    private val now: () -> Long = System::currentTimeMillis,
    /** Last, so the app's trailing lambda stays the dose unit. */
    private val doseUnit: () -> app.fieldtick.model.DoseRateUnit = { app.fieldtick.model.DoseRateUnit.MICRO_SV_H },
) {
    /** Friends' alarms: per member at most [MemberRateLimiter.MAX_PER_MEMBER] alerts (and watch messages) a minute; the rest update one silent line. */
    private val alarmLimiter = MemberRateLimiter()

    fun start(scope: CoroutineScope) {
        FriendFindNotifier(context, core, settings, now = now, doseUnit = doseUnit).start(scope)
        scope.launch { core.memberAlarms.collect { onAlarm(it) } }
        scope.launch {
            // An outing started by someone else that this phone has not joined: offered once per outing (remembered across
            // restarts), and withdrawn as soon as it is joined, ends, or the group is gone, so it never offers a stale outing.
            val offers = context.getSharedPreferences(OFFER_PREFS, Context.MODE_PRIVATE)
            core.groups.collect { gs ->
                // Right after a process start the engine reports no groups until it has loaded them: nothing is withdrawn then.
                if (gs.isEmpty()) return@collect
                val open = HashSet<String>()
                // the outing this phone takes part in now, in any group: joining another one leaves it (one outing at a time)
                val current = gs.flatMap { it.runningOutings + listOfNotNull(it.activeOuting) }.firstOrNull { it.participating }
                // a split group runs two outings at once: each running outing is offered, not only the newest
                for (s in gs) for (o in (s.runningOutings + listOfNotNull(s.activeOuting)).distinctBy { it.id }) {
                    val me = s.members.firstOrNull { it.id == s.group.me }?.state
                    // my record missing = the roster of a group I left or was removed from could not be read back after a restart
                    if (o.participating || o.startedBy == s.group.me || s.group.dissolved || !s.active || s.left || s.leaving || me != MemberState.ACTIVE) continue
                    open += o.id.hex
                    val offered = offers.getStringSet(KEY_OFFERED, emptySet()).orEmpty()
                    if (o.id.hex in offered) continue
                    offers.edit().putStringSet(KEY_OFFERED, (offered.toList() + o.id.hex).takeLast(MAX_OFFERS).toSet()).apply()
                    val by = s.members.firstOrNull { it.id == o.startedBy }?.name.orEmpty()
                    val text = if (current != null && current.id != o.id) context.getString(R.string.ft_group_notif_outing_text_switch, o.name, s.group.name, current.name)
                        else context.getString(R.string.ft_group_notif_outing_text, o.name, s.group.name)
                    post(
                        offerId(o.id.hex), context.getString(R.string.ft_group_notif_outing_title, by), text,
                        join = true, open = GroupIntents.openGroup(context, s.group.id.hex),
                    )
                }
                val shown = offers.getStringSet(KEY_SHOWN, emptySet()).orEmpty()
                for (gone in shown - open) runCatching { NotificationManagerCompat.from(context).cancel(offerId(gone)) }
                if (shown != open) offers.edit().putStringSet(KEY_SHOWN, open).apply()
            }
        }
        scope.launch {
            val active = HashMap<String, Set<MemberId>>()
            core.groups.collect { gs ->
                for (s in gs) {
                    val now = s.members.filter { it.state == MemberState.ACTIVE }.map { it.id }.toSet()
                    val before = active.put(s.group.id.hex, now)
                    if (before != null) for (gone in before - now - s.group.me) {
                        val m = s.members.firstOrNull { it.id == gone } ?: continue
                        // a leave is the member's own choice; a removal was the organizer's (e2e round 2: both read "no longer in the group")
                        val title = if (m.state == MemberState.REVOKED) R.string.ft_group_notif_removed else R.string.ft_group_notif_left
                        post(LEFT_BASE + (gone.hex.hashCode() and 0xFFFF), context.getString(title, m.name), s.group.name, join = false)
                    }
                }
            }
        }
    }

    private suspend fun onAlarm(a: app.fieldtick.group.GroupAlarm) {
        val cfg = settings.settings.first()
        // Phone notification and watch mirror are two independent choices.
        // Only a high (dose) alarm: the wire carries a level number, and anything else (a lost link, an unknown level) is not a
        // "High alarm near you".
        if ((!cfg.notifyMemberAlarms && !cfg.mirrorToWatch) || a.level != AlarmLevel.DANGER.ordinal || a.cleared) return
        // The alarm's own outing decides the group (member ids are per install, so the same friend can be in several groups), and
        // only an outing I take part in, of a group I am still in, alerts me.
        val summary = core.groups.value.firstOrNull { it.activeOuting?.id == a.outing } ?: return
        val active = summary.activeOuting
        val myState = summary.members.firstOrNull { it.id == summary.group.me }?.state
        if (active == null || !active.participating || summary.left || summary.leaving || summary.group.dissolved || myState != MemberState.ACTIVE) return
        val name = summary.members.firstOrNull { it.id == a.member }?.name ?: return
        val mine = core.presence.value[summary.group.me]
        val where = if (mine != null && a.latE7 != null && a.lonE7 != null) {
            val d = GeoMath.distanceMeters(mine.lat, mine.lon, a.latE7!! / 1e7, a.lonE7!! / 1e7)
            if (d >= 1000) context.getString(R.string.ft_group_notif_dist_km, d / 1000.0) else context.getString(R.string.ft_group_notif_dist_m, d.roundToInt())
        } else null
        val text = if (where != null) context.getString(R.string.ft_group_notif_alarm_near, where) else context.getString(R.string.ft_group_notif_alarm)
        val id = alarmId(a.member.hex)
        if (!alarmLimiter.admit(a.member.hex, now())) {
            // Over the member's budget: no sound, no watch message; the member's one notification now also says how many more came.
            val more = alarmLimiter.overflow(a.member.hex)
            val coalesced = context.resources.getQuantityString(R.plurals.ft_group_notif_alarm_more, more, text, more)
            if (cfg.notifyMemberAlarms) post(id, name, coalesced, join = false, channel = NotificationChannels.GROUP_ALARMS, silent = true)
            return
        }
        if (cfg.notifyMemberAlarms) post(id, name, text, join = false, channel = NotificationChannels.GROUP_ALARMS)
        if (cfg.mirrorToWatch) runCatchingCancellable { watch?.sendAlarm(AlarmMessage(AlarmLevel.NOTICE, "$name: $text")) }
    }

    private fun post(
        id: Int, title: String, text: String, join: Boolean, channel: String = CHANNEL,
        open: android.content.Intent = MainActivity.openLiveIntent(context), silent: Boolean = false,
    ) {
        if (!NotificationChannels.canPost(context, channel)) return
        val open = PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_stat_radiation)
            .setContentTitle(title).setContentText(text)
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            // Names and places stay off the lock screen; the watch only gets what the group mirroring sends explicitly.
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(
                NotificationCompat.Builder(context, channel).setSmallIcon(R.drawable.ic_stat_radiation)
                    .setContentTitle(context.getString(R.string.ft_gnotif_public_activity)).setLocalOnly(true).build(),
            )
            .setLocalOnly(true)
            .setTimeoutAfter(6 * 60 * 60_000L)
            .setAutoCancel(true).setContentIntent(open)
            .setSilent(silent)
        if (join) b.addAction(0, context.getString(R.string.ft_group_notif_join), open)
        app.fieldtick.engine.android.AndroidAlarmNotifier.notifySafely(context, id, b.build())
    }

    companion object {
        const val CHANNEL = NotificationChannels.GROUP_ACTIVITY
        private const val OFFER_PREFS = "group_outing_offers"
        private const val KEY_OFFERED = "offered"
        private const val KEY_SHOWN = "shown"
        private const val MAX_OFFERS = 50
        internal fun offerId(outingHex: String) = OUTING_BASE + (outingHex.hashCode() and 0xFFFF)
        internal fun alarmId(memberHex: String) = ALARM_BASE + (memberHex.hashCode() and 0xFFFF)
        private const val OUTING_BASE = 61_000
        private const val LEFT_BASE = 62_000
        private const val ALARM_BASE = 63_000
    }
}

package app.fieldtick.ui.group

import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.engine.FakeWatch
import app.fieldtick.group.AlarmKind
import app.fieldtick.group.Group
import app.fieldtick.group.GroupAlarm
import app.fieldtick.group.OutingId
import app.fieldtick.model.AlarmLevel
import app.fieldtick.group.GroupRepository
import app.fieldtick.group.GroupSummary
import app.fieldtick.group.Outing
import app.fieldtick.group.Scenario
import app.fieldtick.group.SimNetwork
import app.fieldtick.group.SimNode
import app.fieldtick.groupui.model.GroupSettingsUi
import app.fieldtick.groupui.port.GroupSettingsPort
import app.fieldtick.notify.NotificationChannels
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * "Alex started an outing" on Jana's phone with the REAL engine: it opens that group, survives a process start (the engine
 * reports no groups until loaded) without being withdrawn or posted again, and is withdrawn once Jana joins.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class GroupNotifierRealCoreTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val nm = app.getSystemService(NotificationManager::class.java)
    private lateinit var net: SimNetwork
    private lateinit var a: SimNode
    private lateinit var b: SimNode
    private lateinit var group: Group
    private val scopes = ArrayList<CoroutineScope>()

    private class Settings : GroupSettingsPort {
        override val settings: Flow<GroupSettingsUi> = MutableStateFlow(GroupSettingsUi())
        override suspend fun update(transform: (GroupSettingsUi) -> GroupSettingsUi) {}
    }

    /** The real engine, except that no groups are reported until [loaded] (how the app's engine starts). */
    private class NotLoadedYet(val real: GroupRepository, scope: CoroutineScope) : GroupRepository by real {
        private var isLoaded = false
        private val mirror = MutableStateFlow<List<GroupSummary>>(emptyList())
        override val groups: StateFlow<List<GroupSummary>> = mirror
        init { scope.launch { real.groups.collect { if (isLoaded) mirror.value = it } } }
        fun loaded() { isLoaded = true; mirror.value = real.groups.value }
    }

    private fun scope() = net.scopeFor().also { scopes += it }
    private fun offers() = nm.activeNotifications.filter { it.notification.channelId == NotificationChannels.GROUP_ACTIVITY }

    @Before fun setUp() {
        shadowOf(app).grantPermissions("android.permission.POST_NOTIFICATIONS")
        NotificationChannels.ensure(app)
        net = SimNetwork(51)
        a = net.node("a"); b = net.node("b")
        Scenario.linkAll(net, listOf(a, b))
        group = Scenario.formGroup(net, a, listOf(b))
        for (n in listOf(a, b)) n.repo.setControlSyncWanted(true)
    }

    @After fun tearDown() { scopes.forEach { it.cancel() } }

    @Test fun theOfferOpensTheGroupSurvivesARestartAndGoesWhenJoined() {
        GroupNotifier(app, b.repo, Settings(), null).start(scope())
        net.advance(2_000)
        val o: Outing = a.exec { a.repo.startOuting(group.id, "Walk") }
        assertThat(net.until(180_000) { offers().isNotEmpty() }).isTrue()
        val offer = offers().single()
        assertThat(offer.id).isEqualTo(GroupNotifier.offerId(o.id.hex))
        val tap = shadowOf(offer.notification.contentIntent).savedIntent
        assertThat(tap.action).isEqualTo(GroupIntents.ACTION_OPEN_GROUP)
        assertThat(GroupIntents.parseOpenGroup(tap)).isEqualTo(group.id.hex)
        val posted = offer.notification

        // process death: the new notifier first sees "no groups" (engine not loaded yet)
        scopes.forEach { it.cancel() }; scopes.clear()
        b.crash(); b.restart()
        val starting = NotLoadedYet(b.repo, scope())
        GroupNotifier(app, starting, Settings(), null).start(scope())
        net.advance(2_000)
        assertThat(offers().map { it.id }).containsExactly(GroupNotifier.offerId(o.id.hex))
        starting.loaded()
        net.advance(5_000)
        // still there, and the same notification (not posted a second time)
        assertThat(offers().single().notification).isSameInstanceAs(posted)

        // Jana joins: the offer is withdrawn
        b.exec { b.repo.joinOuting(o.id, null) }
        net.advance(5_000)
        assertThat(offers()).isEmpty()
    }

    @Test fun aFriendsAlarmFloodIsCoalescedAndMirroredToTheWatchOnlyWithinTheBudget() {
        val alarms = kotlinx.coroutines.flow.MutableSharedFlow<GroupAlarm>(extraBufferCapacity = 64)
        val repo = object : GroupRepository by b.repo { override val memberAlarms = alarms }
        val settings = object : GroupSettingsPort {
            override val settings: Flow<GroupSettingsUi> = MutableStateFlow(GroupSettingsUi(notifyMemberAlarms = true, mirrorToWatch = true))
            override suspend fun update(transform: (GroupSettingsUi) -> GroupSettingsUi) {}
        }
        val watch = FakeWatch()
        var t = 1_000_000L
        GroupNotifier(app, repo, settings, watch, now = { t }).start(scope())
        net.advance(2_000)
        val o = Scenario.outing(net, a, group.id, listOf(b))
        net.advance(5_000)
        val s = b.repo.groups.value.single()
        val alex = s.members.first { it.id != s.group.me }.id
        val outing = o.id
        fun alarm(seq: Long) = GroupAlarm(
            alex, outing, seq, AlarmLevel.DANGER.ordinal, t, null, null, 5_000, AlarmKind.DOSE,
        )
        fun alarmNotes() = nm.activeNotifications.filter { it.notification.channelId == NotificationChannels.GROUP_ALARMS }
        fun text() = alarmNotes().single().notification.extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString()

        for (i in 1..5L) { alarms.tryEmit(alarm(i)); t += 1_000; net.advance(500) }
        // two alerts and two watch messages; the other three update the same notification silently
        assertThat(watch.alarms.size).isEqualTo(MemberRateLimiter.MAX_PER_MEMBER)
        assertThat(alarmNotes().map { it.id }).containsExactly(GroupNotifier.alarmId(alex.hex))
        assertThat(text()).contains("3 more")

        // a minute later the next alarm alerts (and reaches the watch) again
        t += MemberRateLimiter.WINDOW_MS
        alarms.tryEmit(alarm(6)); net.advance(500)
        assertThat(watch.alarms.size).isEqualTo(MemberRateLimiter.MAX_PER_MEMBER + 1)
        assertThat(text()).doesNotContain("more")
    }

    /**
     * Only a friend's HIGH alarm of an outing I take part in alerts me (and reaches the watch): not an alarm of an outing I have not
     * joined (the engine delivers every outing it syncs), and not a level other than DANGER (e.g. CONNECTION_LOST, which is above
     * DANGER in the enum and used to pass `level >= DANGER`).
     */
    @Test fun onlyAHighAlarmOfMyOutingAlerts() {
        val alarms = kotlinx.coroutines.flow.MutableSharedFlow<GroupAlarm>(extraBufferCapacity = 64)
        val repo = object : GroupRepository by b.repo { override val memberAlarms = alarms }
        val settings = object : GroupSettingsPort {
            override val settings: Flow<GroupSettingsUi> = MutableStateFlow(GroupSettingsUi(notifyMemberAlarms = true, mirrorToWatch = true))
            override suspend fun update(transform: (GroupSettingsUi) -> GroupSettingsUi) {}
        }
        val watch = FakeWatch()
        GroupNotifier(app, repo, settings, watch).start(scope())
        val o: Outing = a.exec { a.repo.startOuting(group.id, "Walk") }
        assertThat(net.until(180_000) { b.repo.groups.value.single().activeOuting?.id == o.id }).isTrue()
        val s = b.repo.groups.value.single()
        val alex = s.members.first { it.id != s.group.me }.id
        fun alarm(seq: Long, level: AlarmLevel) = GroupAlarm(alex, o.id, seq, level.ordinal, net.wallNow(), null, null, 5_000, AlarmKind.DOSE)
        fun alarmNotes() = nm.activeNotifications.filter { it.notification.channelId == NotificationChannels.GROUP_ALARMS }

        // Jana has not joined Alex's outing
        alarms.tryEmit(alarm(1, AlarmLevel.DANGER)); net.advance(1_000)
        assertThat(alarmNotes()).isEmpty()
        assertThat(watch.alarms).isEmpty()

        b.exec { b.repo.joinOuting(o.id, null) }
        net.advance(5_000)
        alarms.tryEmit(alarm(2, AlarmLevel.CONNECTION_LOST)); net.advance(1_000)
        alarms.tryEmit(alarm(3, AlarmLevel.WARNING)); net.advance(1_000)
        assertThat(alarmNotes()).isEmpty()
        assertThat(watch.alarms).isEmpty()

        alarms.tryEmit(alarm(4, AlarmLevel.DANGER)); net.advance(1_000)
        assertThat(alarmNotes()).hasSize(1)
        assertThat(watch.alarms).hasSize(1)
        assertThat(watch.alarms.single().level).isEqualTo(AlarmLevel.NOTICE)
    }

    @Test fun openGroupIntentsAreValidated() {
        val good = GroupIntents.openGroup(app, "0123456789abcdef0123456789abcdef")
        assertThat(GroupIntents.parseOpenGroup(good)).isEqualTo("0123456789abcdef0123456789abcdef")
        val bad = Intent(GroupIntents.ACTION_OPEN_GROUP).putExtra(GroupIntents.EXTRA_GROUP_ID, "../../etc")
        assertThat(GroupIntents.parseOpenGroup(bad)).isNull()
        val short = Intent(GroupIntents.ACTION_OPEN_GROUP).putExtra(GroupIntents.EXTRA_GROUP_ID, "abc")
        assertThat(GroupIntents.parseOpenGroup(short)).isNull()
        assertThat(GroupIntents.parseOpenGroup(Intent("other").putExtra(GroupIntents.EXTRA_GROUP_ID, "0123456789abcdef0123456789abcdef"))).isNull()
    }
}

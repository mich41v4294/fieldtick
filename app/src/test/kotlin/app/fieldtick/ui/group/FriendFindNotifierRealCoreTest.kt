package app.fieldtick.ui.group

import android.app.Application
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.group.FindSnapshot
import app.fieldtick.group.Group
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
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Friends' finds become notifications on the REAL engine (simulated network), across a process death: what was announced
 * stays announced (no repost, not withdrawn), and a find that arrives after the restart is announced.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FriendFindNotifierRealCoreTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val nm = app.getSystemService(NotificationManager::class.java)
    private lateinit var net: SimNetwork
    private lateinit var a: SimNode
    private lateinit var b: SimNode
    private lateinit var group: Group
    private lateinit var outing: Outing
    private val scopes = ArrayList<CoroutineScope>()

    private class Settings : GroupSettingsPort {
        override val settings: Flow<GroupSettingsUi> = MutableStateFlow(GroupSettingsUi())
        override suspend fun update(transform: (GroupSettingsUi) -> GroupSettingsUi) {}
    }

    private fun uuid(n: Int) = "%08x-0000-4000-8000-%012x".format(n, n)
    private fun findNotifications() = nm.activeNotifications.filter { it.notification.group == FriendFindNotifier.GROUP_KEY && it.tag != "summary" }.map { it.tag }

    private fun startNotifier(core: app.fieldtick.group.GroupRepository = a.repo) {
        val s = net.scopeFor().also { scopes += it }
        FriendFindNotifier(app, core, Settings(), now = { net.wallNow() }).start(s)
    }

    /** The real engine, except that "no outing" is reported until [loaded]: how the app's engine looks before it has loaded its groups. */
    private class NotLoadedYet(val real: app.fieldtick.group.GroupRepository) : app.fieldtick.group.GroupRepository by real {
        override val activeOuting = MutableStateFlow<app.fieldtick.group.Outing?>(null)
        fun loaded() { activeOuting.value = real.activeOuting.value }
    }

    @Before fun setUp() {
        shadowOf(app).grantPermissions("android.permission.POST_NOTIFICATIONS")
        NotificationChannels.ensure(app)
        net = SimNetwork(41)
        a = net.node("a"); b = net.node("b")
        Scenario.linkAll(net, listOf(a, b))
        group = Scenario.formGroup(net, a, listOf(b))
        outing = Scenario.outing(net, a, group.id, listOf(b))
        net.advance(5_000)
    }

    @After fun tearDown() { scopes.forEach { it.cancel() } }

    private fun findsOnA() = a.exec { a.repo.outing(outing.id).first() }.finds

    /** Jana logs a find; returns once Alex's phone has it (sync time is the engine's, not under test here). */
    private fun janaFinds(n: Int) {
        b.feed.onFind(FindSnapshot(uuid(n), net.wallNow(), 50.0 + n * 1e-4, 14.0, 5f, "Find $n", "", 3_000, 100, 2.0, 1))
        assertThat(net.until(300_000) { findsOnA().any { it.findUuid == uuid(n) } }).isTrue()
        net.advance(2_000)
    }

    @Test fun announcedFindsSurviveARestartAndNewOnesAreAnnouncedAfterIt() {
        startNotifier()
        net.advance(5_000) // the first look at the outing only remembers what is there
        janaFinds(1)
        assertThat(findNotifications()).containsExactly(uuid(1))

        // process death: the engine is rebuilt and starts with no outing until it has loaded its groups
        scopes.forEach { it.cancel() }; scopes.clear()
        a.crash(); a.restart()
        val starting = NotLoadedYet(a.repo)
        startNotifier(starting)
        net.advance(1_000)
        starting.loaded()
        net.advance(10_000)
        assertThat(findNotifications()).containsExactly(uuid(1))

        janaFinds(2)
        assertThat(findNotifications()).containsExactly(uuid(1), uuid(2))
    }

    @Test fun oneMemberCannotFloodTheShadeTheRestIsOneSilentCatchUp() {
        startNotifier()
        net.advance(5_000)
        // Jana logs five finds within seconds: two get their own notification, the other three are one catch-up line.
        for (n in 1..5) b.feed.onFind(FindSnapshot(uuid(n), net.wallNow(), 50.0 + n * 1e-4, 14.0, 5f, "Find $n", "", 3_000, 100, 2.0, 1))
        assertThat(net.until(300_000) { findsOnA().count { !it.deleted } == 5 }).isTrue()
        net.advance(2_000)
        val shown = findNotifications()
        assertThat(shown.filter { it != "catchup" }).hasSize(MemberRateLimiter.MAX_PER_MEMBER)
        val catchUp = nm.activeNotifications.single { it.tag == "catchup" }.notification
        assertThat(catchUp.extras.getCharSequence(android.app.Notification.EXTRA_TITLE).toString()).contains("3")
        // The bundle's summary counts finds, not notifications: 2 own + 3 in the catch-up line (it said "3 new finds").
        val summary = nm.activeNotifications.single { it.tag == "summary" }.notification
        assertThat(summary.extras.getCharSequence(android.app.Notification.EXTRA_TITLE).toString()).isEqualTo("5 new finds from friends")
        // A minute later Jana's next find has its own notification again.
        net.advance(MemberRateLimiter.WINDOW_MS)
        janaFinds(6)
        assertThat(findNotifications()).contains(uuid(6))
    }

    @Test fun aDeletedFindIsWithdrawnAndTheEndOfTheOutingClearsTheRest() {
        startNotifier()
        net.advance(5_000)
        janaFinds(1); janaFinds(2)
        assertThat(findNotifications()).containsExactly(uuid(1), uuid(2))
        b.feed.onFindDeleted(uuid(1))
        // the stores drop a deleted find from the snapshot
        assertThat(net.until(300_000) { findsOnA().none { it.findUuid == uuid(1) && !it.deleted } }).isTrue()
        net.advance(2_000)
        assertThat(findNotifications()).containsExactly(uuid(2))
        a.exec { a.repo.leaveOuting(outing.id) }
        net.advance(5_000)
        assertThat(findNotifications()).isEmpty()
    }
}

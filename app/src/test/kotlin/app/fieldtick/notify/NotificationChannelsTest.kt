package app.fieldtick.notify

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.ui.group.GroupFindIntents
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NotificationChannelsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val nm get() = context.getSystemService(NotificationManager::class.java)

    @Before fun grantNotifications() {
        shadowOf(context as Application).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    @Test fun everyChannelAndGroupIsCreatedOnceAndAssignedToItsGroup() {
        NotificationChannels.ensure(context)
        NotificationChannels.ensure(context) // idempotent: no duplicates
        val channels = nm.notificationChannels.associateBy { it.id }
        assertThat(channels.keys).containsAtLeastElementsIn(NotificationChannels.specs.map { it.id })
        assertThat(nm.notificationChannels.map { it.id }.toSet()).isEqualTo(NotificationChannels.specs.map { it.id }.toSet() + channels.keys.filter { it == "miscellaneous" })
        val groups = nm.notificationChannelGroups.map { it.id }
        assertThat(groups).containsExactlyElementsIn(ChannelGroup.entries.map { it.id })
        for (spec in NotificationChannels.specs) assertThat(channels.getValue(spec.id).group).isEqualTo(spec.group.id)
        assertThat(NotificationChannels.specs.map { it.id }).containsNoDuplicates()
    }

    @Test fun theFriendFindsChannelIsASocialDefaultImportanceChannelOfTheGroupGroup() {
        val s = NotificationChannels.spec(NotificationChannels.GROUP_FINDS)!!
        assertThat(s.group).isEqualTo(ChannelGroup.GROUP)
        assertThat(s.importance).isEqualTo(NotificationManager.IMPORTANCE_DEFAULT)
        val alarm = NotificationChannels.spec(NotificationChannels.ALARM)!!
        assertThat(alarm.importance).isEqualTo(NotificationManager.IMPORTANCE_HIGH)
        assertThat(NotificationChannels.spec(NotificationChannels.LIVE)!!.importance).isEqualTo(NotificationManager.IMPORTANCE_LOW)
    }

    @Test fun retiredChannelsAreDeletedAndOthersKept() {
        // The retired list is empty today; the mechanism removes exactly the ids it lists.
        val deleted = ArrayList<String>()
        NotificationChannels.migrate(listOf("live", "old-channel")) { deleted += it }
        assertThat(deleted).isEqualTo(NotificationChannels.RETIRED.filter { it in listOf("live", "old-channel") })
        assertThat(NotificationChannels.RETIRED).containsNoneIn(NotificationChannels.specs.map { it.id })
    }

    @Test fun theUsersChoiceOfImportanceIsNotOverriddenOnTheNextStart() {
        NotificationChannels.ensure(context)
        nm.createNotificationChannel(NotificationChannel(NotificationChannels.GROUP_FINDS, "x", NotificationManager.IMPORTANCE_NONE))
        NotificationChannels.ensure(context)
        assertThat(nm.getNotificationChannel(NotificationChannels.GROUP_FINDS).importance).isEqualTo(NotificationManager.IMPORTANCE_NONE)
        assertThat(NotificationChannels.canPost(context, NotificationChannels.GROUP_FINDS)).isFalse()
        assertThat(NotificationChannels.blockOf(context, NotificationChannels.GROUP_FINDS)).isEqualTo(NotificationChannels.Block.CHANNEL)
        assertThat(NotificationChannels.stateOf(context, NotificationChannels.GROUP_FINDS)).isEqualTo(NotificationChannels.State.OFF)
    }

    @Test fun postingIsSuppressedWhenTheAppSwitchIsOff() {
        NotificationChannels.ensure(context)
        assertThat(NotificationChannels.canPost(context, NotificationChannels.ALARM)).isTrue()
        shadowOf(nm).setNotificationsEnabled(false)
        assertThat(NotificationChannels.blockOf(context, NotificationChannels.ALARM)).isEqualTo(NotificationChannels.Block.APP)
        assertThat(NotificationChannels.canPost(context, NotificationChannels.ALARM)).isFalse()
    }

    @Test fun decisionTable() {
        val none = NotificationManager.IMPORTANCE_NONE
        val d = NotificationChannels::decide
        assertThat(d(false, true, 3, false)).isEqualTo(NotificationChannels.Block.APP)
        assertThat(d(true, false, 3, false)).isEqualTo(NotificationChannels.Block.APP)
        assertThat(d(true, true, none, false)).isEqualTo(NotificationChannels.Block.CHANNEL)
        assertThat(d(true, true, 3, true)).isEqualTo(NotificationChannels.Block.CHANNEL)
        assertThat(d(true, true, 3, false)).isEqualTo(NotificationChannels.Block.NONE)
        assertThat(d(true, true, null, false)).isEqualTo(NotificationChannels.Block.NONE)
    }

    @Test fun stateLabels() {
        val s = { i: Int, blocked: Boolean -> NotificationChannels.stateOf(i, blocked) }
        assertThat(s(NotificationManager.IMPORTANCE_NONE, false)).isEqualTo(NotificationChannels.State.OFF)
        assertThat(s(NotificationManager.IMPORTANCE_LOW, false)).isEqualTo(NotificationChannels.State.SILENT)
        assertThat(s(NotificationManager.IMPORTANCE_DEFAULT, false)).isEqualTo(NotificationChannels.State.ON)
        assertThat(s(NotificationManager.IMPORTANCE_HIGH, false)).isEqualTo(NotificationChannels.State.ALERT)
        assertThat(s(NotificationManager.IMPORTANCE_HIGH, true)).isEqualTo(NotificationChannels.State.OFF)
    }

    @Test fun settingsDeepLinksTargetTheChannelAndTheApp() {
        val channel = NotificationChannels.channelSettingsIntent(context, NotificationChannels.GROUP_FINDS)
        assertThat(channel.action).isEqualTo(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
        assertThat(channel.getStringExtra(Settings.EXTRA_CHANNEL_ID)).isEqualTo(NotificationChannels.GROUP_FINDS)
        assertThat(channel.getStringExtra(Settings.EXTRA_APP_PACKAGE)).isEqualTo(context.packageName)
        val app = NotificationChannels.appSettingsIntent(context)
        assertThat(app.action).isEqualTo(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        assertThat(app.getStringExtra(Settings.EXTRA_APP_PACKAGE)).isEqualTo(context.packageName)
    }

    @Test fun groupFindIntentsAreDistinctAndValidated() {
        val uuid = "123e4567-e89b-42d3-a456-426614174000"
        val show = GroupFindIntents.intent(context, uuid, navigate = false)
        val nav = GroupFindIntents.intent(context, uuid, navigate = true)
        assertThat(show.filterEquals(nav)).isFalse() // distinct PendingIntents for tap/show vs navigate
        assertThat(GroupFindIntents.parse(show)).isEqualTo(uuid to false)
        assertThat(GroupFindIntents.parse(nav)).isEqualTo(uuid to true)
        // Untrusted extras: wrong action, bad uuid, missing uuid.
        assertThat(GroupFindIntents.parse(Intent(Intent.ACTION_VIEW).putExtra(GroupFindIntents.EXTRA_UUID, uuid))).isNull()
        assertThat(GroupFindIntents.parse(Intent(GroupFindIntents.ACTION).putExtra(GroupFindIntents.EXTRA_UUID, "../../etc"))).isNull()
        assertThat(GroupFindIntents.parse(Intent(GroupFindIntents.ACTION))).isNull()
        assertThat(GroupFindIntents.parse(null)).isNull()
    }
}

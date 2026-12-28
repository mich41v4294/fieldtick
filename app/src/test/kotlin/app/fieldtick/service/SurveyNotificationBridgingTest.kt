package app.fieldtick.service

import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.wearbridge.GuardStatus
import app.fieldtick.wearbridge.WearPaths
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The survey notification carries the bridge tag the watch app turns off (no second live notification on a watch
 * with the FieldTick watch app), and stays bridged for watches without the app.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SurveyNotificationBridgingTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun build(guard: GuardStatus?) = NotificationCompat.Builder(context, "test")
        .setSmallIcon(android.R.drawable.stat_notify_sync)
        .setOngoing(true)
        .surveyWatchBridging(guard)
        .build()

    @Test fun carriesTheSurveyBridgeTag() {
        val n = build(null)
        assertThat(NotificationCompat.WearableExtender(n).bridgeTag).isEqualTo(WearPaths.SURVEY_NOTIFICATION_BRIDGE_TAG)
    }

    @Test fun bridgedWhileNoWatchGuardRuns() {
        // No watch app (never reported), or its guard is not up: a watch may still need the bridged copy.
        for (g in listOf(null, GuardStatus.IDLE, GuardStatus.REFUSED, GuardStatus.STOPPED_BY_USER, GuardStatus.AUTO_STOPPED)) {
            assertThat(NotificationCompat.getLocalOnly(build(g))).isFalse()
        }
    }

    @Test fun localOnlyWhileTheWatchGuardShowsItsOwnNotification() {
        assertThat(NotificationCompat.getLocalOnly(build(GuardStatus.RUNNING))).isTrue()
        assertThat(surveyNotificationLocalOnly(GuardStatus.RUNNING)).isTrue()
        assertThat(surveyNotificationLocalOnly(null)).isFalse()
    }
}

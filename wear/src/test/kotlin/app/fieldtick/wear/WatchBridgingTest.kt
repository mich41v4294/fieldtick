package app.fieldtick.wear

import androidx.test.core.app.ApplicationProvider
import app.fieldtick.wearbridge.WearPaths
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The watch app turns off bridging of the phone's survey notification only; alarms and the rest stay bridged. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WatchBridgingTest {
    @Test fun excludesOnlyTheSurveyNotification() {
        val c = WatchBridging.config(ApplicationProvider.getApplicationContext())
        assertThat(c.isBridgingEnabled).isTrue()
        assertThat(c.excludedTags).containsExactly(WearPaths.SURVEY_NOTIFICATION_BRIDGE_TAG)
    }

    @Test fun applyNeverThrows() {
        // Not a watch under Robolectric: BridgingManager refuses, and start-up must not care.
        WatchBridging.apply(ApplicationProvider.getApplicationContext())
    }
}

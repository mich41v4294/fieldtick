package app.fieldtick.wear

import androidx.test.core.app.ApplicationProvider
import app.fieldtick.wearbridge.PinpointMessage
import app.fieldtick.wearbridge.PinpointTrend
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PinpointStoreTest {
    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private fun msg(trend: PinpointTrend = PinpointTrend.STEADY, atPeak: Boolean = false, active: Boolean = true, waiting: Boolean = false, epoch: Long? = null) =
        PinpointMessage(1, active, waiting, atPeak, audio = true, percent = 50, holdPercent = 60, trend = trend, surveyEpoch = epoch)

    @Before fun reset() { PinpointStore.resetForTest(); LiveStore.resetForTest() }

    @Test fun cues() {
        assertThat(PinpointStore.cue(null, msg(PinpointTrend.HOTTER))).isEqualTo(PinpointCue.HOTTER)
        assertThat(PinpointStore.cue(msg(PinpointTrend.HOTTER), msg(PinpointTrend.HOTTER))).isNull() // no repeat while it stays hotter
        assertThat(PinpointStore.cue(msg(PinpointTrend.HOTTER), msg(PinpointTrend.COLDER))).isEqualTo(PinpointCue.COLDER)
        assertThat(PinpointStore.cue(msg(PinpointTrend.STEADY), msg(PinpointTrend.COLDER))).isNull()
        assertThat(PinpointStore.cue(msg(PinpointTrend.HOTTER), msg(PinpointTrend.STEADY, atPeak = true))).isEqualTo(PinpointCue.AT_PEAK)
        assertThat(PinpointStore.cue(msg(atPeak = true), msg(atPeak = true))).isNull()
        assertThat(PinpointStore.cue(null, msg(waiting = true, trend = PinpointTrend.HOTTER))).isNull()
        assertThat(PinpointStore.cue(msg(), msg(active = false))).isNull()
    }

    @Test fun hapticPatternsAreDistinctAndShort() {
        val all = PinpointCue.entries.map { PinpointHaptics.pattern(it).toList() }
        assertThat(all.toSet()).hasSize(3)
        assertThat(all.all { it.sum() < 500 }).isTrue()
    }

    @Test fun storesWhileActive_forgetsWhenTheMessageSaysSo_andExpires() {
        PinpointStore.onMessage(context, msg(), now = 1_000)
        assertThat(PinpointStore.state.value).isNotNull()
        assertThat(PinpointStore.active(now = 1_000 + PinpointStore.FRESH_MS)).isNotNull()
        assertThat(PinpointStore.active(now = 1_000 + PinpointStore.FRESH_MS + 1)).isNull() // a silent phone ends the mode
        PinpointStore.onMessage(context, msg(active = false), now = 2_000)
        assertThat(PinpointStore.state.value).isNull()
    }

    @Test fun anOlderSurveyEpochIsIgnored() {
        assertThat(LiveStore.acceptEpoch(5)).isTrue()
        PinpointStore.onMessage(context, msg(epoch = 4), now = 1_000)
        assertThat(PinpointStore.state.value).isNull()
        PinpointStore.onMessage(context, msg(epoch = 5), now = 1_000)
        assertThat(PinpointStore.state.value).isNotNull()
    }
}

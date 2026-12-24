package app.fieldtick.wear.audio

import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AudioConfig
import app.fieldtick.model.LinkState
import app.fieldtick.wear.logic.Freshness
import app.fieldtick.wear.logic.WatchSpeakerRules
import app.fieldtick.wearbridge.LiveFrame
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WatchAudioTest {
    private fun frame() = LiveFrame(
        timestampMs = 0,
        doseRateMicroSvH = 1f,
        cps = 20f,
        cpsErrPct = 1f,
        backgroundRatio = 1f,
        link = LinkState.CONNECTED,
        alarm = AlarmLevel.NONE,
        deviceBatteryPct = 80,
        muted = false,
    )

    @Test fun readingAgeMakesTheSpeakerEnvironmentNonLive() {
        val freshness = WatchAudio.freshness(frame(), ageMs = 0, readingAgeMs = 6_000, phoneReachable = true)
        assertThat(freshness).isEqualTo(Freshness.LAGGING)
        assertThat(WatchSpeakerRules.sessionLive(true, LinkState.CONNECTED, freshness)).isFalse()
    }

    @Test fun emptyAnnouncementSelectionStaysEmpty() {
        val config = WatchAudio.announcementConfig(AudioConfig(announceItems = emptySet()))
        assertThat(config.announceItems).isEmpty()
    }
}

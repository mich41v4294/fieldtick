package app.fieldtick.wear.logic

import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LinkState
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FreshnessTest {
    @Test fun noFrameYet() {
        assertThat(FreshnessRules.classify(null, Long.MAX_VALUE)).isEqualTo(Freshness.NO_DATA_YET)
    }

    @Test fun liveLaggingSilentBoundaries() {
        val c = LinkState.CONNECTED
        assertThat(FreshnessRules.classify(c, 0)).isEqualTo(Freshness.LIVE)
        assertThat(FreshnessRules.classify(c, 5_000)).isEqualTo(Freshness.LIVE)
        assertThat(FreshnessRules.classify(c, 5_001)).isEqualTo(Freshness.LAGGING)
        assertThat(FreshnessRules.classify(c, 15_000)).isEqualTo(Freshness.LAGGING)
        assertThat(FreshnessRules.classify(c, 15_001)).isEqualTo(Freshness.SILENT)
    }

    @Test fun sessionEndedWinsOverAge() {
        assertThat(FreshnessRules.classify(LinkState.DISCONNECTED, 1_000_000)).isEqualTo(Freshness.SESSION_ENDED)
        assertThat(FreshnessRules.classify(LinkState.DISCONNECTED, 0)).isEqualTo(Freshness.SESSION_ENDED)
    }

    @Test fun detectorOfflineWhilePhoneTalks() {
        for (l in listOf(LinkState.SCANNING, LinkState.CONNECTING, LinkState.RECONNECTING, LinkState.NO_DATA)) {
            assertThat(FreshnessRules.classify(l, 1_000)).isEqualTo(Freshness.DETECTOR_OFFLINE)
            // ...but a silent phone is still SILENT, whatever its last link state.
            assertThat(FreshnessRules.classify(l, 20_000)).isEqualTo(Freshness.SILENT)
        }
    }

    @Test fun customThresholds() {
        assertThat(FreshnessRules.classify(LinkState.CONNECTED, 3_000, lagMs = 2_000, silentMs = 10_000)).isEqualTo(Freshness.LAGGING)
        assertThat(FreshnessRules.classify(LinkState.CONNECTED, 11_000, lagMs = 2_000, silentMs = 10_000)).isEqualTo(Freshness.SILENT)
    }

    @Test fun unreachablePhoneIsSilentAfterLag() {
        val c = LinkState.CONNECTED
        assertThat(FreshnessRules.classify(c, 4_000, phoneReachable = false)).isEqualTo(Freshness.LIVE)
        assertThat(FreshnessRules.classify(c, 6_000, phoneReachable = false)).isEqualTo(Freshness.SILENT)
        assertThat(FreshnessRules.classify(c, 6_000, phoneReachable = true)).isEqualTo(Freshness.LAGGING)
        assertThat(FreshnessRules.classify(c, 6_000, phoneReachable = null)).isEqualTo(Freshness.LAGGING)
        // UI (classify) and guard (phoneLost) agree.
        for (age in listOf(1_000L, 5_001L, 9_000L, 15_001L)) for (r in listOf(true, false, null)) {
            assertThat(FreshnessRules.classify(c, age, phoneReachable = r) == Freshness.SILENT)
                .isEqualTo(FreshnessRules.phoneLost(true, age, r))
        }
    }

    @Test fun displayLevel() {
        assertThat(FreshnessRules.displayLevel(Freshness.SILENT, AlarmLevel.NONE)).isEqualTo(AlarmLevel.CONNECTION_LOST)
        assertThat(FreshnessRules.displayLevel(Freshness.LIVE, AlarmLevel.DANGER)).isEqualTo(AlarmLevel.DANGER)
        assertThat(FreshnessRules.displayLevel(Freshness.LAGGING, AlarmLevel.NOTICE)).isEqualTo(AlarmLevel.NOTICE)
        assertThat(FreshnessRules.displayLevel(Freshness.SESSION_ENDED, AlarmLevel.DANGER)).isEqualTo(AlarmLevel.NONE)
        assertThat(FreshnessRules.displayLevel(Freshness.NO_DATA_YET, null)).isEqualTo(AlarmLevel.NONE)
    }

    @Test fun phoneLostRules() {
        // Not armed: never.
        assertThat(FreshnessRules.phoneLost(false, 60_000, false)).isFalse()
        // Armed: after 15 s of silence.
        assertThat(FreshnessRules.phoneLost(true, 15_000, null)).isFalse()
        assertThat(FreshnessRules.phoneLost(true, 15_001, null)).isTrue()
        assertThat(FreshnessRules.phoneLost(true, 15_001, true)).isTrue()
        // Data Layer says unreachable: alarm already after 5 s.
        assertThat(FreshnessRules.phoneLost(true, 4_000, false)).isFalse()
        assertThat(FreshnessRules.phoneLost(true, 5_001, false)).isTrue()
        // Reachable but quiet for a few seconds: no alarm yet.
        assertThat(FreshnessRules.phoneLost(true, 6_000, true)).isFalse()
    }

    /** The phone relays at 1 Hz (SurveyEngine tuning.watchRelayMs); a few dropped frames must not flicker the UI. */
    @Test fun oneHertzRelayToleratesDroppedFrames() {
        val relayMs = 1_000L
        val c = LinkState.CONNECTED
        // Up to 4 consecutive frames lost (plus delivery jitter) still shows LIVE.
        assertThat(FreshnessRules.classify(c, 5 * relayMs)).isEqualTo(Freshness.LIVE)
        // The guard never calls the phone lost while it is reachable and less than 15 frames were missed.
        assertThat(FreshnessRules.phoneLost(armed = true, ageMs = 15 * relayMs, phoneReachable = true)).isFalse()
        assertThat(FreshnessRules.phoneLost(armed = true, ageMs = 15 * relayMs + 1, phoneReachable = true)).isTrue()
        // Unreachable phone: lost after the lag window instead.
        assertThat(FreshnessRules.phoneLost(armed = true, ageMs = 5 * relayMs + 1, phoneReachable = false)).isTrue()
    }
}

package app.fieldtick.audio.speech

import app.fieldtick.audio.SpokenReading
import app.fieldtick.model.AnnounceItem
import app.fieldtick.model.AudioConfig
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AnnouncementSchedulerTest {

    private fun r(dose: Double) = SpokenReading(doseRateMicroSvH = dose, cps = dose * 77)

    /** Feeds readings every 500 ms from [from] to [to]; returns the times it said "speak". */
    private fun AnnouncementScheduler.drive(from: Long, to: Long, value: (Long) -> Double): List<Long> {
        val spoken = mutableListOf<Long>()
        var t = from
        while (t <= to) {
            val reading = r(value(t))
            if (onReading(t, reading)) {
                spoken += t
                markAnnounced(t, reading)
            }
            t += 500
        }
        return spoken
    }

    @Test
    fun firstAnnouncementAfterOneIntervalThenOnlyOnChange() {
        val s = AnnouncementScheduler(AudioConfig())
        s.start(0)
        val spoken = s.drive(0, 300_000) { 0.15 }
        assertThat(spoken).containsExactly(60_000L)
    }

    @Test
    fun changeAboveThresholdIsSpokenOncePerInterval() {
        val s = AnnouncementScheduler(AudioConfig())
        s.start(0)
        // 0.15 until 90 s, then 0.30 (+100 %).
        val spoken = s.drive(0, 300_000) { t -> if (t < 90_000) 0.15 else 0.30 }
        assertThat(spoken).containsExactly(60_000L, 120_000L).inOrder()
    }

    @Test
    fun smallChangesAreNotSpoken() {
        val s = AnnouncementScheduler(AudioConfig())
        s.start(0)
        val spoken = s.drive(0, 300_000) { t -> if (t < 90_000) 0.15 else 0.17 } // +13 %
        assertThat(spoken).containsExactly(60_000L)
    }

    @Test
    fun zeroMinChangeAlwaysSpeaksAtInterval() {
        val s = AnnouncementScheduler(AudioConfig(announceMinChangePct = 0, announceIntervalS = 30))
        s.start(0)
        assertThat(s.drive(0, 120_000) { 0.1 }).containsExactly(30_000L, 60_000L, 90_000L, 120_000L)
    }

    @Test
    fun disabledNeverSpeaks() {
        val s = AnnouncementScheduler(AudioConfig(announceEnabled = false))
        s.start(0)
        assertThat(s.drive(0, 300_000) { t -> t / 1000.0 }).isEmpty()
    }

    @Test
    fun nearZeroNoiseIsNotAChange() {
        val s = AnnouncementScheduler(AudioConfig())
        s.start(0)
        // 0.010 ↔ 0.013 is +30 % relative but below the 0.02 µSv/h floor.
        val spoken = s.drive(0, 300_000) { t -> if ((t / 1000) % 2 == 0L) 0.010 else 0.013 }
        assertThat(spoken).hasSize(1)
    }

    @Test
    fun usesCpsWhenDoseRateNotSelected() {
        val cfg = AudioConfig(announceItems = setOf(AnnounceItem.CPS))
        val s = AnnouncementScheduler(cfg)
        s.start(0)
        val spoken = s.drive(0, 200_000) { t -> if (t < 90_000) 0.2 else 0.5 }
        assertThat(spoken).containsExactly(60_000L, 120_000L)
    }

    @Test
    fun alarmBlocksPeriodicUntilHoldoffEnds() {
        val s = AnnouncementScheduler(AudioConfig(announceMinChangePct = 0))
        s.start(0)
        s.alarmSpeechStarted(59_000)
        assertThat(s.onReading(60_000, r(1.0))).isFalse()
        assertThat(s.isAlarmPending).isTrue()
        s.alarmSpeechFinished(63_000)
        assertThat(s.onReading(65_000, r(1.0))).isFalse() // within 8 s holdoff
        assertThat(s.onReading(71_000, r(1.0))).isTrue()
    }

    @Test
    fun minGapAfterOtherSpeech() {
        val s = AnnouncementScheduler(AudioConfig(announceMinChangePct = 0))
        s.start(0)
        s.markOtherSpeech(58_000)
        assertThat(s.onReading(60_000, r(1.0))).isFalse()
        assertThat(s.onReading(63_000, r(1.0))).isTrue()
    }

    @Test
    fun requestsAreDebouncedAndResetThePeriodicTimer() {
        val s = AnnouncementScheduler(AudioConfig())
        s.start(0)
        assertThat(s.requestNow(10_000)).isTrue()
        s.markAnnounced(10_000, r(0.15))
        assertThat(s.requestNow(10_800)).isFalse()
        assertThat(s.requestNow(12_000)).isTrue()
        s.markAnnounced(12_000, r(0.15))
        // Periodic compares with what was heard on request: unchanged → nothing at 72 s.
        assertThat(s.drive(12_500, 200_000) { 0.15 }).isEmpty()
    }

    @Test
    fun configChangeAppliesImmediately() {
        val s = AnnouncementScheduler(AudioConfig(announceIntervalS = 600))
        s.start(0)
        assertThat(s.onReading(61_000, r(0.2))).isFalse()
        s.config = AudioConfig(announceIntervalS = 60)
        assertThat(s.onReading(61_500, r(0.2))).isTrue()
    }
}

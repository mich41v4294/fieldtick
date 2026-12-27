package app.fieldtick.car

import app.fieldtick.audio.speech.SpeechLanguage
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CarAlertPolicyTest {
    private val hot = CarCue.Hotspot(0.4)

    @Test fun confirmationsAlwaysSpeakButNotTwiceInASecond() {
        val p = CarAlertPolicy()
        assertThat(p.offer(CarCue.DriveStarted, 0)).isTrue()
        assertThat(p.offer(CarCue.SpotMarked, 500)).isFalse()
        assertThat(p.offer(CarCue.SpotMarked, 1_000)).isTrue()
        assertThat(p.offer(CarCue.DriveStopped, 60_000)).isTrue()
    }

    @Test fun informationalCuesNeedEightSecondsBetweenThem() {
        val p = CarAlertPolicy()
        assertThat(p.offer(CarCue.LinkLost, 0)).isTrue()
        assertThat(p.offer(CarCue.GpsLost, 7_999)).isFalse()
        assertThat(p.offer(CarCue.GpsLost, 8_000)).isTrue()
    }

    @Test fun theSameKindHasItsOwnLongerGapAndIsDroppedNotQueued() {
        val p = CarAlertPolicy()
        assertThat(p.offer(hot, 0)).isTrue()
        assertThat(p.offer(hot, 10_000)).isFalse() // 20 s for hotspots
        assertThat(p.offer(hot, 19_999)).isFalse()
        assertThat(p.offer(hot, 20_000)).isTrue()
        // Too fast: once a minute.
        assertThat(p.offer(CarCue.TooFast, 30_000)).isTrue()
        assertThat(p.offer(CarCue.TooFast, 70_000)).isFalse()
        assertThat(p.offer(CarCue.TooFast, 90_000)).isTrue()
    }

    @Test fun aRejectedCueDoesNotStartTheGapOfTheNext() {
        val p = CarAlertPolicy()
        assertThat(p.offer(CarCue.LinkLost, 0)).isTrue()
        assertThat(p.offer(CarCue.GpsLost, 5_000)).isFalse()
        assertThat(p.offer(CarCue.GpsLost, 8_000)).isTrue() // measured from the spoken cue, not the dropped one
    }

    @Test fun atMostSixCuesPerMinute() {
        val p = CarAlertPolicy()
        val schedule = listOf(
            0 to hot, 8 to CarCue.LinkLost, 16 to CarCue.LinkBack, 24 to CarCue.GpsLost, 32 to CarCue.TooFast, 40 to hot,
            48 to CarCue.LinkLost, 56 to CarCue.LinkBack, 60 to CarCue.LinkLost,
        )
        val spoken = schedule.map { (s, c) -> p.offer(c, s * 1000L) }
        assertThat(spoken).containsExactly(true, true, true, true, true, true, false, false, true).inOrder()
    }

    @Test fun aHotspotRightAfterAConfirmationIsDropped() {
        val p = CarAlertPolicy()
        assertThat(p.offer(CarCue.SpotMarked, 10_000)).isTrue()
        assertThat(p.offer(hot, 12_000)).isFalse()
        assertThat(p.offer(hot, 13_000)).isTrue()
    }

    @Test fun confirmationsDoNotUseUpTheInformationalBudget() {
        val p = CarAlertPolicy()
        repeat(20) { assertThat(p.offer(CarCue.SpotMarked, it * 2_000L)).isTrue() }
        assertThat(p.offer(CarCue.LinkLost, 41_000)).isTrue()
    }

    @Test fun resetForgetsEverything() {
        val p = CarAlertPolicy()
        p.offer(hot, 0)
        p.reset()
        assertThat(p.offer(hot, 1)).isTrue()
    }

    @Test fun everyPhraseIsShortInEveryLanguage() {
        val cues = listOf(
            CarCue.DriveStarted, CarCue.DriveStopped, CarCue.SpotMarked, CarCue.SpotNotMarked, CarCue.TooFast,
            CarCue.LinkLost, CarCue.LinkBack, CarCue.GpsLost, CarCue.Hotspot(0.0), CarCue.Hotspot(0.31), CarCue.Hotspot(1.0),
            CarCue.Hotspot(2.0), CarCue.Hotspot(7.45), CarCue.Hotspot(123.4), CarCue.Hotspot(1_250.0),
        )
        for (lang in SpeechLanguage.entries) for (c in cues) {
            val t = CarPhrases.text(c, lang)
            assertThat(t.trim().split(Regex("\\s+")).size).isAtMost(CarPhrases.MAX_WORDS)
            assertThat(t).endsWith(".")
        }
    }

    @Test fun hotspotNumbersAndUnitsInflect() {
        fun en(d: Double) = CarPhrases.text(CarCue.Hotspot(d), SpeechLanguage.EN)
        fun cs(d: Double) = CarPhrases.text(CarCue.Hotspot(d), SpeechLanguage.CS)
        fun sk(d: Double) = CarPhrases.text(CarCue.Hotspot(d), SpeechLanguage.SK)
        assertThat(en(0.314)).isEqualTo("Hotspot, 0.31 microsieverts per hour.")
        assertThat(en(1.0)).isEqualTo("Hotspot, 1 microsievert per hour.")
        assertThat(en(7.46)).isEqualTo("Hotspot, 7.5 microsieverts per hour.")
        assertThat(en(123.4)).isEqualTo("Hotspot, 123 microsieverts per hour.")
        assertThat(cs(0.314)).isEqualTo("Anomálie, 0,31 mikrosievertu za hodinu.")
        assertThat(cs(2.0)).isEqualTo("Anomálie, 2 mikrosiverty za hodinu.")
        assertThat(cs(12.0)).isEqualTo("Anomálie, 12 mikrosievertů za hodinu.")
        assertThat(sk(0.5)).isEqualTo("Anomália, 0,5 mikrosievertu za hodinu.")
        assertThat(sk(3.0)).isEqualTo("Anomália, 3 mikrosieverty za hodinu.")
        assertThat(sk(15.0)).isEqualTo("Anomália, 15 mikrosievertov za hodinu.")
    }
}

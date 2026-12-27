package app.fieldtick.audio.speech

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class GuidancePhrasesTest {
    private val all = listOf(
        GuidanceSpeech.SweepNextLine(3, 12), GuidanceSpeech.SweepNextLine(3, 9, ring = true, deltaM = 2), GuidanceSpeech.SweepNextLine(4, 9, true, -1), GuidanceSpeech.SweepOffLine(6, true), GuidanceSpeech.SweepOffLine(6, false),
        GuidanceSpeech.SweepBackOnLine, GuidanceSpeech.SweepAllDone, GuidanceSpeech.NavArrived,
    ) + GuideTurn.entries.map { GuidanceSpeech.NavDistance(120, it) }

    @Test fun everyPhraseExistsInEveryLanguageWithoutPlaceholders() {
        for (lang in SpeechLanguage.entries) for (s in all) {
            val t = GuidancePhrases.text(s, lang)
            assertThat(t).isNotEmpty()
            assertThat(t).doesNotContain("{")
            assertThat(t).doesNotContain("null")
            assertThat(t).endsWith(".")
        }
    }

    @Test fun ringsSayHowMuchHigherOrLower() {
        val up = GuidanceSpeech.SweepNextLine(3, 9, ring = true, deltaM = 2)
        assertThat(GuidancePhrases.text(up, SpeechLanguage.EN)).isEqualTo("Ring 3 of 9, about 2 metres higher.")
        assertThat(GuidancePhrases.text(up, SpeechLanguage.CS)).isEqualTo("Okruh 3 z 9, asi o 2 metry výše.")
        assertThat(GuidancePhrases.text(up, SpeechLanguage.SK)).isEqualTo("Okruh 3 z 9, približne o 2 metre vyššie.")
        assertThat(GuidancePhrases.text(GuidanceSpeech.SweepNextLine(4, 9, true, -1), SpeechLanguage.EN)).isEqualTo("Ring 4 of 9, about 1 metre lower.")
    }

    @Test fun numbersAppearAndCzechSlovakPluralsAreRight() {
        assertThat(GuidancePhrases.text(GuidanceSpeech.SweepNextLine(3, 12), SpeechLanguage.CS)).isEqualTo("Linie 3 z 12.")
        for ((n, cs, sk) in listOf(
            Triple(1, "1 metr", "1 meter"), Triple(2, "2 metry", "2 metre"), Triple(4, "4 metry", "4 metre"),
            Triple(5, "5 metrů", "5 metrov"), Triple(20, "20 metrů", "20 metrov"), Triple(0, "0 metrů", "0 metrov"),
        )) {
            assertThat(GuidancePhrases.metres(n, SpeechLanguage.CS)).isEqualTo(cs)
            assertThat(GuidancePhrases.metres(n, SpeechLanguage.SK)).isEqualTo(sk)
        }
        assertThat(GuidancePhrases.metres(1, SpeechLanguage.EN)).isEqualTo("1 metre")
        assertThat(GuidancePhrases.metres(30, SpeechLanguage.EN)).isEqualTo("30 metres")
    }

    @Test fun longDistancesAreSpokenInHalfKilometres() {
        assertThat(GuidancePhrases.distance(950, SpeechLanguage.EN)).isEqualTo("950 metres")
        assertThat(GuidancePhrases.distance(1000, SpeechLanguage.EN)).isEqualTo("1 kilometre")
        assertThat(GuidancePhrases.distance(1480, SpeechLanguage.EN)).isEqualTo("1.5 kilometres")
        assertThat(GuidancePhrases.distance(1480, SpeechLanguage.CS)).isEqualTo("1,5 kilometru")
        assertThat(GuidancePhrases.distance(2000, SpeechLanguage.CS)).isEqualTo("2 kilometry")
        assertThat(GuidancePhrases.distance(5200, SpeechLanguage.SK)).isEqualTo("5 kilometrov")
        assertThat(GuidancePhrases.distance(2600, SpeechLanguage.SK)).isEqualTo("2,5 kilometra")
    }

    @Test fun offLineSaysWhichWayToSteer() {
        assertThat(GuidancePhrases.text(GuidanceSpeech.SweepOffLine(6, true), SpeechLanguage.EN)).contains("right")
        assertThat(GuidancePhrases.text(GuidanceSpeech.SweepOffLine(6, false), SpeechLanguage.CS)).contains("vlevo")
        assertThat(GuidancePhrases.text(GuidanceSpeech.SweepOffLine(6, false), SpeechLanguage.SK)).contains("vľavo")
    }
}

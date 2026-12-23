package app.fieldtick.audio

import app.fieldtick.audio.speech.SpeechLanguage
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Locale

class TtsVoiceProbeTest {
    @Test fun localeSpeaksMatchesBcp47AndIso639Codes() {
        assertThat(Locale.forLanguageTag("cs-CZ").speaks(SpeechLanguage.CS)).isTrue()
        assertThat(Locale.forLanguageTag("cs").speaks(SpeechLanguage.CS)).isTrue()
        assertThat(Locale.forLanguageTag("ces").speaks(SpeechLanguage.CS)).isTrue()
        assertThat(Locale.forLanguageTag("sk-SK").speaks(SpeechLanguage.SK)).isTrue()
        assertThat(Locale.forLanguageTag("slk").speaks(SpeechLanguage.SK)).isTrue()
        assertThat(Locale.forLanguageTag("en-US").speaks(SpeechLanguage.EN)).isTrue()
        assertThat(Locale.forLanguageTag("en-US").speaks(SpeechLanguage.CS)).isFalse()
        assertThat(Locale.forLanguageTag("de-DE").speaks(SpeechLanguage.CS)).isFalse()
    }
}

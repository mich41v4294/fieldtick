package app.fieldtick.audio.speech

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RockPromptsTest {
    @Test
    fun everyPromptHasTextInEveryLanguage() {
        for (lang in SpeechLanguage.entries) {
            for (p in RockPrompt.entries) {
                val t = RockPrompts.text(p, lang)
                assertThat(t).isNotEmpty()
                assertThat(t).doesNotContain("{")
            }
        }
        assertThat(RockPrompts.text(RockPrompt.COUNTING, SpeechLanguage.CS)).contains("tři minuty")
    }
}

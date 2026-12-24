package app.fieldtick.ui.diagnostics

import app.fieldtick.R
import app.fieldtick.ui.connect.TextResolver
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AudioDiagnosticMessagesTest {
    private val text = TextResolver { id, args -> "$id:${args.joinToString(",")}" }

    @Test
    fun localizesAudioDiagnosticsAndKeepsDynamicValues() {
        assertThat(AudioDiagnosticMessages.localize("input route changed to USB adapter", text))
            .isEqualTo("${R.string.audio_diag_route_changed}:USB adapter")
        assertThat(AudioDiagnosticMessages.localize("audio input is silent: no readings until a signal returns", text))
            .isEqualTo("${R.string.audio_diag_input_silent}:")
        assertThat(AudioDiagnosticMessages.localize("noisy surroundings: 62.0 % of the time masked, counts less precise", text))
            .isEqualTo("${R.string.audio_diag_noisy}:62.0")
    }

    @Test
    fun leavesDiagnosticsFromOtherDriversUntouched() {
        assertThat(AudioDiagnosticMessages.localize("Raysid overload flag set; values dropped", text)).isNull()
    }
}

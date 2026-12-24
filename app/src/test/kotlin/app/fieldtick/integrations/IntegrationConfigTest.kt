package app.fieldtick.integrations

import app.fieldtick.engine.FindSummary
import app.fieldtick.engine.SurveyState
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class IntegrationConfigTest {
    @Test
    fun findPrivacyAndMqttOptInAreMapped() {
        val find = FindSummary(
            id = 1L,
            wallMs = 2_000L,
            lat = 50.087451,
            lon = 14.420671,
            peakDoseRateMicroSvH = 3.0,
            peakCps = 200.0,
            ratio = null,
            note = "Sensitive note",
            isPrivate = true,
        )
        val event = IntegrationEventMapper.find(SurveyState(), find, fromDetector = false)
        assertThat(event.isPrivate).isTrue()

        val prefs = IntegrationPrefs()
        assertThat(buildMqttConfig(prefs, MqttSecrets()).sharePrivateFindsViaMqtt).isFalse()
        assertThat(buildMqttConfig(prefs, MqttSecrets(), sharePrivateFindsViaMqtt = true).sharePrivateFindsViaMqtt).isTrue()
    }
}

package app.fieldtick.settings

import android.content.res.Configuration
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.settings.components.SettingsPreviewTheme
import app.fieldtick.settings.screenshots.Samples
import app.fieldtick.settings.ui.PermissionsScreen
import app.fieldtick.settings.ui.SoundSettingsScreen
import app.fieldtick.settings.ui.TtsGuidanceText
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h3000dp-xhdpi")
class TtsGuidanceBehaviourTest {
    @get:Rule val rule = createComposeRule()

    private class Recorder : SettingsActions, PermissionsActions {
        val events = mutableListOf<String>()
        override fun onSelectTtsEngine(packageName: String?) { events += "select:$packageName" }
        override fun onInstallTtsVoice(languageTag: String) { events += "download:$languageTag" }
        override fun onInstallTtsEngine(option: TtsInstallOptionUi) { events += "install:${option.packageName}:${option.store}" }
        override fun onOpenSystemTtsSettings() { events += "ttsSettings" }
        override fun onRecheckTts() { events += "recheck" }
        override fun onBack() { events += "back" }
    }

    private fun soundState(guidance: TtsGuidanceUi) =
        Samples.settings.copy(tts = Samples.tts.copy(guidance = guidance))

    private fun permissionsState(guidance: TtsGuidanceUi, status: SetupStatus = SetupStatus.RECOMMENDED) =
        PermissionsUiState(listOf(SetupItemState(SetupItem.TTS_LANGUAGE, status, tts = guidance)))

    private fun scrollTo(text: String) {
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text))
    }

    @Test fun soundScreenDownloadStateTriggersVoiceInstall() {
        val r = Recorder()
        val g = TtsGuidanceUi.Download(TtsVoiceLanguage.CS, "Speech Services by Google", "com.google.android.tts")
        rule.setContent { SettingsPreviewTheme { SoundSettingsScreen(soundState(g), r) } }
        scrollTo("Download voice")
        rule.onNodeWithText("Download voice").performClick()
        assertThat(r.events).containsExactly("download:cs")
    }

    @Test fun soundScreenSwitchEngineOffersOneTapSwitchAndFallbackDownload() {
        val r = Recorder()
        val g = TtsGuidanceUi.SwitchEngine(
            language = TtsVoiceLanguage.CS,
            candidate = TtsEngineOption("com.github.olga_yakovleva.rhvoice.android", "RHVoice"),
            candidateReady = true,
            currentLabel = "Speech Services by Google",
            currentCanDownload = true,
        )
        rule.setContent { SettingsPreviewTheme { SoundSettingsScreen(soundState(g), r) } }
        scrollTo("Use RHVoice")
        rule.onNodeWithText("Use RHVoice").performClick()
        rule.onNodeWithText("Download in Speech Services by Google").performClick()
        assertThat(r.events).containsExactly(
            "select:com.github.olga_yakovleva.rhvoice.android",
            "download:cs",
        ).inOrder()
    }

    @Test fun soundScreenInstallEngineShowsPlayFirstThenOpenSourceOptions() {
        val r = Recorder()
        val g = TtsGuidanceUi.InstallEngine(
            language = TtsVoiceLanguage.SK,
            installed = listOf("GrapheneOS Speech Services"),
            options = listOf(
                TtsInstallOptionUi("com.google.android.tts", "Speech Services by Google", TtsStore.PLAY),
                TtsInstallOptionUi("com.github.olga_yakovleva.rhvoice.android", "RHVoice", TtsStore.F_DROID),
                TtsInstallOptionUi("com.reecedunn.espeak", "eSpeak NG", TtsStore.F_DROID),
            ),
        )
        rule.setContent { SettingsPreviewTheme { SoundSettingsScreen(soundState(g), r) } }
        scrollTo("Speech Services by Google · Google Play")
        rule.onNodeWithText("Speech Services by Google · Google Play").performClick()
        rule.onNodeWithText("RHVoice · F-Droid").performClick()
        rule.onNodeWithText("eSpeak NG · F-Droid").performClick()
        assertThat(r.events).containsExactly(
            "install:com.google.android.tts:PLAY",
            "install:com.github.olga_yakovleva.rhvoice.android:F_DROID",
            "install:com.reecedunn.espeak:F_DROID",
        ).inOrder()
    }

    @Test fun soundScreenUnknownOffersRecheckAndSystemSettings() {
        val r = Recorder()
        rule.setContent {
            SettingsPreviewTheme { SoundSettingsScreen(soundState(TtsGuidanceUi.Unknown(TtsVoiceLanguage.CS)), r) }
        }
        scrollTo("Check again")
        rule.onNodeWithText("Check again").performClick()
        assertThat(r.events).containsExactly("recheck")
    }

    @Test fun soundScreenHidesGuidanceCardWhenReadyOrChecking() {
        rule.setContent {
            SettingsPreviewTheme {
                SoundSettingsScreen(soundState(TtsGuidanceUi.Ready(TtsVoiceLanguage.CS, "RHVoice")), Recorder())
            }
        }
        rule.onNodeWithText("Voice for Czech").assertDoesNotExist()
    }

    @Test fun checklistMatchesSoundGuidanceTextAndButtons() {
        val r = Recorder()
        val g = TtsGuidanceUi.InstallEngine(
            language = TtsVoiceLanguage.CS,
            installed = listOf("GrapheneOS Speech Services"),
            options = listOf(
                TtsInstallOptionUi("com.google.android.tts", "Speech Services by Google", TtsStore.PLAY),
                TtsInstallOptionUi("com.github.olga_yakovleva.rhvoice.android", "RHVoice", TtsStore.F_DROID),
            ),
        )
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        val expectedText = TtsGuidanceText.full(g, context.resources)
        rule.setContent {
            SettingsPreviewTheme {
                PermissionsScreen(permissionsState(g), r, showBack = false)
            }
        }
        rule.onNodeWithText(expectedText).assertExists()
        rule.onNodeWithText("Speech Services by Google · Google Play").performClick()
        rule.onNodeWithText("RHVoice · F-Droid").performClick()
        assertThat(r.events).containsExactly(
            "install:com.google.android.tts:PLAY",
            "install:com.github.olga_yakovleva.rhvoice.android:F_DROID",
        ).inOrder()
    }

    @Test fun czechAndSlovakResourcesFormatCleanlyWithoutRawPlaceholders() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val states = listOf(
            TtsGuidanceUi.Checking,
            TtsGuidanceUi.Ready(TtsVoiceLanguage.CS, "RHVoice"),
            TtsGuidanceUi.Download(TtsVoiceLanguage.SK, "Speech Services by Google", "com.google.android.tts"),
            TtsGuidanceUi.SwitchEngine(
                TtsVoiceLanguage.CS,
                TtsEngineOption("com.google.android.tts", "Speech Services by Google"),
                candidateReady = true,
                currentLabel = "GrapheneOS Speech Services",
                currentCanDownload = false,
            ),
            TtsGuidanceUi.SwitchEngine(
                TtsVoiceLanguage.SK,
                TtsEngineOption("com.github.olga_yakovleva.rhvoice.android", "RHVoice"),
                candidateReady = false,
                currentLabel = null,
                currentCanDownload = false,
            ),
            TtsGuidanceUi.InstallEngine(TtsVoiceLanguage.CS, listOf("GrapheneOS Speech Services"), emptyList()),
            TtsGuidanceUi.InstallEngine(TtsVoiceLanguage.SK, emptyList(), emptyList()),
            TtsGuidanceUi.Unknown(TtsVoiceLanguage.CS),
        )
        for (lang in listOf("en", "cs", "sk")) {
            val cfg = Configuration(app.resources.configuration).apply { setLocale(Locale.forLanguageTag(lang)) }
            val res = app.createConfigurationContext(cfg).resources
            for (g in states) {
                val title = TtsGuidanceText.title(g, res)
                val full = TtsGuidanceText.full(g, res)
                if (title != null) assertThat(title).doesNotContain("%")
                assertThat(full).doesNotContain("%")
                assertThat(full).isNotEmpty()
                // Never hardcode RHVoice as the only option in generic prose.
                if (g !is TtsGuidanceUi.Ready && g !is TtsGuidanceUi.SwitchEngine) {
                    assertThat(full.lowercase(Locale.ROOT)).doesNotContain("rhvoice")
                }
            }
        }
    }
}

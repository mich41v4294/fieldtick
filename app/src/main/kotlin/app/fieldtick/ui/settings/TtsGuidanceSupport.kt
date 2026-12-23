package app.fieldtick.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.speech.tts.TextToSpeech
import app.fieldtick.audio.speech.EngineStore
import app.fieldtick.audio.speech.SpeechLanguage
import app.fieldtick.audio.speech.StoreAvailability
import app.fieldtick.audio.speech.VoiceGuidance
import app.fieldtick.settings.TtsEngineOption
import app.fieldtick.settings.TtsGuidanceUi
import app.fieldtick.settings.TtsInstallOptionUi
import app.fieldtick.settings.TtsStore
import app.fieldtick.settings.TtsVoiceLanguage
import app.fieldtick.ui.connect.startActivitySafely
import java.util.Locale

/** The language announcements should be in: the chosen one, else the app/phone language; English if FieldTick has no phrases for it. */
internal fun wantedSpeechLanguage(ttsLanguageTag: String?, locale: Locale = Locale.getDefault()): SpeechLanguage =
    SpeechLanguage.forTag(ttsLanguageTag ?: locale.toLanguageTag()) ?: SpeechLanguage.EN

internal fun SpeechLanguage.toUi(): TtsVoiceLanguage = when (this) {
    SpeechLanguage.EN -> TtsVoiceLanguage.EN
    SpeechLanguage.CS -> TtsVoiceLanguage.CS
    SpeechLanguage.SK -> TtsVoiceLanguage.SK
}

internal fun VoiceGuidance.toUi(): TtsGuidanceUi = when (this) {
    VoiceGuidance.Checking -> TtsGuidanceUi.Checking
    is VoiceGuidance.Ready -> TtsGuidanceUi.Ready(language.toUi(), engine.label)
    is VoiceGuidance.Download -> TtsGuidanceUi.Download(language.toUi(), engine.label, engine.packageName)
    is VoiceGuidance.SwitchEngine -> TtsGuidanceUi.SwitchEngine(
        language = language.toUi(),
        candidate = TtsEngineOption(candidate.packageName, candidate.label),
        candidateReady = candidateReady,
        currentLabel = current?.label,
        currentCanDownload = currentCanDownload,
    )
    is VoiceGuidance.InstallEngine -> TtsGuidanceUi.InstallEngine(
        language = language.toUi(),
        installed = withoutVoice.map { it.label },
        options = options.map {
            TtsInstallOptionUi(it.engine.packageName, it.engine.displayName, if (it.store == EngineStore.PLAY) TtsStore.PLAY else TtsStore.F_DROID)
        },
    )
    is VoiceGuidance.Unknown -> TtsGuidanceUi.Unknown(language.toUi())
}

/** Intents behind the speech guidance buttons (store pages, voice download, system TTS settings). */
internal object TtsLinks {
    private const val PLAY_STORE = "com.android.vending"
    const val TTS_SETTINGS_ACTION = "com.android.settings.TTS_SETTINGS"

    /** Which stores this phone can open. Capability checks only: no guessing from the OS name. */
    fun stores(context: Context): StoreAvailability {
        val pm = context.packageManager
        val play = runCatching { pm.getApplicationInfo(PLAY_STORE, 0).enabled }.getOrDefault(false)
        val fdroid = runCatching { fdroidIntent("org.fdroid.fdroid").resolveActivity(pm) != null }.getOrDefault(true)
        return StoreAvailability(play = play, fdroid = fdroid)
    }

    /** Opens the store page of [option]; false if nothing could open it. */
    fun openStore(context: Context, option: TtsInstallOptionUi): Boolean = when (option.store) {
        TtsStore.PLAY ->
            context.startActivitySafely(
                Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${option.packageName}")).setPackage(PLAY_STORE),
            ) || context.startActivitySafely(
                Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=${option.packageName}")),
            )
        // The F-Droid client (and its forks) handle f-droid.org links; otherwise the browser opens the page.
        TtsStore.F_DROID -> context.startActivitySafely(fdroidIntent(option.packageName))
    }

    /** Asks [enginePackage] to download voice data; falls back to the system text-to-speech screen. */
    fun installVoice(context: Context, enginePackage: String?): Boolean {
        val install = Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).apply { if (enginePackage != null) setPackage(enginePackage) }
        return context.startActivitySafely(install) || openTtsSettings(context)
    }

    fun openTtsSettings(context: Context): Boolean =
        context.startActivitySafely(Intent(TTS_SETTINGS_ACTION)) || context.startActivitySafely(Intent(android.provider.Settings.ACTION_SETTINGS))

    private fun fdroidIntent(pkg: String) =
        Intent(Intent.ACTION_VIEW, Uri.parse("https://f-droid.org/packages/$pkg/")).addCategory(Intent.CATEGORY_BROWSABLE)
}

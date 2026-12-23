package app.fieldtick.audio.speech

/**
 * What one speech engine can do for one language.
 *
 * Derived from `TextToSpeech.isLanguageAvailable` and the engine's voice list (see [VoiceGuide.classify]).
 */
enum class VoiceSupport {
    /** An offline voice is installed: speech works right now, also without network. */
    READY,
    /** The engine knows the language, but the voice data isn't downloaded (or only a network voice exists). */
    MISSING_DATA,
    /** The engine has no voice for the language at all. */
    NOT_SUPPORTED,
    /** The engine didn't answer (not bound in time, crashed). */
    UNKNOWN,
}

/** An installed speech engine and what it can do for each phrase language. */
data class EngineVoices(
    val packageName: String,
    val label: String,
    val support: Map<SpeechLanguage, VoiceSupport>,
) {
    fun supportFor(language: SpeechLanguage): VoiceSupport = support[language] ?: VoiceSupport.UNKNOWN
}

/** Where an engine can be installed from. */
enum class EngineStore { PLAY, F_DROID }

/**
 * Engines FieldTick can suggest when no installed engine speaks a language. Only used to *offer* installs (and to
 * know that a freshly installed engine without voice packs can still download one); what an installed engine can do
 * is always read from the engine itself.
 */
enum class KnownEngine(
    val packageName: String,
    /** Name as the store shows it (brand name, not translated). */
    val displayName: String,
    val languages: Set<SpeechLanguage>,
    val stores: List<EngineStore>,
) {
    /** Stock Android engine on most phones; voices are downloaded in its settings. */
    GOOGLE("com.google.android.tts", "Speech Services by Google", SpeechLanguage.entries.toSet(), listOf(EngineStore.PLAY)),
    /** Free/open-source; Czech and Slovak voice packs are downloaded inside the app. */
    RHVOICE(
        "com.github.olga_yakovleva.rhvoice.android", "RHVoice",
        setOf(SpeechLanguage.EN, SpeechLanguage.CS, SpeechLanguage.SK), listOf(EngineStore.PLAY, EngineStore.F_DROID),
    ),
    /** Free/open-source, robotic but tiny; all languages built in. */
    ESPEAK_NG("com.reecedunn.espeak", "eSpeak NG", SpeechLanguage.entries.toSet(), listOf(EngineStore.F_DROID)),
    ;

    companion object {
        fun forPackage(packageName: String): KnownEngine? = entries.firstOrNull { it.packageName == packageName }
    }
}

/** One "install this engine from that store" suggestion. */
data class InstallOption(val engine: KnownEngine, val store: EngineStore)

/** Which stores this device can open. */
data class StoreAvailability(
    /** The Google Play Store app is installed and enabled. */
    val play: Boolean,
    /** An F-Droid link can be opened (F-Droid client or a browser). */
    val fdroid: Boolean,
)

/** What the user should do so that [language] is spoken. */
sealed interface VoiceGuidance {
    /** The engines haven't been probed yet. */
    data object Checking : VoiceGuidance

    /** The engine in use speaks [language] offline. */
    data class Ready(val language: SpeechLanguage, val engine: EngineVoices) : VoiceGuidance

    /** The engine in use knows [language] but its voice isn't downloaded: offer to download it in [engine]. */
    data class Download(val language: SpeechLanguage, val engine: EngineVoices) : VoiceGuidance

    /**
     * Another installed engine ([candidate]) speaks [language] ([candidateReady]) or can after a download.
     * [current] is the engine in use (null if unknown); [currentCanDownload] means downloading in it is an option too.
     */
    data class SwitchEngine(
        val language: SpeechLanguage,
        val candidate: EngineVoices,
        val candidateReady: Boolean,
        val current: EngineVoices?,
        val currentCanDownload: Boolean,
    ) : VoiceGuidance

    /**
     * No installed engine speaks [language]. [withoutVoice] are the installed engines that can't (empty = no engine
     * at all); [options] are engines to install, best first (may be empty if no store can be opened).
     */
    data class InstallEngine(
        val language: SpeechLanguage,
        val withoutVoice: List<EngineVoices>,
        val options: List<InstallOption>,
    ) : VoiceGuidance

    /** The engines didn't answer, so nothing can be said. */
    data class Unknown(val language: SpeechLanguage) : VoiceGuidance
}

/** Facts about one voice of an engine, as `TextToSpeech.getVoices()` reports it. */
data class VoiceFacts(
    /** The voice's locale is the language being checked. */
    val matchesLanguage: Boolean,
    /** `features` contains `TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED`. */
    val notInstalled: Boolean,
    /** `isNetworkConnectionRequired`. */
    val networkRequired: Boolean,
)

/** Turns an engine inventory into [VoiceGuidance]. Pure; the Android probing lives in `:core:audio`. */
object VoiceGuide {
    /** `TextToSpeech.LANG_MISSING_DATA`. */
    const val LANG_MISSING_DATA = -1
    /** `TextToSpeech.LANG_AVAILABLE` (country/variant results are higher). */
    const val LANG_AVAILABLE = 0

    /**
     * Classifies an engine for one language from `isLanguageAvailable` ([availability]) and its voices ([voices], null
     * if the engine doesn't list voices). A voice that is network-only counts as [VoiceSupport.MISSING_DATA]: in the
     * field there often is no signal, so only an offline voice is "ready".
     */
    fun classify(availability: Int?, voices: List<VoiceFacts>?): VoiceSupport {
        val own = voices.orEmpty().filter { it.matchesLanguage }
        return when {
            own.any { !it.notInstalled && !it.networkRequired } -> VoiceSupport.READY
            own.isNotEmpty() -> VoiceSupport.MISSING_DATA
            availability == null -> VoiceSupport.UNKNOWN
            availability == LANG_MISSING_DATA -> VoiceSupport.MISSING_DATA
            // Engines that don't list voices (or list them under other locales) but say yes.
            availability >= LANG_AVAILABLE -> VoiceSupport.READY
            else -> VoiceSupport.NOT_SUPPORTED
        }
    }

    /**
     * What to do so that [language] is spoken.
     *
     * @param engines installed engines (null = not probed yet).
     * @param currentEngine package of the engine in use (the selected one or the system default).
     * @param currentFailed the engine in use doesn't work at all (bind failure): it is never [VoiceGuidance.Ready].
     *
     * Precedence: ready in the current engine → ready in another engine (switching works offline at once) →
     * download in the current engine → download in another engine → install an engine.
     */
    fun resolve(
        language: SpeechLanguage,
        engines: List<EngineVoices>?,
        currentEngine: String?,
        stores: StoreAvailability,
        currentFailed: Boolean = false,
    ): VoiceGuidance {
        if (engines == null) return VoiceGuidance.Checking
        val all = engines.map { upgradeKnown(it, language) }
        val current = all.firstOrNull { it.packageName == currentEngine }
        val currentSupport = if (currentFailed) VoiceSupport.NOT_SUPPORTED else current?.supportFor(language)
        val others = all.filter { it !== current }
        if (current != null && currentSupport == VoiceSupport.READY) return VoiceGuidance.Ready(language, current)
        val currentCanDownload = current != null && currentSupport == VoiceSupport.MISSING_DATA
        others.firstOrNull { it.supportFor(language) == VoiceSupport.READY }?.let {
            return VoiceGuidance.SwitchEngine(language, it, candidateReady = true, current, currentCanDownload)
        }
        if (currentCanDownload) return VoiceGuidance.Download(language, current!!)
        others.firstOrNull { it.supportFor(language) == VoiceSupport.MISSING_DATA }?.let {
            return VoiceGuidance.SwitchEngine(language, it, candidateReady = false, current, currentCanDownload = false)
        }
        val anyUnknown = (current != null && currentSupport == VoiceSupport.UNKNOWN) ||
            others.any { it.supportFor(language) == VoiceSupport.UNKNOWN }
        // Engines that didn't answer might well have the voice: don't send the user shopping on a guess.
        if (anyUnknown) return VoiceGuidance.Unknown(language)
        return VoiceGuidance.InstallEngine(language, all, installOptions(language, all.map { it.packageName }.toSet(), stores))
    }

    /** Engines to suggest for [language], best first: Play before F-Droid, installed ones left out. */
    fun installOptions(language: SpeechLanguage, installed: Set<String>, stores: StoreAvailability): List<InstallOption> =
        KnownEngine.entries
            .filter { language in it.languages && it.packageName !in installed }
            .flatMap { e -> e.stores.map { InstallOption(e, it) } }
            .filter { (it.store == EngineStore.PLAY && stores.play) || (it.store == EngineStore.F_DROID && stores.fdroid) }
            .sortedBy { it.store.ordinal }

    /**
     * A known engine that offers [language] as a download but reports it as unsupported until a voice pack is
     * installed (RHVoice right after install) is treated as [VoiceSupport.MISSING_DATA], so the user is sent to
     * download the voice in it rather than to install yet another engine.
     */
    private fun upgradeKnown(e: EngineVoices, language: SpeechLanguage): EngineVoices {
        val known = KnownEngine.forPackage(e.packageName) ?: return e
        if (language !in known.languages || e.supportFor(language) != VoiceSupport.NOT_SUPPORTED) return e
        return e.copy(support = e.support + (language to VoiceSupport.MISSING_DATA))
    }
}

package app.fieldtick.audio.speech

import app.fieldtick.audio.speech.SpeechLanguage.CS
import app.fieldtick.audio.speech.SpeechLanguage.EN
import app.fieldtick.audio.speech.SpeechLanguage.SK
import app.fieldtick.audio.speech.VoiceSupport.MISSING_DATA
import app.fieldtick.audio.speech.VoiceSupport.NOT_SUPPORTED
import app.fieldtick.audio.speech.VoiceSupport.READY
import app.fieldtick.audio.speech.VoiceSupport.UNKNOWN
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class VoiceGuideTest {
    private val playAndFdroid = StoreAvailability(play = true, fdroid = true)
    private val fdroidOnly = StoreAvailability(play = false, fdroid = true)

    // Fake engine inventories, as real phones report them.
    private val graphene = EngineVoices("app.grapheneos.speechservices", "GrapheneOS Speech Services", mapOf(EN to READY, CS to NOT_SUPPORTED, SK to NOT_SUPPORTED))
    private val googleCsMissing = EngineVoices(KnownEngine.GOOGLE.packageName, "Speech Services by Google", mapOf(EN to READY, CS to MISSING_DATA, SK to MISSING_DATA))
    private val googleCsReady = googleCsMissing.copy(support = mapOf(EN to READY, CS to READY, SK to MISSING_DATA))
    private val rhvoiceCs = EngineVoices(KnownEngine.RHVOICE.packageName, "RHVoice", mapOf(EN to READY, CS to READY, SK to NOT_SUPPORTED))
    private val rhvoiceNoPacks = EngineVoices(KnownEngine.RHVOICE.packageName, "RHVoice", mapOf(EN to NOT_SUPPORTED, CS to NOT_SUPPORTED, SK to NOT_SUPPORTED))
    private val samsung = EngineVoices("com.samsung.SMT", "Samsung text-to-speech engine", mapOf(EN to READY, CS to MISSING_DATA, SK to NOT_SUPPORTED))

    private fun resolve(lang: SpeechLanguage, current: EngineVoices?, vararg others: EngineVoices, stores: StoreAvailability = playAndFdroid) =
        VoiceGuide.resolve(lang, listOfNotNull(current) + others, current?.packageName, stores)

    // ---- classify ------------------------------------------------------------------------------

    @Test fun anOfflineVoiceIsReady() {
        val v = listOf(VoiceFacts(true, notInstalled = false, networkRequired = false))
        assertThat(VoiceGuide.classify(-2, v)).isEqualTo(READY)
    }

    @Test fun notInstalledOrNetworkOnlyVoicesNeedADownload() {
        assertThat(VoiceGuide.classify(1, listOf(VoiceFacts(true, notInstalled = true, networkRequired = false)))).isEqualTo(MISSING_DATA)
        assertThat(VoiceGuide.classify(1, listOf(VoiceFacts(true, notInstalled = false, networkRequired = true)))).isEqualTo(MISSING_DATA)
    }

    @Test fun withoutVoicesTheAvailabilityCodeDecides() {
        assertThat(VoiceGuide.classify(1, emptyList())).isEqualTo(READY)
        assertThat(VoiceGuide.classify(-1, null)).isEqualTo(MISSING_DATA)
        assertThat(VoiceGuide.classify(-2, listOf(VoiceFacts(false, false, false)))).isEqualTo(NOT_SUPPORTED)
        assertThat(VoiceGuide.classify(null, null)).isEqualTo(UNKNOWN)
    }

    // ---- resolve -------------------------------------------------------------------------------

    @Test fun notProbedYetIsChecking() {
        assertThat(VoiceGuide.resolve(CS, null, null, playAndFdroid)).isEqualTo(VoiceGuidance.Checking)
    }

    @Test fun stockPixelGoogleWithCzechNotDownloadedOffersTheDownload() {
        val g = resolve(CS, googleCsMissing)
        assertThat(g).isEqualTo(VoiceGuidance.Download(CS, googleCsMissing))
    }

    @Test fun googleWithTheVoiceIsReady() {
        assertThat(resolve(CS, googleCsReady)).isEqualTo(VoiceGuidance.Ready(CS, googleCsReady))
    }

    @Test fun grapheneOsDefaultOnlyOffersEnginesToInstallWithPlayFirst() {
        val g = resolve(SK, graphene) as VoiceGuidance.InstallEngine
        assertThat(g.withoutVoice).containsExactly(graphene)
        assertThat(g.options).containsExactly(
            InstallOption(KnownEngine.GOOGLE, EngineStore.PLAY),
            InstallOption(KnownEngine.RHVOICE, EngineStore.PLAY),
            InstallOption(KnownEngine.RHVOICE, EngineStore.F_DROID),
            InstallOption(KnownEngine.ESPEAK_NG, EngineStore.F_DROID),
        ).inOrder()
    }

    @Test fun withoutPlayOnlyFdroidEnginesAreOffered() {
        val g = resolve(CS, graphene, stores = fdroidOnly) as VoiceGuidance.InstallEngine
        assertThat(g.options).containsExactly(
            InstallOption(KnownEngine.RHVOICE, EngineStore.F_DROID),
            InstallOption(KnownEngine.ESPEAK_NG, EngineStore.F_DROID),
        ).inOrder()
        val none = resolve(CS, graphene, stores = StoreAvailability(play = false, fdroid = false)) as VoiceGuidance.InstallEngine
        assertThat(none.options).isEmpty()
    }

    @Test fun englishOnGrapheneOsIsReady() {
        assertThat(resolve(EN, graphene)).isEqualTo(VoiceGuidance.Ready(EN, graphene))
    }

    @Test fun rhvoiceInstalledButNotSelectedOffersTheSwitch() {
        val g = resolve(CS, graphene, rhvoiceCs)
        assertThat(g).isEqualTo(VoiceGuidance.SwitchEngine(CS, rhvoiceCs, candidateReady = true, current = graphene, currentCanDownload = false))
    }

    @Test fun aReadyOtherEngineBeatsDownloadingInTheCurrentOne() {
        val g = resolve(CS, googleCsMissing, rhvoiceCs) as VoiceGuidance.SwitchEngine
        assertThat(g.candidate).isEqualTo(rhvoiceCs)
        assertThat(g.currentCanDownload).isTrue()
    }

    @Test fun rhvoiceWithoutVoicePacksCountsAsDownloadable() {
        val g = resolve(SK, rhvoiceNoPacks)
        assertThat(g).isInstanceOf(VoiceGuidance.Download::class.java)
        // ...also when it isn't the engine in use: switch to it, then download.
        val s = resolve(SK, graphene, rhvoiceNoPacks) as VoiceGuidance.SwitchEngine
        assertThat(s.candidateReady).isFalse()
    }

    @Test fun samsungDecidesFromWhatItReports() {
        assertThat(resolve(CS, samsung)).isEqualTo(VoiceGuidance.Download(CS, samsung))
        val sk = resolve(SK, samsung) as VoiceGuidance.InstallEngine
        assertThat(sk.withoutVoice).containsExactly(samsung)
        assertThat(sk.options.first()).isEqualTo(InstallOption(KnownEngine.GOOGLE, EngineStore.PLAY))
    }

    @Test fun installedEnginesAreNotSuggestedAgain() {
        val googleNoSk = googleCsMissing.copy(support = mapOf(SK to NOT_SUPPORTED))
        val g = VoiceGuide.resolve(SK, listOf(graphene, googleNoSk), graphene.packageName, playAndFdroid, currentFailed = false)
        // Google is known to offer Slovak: treated as downloadable, so the user is sent there, not to the store.
        assertThat(g).isInstanceOf(VoiceGuidance.SwitchEngine::class.java)
        val options = VoiceGuide.installOptions(SK, setOf(KnownEngine.GOOGLE.packageName), playAndFdroid)
        assertThat(options.map { it.engine }).doesNotContain(KnownEngine.GOOGLE)
    }

    @Test fun noEngineAtAllOffersInstalls() {
        val g = VoiceGuide.resolve(CS, emptyList(), null, playAndFdroid) as VoiceGuidance.InstallEngine
        assertThat(g.withoutVoice).isEmpty()
        assertThat(g.options).isNotEmpty()
    }

    @Test fun aFailedCurrentEngineIsNeverReady() {
        val g = VoiceGuide.resolve(CS, listOf(googleCsReady, rhvoiceCs), googleCsReady.packageName, playAndFdroid, currentFailed = true)
        assertThat(g).isEqualTo(VoiceGuidance.SwitchEngine(CS, rhvoiceCs, true, googleCsReady, false))
    }

    @Test fun anEngineThatDidNotAnswerMakesTheResultUnknown() {
        val silent = graphene.copy(support = emptyMap())
        assertThat(resolve(CS, silent)).isEqualTo(VoiceGuidance.Unknown(CS))
        // ...but a definite answer elsewhere still helps.
        assertThat(resolve(CS, silent, rhvoiceCs)).isInstanceOf(VoiceGuidance.SwitchEngine::class.java)
    }

    @Test fun anUnknownCurrentEngineFallsBackToAnyEngine() {
        // Current package not among the probed engines (uninstalled): any ready engine is offered.
        val g = VoiceGuide.resolve(CS, listOf(graphene, rhvoiceCs), "gone.engine", playAndFdroid)
        assertThat(g).isEqualTo(VoiceGuidance.SwitchEngine(CS, rhvoiceCs, true, null, false))
    }
}

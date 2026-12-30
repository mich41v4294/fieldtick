package app.fieldtick.ui.onboarding

import android.Manifest
import android.app.NotificationManager
import android.location.LocationManager
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.fieldtick.FieldTickApp
import app.fieldtick.R
import app.fieldtick.audio.TtsInventory
import app.fieldtick.audio.TtsVoiceProbe
import app.fieldtick.audio.speech.StoreAvailability
import app.fieldtick.audio.speech.VoiceGuide
import app.fieldtick.engine.SurveyCommands
import app.fieldtick.engine.SurveyState
import app.fieldtick.model.AppSettings
import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.settings.PermissionsUiState
import app.fieldtick.settings.SetupItem
import app.fieldtick.settings.TtsGuidanceUi
import app.fieldtick.ui.connect.BatteryExemption
import app.fieldtick.ui.connect.SurveyPermissions
import app.fieldtick.ui.connect.TextResolver
import app.fieldtick.ui.connect.bluetoothEnabled
import app.fieldtick.ui.diagnostics.UiPrefsAccess
import app.fieldtick.ui.diagnostics.access
import app.fieldtick.ui.settings.TtsLinks
import app.fieldtick.ui.settings.toUi
import app.fieldtick.ui.settings.wantedSpeechLanguage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Reads the system state behind the checklist (watch fields are filled in by the ViewModel). */
interface SetupProbe {
    suspend fun snapshot(): SetupSnapshot
    /** Probes every installed speech engine; if [expectedEngine] is set, waits briefly for the announcer to switch first. */
    suspend fun tts(expectedEngine: String? = null): TtsInventory?
    /** Which stores this device can open for speech engine install suggestions. */
    fun stores(): StoreAvailability = StoreAvailability(play = true, fdroid = true)
}

class AndroidSetupProbe(private val app: FieldTickApp) : SetupProbe {
    override suspend fun snapshot(): SetupSnapshot = withContext(Dispatchers.Default) {
        val nm = app.getSystemService(NotificationManager::class.java)
        val sdk = Build.VERSION.SDK_INT
        SetupSnapshot(
            sdkInt = sdk,
            bluetoothGranted = SurveyPermissions.bluetoothGranted(app),
            bluetoothOn = app.bluetoothEnabled(),
            notificationPermission = sdk < Build.VERSION_CODES.TIRAMISU || SurveyPermissions.granted(app, Manifest.permission.POST_NOTIFICATIONS),
            notificationsEnabled = NotificationManagerCompat.from(app).areNotificationsEnabled(),
            alarmChannelEnabled = runCatching {
                nm.getNotificationChannel(FieldTickApp.CHANNEL_ALARM)?.importance != NotificationManager.IMPORTANCE_NONE
            }.getOrDefault(true),
            fineLocation = SurveyPermissions.granted(app, Manifest.permission.ACCESS_FINE_LOCATION),
            coarseLocation = SurveyPermissions.granted(app, Manifest.permission.ACCESS_COARSE_LOCATION),
            locationEnabled = runCatching { app.getSystemService(LocationManager::class.java).isLocationEnabled }.getOrDefault(true),
            ignoringBatteryOptimisations = BatteryExemption.isExempt(app),
            canPostPromoted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) runCatching { nm.canPostPromotedNotifications() }.getOrNull() else null,
        )
    }

    /** Probes every installed speech engine (same probe and guidance rules as Settings › Sound). */
    override suspend fun tts(expectedEngine: String?): TtsInventory {
        val announcer = withContext(Dispatchers.Main) { app.graph.audio.announcer() }
        if (expectedEngine != null) {
            withTimeoutOrNull(TTS_WAIT_MS) {
                announcer.state.first { (it.ready || it.failed) && it.enginePackage == expectedEngine }
            }
        }
        if (announcer.state.value.ready) {
            withContext(Dispatchers.IO) { runCatching { announcer.refreshLanguage() } }
        }
        return TtsVoiceProbe(app).inventory(announcer)
    }

    override fun stores(): StoreAvailability = TtsLinks.stores(app)

    private companion object {
        const val TTS_WAIT_MS = 6_000L
    }
}

/**
 * Setup checklist (onboarding step and Settings → Permissions). Statuses are re-read on every resume
 * ([refresh]); the watch row follows [SurveyState.watch] live, and speech guidance uses the exact same
 * [VoiceGuide] rules and UI model as Settings › Sound.
 */
class PermissionsViewModel(
    survey: StateFlow<SurveyState>,
    private val commands: SurveyCommands,
    private val probe: SetupProbe,
    private val prefs: UiPrefsAccess,
    private val text: TextResolver,
    settings: Flow<AppSettings> = flowOf(AppSettings()),
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val system = MutableStateFlow<SetupSnapshot?>(null)
    private val ttsInventory = MutableStateFlow<TtsInventory?>(null)
    private val ttsStores = MutableStateFlow(StoreAvailability(play = true, fdroid = true))
    private val pingAnswered = MutableStateFlow(false)
    private val messageChannel = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = messageChannel.receiveAsFlow()
    private var refreshJob: Job? = null
    private var ttsJob: Job? = null
    private var lastSelectedEngine: String? = null

    private val wantedLanguage = settings
        .map { wantedSpeechLanguage(it.audio.ttsLanguageTag) }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, wantedSpeechLanguage(null))

    init {
        viewModelScope.launch {
            prefs.prefs.map { it.ttsEngine }.distinctUntilChanged().drop(1).collect { pkg ->
                lastSelectedEngine = pkg
                recheckTts(expectedEngine = pkg)
            }
        }
    }

    private data class TtsInputs(
        val inventory: TtsInventory?,
        val language: app.fieldtick.audio.speech.SpeechLanguage,
        val stores: StoreAvailability,
    )

    private val ttsGuidance: Flow<TtsGuidanceUi> = combine(
        ttsInventory,
        wantedLanguage,
        ttsStores,
    ) { inv, lang, stores -> TtsInputs(inv, lang, stores) }.map { (inv, lang, stores) ->
        VoiceGuide.resolve(
            language = lang,
            engines = inv?.engines,
            currentEngine = inv?.currentEngine,
            stores = stores,
            currentFailed = inv?.currentFailed == true,
        ).toUi()
    }

    /** The last system snapshot merged with the live watch state and speech guidance (the route decides how to fix an item from it). */
    val snapshot: StateFlow<SetupSnapshot?> = combine(
        system,
        survey.map { it.watch }.distinctUntilChanged(),
        pingAnswered,
        ttsGuidance,
    ) { s, w, ping, g ->
        s?.copy(watchNodes = w.nodes.size, watchReachable = w.reachable, watchPingAnswered = ping, ttsGuidance = g)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val state: StateFlow<PermissionsUiState> = snapshot.map { s ->
        if (s == null) PermissionsUiState() else SetupChecks.toUiState(SetupChecks.compute(s), text)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PermissionsUiState())

    /** Whether the safety note was accepted; null until read. */
    val safetyAccepted: StateFlow<Boolean?> = prefs.prefs.map<_, Boolean?> { it.safetyAccepted }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun refresh() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            try {
                system.value = probe.snapshot()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messageChannel.trySend(text.get(R.string.ft_setup_failed, e.message ?: ""))
            }
        }
        // Re-check speech on resume (the user may have returned from voice downloads, TTS settings or a store).
        if (ttsJob?.isActive != true) {
            recheckTts()
        }
    }

    /** Probes all installed speech engines and store links again. */
    fun recheckTts(expectedEngine: String? = null) {
        ttsJob?.cancel()
        ttsJob = viewModelScope.launch {
            val stores = withContext(io) { runCatching { probe.stores() }.getOrDefault(ttsStores.value) }
            ttsStores.value = stores
            val inv = try {
                probe.tts(expectedEngine)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                TtsInventory(emptyList(), null, currentFailed = true)
            }
            ttsInventory.value = inv ?: TtsInventory(emptyList(), null, currentFailed = true)
        }
    }

    /** Switches the app's TTS engine (null = system default); persists to UiPrefs so Settings › Sound matches. */
    fun selectTtsEngine(packageName: String?) {
        lastSelectedEngine = packageName
        viewModelScope.launch { runCatchingCancellable { prefs.update { it.copy(ttsEngine = packageName) } } }
    }

    /** Package of the engine to pass to `ACTION_INSTALL_TTS_DATA`. */
    fun currentTtsEnginePackage(): String? = when (val g = state.value.items.firstOrNull { it.item == SetupItem.TTS_LANGUAGE }?.tts) {
        is TtsGuidanceUi.Download -> g.enginePackage
        else -> ttsInventory.value?.currentEngine ?: lastSelectedEngine
    }

    fun pingWatch() {
        viewModelScope.launch {
            val rtt = runCatchingCancellable { commands.pingWatch() }.getOrNull()
            pingAnswered.value = rtt != null
            messageChannel.trySend(
                if (rtt != null) text.get(R.string.ft_setup_debug_ping_ok, rtt.toInt()) else text.get(R.string.ft_setup_debug_ping_fail),
            )
        }
    }

    fun acceptSafety() {
        viewModelScope.launch { prefs.update { it.copy(safetyAccepted = true) } }
    }

    fun message(text: String) { messageChannel.trySend(text) }

    companion object {
        fun factory(app: FieldTickApp): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val g = app.graph
                PermissionsViewModel(g.state, g.commands, AndroidSetupProbe(app), g.uiPrefs.access(), TextResolver.of(app.resources), g.settings)
            }
        }
    }
}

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
import app.fieldtick.engine.SurveyCommands
import app.fieldtick.engine.SurveyState
import app.fieldtick.settings.PermissionsUiState
import app.fieldtick.ui.connect.BatteryExemption
import app.fieldtick.ui.connect.SurveyPermissions
import app.fieldtick.ui.connect.TextResolver
import app.fieldtick.ui.connect.bluetoothEnabled
import app.fieldtick.ui.diagnostics.UiPrefsAccess
import app.fieldtick.ui.diagnostics.access
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Reads the system state behind the checklist (watch fields are filled in by the ViewModel). */
interface SetupProbe {
    suspend fun snapshot(): SetupSnapshot
    suspend fun tts(): TtsCheck
}

class AndroidSetupProbe(private val app: FieldTickApp) : SetupProbe {
    override suspend fun snapshot(): SetupSnapshot = withContext(Dispatchers.Default) {
        val nm = app.getSystemService(NotificationManager::class.java)
        val sdk = Build.VERSION.SDK_INT
        SetupSnapshot(
            sdkInt = sdk,
            bluetoothGranted = SurveyPermissions.bluetoothGranted(app),
            bluetoothOn = app.bluetoothEnabled(),
            notificationPermission = sdk < 33 || SurveyPermissions.granted(app, Manifest.permission.POST_NOTIFICATIONS),
            notificationsEnabled = NotificationManagerCompat.from(app).areNotificationsEnabled(),
            alarmChannelEnabled = runCatching {
                nm.getNotificationChannel(FieldTickApp.CHANNEL_ALARM)?.importance != NotificationManager.IMPORTANCE_NONE
            }.getOrDefault(true),
            fineLocation = SurveyPermissions.granted(app, Manifest.permission.ACCESS_FINE_LOCATION),
            coarseLocation = SurveyPermissions.granted(app, Manifest.permission.ACCESS_COARSE_LOCATION),
            locationEnabled = runCatching { app.getSystemService(LocationManager::class.java).isLocationEnabled }.getOrDefault(true),
            ignoringBatteryOptimisations = BatteryExemption.isExempt(app),
            canPostPromoted = if (Build.VERSION.SDK_INT >= 36) runCatching { nm.canPostPromotedNotifications() }.getOrNull() else null,
        )
    }

    /** Binds the speech engine (main thread), waits until it is ready, then lists its languages (IO). */
    override suspend fun tts(): TtsCheck {
        val announcer = withContext(Dispatchers.Main) { app.graph.audio.announcer() }
        val st = withTimeoutOrNull(TTS_WAIT_MS) { announcer.state.first { it.ready || it.failed } } ?: return TtsCheck.CHECKING
        if (st.failed) return TtsCheck.FAILED
        val langs = withContext(Dispatchers.IO) { announcer.availableLanguages() }
        return if (langs.any { SetupChecks.isCzechOrSlovak(it.toLanguageTag()) || SetupChecks.isCzechOrSlovak(it.language) }) TtsCheck.OK
        else TtsCheck.NO_CZECH_OR_SLOVAK
    }

    private companion object {
        const val TTS_WAIT_MS = 5_000L
    }
}

/**
 * Setup checklist (onboarding step and Settings → Permissions). Statuses are re-read on every resume
 * ([refresh]); the watch row follows [SurveyState.watch] live.
 */
class PermissionsViewModel(
    survey: StateFlow<SurveyState>,
    private val commands: SurveyCommands,
    private val probe: SetupProbe,
    private val prefs: UiPrefsAccess,
    private val text: TextResolver,
) : ViewModel() {
    private val system = MutableStateFlow<SetupSnapshot?>(null)
    private val tts = MutableStateFlow(TtsCheck.CHECKING)
    private val pingAnswered = MutableStateFlow(false)
    private val messageChannel = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = messageChannel.receiveAsFlow()
    private var refreshJob: Job? = null
    private var ttsJob: Job? = null

    /** The last system snapshot merged with the live watch state (the route decides how to fix an item from it). */
    val snapshot: StateFlow<SetupSnapshot?> = combine(
        system,
        survey.map { it.watch }.distinctUntilChanged(),
        pingAnswered,
        tts,
    ) { s, w, ping, t ->
        s?.copy(watchNodes = w.nodes.size, watchReachable = w.reachable, watchPingAnswered = ping, tts = t)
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
        // The voice check binds the speech engine: run it once, and again while it is still unresolved or missing.
        if (ttsJob?.isActive != true && tts.value != TtsCheck.OK) {
            ttsJob = viewModelScope.launch { tts.value = runCatching { probe.tts() }.getOrDefault(TtsCheck.FAILED) }
        }
    }

    fun pingWatch() {
        viewModelScope.launch {
            val rtt = runCatching { commands.pingWatch() }.getOrNull()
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
                PermissionsViewModel(g.state, g.commands, AndroidSetupProbe(app), g.uiPrefs.access(), TextResolver.of(app.resources))
            }
        }
    }
}

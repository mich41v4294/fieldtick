package app.fieldtick.ui.settings

import app.fieldtick.appinfo.AppInfo
import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.fieldtick.DriveSupport
import app.fieldtick.FieldTickApp
import app.fieldtick.R
import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.settings.R as SettingsR
import app.fieldtick.audio.AlertKind
import app.fieldtick.audio.AnnouncerState
import app.fieldtick.audio.AudioAlert
import app.fieldtick.audio.TtsEngineInfo
import app.fieldtick.audio.TtsInventory
import app.fieldtick.audio.TtsVoiceProbe
import app.fieldtick.audio.speech.SpeechLanguage
import app.fieldtick.audio.speech.StoreAvailability
import app.fieldtick.audio.speech.VoiceGuide
import app.fieldtick.audio.speech.VoiceSupport
import app.fieldtick.data.backup.BackupError
import app.fieldtick.data.backup.BackupException
import app.fieldtick.data.backup.PendingRestoreStatus
import app.fieldtick.drive.DriveBackup
import app.fieldtick.drive.DriveBackupInfo
import app.fieldtick.drive.DriveBackupState
import app.fieldtick.drive.DriveSchedule
import app.fieldtick.engine.AudioInfo
import app.fieldtick.engine.SurveyState
import app.fieldtick.engine.WatchInfo
import app.fieldtick.map.OfflineMapManager
import app.fieldtick.model.AlarmConfig
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AppSettings
import app.fieldtick.model.LinkState
import app.fieldtick.model.SoundMode
import app.fieldtick.session.Target
import app.fieldtick.backup.BackupKind
import app.fieldtick.backup.BackupPrefs
import app.fieldtick.backup.BackupPrefsStore
import app.fieldtick.backup.BackupReminders
import app.fieldtick.backup.FolderBackupConfig
import app.fieldtick.backup.FolderCheck
import app.fieldtick.backup.FolderProblem
import app.fieldtick.backup.ShareableBackup
import app.fieldtick.settings.AuditionKind
import app.fieldtick.settings.AuditionPhase
import app.fieldtick.settings.AuditionUiState
import app.fieldtick.settings.BackupEntry
import app.fieldtick.settings.BackupProgressUi
import app.fieldtick.settings.BackupTargetKind
import app.fieldtick.settings.FolderBackupUi
import app.fieldtick.settings.FolderIssue
import app.fieldtick.settings.LastBackupUi
import app.fieldtick.settings.LocalBackupTask
import app.fieldtick.settings.BackupStatus
import app.fieldtick.settings.BackupUiState
import app.fieldtick.settings.DetectorSummary
import app.fieldtick.settings.OfflineMapsSummary
import app.fieldtick.settings.PendingRestoreUi
import app.fieldtick.settings.PrivacyUiState
import app.fieldtick.settings.SettingsDestination
import app.fieldtick.settings.logic.RestoreDefaults
import app.fieldtick.settings.SettingsUiState
import app.fieldtick.settings.SetupStatus
import app.fieldtick.settings.TtsEngineOption
import app.fieldtick.settings.TtsGuidanceUi
import app.fieldtick.settings.TtsLanguageOption
import app.fieldtick.settings.TtsUiState
import app.fieldtick.settings.WatchLinkStatus
import app.fieldtick.settings.WatchLinkUiState
import app.fieldtick.ui.onboarding.AndroidSetupProbe
import app.fieldtick.ui.onboarding.SetupChecks
import app.fieldtick.ui.onboarding.SetupSnapshot
import app.fieldtick.android.isGranted
import app.fieldtick.wearbridge.AlarmMessage
import app.fieldtick.wearbridge.WatchFacesOpen
import app.fieldtick.wearbridge.WatchFacesResult
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * State and side effects of the settings root and its sections ([SettingsDestination.isSettingsSection]).
 * One instance per navigation entry; only what [destination] renders is started (the root list never
 * binds the TTS engine, only MAP opens the offline map database, …).
 *
 * Settings edits are applied optimistically (the screens build each edit from the state they show, so a
 * second edit must already see the first) and written by a single conflated writer: latest wins, nothing
 * is lost, and an edit made just before leaving the screen still lands ([SettingsDeps.writeScope]).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModel(
    val destination: SettingsDestination,
    private val deps: SettingsDeps,
) : ViewModel() {

    // ---- settings edits ----------------------------------------------------------------------
    /** Edit not yet confirmed by the store; shown instead of the persisted value. */
    private val pendingEdit = MutableStateFlow<AppSettings?>(null)
    private val edits = Channel<AppSettings>(Channel.CONFLATED)

    // ---- transient section state -------------------------------------------------------------
    private data class Local(
        val pinging: Boolean = false,
        val lastPing: PingOutcome? = null,
        val probe: WatchProbeResult? = null,
        /** The FieldTick face installed on the watch, as the watch last reported it. */
        val installedFace: String? = null,
        val backups: List<BackupEntry> = emptyList(),
        val loadingList: Boolean = false,
        val progress: BackupProgressUi? = null,
        /** A folder just picked for automatic backup that FieldTick can't write to. */
        val folderPick: FolderCheck.Unsupported? = null,
        val hasBackupData: Boolean = false,
        val setupIssues: Int = 0,
        val setupSnapshot: app.fieldtick.ui.onboarding.SetupSnapshot? = null,
        val savedTarget: Target? = null,
        val engines: List<TtsEngineInfo> = emptyList(),
        val voices: Set<Locale> = emptySet(),
        val ttsInventory: TtsInventory? = null,
        val stores: StoreAvailability = StoreAvailability(play = true, fdroid = true),
        val pendingRestore: PendingRestoreUi = PendingRestoreUi.NONE,
        val pendingRestoreBlockedAt: Long? = null,
        /** The user paused the running sound-mode audition (Sound screen button). */
        val auditionPaused: Boolean = false,
    )

    private val local = MutableStateFlow(Local())
    private val _messages = Channel<SettingsMessage>(Channel.BUFFERED)
    /** One-shot snackbar messages. */
    val messages: Flow<SettingsMessage> = _messages.receiveAsFlow()

    private val _restartPending = MutableStateFlow(false)
    /** A restore was staged; the route asks the user to restart. */
    val restartPending: StateFlow<Boolean> = _restartPending.asStateFlow()

    private var driveInstance: DriveBackup? = null
    private val driveFlow: Flow<DriveBackup?> = deps.drive?.let { get ->
        flow {
            val d = runCatchingCancellable { withContext(deps.io) { get() } }.getOrNull()
            driveInstance = d
            emit(d)
        }
    } ?: flowOf(null)

    private val ttsPort: TtsPort? by lazy { deps.tts?.invoke() }

    private val _shareRequests = Channel<ShareableBackup>(Channel.BUFFERED)
    /** A backup ZIP is ready: the route opens the share sheet. */
    val shareRequests: Flow<ShareableBackup> = _shareRequests.receiveAsFlow()

    /** Running share/save/restore; cancellable from the UI. */
    private var localTask: kotlinx.coroutines.Job? = null
    private var localTaskCancelled = false
    private var ttsQueryJob: kotlinx.coroutines.Job? = null
    private var auditionStarted = false

    init {
        // Single writer: drains the conflated edits; ends after the VM is cleared and the last edit is written.
        deps.writeScope.launch {
            for (s in edits) {
                try {
                    deps.persistSettings(s)
                    // Persisted: show the store again even if it normalised (clamped) the value or dropped a no-op write.
                    pendingEdit.compareAndSet(s, null)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    pendingEdit.compareAndSet(s, null)
                    _messages.trySend(SettingsMessage(R.string.ft_settings_msg_settings_save_failed, listOf(e.message ?: e.javaClass.simpleName)))
                }
            }
        }
        // The store caught up with the optimistic edit: show the store again.
        viewModelScope.launch { deps.settings.collect { p -> pendingEdit.compareAndSet(p, null) } }
        refreshOnResume()
        if (deps.tts != null) startTts()
        if (destination == SettingsDestination.BACKUP && deps.drive != null) watchDriveForList()
    }

    // ---- state -------------------------------------------------------------------------------

    private data class SurveyBits(
        val running: Boolean,
        val watch: WatchInfo,
        val detector: DetectorBits,
        val audio: AudioInfo,
        /** The connected detector's capabilities and name (null when none is connected). */
        val connected: ConnectedDetector?,
    )

    private val surveyBits: Flow<SurveyBits> = deps.survey.map { s ->
        SurveyBits(
            running = s.isRunning,
            watch = s.watch,
            detector = DetectorBits(s.device?.model, s.device?.serial, s.device?.batteryPct, s.target, s.link.state),
            audio = s.audio,
            connected = s.device?.takeIf { s.isRunning }?.let { d -> d.capabilities?.let { ConnectedDetector(deps.detectorName(d), it) } },
        )
    }.distinctUntilChanged()

    private val known: Flow<app.fieldtick.prefs.KnownDetector?> = deps.knownDetector.onStart { emit(null) }.catch { emit(null) }

    private val settingsView: Flow<AppSettings> = combine(deps.settings, pendingEdit) { p, edit -> edit ?: p }

    private val announcerState: Flow<AnnouncerState?> =
        if (deps.tts == null) flowOf(null) else flow { emitAll(ttsPort!!.state) }.catch { emit(AnnouncerState(failed = true)) }

    private val backupView: Flow<BackupView> = driveFlow.flatMapLatest { d ->
        if (d == null) {
            flowOf(BackupView())
        } else {
            combine(d.driveState.scan(DriveMemo(), ::reduceDrive), d.schedule) { memo, schedule -> BackupView(memo, schedule) }
        }
    }

    private val backupPrefsView: Flow<BackupPrefs?> =
        deps.backupPrefs?.let { f -> f.map<BackupPrefs, BackupPrefs?> { it }.onStart { emit(null) }.catch { emit(null) } } ?: flowOf(null)

    private val offline: Flow<OfflineMapsSummary?> = deps.offlineMaps.onStart { emit(null) }.catch { emit(null) }

    private val integrationsSummary: Flow<String?> = deps.integrationsSummary.onStart { emit(null) }.catch { emit(null) }

    /** The sound mode being previewed (null = nothing); the Sound screen's play/pause button follows it. */
    private val auditionMode: Flow<SoundMode?> = deps.audition?.playingMode ?: flowOf(null)

    private val ttsEngineSelected: Flow<String?> = deps.ttsEngine.onStart { emit(null) }.distinctUntilChanged()

    private val privacyView: Flow<app.fieldtick.settings.PrivacyUiState> = deps.privacy.catch { emit(app.fieldtick.settings.PrivacyUiState()) }

    /** A privacy switch changed: written to the UI preferences where the switch has always lived. */
    fun onPrivacyChange(next: app.fieldtick.settings.PrivacyUiState) {
        viewModelScope.launch { runCatching { deps.savePrivacy(next) } }
    }

    /**
     * "Restore defaults" of [page]: that page's stored values go back to their defaults (nothing else changes) and the
     * snackbar offers Undo, which puts the page's previous values back on top of whatever the settings are by then.
     */
    fun restoreDefaults(page: SettingsDestination) {
        if (!RestoreDefaults.supports(page)) return
        val cur = state.value ?: return
        val before = cur.settings
        val beforePrivacy = cur.privacy
        val beforeEngine = cur.tts.selectedEngine
        onSettingsChange(RestoreDefaults.restore(page, before, deps.nowWallMs()))
        if (page == SettingsDestination.PRIVACY) onPrivacyChange(app.fieldtick.settings.PrivacyUiState())
        // The speech engine is stored apart from the other sound settings; null is "the system default".
        if (page == SettingsDestination.SOUND && beforeEngine != null) selectTtsEngine(null)
        val undo = {
            val latest = pendingEdit.value ?: state.value?.settings ?: before
            onSettingsChange(RestoreDefaults.copyPage(page, from = before, into = latest, nowMs = deps.nowWallMs()))
            if (page == SettingsDestination.PRIVACY) onPrivacyChange(beforePrivacy)
            if (page == SettingsDestination.SOUND && beforeEngine != null) selectTtsEngine(beforeEngine)
            showMessage(SettingsMessage(app.fieldtick.settings.R.string.restore_defaults_undone))
        }
        showMessage(
            SettingsMessage(
                app.fieldtick.settings.R.string.restore_defaults_done,
                listOf(StringArg(RestoreDefaults.titleRes(page))),
                actionRes = app.fieldtick.settings.R.string.restore_defaults_undo,
                onAction = undo,
            ),
        )
    }

    /** Null until the settings were read (editing defaults would overwrite the stored settings). */
    val state: StateFlow<SettingsUiState?> = combine(
        combine(settingsView, surveyBits, local) { s, b, l -> Triple(s, b, l) },
        combine(announcerState, ttsEngineSelected) { a, e -> a to e },
        combine(backupView, backupPrefsView) { v, p -> v to p },
        combine(offline, known, integrationsSummary) { m, k, i -> Triple(m, k, i) },
        combine(auditionMode, privacyView) { a, p -> a to p },
    ) { (settings, bits, l), (announcer, engine), (backup, backupPrefs), (maps, knownDetector, integ), (audition, privacy) ->
        val wanted = wantedSpeechLanguage(settings.audio.ttsLanguageTag)
        val guidance = VoiceGuide.resolve(
            language = wanted,
            engines = l.ttsInventory?.engines,
            currentEngine = l.ttsInventory?.currentEngine ?: announcer?.enginePackage ?: engine,
            stores = l.stores,
            currentFailed = l.ttsInventory?.currentFailed ?: (announcer?.failed == true),
        ).toUi()
        SettingsUiState(
            settings = settings,
            surveyRunning = bits.running,
            audition = audition?.let { m ->
                AuditionUiState(
                    kind = AuditionKind.SOUND_MODE,
                    mode = m,
                    phase = if (l.auditionPaused) AuditionPhase.PAUSED else AuditionPhase.PLAYING,
                )
            },
            tts = mapTts(
                announcer = announcer,
                engines = l.engines,
                voices = l.voices,
                selectedEngine = engine,
                audio = bits.audio,
                guidance = guidance,
                failedText = deps.strings(R.string.ft_settings_tts_failed),
                inventory = l.ttsInventory,
            ),
            watch = mapWatch(bits.watch, l.probe, l.pinging, l.lastPing, surveyRunning = bits.running, installedFace = l.installedFace),
            backup = mapBackup(
                backup, deps.strings(R.string.ft_settings_google_account),
                LocalBits(l.backups, l.loadingList, l.progress, l.folderPick, l.hasBackupData),
                backupPrefs, deps.nowWallMs(),
            ),
            detectorSummary = detectorSummary(bits.detector, l.savedTarget, deps.strings(R.string.ft_settings_detector_simulator)),
            setupIssues = l.setupSnapshot?.let { openSetupItems(it, bits.watch, l.probe, l.lastPing is PingOutcome.Ok) } ?: l.setupIssues,
            offlineMaps = maps,
            appVersion = deps.appVersion,
            pendingRestore = l.pendingRestore,
            pendingRestoreBlockedAtMs = l.pendingRestoreBlockedAt,
            detector = detectorContext(bits.connected, knownDetector, settings.alarm),
            integrationsSummary = integ,
            privacy = privacy,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    // ---- settings ----------------------------------------------------------------------------

    fun onSettingsChange(settings: AppSettings) {
        pendingEdit.value = settings
        edits.trySend(settings)
    }

    // ---- lifecycle ---------------------------------------------------------------------------

    /** Re-checks things that can change while the app was in the background (permissions, watch, voices). */
    fun refreshOnResume() {
        viewModelScope.launch {
            val missing = withContext(deps.io) { runCatching { deps.missingPermissions() }.getOrDefault(0) }
            val saved = withContext(deps.io) { runCatchingCancellable { deps.savedTarget() }.getOrNull() }
            val hasData = deps.backupPrefs != null && withContext(deps.io) { runCatching { deps.hasBackupData() }.getOrDefault(false) }
            val snapshot = runCatching { deps.setupSnapshot() }.onFailure { if (it is CancellationException) throw it }.getOrNull()
            local.update { it.copy(setupIssues = missing, setupSnapshot = snapshot, savedTarget = saved, hasBackupData = hasData) }
        }
        refreshPendingRestore()
        probeWatch()
        if (deps.tts != null && ttsPort?.state?.value?.let { it.ready || it.failed } == true) {
            recheckTts()
        } else if (deps.tts != null) {
            viewModelScope.launch {
                val s = withContext(deps.io) { runCatching { deps.stores() }.getOrNull() }
                if (s != null) local.update { it.copy(stores = s) }
            }
        }
    }

    // ---- speech ------------------------------------------------------------------------------

    private fun startTts() {
        viewModelScope.launch {
            val port = runCatching { ttsPort }.getOrNull() ?: return@launch
            // engines() is empty until the engine has bound; re-probe on (re)bind, switch, or bind failure.
            port.state.map { Triple(it.ready, it.failed, it.enginePackage) }.distinctUntilChanged().collect { (ready, failed, _) ->
                if (ready || failed) queryTts()
            }
        }
    }

    /** Re-checks installed engines, voices and store links (called on resume and by "Check again"). */
    fun recheckTts() {
        if (deps.tts == null) return
        val port = runCatching { ttsPort }.getOrNull() ?: return
        ttsQueryJob?.cancel()
        ttsQueryJob = viewModelScope.launch {
            if (port.state.value.ready) {
                withContext(deps.io) { runCatching { port.refreshLanguage() } }
            }
            queryTtsLocked(port)
        }
    }

    private fun queryTts() {
        val port = runCatching { ttsPort }.getOrNull() ?: return
        ttsQueryJob?.cancel()
        ttsQueryJob = viewModelScope.launch { queryTtsLocked(port) }
    }

    private suspend fun queryTtsLocked(port: TtsPort) {
        val st = port.state.value
        val (engines, voices) = if (st.ready) {
            withContext(deps.io) { port.engines() to port.availableLanguages() }
        } else {
            emptyList<TtsEngineInfo>() to emptySet()
        }
        val stores = withContext(deps.io) { runCatching { deps.stores() }.getOrDefault(local.value.stores) }
        val inventory = try {
            withContext(deps.io) { port.inventory() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        local.update { it.copy(engines = engines, voices = voices, ttsInventory = inventory, stores = stores) }
    }

    fun selectTtsEngine(packageName: String?) {
        viewModelScope.launch { runCatching { deps.saveTtsEngine(packageName) } }
    }

    /** Package of the engine in use (selected or system default), for voice-data install requests. */
    fun currentTtsEnginePackage(selected: String?): String? =
        selected ?: local.value.engines.firstOrNull { it.isDefault }?.packageName ?: ttsPort?.state?.value?.enginePackage

    fun auditionSound(mode: SoundMode) {
        val a = deps.audition ?: return
        if (refuseDuringSurvey()) return
        auditionStarted = true
        // A fresh preview always starts playing, even if the previous one was left paused.
        local.update { it.copy(auditionPaused = false) }
        a.playSoundMode(mode)
    }

    /** Pauses the running sound-mode audition; the Sound screen's button turns into a resume. */
    fun pauseAudition() {
        val a = deps.audition ?: return
        if (a.playingMode.value == null || local.value.auditionPaused) return
        local.update { it.copy(auditionPaused = true) }
        runCatching { a.pause() }
    }

    /** Continues the sound-mode audition paused by [pauseAudition]. */
    fun resumeAudition() {
        val a = deps.audition ?: return
        if (a.playingMode.value == null || !local.value.auditionPaused) return
        local.update { it.copy(auditionPaused = false) }
        runCatching { a.resume() }
    }

    fun testVoice() {
        val a = deps.audition ?: return
        // The sample feeds a fake reading into the outputs; during a survey that would be spoken as live.
        if (refuseDuringSurvey()) return
        auditionStarted = true
        a.speakSample()
    }

    /** Sounds the alarm on the phone/earbuds and vibrates the watch (test path: no alarm state anywhere). */
    fun testAlarm(level: AlarmLevel, alarm: AlarmConfig) {
        val a = deps.audition
        val watch = deps.testWatchAlarm
        if (a == null && watch == null) return
        if (refuseDuringSurvey()) return
        if (a != null) {
            auditionStarted = true
            a.playAlert(testAlertFor(level, alarm))
        }
        if (watch != null) {
            val msg = AlarmMessage(level, deps.strings(R.string.ft_settings_test_alarm_watch))
            viewModelScope.launch { runCatchingCancellable { watch(msg) } }
        }
    }

    private fun refuseDuringSurvey(): Boolean {
        if (!deps.survey.value.isRunning) return false
        _messages.trySend(
            SettingsMessage(
                R.string.ft_settings_msg_stop_survey_to_audition,
                actionRes = R.string.ft_settings_action_stop_survey,
            ),
        )
        return true
    }

    /** Stops the survey from the explanatory card on the Sound & speech screen. */
    fun stopSurvey() {
        if (!deps.survey.value.isRunning) return
        runCatching { deps.stopSurvey() }
    }

    // ---- watch -------------------------------------------------------------------------------

    private fun probeWatch() {
        val probe = deps.watchProbe ?: return
        viewModelScope.launch {
            val r = runCatchingCancellable { probe.probe() }.getOrElse { WatchProbeResult(unavailable = true) }
            local.update { l ->
                // A probe that sees no watch (or no app) invalidates an older successful ping.
                val ping = when {
                    r.connectedNodes.isEmpty() && r.appNodes.isEmpty() -> null
                    r.appNodes.isEmpty() && l.lastPing is PingOutcome.Ok -> null
                    else -> l.lastPing
                }
                l.copy(probe = r, lastPing = ping)
            }
            // Which FieldTick face the watch has, for the "Watch faces" row. Only when a watch app is there to answer.
            if (r.appNodes.isNotEmpty()) {
                val reported = runCatchingCancellable { deps.watchFaces?.invoke(false) }.getOrNull()
                if (reported != null) local.update { it.copy(installedFace = reported.installedFace) }
            }
        }
    }

    /** The "Watch faces" row: opens the Watch faces page on the watch and says what happened. */
    fun openWatchFaces() {
        val faces = deps.watchFaces ?: return
        viewModelScope.launch {
            val r = runCatchingCancellable { faces(true) }.getOrNull() ?: WatchFacesResult(WatchFacesOpen.NOT_CONNECTED)
            if (r.open == WatchFacesOpen.OPENED || r.open == WatchFacesOpen.FAILED) local.update { it.copy(installedFace = r.installedFace) }
            _messages.trySend(
                SettingsMessage(
                    when (r.open) {
                        WatchFacesOpen.OPENED -> R.string.ft_settings_msg_faces_opened
                        WatchFacesOpen.NOT_CONNECTED -> R.string.ft_settings_msg_faces_not_connected
                        WatchFacesOpen.NEEDS_WEAR_6 -> R.string.ft_settings_msg_faces_needs_wear6
                        WatchFacesOpen.FAILED -> R.string.ft_settings_msg_faces_failed
                    },
                ),
            )
        }
    }

    fun pingWatch() {
        if (local.value.pinging) return
        local.update { it.copy(pinging = true) }
        viewModelScope.launch {
            val rtt = try {
                deps.pingWatch()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                null
            }
            local.update { it.copy(pinging = false, lastPing = if (rtt != null) PingOutcome.Ok(rtt) else PingOutcome.Failed) }
            _messages.trySend(
                if (rtt != null) SettingsMessage(R.string.ft_settings_msg_ping_ok, listOf(rtt))
                else SettingsMessage(R.string.ft_settings_msg_ping_failed),
            )
            if (deps.watchProbe != null) {
                val r = runCatchingCancellable { deps.watchProbe.probe() }.getOrNull()
                if (r != null) local.update { it.copy(probe = r) }
            }
        }
    }

    // ---- Drive -------------------------------------------------------------------------------

    /** The sign-in intent, or null (with a message) when Drive isn't available. */
    fun driveSignInIntent(): Intent? {
        val d = driveInstance
        if (d == null) {
            _messages.trySend(SettingsMessage(if (deps.drive == null) DriveSupport.Msg.NOT_CONFIGURED else DriveSupport.Msg.LOADING))
            return null
        }
        return try {
            d.createSignInIntent()
        } catch (e: IllegalStateException) {
            _messages.trySend(SettingsMessage(DriveSupport.Msg.NOT_CONFIGURED))
            null
        }
    }

    fun onDriveSignInResult(data: Intent?) {
        val d = driveInstance ?: return
        viewModelScope.launch {
            val r = try {
                withContext(deps.io) { d.handleSignInResult(data) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Result.failure(e)
            }
            r.onSuccess {
                _messages.trySend(SettingsMessage(DriveSupport.Msg.CONNECTED))
                refreshBackups()
            }.onFailure { e ->
                _messages.trySend(
                    if (data == null) SettingsMessage(DriveSupport.Msg.CANCELLED)
                    else SettingsMessage(DriveSupport.Msg.CONNECT_FAILED, listOf(e.message ?: e.javaClass.simpleName)),
                )
            }
        }
    }

    fun disconnectDrive() = withDrive { d ->
        runCatchingCancellable { withContext(deps.io) { d.disconnect() } }
        local.update { it.copy(backups = emptyList()) }
        _messages.trySend(SettingsMessage(DriveSupport.Msg.DISCONNECTED))
    }

    fun backupNow() = withDrive { d ->
        runCatchingCancellable { withContext(deps.io) { d.scheduleBackupNow() } }
            .onSuccess { _messages.trySend(SettingsMessage(R.string.ft_settings_msg_backup_scheduled)) }
            .onFailure { e -> _messages.trySend(SettingsMessage(R.string.ft_settings_msg_backup_failed, listOf(e.message ?: "?"))) }
    }

    fun refreshBackups() = withDrive { d ->
        if (local.value.loadingList) return@withDrive
        local.update { it.copy(loadingList = true) }
        val r = try {
            withContext(deps.io) { d.listDetailed() }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Result.failure(e)
        }
        r.onSuccess { list -> local.update { it.copy(loadingList = false, backups = list.map(DriveBackupInfo::toEntry)) } }
            .onFailure { e ->
                local.update { it.copy(loadingList = false) }
                _messages.trySend(SettingsMessage(R.string.ft_settings_msg_list_failed, listOf(e.message ?: "?")))
            }
    }

    fun restoreBackup(id: String) = withDrive { d ->
        val r = try {
            withContext(deps.io) { d.restore(id) }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Result.failure(e)
        }
        r.onSuccess { _restartPending.value = true; refreshPendingRestore() }
            .onFailure { e -> _messages.trySend(SettingsMessage(R.string.ft_settings_msg_restore_failed, listOf(backupFailureDetail(e)))) }
    }

    fun setAutoBackup(enabled: Boolean) = withDrive { d ->
        runCatchingCancellable { withContext(deps.io) { d.updateSchedule(d.schedule.value.copy(periodicEnabled = enabled)) } }
            .onFailure { e -> _messages.trySend(SettingsMessage(R.string.ft_settings_msg_schedule_failed, listOf(e.message ?: "?"))) }
    }

    private fun withDrive(block: suspend (DriveBackup) -> Unit) {
        viewModelScope.launch {
            val d = driveInstance ?: deps.drive?.let { get -> runCatchingCancellable { withContext(deps.io) { get() } }.getOrNull() }
            if (d == null) {
                _messages.trySend(SettingsMessage(DriveSupport.Msg.NOT_CONFIGURED))
                return@launch
            }
            driveInstance = d
            block(d)
        }
    }

    /** BACKUP: load the list once connected, and again after each backup finishes. */
    private fun watchDriveForList() {
        viewModelScope.launch {
            driveFlow.collect { d ->
                if (d == null) return@collect
                var wasConnected = false
                var wasRunning = false
                d.driveState.collect { s ->
                    val connected = s is DriveBackupState.Idle || (s is DriveBackupState.Error && s.accountEmail != null)
                    val running = s is DriveBackupState.Running
                    if ((connected && !wasConnected) || (wasRunning && s is DriveBackupState.Idle)) refreshBackups()
                    if (s is DriveBackupState.SignedOut || s is DriveBackupState.NotConfigured) local.update { it.copy(backups = emptyList()) }
                    wasConnected = connected || (wasConnected && running)
                    wasRunning = running
                }
            }
        }
    }

    // ---- local backup (share / save / folder / restore; no account) ----------------------------

    /** "Share backup…": builds the ZIP, then the route opens the share sheet ([shareRequests]). */
    fun shareBackup() = runLocalTask(LocalBackupTask.SHARE) { port ->
        val backup = port.prepareShare()
        _shareRequests.send(backup)
    }

    /** "Save to…": [uri] from ACTION_CREATE_DOCUMENT. */
    fun exportLocal(uri: Uri) = runLocalTask(LocalBackupTask.SAVE) { port ->
        val m = port.exportTo(uri) { p -> setProgress(LocalBackupTask.SAVE, p) }
        _messages.trySend(SettingsMessage(R.string.ft_settings_msg_export_done, listOf(m.sessions, m.finds)))
    }

    /** "Restore from file…": [uri] from ACTION_OPEN_DOCUMENT; on success the restart dialog asks to restart. */
    fun importLocal(uri: Uri) = runLocalTask(LocalBackupTask.RESTORE) { port ->
        port.stageFrom(uri) { p -> setProgress(LocalBackupTask.RESTORE, p) }
        _restartPending.value = true
        refreshPendingRestore()
    }

    /** Cancels the running share/save/restore preparation (a half-written document is deleted). */
    fun cancelLocalTask() {
        val job = localTask ?: return
        localTaskCancelled = true
        job.cancel()
    }

    /** Localised reason for a failed restore: the [BackupError] code of a [BackupException], else the raw message. */
    private fun backupFailureDetail(e: Throwable): Any {
        var t: Throwable? = e
        while (t != null) {
            if (t is BackupException) return StringArg(backupErrorRes(t.code))
            t = t.cause?.takeIf { it !== t }
        }
        return e.message ?: e.javaClass.simpleName
    }

    private fun setProgress(task: LocalBackupTask, p: Float?) {
        local.update { l -> if (l.progress?.task == task) l.copy(progress = BackupProgressUi(task, p)) else l }
    }

    private fun runLocalTask(task: LocalBackupTask, block: suspend (LocalBackupPort) -> Unit) {
        val port = deps.localBackup ?: return
        if (local.value.progress != null) return
        local.update { it.copy(progress = BackupProgressUi(task, null)) }
        localTaskCancelled = false
        localTask = viewModelScope.launch {
            try {
                block(port)
            } catch (e: CancellationException) {
                if (localTaskCancelled) _messages.trySend(SettingsMessage(R.string.ft_settings_msg_backup_cancelled))
                throw e
            } catch (e: Exception) {
                val detail = if (task == LocalBackupTask.RESTORE) backupFailureDetail(e) else (e.message ?: e.javaClass.simpleName)
                _messages.trySend(
                    when (task) {
                        LocalBackupTask.SHARE -> SettingsMessage(R.string.ft_settings_msg_share_failed, listOf(detail))
                        LocalBackupTask.SAVE -> SettingsMessage(R.string.ft_settings_msg_export_failed, listOf(detail))
                        LocalBackupTask.RESTORE -> SettingsMessage(R.string.ft_settings_msg_import_failed, listOf(detail))
                    },
                )
            } finally {
                local.update { it.copy(progress = null) }
                localTask = null
                if (task == LocalBackupTask.RESTORE) refreshPendingRestore()
            }
        }
    }

    /** A folder picked with ACTION_OPEN_DOCUMENT_TREE for automatic backups. */
    fun onBackupFolderPicked(tree: Uri) {
        val port = deps.localBackup ?: return
        viewModelScope.launch {
            val check = try {
                port.checkFolder(tree)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                FolderCheck.Unsupported(null, e.message ?: e.javaClass.simpleName)
            }
            when (check) {
                is FolderCheck.Ok -> {
                    var previous: String? = null
                    var config: FolderBackupConfig? = null
                    runCatching {
                        deps.updateBackupPrefs { p ->
                            previous = p.folder.treeUri
                            val next = p.folder.copy(treeUri = tree.toString(), folderName = check.displayName)
                            config = next
                            p.copy(folder = next, folderProblem = null, folderError = null)
                        }
                    }.onFailure { e ->
                        _messages.trySend(SettingsMessage(R.string.ft_settings_msg_schedule_failed, listOf(e.message ?: "?")))
                        return@launch
                    }
                    previous?.takeIf { it != tree.toString() }?.let { runCatching { port.releaseFolder(Uri.parse(it)) } }
                    local.update { it.copy(folderPick = null) }
                    config?.let { c -> runCatching { port.applyFolderSchedule(c) } }
                    runCatching { port.runFolderBackupNow() }
                    _messages.trySend(SettingsMessage(R.string.ft_settings_msg_folder_ready))
                }
                is FolderCheck.Unsupported -> {
                    // Keep nothing of a folder we can't use (unless it's the one already configured).
                    val current = runCatchingCancellable { deps.backupPrefs?.first()?.folder?.treeUri }.getOrNull()
                    if (current != tree.toString()) runCatching { port.releaseFolder(tree) }
                    local.update { it.copy(folderPick = check) }
                }
            }
        }
    }

    fun removeBackupFolder() {
        val port = deps.localBackup
        viewModelScope.launch {
            var old: String? = null
            runCatching {
                deps.updateBackupPrefs { p ->
                    old = p.folder.treeUri
                    p.copy(folder = p.folder.copy(treeUri = null, folderName = null), folderProblem = null, folderError = null, folderLastRunWallMs = null)
                }
            }
            local.update { it.copy(folderPick = null) }
            if (port != null) {
                old?.let { runCatching { port.releaseFolder(Uri.parse(it)) } }
                runCatching { port.applyFolderSchedule(FolderBackupConfig()) }
            }
        }
    }

    fun updateFolderBackup(ui: FolderBackupUi) {
        viewModelScope.launch {
            var config: FolderBackupConfig? = null
            runCatching {
                deps.updateBackupPrefs { p ->
                    val next = p.folder.copy(daily = ui.daily, afterSession = ui.afterSession, chargingOnly = ui.chargingOnly, keep = ui.keep.coerceIn(1, 100))
                    config = next
                    p.copy(folder = next)
                }
            }.onFailure { e -> _messages.trySend(SettingsMessage(R.string.ft_settings_msg_schedule_failed, listOf(e.message ?: "?"))) }
            config?.let { c -> runCatching { deps.localBackup?.applyFolderSchedule(c) } }
        }
    }

    fun folderBackupNow() {
        val port = deps.localBackup ?: return
        viewModelScope.launch {
            runCatching { deps.updateBackupPrefs { it.copy(folderProblem = null, folderError = null) } }
            runCatching { port.runFolderBackupNow() }
                .onSuccess { _messages.trySend(SettingsMessage(R.string.ft_settings_msg_folder_backup_started)) }
                .onFailure { e -> _messages.trySend(SettingsMessage(R.string.ft_settings_msg_schedule_failed, listOf(e.message ?: "?"))) }
        }
    }

    fun setBackupReminder(days: Int) {
        viewModelScope.launch { runCatching { deps.updateBackupPrefs { it.copy(reminderDays = days.coerceIn(0, 365)) } } }
    }

    /** Hides the "restore ready" dialog; the restore stays staged and the banner keeps offering it. */
    fun dismissRestart() {
        _restartPending.value = false
    }

    /** Re-reads whether a restore is staged / held back (banner). */
    fun refreshPendingRestore() {
        val port = deps.pendingRestore ?: return
        viewModelScope.launch {
            val status = runCatchingCancellable { port.status() }.getOrNull() ?: return@launch
            val blockedAt = if (status == PendingRestoreStatus.BLOCKED) runCatchingCancellable { port.blockedByDataAt() }.getOrNull() else null
            local.update { it.copy(pendingRestore = status.toUi(), pendingRestoreBlockedAt = blockedAt) }
        }
    }

    /** "Discard restore": the current data stays. */
    fun discardPendingRestore() {
        _restartPending.value = false
        val port = deps.pendingRestore ?: return
        viewModelScope.launch {
            val ok = runCatchingCancellable { port.discard() }.getOrDefault(false)
            _messages.trySend(SettingsMessage(if (ok) R.string.ft_settings_msg_restore_discarded else R.string.ft_settings_msg_restore_busy))
            refreshPendingRestore()
        }
    }

    /**
     * The user chose to restart now: records the confirmation (data up to now may be replaced) so the next
     * start applies the restore even if it was held back. Call after the survey stopped, right before restarting.
     */
    suspend fun confirmPendingRestore(): Boolean = runCatchingCancellable { deps.pendingRestore?.confirm() ?: false }.getOrDefault(false)

    /** Called right before the process restarts: ends a running survey cleanly. */
    fun prepareRestart() {
        if (deps.survey.value.isRunning) runCatching { deps.stopSurvey() }
    }

    /** Message to show (e.g. a failed intent launch from the route). */
    fun showMessage(message: SettingsMessage) {
        _messages.trySend(message)
    }

    override fun onCleared() {
        edits.close()
        if (auditionStarted) runCatching { deps.audition?.cancel() }
    }

    companion object {
        fun factory(app: FieldTickApp, destination: SettingsDestination): ViewModelProvider.Factory = viewModelFactory {
            initializer { SettingsViewModel(destination, androidDeps(app, destination)) }
        }

        /** Real dependencies; only what [destination] renders is wired (no TTS bind or map DB for the root list). */
        internal fun androidDeps(app: FieldTickApp, destination: SettingsDestination): SettingsDeps {
            val g = app.graph
            val backupShown = destination == SettingsDestination.ROOT || destination == SettingsDestination.BACKUP
            return SettingsDeps(
                settings = g.settings,
                persistSettings = { s -> g.updateSettings { s } },
                writeScope = g.appScope,
                survey = g.state,
                knownDetector = g.knownDetectors.last,
                detectorName = g::detectorName,
                ttsEngine = g.uiPrefs.prefs.map { it.ttsEngine },
                saveTtsEngine = { pkg -> g.uiPrefs.update { it.copy(ttsEngine = pkg) } },
                privacy = if (destination == SettingsDestination.PRIVACY || destination == SettingsDestination.ROOT) {
                    g.uiPrefs.prefs.map { p ->
                        PrivacyUiState(
                            onlinePlaceSearch = p.mapOnlineSearch, rawCapture = p.rawCapture,
                            crashPrompt = p.crashPrompt, groupLan = p.groupTransportLan,
                        )
                    }
                } else {
                    kotlinx.coroutines.flow.flowOf(PrivacyUiState())
                },
                savePrivacy = { n ->
                    g.uiPrefs.update {
                        it.copy(mapOnlineSearch = n.onlinePlaceSearch, rawCapture = n.rawCapture, crashPrompt = n.crashPrompt, groupTransportLan = n.groupLan)
                    }
                },
                tts = if (destination == SettingsDestination.SOUND) ({ AnnouncerTtsPort(g.audio.announcer(), TtsVoiceProbe(app)) }) else null,
                // The direct Drive sync (OAuth) only exists in builds with a client ID; everyone else uses share / save / folder.
                drive = if ((destination == SettingsDestination.ROOT || destination == SettingsDestination.BACKUP) && driveClientConfigured(app)) ({ g.drive!! }) else null,
                pingWatch = { g.commands.pingWatch() },
                watchProbe = if (destination == SettingsDestination.ROOT || destination == SettingsDestination.WATCH) DataLayerWatchProbe(app) else null,
                audition = if (destination == SettingsDestination.SOUND || destination == SettingsDestination.ALARMS) AudioAuditions(g.audio) else null,
                watchFaces = if (destination == SettingsDestination.WATCH) ({ open -> if (open) g.wear.openWatchFaces() else WatchFacesResult.of(g.wear.queryWatchFaces(), remoteOpened = false) }) else null,
                testWatchAlarm = if (destination == SettingsDestination.ALARMS) ({ m -> g.wear.sendTestAlarm(m) }) else null,
                localBackup = if (destination == SettingsDestination.BACKUP) SafLocalBackup(app) { g.dataAsync() } else null,
                backupPrefs = if (backupShown) BackupPrefsStore.get(app).prefs else null,
                updateBackupPrefs = { t -> BackupPrefsStore.get(app).update(t) },
                hasBackupData = {
                    val d = g.dataAsync()
                    d.database.sessionDao().count() > 0 || d.database.findDao().count() > 0
                },
                pendingRestore = if (destination == SettingsDestination.ROOT || destination == SettingsDestination.BACKUP) {
                    DataPendingRestore { g.dataAsync() }
                } else {
                    null
                },
                stopSurvey = { g.commands.stop() },
                missingPermissions = { missingRequiredPermissions(app) },
                setupSnapshot = if (destination == SettingsDestination.ROOT) ({ AndroidSetupProbe(app).snapshot() }) else ({ null }),
                savedTarget = { app.savedTarget() },
                offlineMaps = if (destination == SettingsDestination.MAP) offlineMapsSummary(app) else flowOf(null),
                integrationsSummary = if (destination == SettingsDestination.ROOT) {
                    g.integrations.prefs.map { p ->
                        val parts = buildList {
                            if (p.broadcast.enabled) add(app.getString(SettingsR.string.integrations_summary_broadcast))
                            if (p.mqtt.enabled) add(app.getString(SettingsR.string.integrations_summary_mqtt))
                        }
                        parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
                    }
                } else {
                    flowOf(null)
                },
                appVersion = AppInfo.of(app).versionName,
                stores = { TtsLinks.stores(app) },
                strings = app::getString,
            )
        }

        private fun offlineMapsSummary(context: Context): Flow<OfflineMapsSummary?> = flow {
            // MapLibre's offline manager must be created on the main thread.
            val manager = withContext(kotlinx.coroutines.Dispatchers.Main) { OfflineMapManager.get(context) }
            emitAll(
                manager.state.map { s -> if (s.regions.isEmpty()) null else OfflineMapsSummary(s.regions.size, s.regionBytes) },
            )
        }

        /** True when this build has the optional Drive sync (-Pfieldtick.driveSync=true) and a valid Google OAuth client ID. */
        internal fun driveClientConfigured(context: Context): Boolean = DriveSupport.clientConfigured(context)
    }
}

/** Result of the last watch ping. */
internal sealed interface PingOutcome {
    data class Ok(val rttMs: Long) : PingOutcome
    data object Failed : PingOutcome
}

/** Runtime permissions FieldTick can't work without (BLE scan/connect; notifications on 33+). */
internal fun requiredPermissions(sdk: Int = Build.VERSION.SDK_INT): List<String> = buildList {
    add(Manifest.permission.BLUETOOTH_SCAN)
    add(Manifest.permission.BLUETOOTH_CONNECT)
    if (sdk >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
}

/**
 * Open items of the setup checklist (needing action or recommended), as Settings › Setup lists them, with the
 * live watch state. The speech check is left out (it would bind the TTS engine just for a summary line).
 */
internal fun openSetupItems(snapshot: SetupSnapshot, watch: WatchInfo, probe: WatchProbeResult?, pingAnswered: Boolean): Int {
    val s = snapshot.copy(
        watchNodes = maxOf(watch.nodes.size, probe?.connectedNodes?.size ?: 0),
        watchReachable = watch.reachable || !probe?.appNodes.isNullOrEmpty(),
        watchPingAnswered = pingAnswered,
        ttsGuidance = TtsGuidanceUi.Checking,
    )
    return SetupChecks.compute(s).count { it.status == SetupStatus.NEEDS_ACTION || it.status == SetupStatus.RECOMMENDED }
}

internal fun missingRequiredPermissions(context: Context): Int =
    requiredPermissions().count { !context.isGranted(it) }

// ---------------------------------------------------------------------------------------------
// Pure mapping (unit-tested)
// ---------------------------------------------------------------------------------------------

/** What Settings remembers across Drive states that don't carry it (Running has no account). */
internal data class DriveMemo(
    val state: DriveBackupState? = null,
    /** Connected account; [CONNECTED_UNKNOWN] when connected but the e-mail is unknown. */
    val account: String? = null,
    val lastBackupAt: Long? = null,
)

internal const val CONNECTED_UNKNOWN = "\u0000"

internal fun reduceDrive(memo: DriveMemo, s: DriveBackupState): DriveMemo = when (s) {
    is DriveBackupState.NotConfigured, is DriveBackupState.SignedOut -> DriveMemo(state = s)
    is DriveBackupState.Connecting -> memo.copy(state = s)
    is DriveBackupState.Idle -> DriveMemo(
        state = s,
        account = s.accountEmail ?: memo.account ?: CONNECTED_UNKNOWN,
        lastBackupAt = s.lastBackupAt ?: memo.lastBackupAt,
    )
    // Backups and restores only run while connected.
    is DriveBackupState.Running -> memo.copy(state = s, account = memo.account ?: CONNECTED_UNKNOWN)
    is DriveBackupState.Error -> memo.copy(state = s, account = s.accountEmail ?: memo.account)
}

internal data class BackupView(val memo: DriveMemo = DriveMemo(), val schedule: DriveSchedule? = null)

/** Local list/progress flags that live in the ViewModel. */
internal data class LocalBits(
    val backups: List<BackupEntry> = emptyList(),
    val loadingList: Boolean = false,
    val progress: BackupProgressUi? = null,
    val folderPick: FolderCheck.Unsupported? = null,
    val hasData: Boolean = false,
)

internal fun mapBackup(
    v: BackupView,
    accountFallback: String,
    local: LocalBits = LocalBits(),
    prefs: BackupPrefs? = null,
    nowWallMs: Long = System.currentTimeMillis(),
): BackupUiState {
    val s = v.memo.state
    val driveLast = v.memo.lastBackupAt?.let { LastBackupUi(it, null, BackupTargetKind.DRIVE) }
    val localLast = prefs?.last?.let { r ->
        LastBackupUi(
            r.wallMs, r.sizeBytes,
            when (r.kind) {
                BackupKind.SHARE -> BackupTargetKind.SHARE
                BackupKind.FILE -> BackupTargetKind.FILE
                BackupKind.FOLDER -> BackupTargetKind.FOLDER
                BackupKind.DRIVE -> BackupTargetKind.DRIVE
            },
            r.label,
        )
    }
    val last = listOfNotNull(localLast, driveLast).maxByOrNull { it.wallMs }
    val reminder = prefs?.let { p -> BackupReminders.reminder(last?.wallMs, p.firstSeenWallMs, local.hasData, nowWallMs, p.reminderDays) }
    val folder = prefs?.folder?.takeIf { it.configured }?.let { f ->
        FolderBackupUi(
            folderName = f.folderName?.takeIf { it.isNotBlank() } ?: Uri.parse(f.treeUri).lastPathSegment.orEmpty(),
            daily = f.daily, afterSession = f.afterSession, chargingOnly = f.chargingOnly, keep = f.keep,
            lastRunWallMs = prefs.folderLastRunWallMs,
        )
    }
    val issue = when {
        local.folderPick != null -> FolderIssue.UNSUPPORTED
        folder == null -> null
        else -> when (prefs.folderProblem) {
            FolderProblem.UNSUPPORTED -> FolderIssue.UNSUPPORTED
            FolderProblem.ACCESS_LOST -> FolderIssue.ACCESS_LOST
            FolderProblem.FAILED -> FolderIssue.FAILED
            null -> null
        }
    }
    return BackupUiState(
        last = last,
        reminderDays = reminder?.let { it.daysSinceLast ?: BackupUiState.REMINDER_NEVER },
        reminderAfterDays = prefs?.reminderDays ?: BackupPrefs.DEFAULT_REMINDER_DAYS,
        progress = local.progress,
        folder = folder,
        folderIssue = issue,
        folderIssueName = if (local.folderPick != null) local.folderPick.displayName else folder?.folderName,
        folderIssueDetail = if (local.folderPick != null) local.folderPick.reason else prefs?.folderError,
        driveConfigured = s != null && s !is DriveBackupState.NotConfigured,
        account = v.memo.account?.let { if (it == CONNECTED_UNKNOWN) accountFallback else it },
        status = when (s) {
            is DriveBackupState.Running, DriveBackupState.Connecting -> BackupStatus.RUNNING
            is DriveBackupState.Error -> BackupStatus.FAILED
            else -> BackupStatus.IDLE
        },
        lastBackupWallMs = v.memo.lastBackupAt,
        lastError = when (s) {
            is DriveBackupState.Error -> s.message
            is DriveBackupState.SignedOut -> s.reason
            is DriveBackupState.NotConfigured -> s.reason
            else -> null
        },
        backups = if (v.memo.account == null) emptyList() else local.backups,
        loadingList = local.loadingList,
        autoBackup = v.schedule?.periodicEnabled ?: false,
    )
}

internal fun DriveBackupInfo.toEntry() = BackupEntry(id = id, name = name, createdWallMs = createdAt, sizeBytes = sizeBytes)

internal fun mapWatch(
    info: WatchInfo,
    probe: WatchProbeResult?,
    pinging: Boolean,
    lastPing: PingOutcome?,
    surveyRunning: Boolean,
    installedFace: String? = null,
): WatchLinkUiState {
    // WatchInfo is only refreshed by sends (live frames), so it goes stale once the survey stops.
    val live = surveyRunning && info.reachable
    val connected = probe?.connectedNodes.orEmpty().ifEmpty { if (surveyRunning) info.nodes else emptyList() }
    val appNodes = probe?.appNodes.orEmpty()
    val status = when {
        pinging -> WatchLinkStatus.PINGING
        live -> WatchLinkStatus.CONNECTED
        lastPing is PingOutcome.Ok -> WatchLinkStatus.CONNECTED
        probe?.unavailable == true && connected.isEmpty() && appNodes.isEmpty() -> WatchLinkStatus.UNAVAILABLE
        connected.isEmpty() && appNodes.isEmpty() -> WatchLinkStatus.NO_WATCH
        probe != null && appNodes.isEmpty() -> WatchLinkStatus.APP_NOT_INSTALLED
        lastPing == PingOutcome.Failed -> WatchLinkStatus.UNREACHABLE
        probe != null -> WatchLinkStatus.CONNECTED
        else -> WatchLinkStatus.UNREACHABLE
    }
    return WatchLinkUiState(
        status = status,
        watchName = appNodes.firstOrNull() ?: connected.firstOrNull(),
        lastPingRttMs = (lastPing as? PingOutcome.Ok)?.rttMs ?: info.lastPingMs,
        lastSeenWallMs = info.lastDeliveredWallMs,
        framesSent = info.framesSent,
        lastError = if (status == WatchLinkStatus.CONNECTED || status == WatchLinkStatus.PINGING) null else info.lastError,
        installedFace = installedFace,
    )
}

/** Speech languages FieldTick has phrases for, with the tag stored in [app.fieldtick.model.AudioConfig.ttsLanguageTag]. */
internal val SpeechLanguageTags = listOf(SpeechLanguage.CS to "cs-CZ", SpeechLanguage.SK to "sk-SK", SpeechLanguage.EN to "en-US")

private fun Locale.speaks(lang: SpeechLanguage): Boolean {
    val want = lang.locale
    if (language.equals(want.language, ignoreCase = true)) return true
    return runCatching { isO3Language.equals(want.isO3Language, ignoreCase = true) }.getOrDefault(false)
}

internal fun displayName(tag: String, locale: Locale = Locale.getDefault()): String =
    Locale.forLanguageTag(tag).getDisplayName(locale).replaceFirstChar { it.titlecase(locale) }

internal fun mapTts(
    announcer: AnnouncerState?,
    engines: List<TtsEngineInfo>,
    voices: Set<Locale>,
    selectedEngine: String?,
    audio: AudioInfo,
    guidance: TtsGuidanceUi,
    failedText: String,
    inventory: TtsInventory? = null,
    locale: Locale = Locale.getDefault(),
): TtsUiState {
    val ready = announcer?.ready ?: audio.ttsReady
    // The engine tried the requested language and fell back: its voice isn't usable even if listed.
    val failedLanguage = announcer?.takeIf { it.ready && it.languageFallback }?.requestedLanguageTag?.let(SpeechLanguage::forTag)
    val currentVoices = inventory?.let { inv -> inv.engines.firstOrNull { it.packageName == inv.currentEngine } }
    val languages = if (!ready) emptyList() else SpeechLanguageTags.map { (lang, tag) ->
        val support = currentVoices?.supportFor(lang)
        val available = when {
            lang == failedLanguage -> false
            support != null && support != VoiceSupport.UNKNOWN -> support == VoiceSupport.READY
            else -> voices.any { it.speaks(lang) }
        }
        TtsLanguageOption(
            tag = tag,
            displayName = displayName(tag, locale),
            available = available,
            needsDownload = support == VoiceSupport.MISSING_DATA,
        )
    }
    val effective = announcer?.takeIf { it.ready }?.resolvedLanguage?.tag ?: audio.speechLanguage
    return TtsUiState(
        ready = ready,
        engines = engines.map { TtsEngineOption(it.packageName, it.label) },
        selectedEngine = selectedEngine,
        languages = languages,
        guidance = guidance,
        effectiveLanguage = displayName(effective, locale),
        error = if (announcer?.failed == true || (announcer == null && audio.ttsFailed)) failedText else null,
    )
}

/** A connected detector as Settings needs it. */
internal data class ConnectedDetector(val name: String, val capabilities: app.fieldtick.detector.Capabilities)

/**
 * What the connected detector — else the last one connected ([known]) — supports of the detector-dependent
 * settings, from its capabilities only (no vendor lists). Neither: UNKNOWN everywhere, no name.
 */
internal fun detectorContext(
    connected: ConnectedDetector?,
    known: app.fieldtick.prefs.KnownDetector?,
    alarm: AlarmConfig,
): app.fieldtick.settings.DetectorContextUi {
    val caps = connected?.capabilities ?: known?.capabilities
    val name = connected?.name ?: known?.name
    fun ui(f: app.fieldtick.detector.DetectorFeature) = app.fieldtick.detector.DetectorFeatures.support(f, caps).let { s ->
        app.fieldtick.settings.FeatureStateUi(
            availability = app.fieldtick.settings.FeatureAvailabilityUi.valueOf(s.availability.name),
            supported = s.supported.map { app.fieldtick.settings.DetectorPartUi.valueOf(it.name) },
            missing = s.missing.map { app.fieldtick.settings.DetectorPartUi.valueOf(it.name) },
        )
    }
    return app.fieldtick.settings.DetectorContextUi(
        name = name?.takeIf { it.isNotBlank() },
        connected = connected != null,
        backupAlarms = ui(app.fieldtick.detector.DetectorFeature.BACKUP_ALARMS),
        backupLevelsMicroSvH = caps?.let { app.fieldtick.detector.BackupAlarms.plan(alarm.doseRateNotice, alarm.doseRateWarning, it)?.doseRateLevelsMicroSvH }.orEmpty(),
        batteryAlarm = ui(app.fieldtick.detector.DetectorFeature.DETECTOR_BATTERY_ALARM),
    )
}

/** Detector fields the root list shows. */
internal data class DetectorBits(val model: String?, val serial: String?, val battery: Int?, val target: Target?, val link: LinkState)

internal fun detectorSummary(d: DetectorBits, saved: Target?, simulatorLabel: String): DetectorSummary? {
    if (d.model != null) return DetectorSummary(model = d.model, serial = d.serial.orEmpty(), link = d.link, batteryPct = d.battery)
    return when (val t = d.target ?: saved) {
        is Target.Ble -> DetectorSummary(model = t.name, serial = t.address, link = d.link)
        is Target.Usb -> DetectorSummary(model = t.name, serial = "%04X:%04X".format(t.vendorId, t.productId), link = d.link)
        is Target.Spp -> DetectorSummary(model = t.name, serial = t.address, link = d.link)
        is Target.Lan -> DetectorSummary(model = t.name, serial = t.url ?: "${t.host}:${t.port}", link = d.link)
        is Target.Audio -> DetectorSummary(model = t.label.ifBlank { t.inputName }, serial = t.inputKey, link = d.link)
        Target.Simulator, is Target.DriverSimulator -> DetectorSummary(model = simulatorLabel, serial = "", link = d.link)
        null -> null
    }
}

/** The alert a "test alarm" button plays: the user's own thresholds, so it sounds exactly like the real one. */
internal fun testAlertFor(level: AlarmLevel, alarm: AlarmConfig): AudioAlert = when (level) {
    AlarmLevel.NOTICE -> AudioAlert(AlertKind.DOSE_RATE, AlarmLevel.NOTICE, doseRateMicroSvH = alarm.doseRateNotice)
    AlarmLevel.WARNING -> AudioAlert(AlertKind.DOSE_RATE, AlarmLevel.WARNING, doseRateMicroSvH = alarm.doseRateWarning)
    AlarmLevel.DANGER -> AudioAlert(AlertKind.DOSE_RATE, AlarmLevel.DANGER, doseRateMicroSvH = alarm.doseRateDanger)
    AlarmLevel.CONNECTION_LOST -> AudioAlert(AlertKind.CONNECTION_LOST, AlarmLevel.CONNECTION_LOST)
    AlarmLevel.NONE -> AudioAlert(AlertKind.BACK_TO_NORMAL, AlarmLevel.NONE)
}

internal fun PendingRestoreStatus.toUi(): PendingRestoreUi = when (this) {
    PendingRestoreStatus.NONE -> PendingRestoreUi.NONE
    PendingRestoreStatus.PENDING -> PendingRestoreUi.PENDING
    PendingRestoreStatus.BLOCKED -> PendingRestoreUi.BLOCKED
}

@androidx.annotation.StringRes
internal fun backupErrorRes(code: BackupError): Int = when (code) {
    BackupError.NO_MANIFEST -> R.string.ft_settings_backup_err_no_manifest
    BackupError.CORRUPT_MANIFEST -> R.string.ft_settings_backup_err_manifest_corrupt
    BackupError.FORMAT_TOO_NEW, BackupError.APP_TOO_OLD -> R.string.ft_settings_backup_err_format_new
    BackupError.NO_DATABASE -> R.string.ft_settings_backup_err_no_db
    BackupError.UNSAFE_PATH -> R.string.ft_settings_backup_err_unsafe
    BackupError.TOO_LARGE -> R.string.ft_settings_backup_err_too_large
    BackupError.DB_UNREADABLE -> R.string.ft_settings_backup_err_db_unreadable
    BackupError.DB_VERSION_UNSUPPORTED -> R.string.ft_settings_backup_err_db_version
    BackupError.NOT_FIELDTICK_DB -> R.string.ft_settings_backup_err_not_fieldtick
    BackupError.DB_CORRUPT -> R.string.ft_settings_backup_err_db_corrupt
    BackupError.DB_INCOMPATIBLE -> R.string.ft_settings_backup_err_db_incompatible
    BackupError.RESTORE_FAILED -> R.string.ft_settings_backup_err_restore
    BackupError.OTHER -> R.string.ft_settings_backup_err_other
}

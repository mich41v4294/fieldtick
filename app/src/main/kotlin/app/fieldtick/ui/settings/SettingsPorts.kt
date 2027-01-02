package app.fieldtick.ui.settings

import android.content.Context
import android.net.Uri
import androidx.annotation.StringRes
import app.fieldtick.audio.AnnouncerState
import app.fieldtick.backup.BackupPrefs
import app.fieldtick.backup.FolderBackupConfig
import app.fieldtick.backup.FolderBackupWorker
import app.fieldtick.backup.FolderCheck
import app.fieldtick.backup.LocalBackups
import app.fieldtick.backup.SafTreeFolder
import app.fieldtick.backup.ShareableBackup
import app.fieldtick.audio.Announcer
import app.fieldtick.audio.AudioAlert
import app.fieldtick.audio.TtsEngineInfo
import app.fieldtick.audio.TtsInventory
import app.fieldtick.audio.TtsVoiceProbe
import app.fieldtick.audio.speech.StoreAvailability
import app.fieldtick.data.FieldTickData
import app.fieldtick.data.backup.BackupManifest
import app.fieldtick.drive.DriveBackup
import app.fieldtick.engine.SurveyState
import app.fieldtick.engine.android.AndroidAudioPort
import app.fieldtick.model.AppSettings
import app.fieldtick.model.SoundMode
import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.session.Target
import app.fieldtick.settings.OfflineMapsSummary
import app.fieldtick.wearbridge.AlarmMessage
import app.fieldtick.wearbridge.WatchFacesResult
import app.fieldtick.wearbridge.WearPaths
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/** A transient message for the snackbar, resolved from string resources by the route. */
data class SettingsMessage(
    @param:StringRes val res: Int,
    val args: List<Any> = emptyList(),
    @param:StringRes val actionRes: Int? = null,
    /** Runs when the user taps the action (Undo); the snackbar then stays the long duration so the choice is not rushed. */
    val onAction: (() -> Unit)? = null,
)

/** A [SettingsMessage] argument that is itself a string resource, resolved by the route (so VM code stays Context-free). */
@JvmInline
value class StringArg(@param:StringRes val res: Int)

/** The speech engine as Settings sees it (engines, languages, readiness). */
interface TtsPort {
    val state: StateFlow<AnnouncerState>
    /** Installed engines; empty until the engine has bound. May block briefly (binder). */
    fun engines(): List<TtsEngineInfo>
    /** Locales the current engine has voice data for; empty until ready. */
    fun availableLanguages(): Set<Locale>
    /** Re-applies the requested language (e.g. after returning from voice downloads). */
    fun refreshLanguage() {}
    /** Probes every installed speech engine for what it can speak; null if unavailable. */
    suspend fun inventory(): TtsInventory? = null
}

/** Sound previews ("auditions") through the audio outputs. */
interface AuditionPort {
    /**
     * The sound mode being previewed, null when nothing (or a preview without a mode, e.g. a voice
     * sample) plays. Cleared when the preview ends, is replaced or is cancelled; the Sound screen's
     * play/pause button follows it.
     */
    val playingMode: StateFlow<SoundMode?>

    fun playSoundMode(mode: SoundMode)
    fun speakSample()
    fun playAlert(alert: AudioAlert)

    /** Suspends the running sound-mode preview; speech and earcons can't pause (no effect). */
    fun pause()

    /** Continues a preview suspended by [pause]. */
    fun resume()
    fun cancel()
}

/** What the Data Layer currently sees of the watch, without sending anything. */
data class WatchProbeResult(
    /** Connected (paired, in range) nodes, by display name. */
    val connectedNodes: List<String> = emptyList(),
    /** Reachable nodes advertising the FieldTick watch app capability. */
    val appNodes: List<String> = emptyList(),
    /** The Data Layer could not be queried (Play services missing / no permission). */
    val unavailable: Boolean = false,
)

fun interface WatchProbe {
    suspend fun probe(): WatchProbeResult
}

/** A staged backup restore (production: `BackupSource` / `PendingRestore`). Calls do their own IO. */
interface PendingRestorePort {
    suspend fun status(): app.fieldtick.data.backup.PendingRestoreStatus

    /** BLOCKED: newest live data that applying would remove, epoch ms. */
    suspend fun blockedByDataAt(): Long?

    /** The user restarts now to apply it (call after the survey stopped, right before the restart). */
    suspend fun confirm(): Boolean

    /** Throws the staged restore away. False if an interrupted apply must finish first. */
    suspend fun discard(): Boolean
}

/** Backups without an account: share sheet, SAF document, SAF folder; restore from a SAF document. */
interface LocalBackupPort {
    /** "Save to…": writes a full backup ZIP to [uri]; progress null while building, then 0..1. */
    suspend fun exportTo(uri: Uri, onProgress: (Float?) -> Unit = {}): BackupManifest
    /** "Restore from file…": copies [uri] to the cache, validates and stages it for the next process start. */
    suspend fun stageFrom(uri: Uri, onProgress: (Float?) -> Unit = {}): BackupManifest
    /** Builds a ZIP in the FileProvider's backups directory for the share sheet. */
    suspend fun prepareShare(): ShareableBackup
    /** Takes the persistable permission of a picked folder and checks FieldTick can create files there. */
    suspend fun checkFolder(tree: Uri): FolderCheck
    fun releaseFolder(tree: Uri)
    /** (Re)schedules the automatic folder backup for [config]. */
    fun applyFolderSchedule(config: FolderBackupConfig)
    fun runFolderBackupNow()
}

/**
 * Everything [SettingsViewModel] needs, as plain values, flows and lambdas (tests build this by hand).
 * Optional parts are null when the section doesn't use them, so e.g. the root list never creates the TTS engine.
 */
class SettingsDeps(
    val settings: Flow<AppSettings>,
    /** Persists the whole settings object. */
    val persistSettings: suspend (AppSettings) -> Unit,
    /** Long-lived scope for settings writes (an edit made just before leaving the screen still lands). */
    val writeScope: CoroutineScope,
    val survey: StateFlow<SurveyState>,
    /** Selected TTS engine package (null = system default). */
    val ttsEngine: Flow<String?> = emptyFlow(),
    val saveTtsEngine: suspend (String?) -> Unit = {},
    /** Created on first use, on the main thread (binds the TTS engine). Null = section doesn't show speech. */
    val tts: (() -> TtsPort)? = null,
    /** Resolved off the main thread. Null = section doesn't show backups. */
    val drive: (suspend () -> DriveBackup)? = null,
    val pingWatch: suspend () -> Long? = { null },
    /** Null = section doesn't show the watch status. */
    val watchProbe: WatchProbe? = null,
    /**
     * The Watch settings "Watch faces" row: `true` asks the watch and opens its Watch faces page, `false` only asks which
     * FieldTick face is installed. Null = not offered.
     */
    val watchFaces: (suspend (open: Boolean) -> WatchFacesResult)? = null,
    val audition: AuditionPort? = null,
    /** Sends a test alarm to the watch (vibration + short notification, no alarm state). Null = not offered. */
    val testWatchAlarm: (suspend (AlarmMessage) -> Boolean)? = null,
    val localBackup: LocalBackupPort? = null,
    /** Backup bookkeeping (last backup, folder, reminder). Null = section doesn't show backup status. */
    val backupPrefs: Flow<BackupPrefs>? = null,
    val updateBackupPrefs: suspend ((BackupPrefs) -> BackupPrefs) -> Unit = {},
    /** True when there is something worth backing up (sessions or finds); called off the main thread. */
    val hasBackupData: suspend () -> Boolean = { false },
    val nowWallMs: () -> Long = System::currentTimeMillis,
    /** Null = section doesn't show the staged-restore banner. */
    val pendingRestore: PendingRestorePort? = null,
    /** Stops a running survey (before a restore restart). */
    val stopSurvey: () -> Unit = {},
    /** Number of missing runtime permissions the app can't work without. */
    val missingPermissions: () -> Int = { 0 },
    /**
     * The setup checklist's system snapshot (permissions, Bluetooth, battery, …), so the root's summary counts the
     * same open items as the checklist (watch rows included). Null = unavailable: [missingPermissions] is used.
     */
    val setupSnapshot: suspend () -> app.fieldtick.ui.onboarding.SetupSnapshot? = { null },
    /** The remembered detector (reads warmed SharedPreferences; called off the main thread). */
    val savedTarget: () -> Target? = { null },
    val offlineMaps: Flow<OfflineMapsSummary?> = emptyFlow(),
    /** One-line summary for the Settings › Integrations row (null = Off). */
    val integrationsSummary: Flow<String?> = emptyFlow(),
    val appVersion: String = "",
    /** The privacy switches (stored in the UI preferences); empty = the screen shows defaults and edits go nowhere. */
    val privacy: Flow<app.fieldtick.settings.PrivacyUiState> = kotlinx.coroutines.flow.flowOf(app.fieldtick.settings.PrivacyUiState()),
    val savePrivacy: suspend (app.fieldtick.settings.PrivacyUiState) -> Unit = {},
    /** The last connected detector and its capabilities (Settings availability while disconnected). */
    val knownDetector: Flow<app.fieldtick.prefs.KnownDetector?> = kotlinx.coroutines.flow.flowOf(null),
    /** UI name of a connected detector (driver name + model). */
    val detectorName: (app.fieldtick.engine.DeviceInfo) -> String = { it.model },
    /** Which stores this device can open for speech engine install suggestions. */
    val stores: () -> StoreAvailability = { StoreAvailability(play = true, fdroid = true) },
    /** String lookup for the few texts that end up inside [app.fieldtick.settings.SettingsUiState]. */
    val strings: (Int) -> String = { "" },
    val io: CoroutineDispatcher = Dispatchers.IO,
)

// ---------------------------------------------------------------------------------------------
// Android implementations
// ---------------------------------------------------------------------------------------------

internal class AnnouncerTtsPort(
    private val announcer: Announcer,
    private val probe: TtsVoiceProbe,
) : TtsPort {
    override val state: StateFlow<AnnouncerState> get() = announcer.state
    override fun engines(): List<TtsEngineInfo> = runCatching { announcer.engines() }.getOrDefault(emptyList())
    override fun availableLanguages(): Set<Locale> = runCatching { announcer.availableLanguages() }.getOrDefault(emptySet())
    override fun refreshLanguage() { runCatching { announcer.refreshLanguage() } }
    override suspend fun inventory(): TtsInventory? = runCatchingCancellable { probe.inventory(announcer) }.getOrNull()
}

internal class AudioAuditions(private val audio: AndroidAudioPort) : AuditionPort {
    override val playingMode: StateFlow<SoundMode?> get() = audio.auditionMode

    override fun playSoundMode(mode: SoundMode) = audio.audition(mode = mode) { demo, _ -> demo.playScenario(mode) }

    override fun speakSample() = audio.audition { demo, _ -> demo.speakSampleReading(); null }

    override fun playAlert(alert: AudioAlert) = audio.audition(holdMs = 9_000) { _, outputs ->
        // Earcons only play inside a session (see AudioOutputs.onAlert); the audition stops it afterwards.
        outputs.start()
        outputs.onAlert(alert, force = true)
        null
    }

    override fun pause() = audio.pauseAudition()

    override fun resume() = audio.resumeAudition()

    override fun cancel() = audio.cancelAudition()
}

internal class DataLayerWatchProbe(context: Context) : WatchProbe {
    private val appContext = context.applicationContext

    override suspend fun probe(): WatchProbeResult = try {
        val connected = withTimeoutOrNull(TIMEOUT_MS) { Wearable.getNodeClient(appContext).connectedNodes.await() }
        val capable = withTimeoutOrNull(TIMEOUT_MS) {
            Wearable.getCapabilityClient(appContext)
                .getCapability(WearPaths.WATCH_CAPABILITY, CapabilityClient.FILTER_REACHABLE).await().nodes
        }
        WatchProbeResult(
            connectedNodes = connected.orEmpty().map { it.displayName },
            appNodes = capable.orEmpty().map { it.displayName },
            unavailable = connected == null && capable == null,
        )
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        WatchProbeResult(unavailable = true)
    }

    private companion object {
        const val TIMEOUT_MS = 3_000L
    }
}

internal class SafLocalBackup(
    context: Context,
    data: suspend () -> FieldTickData,
) : LocalBackupPort {
    private val appContext = context.applicationContext
    private val backups = LocalBackups.create(appContext, data, LocalBackups.appVersion(appContext))

    override suspend fun exportTo(uri: Uri, onProgress: (Float?) -> Unit): BackupManifest =
        backups.saveTo(uri, providerLabel(uri), onProgress)

    override suspend fun stageFrom(uri: Uri, onProgress: (Float?) -> Unit): BackupManifest = backups.restoreFrom(uri, onProgress)

    override suspend fun prepareShare(): ShareableBackup = backups.prepareShare()

    override suspend fun checkFolder(tree: Uri): FolderCheck = withContext(Dispatchers.IO) {
        if (!SafTreeFolder.takePermission(appContext, tree)) {
            return@withContext FolderCheck.Unsupported(null, "The folder's app didn't grant lasting access")
        }
        SafTreeFolder(appContext.contentResolver, tree).check()
    }

    override fun releaseFolder(tree: Uri) = SafTreeFolder.releasePermission(appContext, tree)

    override fun applyFolderSchedule(config: FolderBackupConfig) = FolderBackupWorker.apply(appContext, config)

    override fun runFolderBackupNow() = FolderBackupWorker.runNow(appContext)

    /** The app behind the picked document ("Drive", "Files" …), shown as "saved to Drive". */
    private suspend fun providerLabel(uri: Uri): String? = withContext(Dispatchers.IO) {
        runCatching {
            val pm = appContext.packageManager
            // The system provider's own label is the technical "Download Manager"; say what the user picked.
            if (uri.authority == "com.android.providers.downloads.documents") {
                return@runCatching appContext.getString(app.fieldtick.R.string.ft_backup_downloads_folder)
            }
            pm.resolveContentProvider(uri.authority ?: return@runCatching null, 0)?.applicationInfo?.loadLabel(pm)?.toString()
        }.getOrNull()
    }
}

internal class DataPendingRestore(private val data: suspend () -> FieldTickData) : PendingRestorePort {
    override suspend fun status() = withContext(Dispatchers.IO) { data().backupSource.pendingRestoreStatus() }
    override suspend fun blockedByDataAt() = withContext(Dispatchers.IO) { data().backupSource.pendingRestoreBlockedAt() }
    override suspend fun confirm() = withContext(Dispatchers.IO) { data().backupSource.confirmPendingRestore() }
    override suspend fun discard() = withContext(Dispatchers.IO) { data().backupSource.cancelPendingRestore() }
}

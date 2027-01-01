package app.fieldtick.ui.settings

import android.app.Application
import android.net.Uri
import app.fieldtick.R
import app.fieldtick.audio.AlertKind
import app.fieldtick.audio.AnnouncerState
import app.fieldtick.audio.TtsInventory
import app.fieldtick.audio.speech.EngineVoices
import app.fieldtick.audio.speech.KnownEngine
import app.fieldtick.audio.speech.SpeechLanguage
import app.fieldtick.audio.speech.StoreAvailability
import app.fieldtick.audio.speech.VoiceSupport
import app.fieldtick.drive.DriveBackupInfo
import app.fieldtick.drive.DriveBackupState
import app.fieldtick.engine.DeviceInfo
import app.fieldtick.engine.LinkInfo
import app.fieldtick.engine.SurveyPhase
import app.fieldtick.engine.SurveyState
import app.fieldtick.engine.WatchInfo
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AppSettings
import app.fieldtick.model.LinkState
import app.fieldtick.model.SoundMode
import app.fieldtick.session.Target
import app.fieldtick.backup.BackupKind
import app.fieldtick.backup.BackupPrefs
import app.fieldtick.backup.BackupRecord
import app.fieldtick.backup.FolderBackupConfig
import app.fieldtick.backup.FolderCheck
import app.fieldtick.backup.FolderProblem
import app.fieldtick.settings.BackupStatus
import app.fieldtick.settings.BackupTargetKind
import app.fieldtick.settings.BackupUiState
import app.fieldtick.settings.FolderBackupUi
import app.fieldtick.settings.FolderIssue
import app.fieldtick.settings.LocalBackupTask
import app.fieldtick.settings.SettingsDestination
import app.fieldtick.settings.SettingsUiState
import app.fieldtick.settings.AuditionKind
import app.fieldtick.settings.AuditionPhase
import app.fieldtick.settings.AuditionUiState
import app.fieldtick.settings.TtsGuidanceUi
import app.fieldtick.settings.TtsInstallOptionUi
import app.fieldtick.settings.TtsStore
import app.fieldtick.settings.TtsVoiceLanguage
import app.fieldtick.settings.WatchLinkStatus
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import app.fieldtick.data.backup.PendingRestoreStatus
import app.fieldtick.settings.PendingRestoreUi
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SettingsViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val settings = MutableStateFlow(AppSettings())
    private val survey = MutableStateFlow(SurveyState())
    private val persisted = mutableListOf<AppSettings>()
    private val messages = mutableListOf<SettingsMessage>()

    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { Dispatchers.resetMain() }

    private fun strings(id: Int): String = when (id) {
        R.string.ft_settings_google_account -> "Google account"
        R.string.ft_settings_detector_simulator -> "Simulator"
        R.string.ft_settings_tts_failed -> "TTS failed"
        R.string.ft_settings_test_alarm_watch -> "Test alarm"
        else -> "?"
    }

    private fun TestScope.vm(
        destination: SettingsDestination = SettingsDestination.ROOT,
        settingsFlow: Flow<AppSettings> = settings,
        persist: suspend (AppSettings) -> Unit = { s -> persisted += s; settings.value = s },
        drive: FakeDrive? = null,
        tts: FakeTts? = null,
        ttsEngine: Flow<String?> = MutableStateFlow(null),
        probe: WatchProbe? = null,
        ping: suspend () -> Long? = { null },
        audition: FakeAudition = FakeAudition(),
        localBackup: FakeLocalBackup? = null,
        pendingRestore: PendingRestorePort? = null,
        missing: Int = 0,
        saved: Target? = null,
        stopSurvey: () -> Unit = {},
        watchTest: (suspend (app.fieldtick.wearbridge.AlarmMessage) -> Boolean)? = null,
        watchFaces: (suspend (Boolean) -> app.fieldtick.wearbridge.WatchFacesResult)? = null,
        backupPrefs: MutableStateFlow<BackupPrefs>? = null,
        hasData: Boolean = true,
        stores: () -> StoreAvailability = { StoreAvailability(play = true, fdroid = true) },
    ): SettingsViewModel {
        val vm = SettingsViewModel(
            destination,
            SettingsDeps(
                settings = settingsFlow,
                persistSettings = persist,
                writeScope = CoroutineScope(dispatcher),
                survey = survey,
                ttsEngine = ttsEngine,
                tts = tts?.let { t -> { t } },
                drive = drive?.let { d -> { d } },
                pingWatch = ping,
                watchProbe = probe,
                audition = audition,
                testWatchAlarm = watchTest,
                watchFaces = watchFaces,
                localBackup = localBackup,
                backupPrefs = backupPrefs,
                updateBackupPrefs = { t -> backupPrefs?.let { it.value = t(it.value) } },
                hasBackupData = { hasData },
                nowWallMs = { NOW },
                pendingRestore = pendingRestore,
                stopSurvey = stopSurvey,
                missingPermissions = { missing },
                savedTarget = { saved },
                appVersion = "0.1.0",
                stores = stores,
                strings = ::strings,
                io = dispatcher,
            ),
        )
        backgroundScope.launch { vm.state.collect {} }
        backgroundScope.launch { vm.messages.collect { messages += it } }
        return vm
    }

    private val SettingsViewModel.ui: SettingsUiState get() = state.value!!

    private class FakePendingRestore(var status: PendingRestoreStatus = PendingRestoreStatus.NONE) : PendingRestorePort {
        var confirmed = 0
        var discarded = 0
        var discardOk = true
        override suspend fun status() = status
        override suspend fun blockedByDataAt(): Long? = if (status == PendingRestoreStatus.BLOCKED) 1_766_500_000_000 else null
        override suspend fun confirm(): Boolean { confirmed++; status = PendingRestoreStatus.PENDING; return true }
        override suspend fun discard(): Boolean { discarded++; if (discardOk) status = PendingRestoreStatus.NONE; return discardOk }
    }

    // ---- staged restore ------------------------------------------------------------------------

    @Test fun stagedRestoreShowsABannerUntilAppliedOrDiscarded() = runTest(dispatcher) {
        val port = FakePendingRestore(PendingRestoreStatus.BLOCKED)
        val vm = vm(destination = SettingsDestination.BACKUP, pendingRestore = port, localBackup = FakeLocalBackup())
        assertThat(vm.ui.pendingRestore).isEqualTo(PendingRestoreUi.BLOCKED)
        assertThat(vm.ui.pendingRestoreBlockedAtMs).isEqualTo(1_766_500_000_000)

        // A new import stages a restore: dialog + banner. Dismissing the dialog keeps the banner (no silent "Later").
        port.status = PendingRestoreStatus.PENDING
        vm.importLocal(Uri.parse("content://x/backup.zip"))
        assertThat(vm.restartPending.value).isTrue()
        assertThat(vm.ui.pendingRestore).isEqualTo(PendingRestoreUi.PENDING)
        vm.dismissRestart()
        assertThat(vm.restartPending.value).isFalse()
        assertThat(vm.ui.pendingRestore).isEqualTo(PendingRestoreUi.PENDING)

        // "Restart now" records the confirmation right before the restart.
        assertThat(vm.confirmPendingRestore()).isTrue()
        assertThat(port.confirmed).isEqualTo(1)

        // "Discard restore" removes it and says so.
        vm.discardPendingRestore()
        assertThat(port.discarded).isEqualTo(1)
        assertThat(vm.ui.pendingRestore).isEqualTo(PendingRestoreUi.NONE)
        assertThat(messages.last().res).isEqualTo(R.string.ft_settings_msg_restore_discarded)

        // An interrupted apply can't be discarded: the user is told, the banner stays.
        port.status = PendingRestoreStatus.PENDING
        port.discardOk = false
        vm.refreshPendingRestore()
        vm.discardPendingRestore()
        assertThat(messages.last().res).isEqualTo(R.string.ft_settings_msg_restore_busy)
        assertThat(vm.ui.pendingRestore).isEqualTo(PendingRestoreUi.PENDING)
    }

    // ---- settings ---------------------------------------------------------------------------

    @Test fun stateIsNullUntilSettingsAreRead() = runTest(dispatcher) {
        val source = MutableSharedFlow<AppSettings>(replay = 1)
        val vm = vm(settingsFlow = source)
        assertThat(vm.state.value).isNull()
        source.emit(AppSettings())
        assertThat(vm.state.value).isNotNull()
        assertThat(vm.ui.appVersion).isEqualTo("0.1.0")
    }

    @Test fun rapidEditsAreShownImmediatelyAndNoneIsLost() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        val vm = vm(persist = { s -> gate.await(); persisted += s; settings.value = s })
        // Edit 1 is in flight (the store hasn't answered); edit 2 is built from what the screen shows.
        val edit1 = vm.ui.settings.let { it.copy(display = it.display.copy(gloveMode = true)) }
        vm.onSettingsChange(edit1)
        assertThat(vm.ui.settings.display.gloveMode).isTrue()
        val edit2 = vm.ui.settings.let { it.copy(audio = it.audio.copy(speechRate = 1.5f)) }
        vm.onSettingsChange(edit2)
        val edit3 = vm.ui.settings.let { it.copy(alarm = it.alarm.copy(doseRateNotice = 2.0)) }
        vm.onSettingsChange(edit3)
        assertThat(vm.ui.settings).isEqualTo(edit3)
        gate.complete(Unit)

        val last = persisted.last()
        assertThat(last.display.gloveMode).isTrue()
        assertThat(last.audio.speechRate).isEqualTo(1.5f)
        assertThat(last.alarm.doseRateNotice).isEqualTo(2.0)
        // Conflated: the middle edit may be skipped, but never written after a newer one.
        assertThat(persisted.size).isAtMost(3)
        assertThat(vm.ui.settings).isEqualTo(edit3)
    }

    @Test fun failedWriteFallsBackToStoreAndReports() = runTest(dispatcher) {
        val vm = vm(persist = { throw java.io.IOException("disk full") })
        vm.onSettingsChange(AppSettings().let { it.copy(display = it.display.copy(gloveMode = true)) })
        assertThat(vm.ui.settings.display.gloveMode).isFalse()
        assertThat(messages.map { it.res }).contains(R.string.ft_settings_msg_settings_save_failed)
        assertThat(messages.last().args).containsExactly("disk full")
    }

    // ---- restore defaults ---------------------------------------------------------------------

    @Test fun restoreDefaultsResetsOnlyThePageAndUndoBringsItBackOverLaterEdits() = runTest(dispatcher) {
        val vm = vm(destination = SettingsDestination.DISPLAY)
        vm.onSettingsChange(
            vm.ui.settings.let {
                it.copy(
                    display = it.display.copy(gloveMode = true, keepScreenOn = true),
                    audio = it.audio.copy(speechRate = 1.5f),
                    sharing = it.sharing.copy(observerName = "Ada"),
                )
            },
        )

        vm.restoreDefaults(SettingsDestination.DISPLAY)
        assertThat(vm.ui.settings.display).isEqualTo(AppSettings().display)
        // Other pages and the observer name stay.
        assertThat(vm.ui.settings.audio.speechRate).isEqualTo(1.5f)
        assertThat(vm.ui.settings.sharing.observerName).isEqualTo("Ada")
        val offer = messages.last()
        assertThat(offer.res).isEqualTo(app.fieldtick.settings.R.string.restore_defaults_done)
        assertThat(offer.actionRes).isEqualTo(app.fieldtick.settings.R.string.restore_defaults_undo)
        assertThat(offer.onAction).isNotNull()

        // An edit made elsewhere before Undo is kept; the page's old values come back.
        vm.onSettingsChange(vm.ui.settings.let { it.copy(map = it.map.copy(heatCellMeters = 25)) })
        offer.onAction!!.invoke()
        assertThat(vm.ui.settings.display.gloveMode).isTrue()
        assertThat(vm.ui.settings.display.keepScreenOn).isTrue()
        assertThat(vm.ui.settings.map.heatCellMeters).isEqualTo(25)
        assertThat(messages.last().res).isEqualTo(app.fieldtick.settings.R.string.restore_defaults_undone)
    }

    @Test fun restoreDefaultsIgnoresPagesWithoutTheMenu() = runTest(dispatcher) {
        val vm = vm()
        val before = messages.size
        vm.restoreDefaults(SettingsDestination.BACKUP)
        vm.restoreDefaults(SettingsDestination.ROOT)
        assertThat(messages).hasSize(before)
        assertThat(persisted).isEmpty()
    }

    @Test fun restoreOnTheSoundPageStampsTheWatchSpeakerChange() = runTest(dispatcher) {
        val vm = vm(destination = SettingsDestination.SOUND)
        vm.onSettingsChange(vm.ui.settings.let { it.copy(watch = it.watch.copy(speaker = app.fieldtick.model.WatchSpeakerMode.ALARMS, speakerChangedAtMs = 7L)) })
        vm.restoreDefaults(SettingsDestination.SOUND)
        assertThat(vm.ui.settings.watch.speaker).isEqualTo(app.fieldtick.model.WatchSpeakerMode.OFF)
        assertThat(vm.ui.settings.watch.speakerChangedAtMs).isEqualTo(NOW)
    }

    // ---- backup -----------------------------------------------------------------------------

    @Test fun backupStatesMapAndKeepTheAccountWhileRunning() = runTest(dispatcher) {
        val drive = FakeDrive(DriveBackupState.NotConfigured("no client id"))
        val vm = vm(drive = drive)
        assertThat(vm.ui.backup.driveConfigured).isFalse()
        assertThat(vm.ui.backup.account).isNull()

        drive.driveState.value = DriveBackupState.SignedOut()
        assertThat(vm.ui.backup.driveConfigured).isTrue()
        assertThat(vm.ui.backup.account).isNull()

        drive.driveState.value = DriveBackupState.Idle(lastBackupAt = 1_000, lastBackupSize = 10, accountEmail = "me@example.com")
        assertThat(vm.ui.backup.account).isEqualTo("me@example.com")
        assertThat(vm.ui.backup.lastBackupWallMs).isEqualTo(1_000)
        assertThat(vm.ui.backup.status).isEqualTo(BackupStatus.IDLE)
        assertThat(vm.ui.backup.autoBackup).isTrue()

        drive.driveState.value = DriveBackupState.Running(DriveBackupState.Phase.UPLOADING, 0.5f)
        assertThat(vm.ui.backup.status).isEqualTo(BackupStatus.RUNNING)
        assertThat(vm.ui.backup.account).isEqualTo("me@example.com")
        assertThat(vm.ui.backup.lastBackupWallMs).isEqualTo(1_000)

        drive.driveState.value = DriveBackupState.Error("quota", retryable = true, accountEmail = null)
        assertThat(vm.ui.backup.status).isEqualTo(BackupStatus.FAILED)
        assertThat(vm.ui.backup.lastError).isEqualTo("quota")
        assertThat(vm.ui.backup.account).isEqualTo("me@example.com")

        drive.driveState.value = DriveBackupState.SignedOut("token expired")
        assertThat(vm.ui.backup.account).isNull()
        assertThat(vm.ui.backup.lastError).isEqualTo("token expired")
    }

    @Test fun connectedWithoutEmailUsesGenericAccountLabel() = runTest(dispatcher) {
        val vm = vm(drive = FakeDrive(DriveBackupState.Idle(null, null, null)))
        assertThat(vm.ui.backup.account).isEqualTo("Google account")
    }

    @Test fun backupSectionLoadsListOnConnectAndAfterABackup() = runTest(dispatcher) {
        val drive = FakeDrive(DriveBackupState.SignedOut())
        drive.list = Result.success(listOf(DriveBackupInfo("id1", "fieldtick-1.zip", 2048, 5_000, null, null, null, null, null, null)))
        val vm = vm(destination = SettingsDestination.BACKUP, drive = drive)
        assertThat(drive.listCalls).isEqualTo(0)

        drive.driveState.value = DriveBackupState.Idle(null, null, "me@example.com")
        assertThat(drive.listCalls).isEqualTo(1)
        assertThat(vm.ui.backup.backups.single().id).isEqualTo("id1")
        assertThat(vm.ui.backup.backups.single().sizeBytes).isEqualTo(2048)

        drive.driveState.value = DriveBackupState.Running(DriveBackupState.Phase.UPLOADING, null)
        drive.driveState.value = DriveBackupState.Idle(9_000, 1, "me@example.com")
        assertThat(drive.listCalls).isEqualTo(2)
    }

    @Test fun driveActions() = runTest(dispatcher) {
        val drive = FakeDrive(DriveBackupState.Idle(null, null, "me@example.com"))
        val vm = vm(destination = SettingsDestination.BACKUP, drive = drive)

        vm.backupNow()
        assertThat(drive.backupNowCalls).isEqualTo(1)
        assertThat(messages.last().res).isEqualTo(R.string.ft_settings_msg_backup_scheduled)

        vm.setAutoBackup(false)
        assertThat(drive.schedule.value.periodicEnabled).isFalse()
        assertThat(vm.ui.backup.autoBackup).isFalse()

        vm.restoreBackup("id9")
        assertThat(drive.restored).containsExactly("id9")
        assertThat(vm.restartPending.value).isTrue()
        vm.dismissRestart()
        assertThat(vm.restartPending.value).isFalse()

        drive.restoreResult = Result.failure(IllegalStateException("corrupt"))
        vm.restoreBackup("id8")
        assertThat(vm.restartPending.value).isFalse()
        assertThat(messages.last().res).isEqualTo(R.string.ft_settings_msg_restore_failed)

        assertThat(vm.driveSignInIntent()?.action).isEqualTo("test.SIGN_IN")
        vm.onDriveSignInResult(android.content.Intent())
        assertThat(messages.last().res).isEqualTo(app.fieldtick.DriveSupport.Msg.CONNECTED)
        drive.signInResult = Result.failure(Exception("x"))
        vm.onDriveSignInResult(null)
        assertThat(messages.last().res).isEqualTo(app.fieldtick.DriveSupport.Msg.CANCELLED)

        drive.configured = false
        assertThat(vm.driveSignInIntent()).isNull()
        assertThat(messages.last().res).isEqualTo(app.fieldtick.DriveSupport.Msg.NOT_CONFIGURED)

        vm.disconnectDrive()
        assertThat(drive.disconnected).isEqualTo(1)
        assertThat(vm.ui.backup.account).isNull()
        assertThat(vm.ui.backup.backups).isEmpty()
    }

    @Test fun localExportAndImport() = runTest(dispatcher) {
        val local = FakeLocalBackup()
        val vm = vm(destination = SettingsDestination.BACKUP, localBackup = local)
        val uri = Uri.parse("content://docs/backup.zip")
        vm.exportLocal(uri)
        assertThat(local.exported).containsExactly(uri)
        assertThat(messages.last()).isEqualTo(SettingsMessage(R.string.ft_settings_msg_export_done, listOf(3, 7)))
        assertThat(vm.ui.backup.localBusy).isFalse()

        vm.importLocal(uri)
        assertThat(local.staged).containsExactly(uri)
        assertThat(vm.restartPending.value).isTrue()

        vm.dismissRestart()
        local.failure = app.fieldtick.data.backup.BackupException(
            "Not a FieldTick backup (no manifest)", code = app.fieldtick.data.backup.BackupError.NO_MANIFEST,
        )
        vm.importLocal(uri)
        assertThat(vm.restartPending.value).isFalse()
        assertThat(messages.last().res).isEqualTo(R.string.ft_settings_msg_import_failed)
        // The BackupError code is shown as localised text, not the English exception message.
        assertThat(messages.last().args).containsExactly(StringArg(R.string.ft_settings_backup_err_no_manifest))
    }

    @Test fun shareBuildsTheZipThenAsksTheRouteToShare() = runTest(dispatcher) {
        val local = FakeLocalBackup().apply { gate = CompletableDeferred() }
        val vm = vm(destination = SettingsDestination.BACKUP, localBackup = local)
        val shared = mutableListOf<app.fieldtick.backup.ShareableBackup>()
        backgroundScope.launch { vm.shareRequests.collect { shared += it } }
        vm.shareBackup()
        assertThat(vm.ui.backup.progress?.task).isEqualTo(LocalBackupTask.SHARE)
        assertThat(vm.ui.backup.progress?.progress).isNull()
        vm.shareBackup() // ignored while busy
        local.gate!!.complete(Unit)
        advanceUntilIdle()
        assertThat(local.shares).isEqualTo(1)
        assertThat(shared.single().file.name).isEqualTo("FieldTick-backup-2026-12-23_1405-v0.1.0.zip")
        assertThat(vm.ui.backup.progress).isNull()
    }

    @Test fun saveShowsProgressAndCanBeCancelled() = runTest(dispatcher) {
        val local = FakeLocalBackup().apply { gate = CompletableDeferred() }
        val vm = vm(destination = SettingsDestination.BACKUP, localBackup = local)
        vm.exportLocal(Uri.parse("content://docs/a.zip"))
        assertThat(vm.ui.backup.progress?.task).isEqualTo(LocalBackupTask.SAVE)
        assertThat(vm.ui.backup.progress?.progress).isEqualTo(0.5f)
        vm.cancelLocalTask()
        advanceUntilIdle()
        assertThat(local.exported).isEmpty()
        assertThat(vm.ui.backup.progress).isNull()
        assertThat(messages.last()).isEqualTo(SettingsMessage(R.string.ft_settings_msg_backup_cancelled))
    }

    @Test fun pickingAFolderThatWorksSetsUpAutomaticBackup() = runTest(dispatcher) {
        val prefs = MutableStateFlow(BackupPrefs(folder = FolderBackupConfig(treeUri = "content://old/tree/x", folderName = "Old")))
        val local = FakeLocalBackup().apply { folderCheck = FolderCheck.Ok("FieldTick") }
        val vm = vm(destination = SettingsDestination.BACKUP, localBackup = local, backupPrefs = prefs)
        val tree = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ABackups")
        vm.onBackupFolderPicked(tree)
        advanceUntilIdle()
        assertThat(prefs.value.folder.treeUri).isEqualTo(tree.toString())
        assertThat(vm.ui.backup.folder?.folderName).isEqualTo("FieldTick")
        assertThat(local.released).containsExactly(Uri.parse("content://old/tree/x"))
        assertThat(local.schedules.last().treeUri).isEqualTo(tree.toString())
        assertThat(local.runNowCalls).isEqualTo(1)
        assertThat(messages.last()).isEqualTo(SettingsMessage(R.string.ft_settings_msg_folder_ready))

        vm.updateFolderBackup(vm.ui.backup.folder!!.copy(afterSession = true, keep = 3))
        advanceUntilIdle()
        assertThat(prefs.value.folder.afterSession).isTrue()
        assertThat(prefs.value.folder.keep).isEqualTo(3)
        assertThat(local.schedules.last().keep).isEqualTo(3)

        vm.removeBackupFolder()
        advanceUntilIdle()
        assertThat(prefs.value.folder.configured).isFalse()
        assertThat(vm.ui.backup.folder).isNull()
        assertThat(local.released).contains(tree)
    }

    @Test fun pickingAnUnsupportedFolderExplainsAndKeepsNothing() = runTest(dispatcher) {
        val prefs = MutableStateFlow(BackupPrefs())
        val local = FakeLocalBackup().apply { folderCheck = FolderCheck.Unsupported("My Drive", "The folder doesn't allow new files") }
        val vm = vm(destination = SettingsDestination.BACKUP, localBackup = local, backupPrefs = prefs)
        val tree = Uri.parse("content://com.google.android.apps.docs.storage/tree/root")
        vm.onBackupFolderPicked(tree)
        advanceUntilIdle()
        assertThat(prefs.value.folder.configured).isFalse()
        assertThat(local.released).containsExactly(tree)
        assertThat(local.runNowCalls).isEqualTo(0)
        assertThat(vm.ui.backup.folderIssue).isEqualTo(FolderIssue.UNSUPPORTED)
        assertThat(vm.ui.backup.folderIssueName).isEqualTo("My Drive")
    }

    @Test fun lastBackupAndReminderComeFromTheBackupPrefs() = runTest(dispatcher) {
        val day = 24 * 60 * 60_000L
        val prefs = MutableStateFlow(BackupPrefs(last = BackupRecord(NOW - 9 * day, 12_000_000, BackupKind.SHARE, "Drive"), firstSeenWallMs = NOW - 100 * day))
        val vm = vm(destination = SettingsDestination.ROOT, backupPrefs = prefs)
        advanceUntilIdle()
        assertThat(vm.ui.backup.last?.kind).isEqualTo(BackupTargetKind.SHARE)
        assertThat(vm.ui.backup.last?.label).isEqualTo("Drive")
        assertThat(vm.ui.backup.reminderDays).isEqualTo(9)

        prefs.value = prefs.value.copy(last = BackupRecord(NOW - day, null, BackupKind.FOLDER, "Backups"))
        advanceUntilIdle()
        assertThat(vm.ui.backup.reminderDays).isNull()

        vm.setBackupReminder(0)
        prefs.value = prefs.value.copy(last = null)
        advanceUntilIdle()
        assertThat(vm.ui.backup.reminderDays).isNull()
        vm.setBackupReminder(7)
        advanceUntilIdle()
        assertThat(vm.ui.backup.reminderDays).isEqualTo(BackupUiState.REMINDER_NEVER)
    }

    @Test fun noReminderWhileThereIsNothingToBackUp() = runTest(dispatcher) {
        val prefs = MutableStateFlow(BackupPrefs(firstSeenWallMs = NOW - 400L * 24 * 60 * 60_000L))
        val vm = vm(destination = SettingsDestination.ROOT, backupPrefs = prefs, hasData = false)
        advanceUntilIdle()
        assertThat(vm.ui.backup.reminderDays).isNull()
    }

    @Test fun folderProblemsFromTheWorkerAreShown() = runTest(dispatcher) {
        val prefs = MutableStateFlow(
            BackupPrefs(folder = FolderBackupConfig(treeUri = "content://t/tree/a", folderName = "SD"), folderProblem = FolderProblem.ACCESS_LOST),
        )
        val vm = vm(destination = SettingsDestination.BACKUP, localBackup = FakeLocalBackup(), backupPrefs = prefs)
        advanceUntilIdle()
        assertThat(vm.ui.backup.folderIssue).isEqualTo(FolderIssue.ACCESS_LOST)
        vm.folderBackupNow()
        advanceUntilIdle()
        assertThat(prefs.value.folderProblem).isNull()
    }

    @Test fun restartStopsARunningSurvey() = runTest(dispatcher) {
        var stops = 0
        val vm = vm(stopSurvey = { stops++ })
        vm.prepareRestart()
        assertThat(stops).isEqualTo(0)
        survey.value = SurveyState(phase = SurveyPhase.RUNNING)
        vm.prepareRestart()
        assertThat(stops).isEqualTo(1)
    }

    // ---- watch ------------------------------------------------------------------------------

    @Test fun watchStatusFromProbeAndPing() = runTest(dispatcher) {
        var probeResult = WatchProbeResult()
        val pingGate = CompletableDeferred<Long?>()
        val vm = vm(destination = SettingsDestination.WATCH, probe = { probeResult }, ping = { pingGate.await() })
        assertThat(vm.ui.watch.status).isEqualTo(WatchLinkStatus.NO_WATCH)

        probeResult = WatchProbeResult(connectedNodes = listOf("Example Watch"))
        vm.refreshOnResume()
        assertThat(vm.ui.watch.status).isEqualTo(WatchLinkStatus.APP_NOT_INSTALLED)
        assertThat(vm.ui.watch.watchName).isEqualTo("Example Watch")

        probeResult = WatchProbeResult(connectedNodes = listOf("Example Watch"), appNodes = listOf("Example Watch"))
        vm.refreshOnResume()
        assertThat(vm.ui.watch.status).isEqualTo(WatchLinkStatus.CONNECTED)

        vm.pingWatch()
        assertThat(vm.ui.watch.status).isEqualTo(WatchLinkStatus.PINGING)
        pingGate.complete(null)
        assertThat(vm.ui.watch.status).isEqualTo(WatchLinkStatus.UNREACHABLE)
        assertThat(messages.last().res).isEqualTo(R.string.ft_settings_msg_ping_failed)
    }

    @Test fun watchFacesRowSaysWhatHappened() = runTest(dispatcher) {
        val cases = mapOf(
            app.fieldtick.wearbridge.WatchFacesOpen.OPENED to R.string.ft_settings_msg_faces_opened,
            app.fieldtick.wearbridge.WatchFacesOpen.NOT_CONNECTED to R.string.ft_settings_msg_faces_not_connected,
            app.fieldtick.wearbridge.WatchFacesOpen.NEEDS_WEAR_6 to R.string.ft_settings_msg_faces_needs_wear6,
            app.fieldtick.wearbridge.WatchFacesOpen.FAILED to R.string.ft_settings_msg_faces_failed,
        )
        for ((outcome, message) in cases) {
            val vm = vm(destination = SettingsDestination.WATCH, watchFaces = { open -> app.fieldtick.wearbridge.WatchFacesResult(if (open) outcome else app.fieldtick.wearbridge.WatchFacesOpen.OPENED) })
            vm.openWatchFaces()
            assertThat(messages.last().res).isEqualTo(message)
        }
    }

    @Test fun watchFacesRowShowsTheInstalledFaceTheWatchReported() = runTest(dispatcher) {
        val opened = mutableListOf<Boolean>()
        val vm = vm(
            destination = SettingsDestination.WATCH,
            probe = { WatchProbeResult(listOf("W"), listOf("W")) },
            watchFaces = { open ->
                opened += open
                app.fieldtick.wearbridge.WatchFacesResult(app.fieldtick.wearbridge.WatchFacesOpen.OPENED, "Classic")
            },
        )
        // Asking at screen start only queries; it does not open anything on the watch.
        assertThat(opened).containsExactly(false)
        assertThat(vm.ui.watch.installedFace).isEqualTo("Classic")
        assertThat(vm.ui.watch.showsWatchFaces).isTrue()
    }

    @Test fun noWatchAppMeansNoQueryAndNoRow() = runTest(dispatcher) {
        var asked = false
        val vm = vm(
            destination = SettingsDestination.WATCH,
            probe = { WatchProbeResult(connectedNodes = listOf("W")) },
            watchFaces = { asked = true; app.fieldtick.wearbridge.WatchFacesResult(app.fieldtick.wearbridge.WatchFacesOpen.OPENED) },
        )
        assertThat(asked).isFalse()
        assertThat(vm.ui.watch.showsWatchFaces).isFalse()
    }

    @Test fun successfulPingShowsRoundTrip() = runTest(dispatcher) {
        val vm = vm(destination = SettingsDestination.WATCH, probe = { WatchProbeResult(listOf("W"), listOf("W")) }, ping = { 42L })
        vm.pingWatch()
        assertThat(vm.ui.watch.status).isEqualTo(WatchLinkStatus.CONNECTED)
        assertThat(vm.ui.watch.lastPingRttMs).isEqualTo(42L)
        assertThat(messages.last()).isEqualTo(SettingsMessage(R.string.ft_settings_msg_ping_ok, listOf(42L)))
    }

    @Test fun dataLayerUnavailable() = runTest(dispatcher) {
        val vm = vm(probe = { WatchProbeResult(unavailable = true) })
        assertThat(vm.ui.watch.status).isEqualTo(WatchLinkStatus.UNAVAILABLE)
    }

    @Test fun liveFramesMeanConnected() = runTest(dispatcher) {
        val vm = vm(probe = { WatchProbeResult() })
        val watch = WatchInfo(nodes = listOf("W"), reachable = true, lastDeliveredWallMs = 7, framesSent = 12)
        survey.value = SurveyState(phase = SurveyPhase.RUNNING, watch = watch)
        assertThat(vm.ui.watch.status).isEqualTo(WatchLinkStatus.CONNECTED)
        assertThat(vm.ui.watch.framesSent).isEqualTo(12)
        assertThat(vm.ui.watch.lastSeenWallMs).isEqualTo(7)

        // After the survey stops nothing refreshes WatchInfo: don't trust its stale "reachable".
        survey.value = SurveyState(phase = SurveyPhase.IDLE, watch = watch)
        assertThat(vm.ui.watch.status).isEqualTo(WatchLinkStatus.NO_WATCH)
    }

    @Test fun requestedLanguageThatFellBackIsNotAvailable() = runTest(dispatcher) {
        val tts = FakeTts().apply { voices = setOf(Locale.US, Locale.forLanguageTag("cs-CZ")) }
        val vm = vm(destination = SettingsDestination.SOUND, tts = tts)
        tts.state.value = AnnouncerState(ready = true, requestedLanguageTag = "cs-CZ", languageFallback = true)
        assertThat(vm.ui.tts.languages.first { it.tag == "cs-CZ" }.available).isFalse()
        assertThat(vm.ui.tts.effectiveLanguage).isEqualTo(displayName("en"))
    }

    // ---- sound ------------------------------------------------------------------------------

    @Test fun auditionsAreRefusedDuringASurvey() = runTest(dispatcher) {
        val audition = FakeAudition()
        val vm = vm(destination = SettingsDestination.SOUND, audition = audition)
        vm.auditionSound(SoundMode.VARIO)
        vm.testVoice()
        assertThat(audition.played).containsExactly(SoundMode.VARIO)
        assertThat(audition.samples).isEqualTo(1)

        survey.value = SurveyState(phase = SurveyPhase.RUNNING)
        vm.auditionSound(SoundMode.GEIGER)
        vm.testVoice()
        vm.testAlarm(AlarmLevel.WARNING, AppSettings().alarm)
        assertThat(audition.played).containsExactly(SoundMode.VARIO)
        assertThat(audition.samples).isEqualTo(1)
        assertThat(audition.alerts).isEmpty()
        assertThat(messages.map { it.res }.distinct()).containsExactly(R.string.ft_settings_msg_stop_survey_to_audition)
        assertThat(messages.map { it.actionRes }.distinct()).containsExactly(R.string.ft_settings_action_stop_survey)
    }

    @Test fun auditionStateFollowsPlayingPausedAndEnd() = runTest(dispatcher) {
        val audition = FakeAudition()
        val vm = vm(destination = SettingsDestination.SOUND, audition = audition)
        assertThat(vm.ui.audition).isNull()

        vm.auditionSound(SoundMode.GEIGER)
        assertThat(vm.ui.audition).isEqualTo(AuditionUiState(AuditionKind.SOUND_MODE, SoundMode.GEIGER, AuditionPhase.PLAYING))

        vm.pauseAudition()
        assertThat(vm.ui.audition?.phase).isEqualTo(AuditionPhase.PAUSED)
        assertThat(audition.pauses).isEqualTo(1)
        // Pausing again changes nothing.
        vm.pauseAudition()
        assertThat(audition.pauses).isEqualTo(1)

        vm.resumeAudition()
        assertThat(vm.ui.audition?.phase).isEqualTo(AuditionPhase.PLAYING)
        assertThat(audition.resumes).isEqualTo(1)

        // The preview ends by itself (or is replaced): the button goes back to idle.
        audition.playingMode.value = null
        assertThat(vm.ui.audition).isNull()
    }

    @Test fun startingAnotherAuditionClearsThePausedPhase() = runTest(dispatcher) {
        val audition = FakeAudition()
        val vm = vm(destination = SettingsDestination.SOUND, audition = audition)
        vm.auditionSound(SoundMode.GEIGER)
        vm.pauseAudition()
        assertThat(vm.ui.audition?.phase).isEqualTo(AuditionPhase.PAUSED)

        vm.auditionSound(SoundMode.VARIO)
        assertThat(vm.ui.audition).isEqualTo(AuditionUiState(AuditionKind.SOUND_MODE, SoundMode.VARIO, AuditionPhase.PLAYING))
        assertThat(audition.played).containsExactly(SoundMode.GEIGER, SoundMode.VARIO).inOrder()
    }

    @Test fun pauseAndResumeAreIgnoredWhenNothingPlays() = runTest(dispatcher) {
        val audition = FakeAudition()
        val vm = vm(destination = SettingsDestination.SOUND, audition = audition)
        vm.pauseAudition()
        vm.resumeAudition()
        assertThat(audition.pauses).isEqualTo(0)
        assertThat(audition.resumes).isEqualTo(0)
        assertThat(vm.ui.audition).isNull()
    }

    @Test fun stopSurveyActionDelegatesToTheSurveyController() = runTest(dispatcher) {
        var stopped = 0
        val vm = vm(destination = SettingsDestination.SOUND, stopSurvey = { stopped++ })
        survey.value = SurveyState(phase = SurveyPhase.RUNNING)
        advanceUntilIdle()
        assertThat(vm.ui.surveyRunning).isTrue()
        vm.stopSurvey()
        assertThat(stopped).isEqualTo(1)
    }

    @Test fun testAlarmUsesTheUsersThresholds() = runTest(dispatcher) {
        val audition = FakeAudition()
        val vm = vm(destination = SettingsDestination.ALARMS, audition = audition)
        val alarm = AppSettings().alarm.copy(doseRateNotice = 0.5, doseRateWarning = 5.0, doseRateDanger = 50.0)
        vm.testAlarm(AlarmLevel.NOTICE, alarm)
        vm.testAlarm(AlarmLevel.DANGER, alarm)
        vm.testAlarm(AlarmLevel.CONNECTION_LOST, alarm)
        assertThat(audition.alerts.map { it.doseRateMicroSvH }).containsExactly(0.5, 50.0, null).inOrder()
        assertThat(audition.alerts.last().kind).isEqualTo(AlertKind.CONNECTION_LOST)
    }

    @Test fun testAlarmAlsoVibratesTheWatchButNotDuringASurvey() = runTest(dispatcher) {
        val sent = mutableListOf<app.fieldtick.wearbridge.AlarmMessage>()
        val audition = FakeAudition()
        val vm = vm(destination = SettingsDestination.ALARMS, audition = audition, watchTest = { sent += it; true })
        vm.testAlarm(AlarmLevel.WARNING, AppSettings().alarm)
        advanceUntilIdle()
        assertThat(sent).containsExactly(app.fieldtick.wearbridge.AlarmMessage(AlarmLevel.WARNING, "Test alarm"))
        assertThat(audition.alerts).hasSize(1)

        survey.value = SurveyState(phase = SurveyPhase.RUNNING)
        vm.testAlarm(AlarmLevel.DANGER, AppSettings().alarm)
        advanceUntilIdle()
        assertThat(sent).hasSize(1)
        assertThat(audition.alerts).hasSize(1)
    }

    @Test fun ttsListsAppearOnceTheEngineBinds() = runTest(dispatcher) {
        val tts = FakeTts()
        val engine = MutableStateFlow<String?>(null)
        val vm = vm(destination = SettingsDestination.SOUND, tts = tts, ttsEngine = engine)
        assertThat(vm.ui.tts.ready).isFalse()
        assertThat(vm.ui.tts.engines).isEmpty()
        assertThat(vm.ui.tts.languages).isEmpty()

        tts.state.value = AnnouncerState(ready = true, enginePackage = "org.grapheneos.tts")
        assertThat(vm.ui.tts.ready).isTrue()
        assertThat(vm.ui.tts.engines.single().label).isEqualTo("GrapheneOS Speech")
        assertThat(vm.ui.tts.languages.map { it.tag }).containsExactly("cs-CZ", "sk-SK", "en-US").inOrder()
        assertThat(vm.ui.tts.languages.first { it.tag == "en-US" }.available).isTrue()
        assertThat(vm.ui.tts.languages.first { it.tag == "cs-CZ" }.available).isFalse()

        // Install RHVoice, switch to it: lists are re-queried after the rebind.
        tts.engineList = tts.engineList + app.fieldtick.audio.TtsEngineInfo("com.github.olga_yakovleva.rhvoice.android", "RHVoice", false)
        tts.voices = setOf(Locale.US, Locale.forLanguageTag("cs-CZ"))
        engine.value = "com.github.olga_yakovleva.rhvoice.android"
        tts.state.value = AnnouncerState(ready = false, enginePackage = "com.github.olga_yakovleva.rhvoice.android")
        tts.state.value = AnnouncerState(ready = true, enginePackage = "com.github.olga_yakovleva.rhvoice.android", resolvedLanguage = SpeechLanguage.CS)
        assertThat(vm.ui.tts.selectedEngine).isEqualTo("com.github.olga_yakovleva.rhvoice.android")
        assertThat(vm.ui.tts.engines).hasSize(2)
        assertThat(vm.ui.tts.languages.first { it.tag == "cs-CZ" }.available).isTrue()
        assertThat(vm.currentTtsEnginePackage(null)).isEqualTo("org.grapheneos.tts")
        assertThat(vm.currentTtsEnginePackage("x")).isEqualTo("x")
    }

    @Test fun ttsGuidanceCoversPixelGrapheneRhvoiceAndSamsungAndRefreshesOnResume() = runTest(dispatcher) {
        val csSettings = settings.value.copy(audio = settings.value.audio.copy(ttsLanguageTag = "cs-CZ"))
        settings.value = csSettings
        val googleMissing = EngineVoices(
            KnownEngine.GOOGLE.packageName, "Speech Services by Google",
            mapOf(SpeechLanguage.EN to VoiceSupport.READY, SpeechLanguage.CS to VoiceSupport.MISSING_DATA, SpeechLanguage.SK to VoiceSupport.MISSING_DATA),
        )
        val googleReady = googleMissing.copy(
            support = mapOf(SpeechLanguage.EN to VoiceSupport.READY, SpeechLanguage.CS to VoiceSupport.READY, SpeechLanguage.SK to VoiceSupport.MISSING_DATA),
        )
        val graphene = EngineVoices(
            "app.grapheneos.speechservices", "GrapheneOS Speech Services",
            mapOf(SpeechLanguage.EN to VoiceSupport.READY, SpeechLanguage.CS to VoiceSupport.NOT_SUPPORTED, SpeechLanguage.SK to VoiceSupport.NOT_SUPPORTED),
        )
        val rhvoice = EngineVoices(
            KnownEngine.RHVOICE.packageName, "RHVoice",
            mapOf(SpeechLanguage.EN to VoiceSupport.READY, SpeechLanguage.CS to VoiceSupport.READY, SpeechLanguage.SK to VoiceSupport.NOT_SUPPORTED),
        )
        val samsung = EngineVoices(
            "com.samsung.SMT", "Samsung text-to-speech engine",
            mapOf(SpeechLanguage.EN to VoiceSupport.READY, SpeechLanguage.CS to VoiceSupport.MISSING_DATA, SpeechLanguage.SK to VoiceSupport.NOT_SUPPORTED),
        )

        val tts = FakeTts()
        var stores = StoreAvailability(play = true, fdroid = true)
        val vm = vm(destination = SettingsDestination.SOUND, tts = tts, stores = { stores })
        assertThat(vm.ui.tts.guidance).isEqualTo(TtsGuidanceUi.Checking)

        // Stock Pixel / Google TTS missing Czech voice data -> Download + needsDownload flag on language picker.
        tts.inventoryResult = TtsInventory(listOf(googleMissing), googleMissing.packageName)
        tts.state.value = AnnouncerState(ready = true, enginePackage = googleMissing.packageName)
        advanceUntilIdle()
        assertThat(vm.ui.tts.guidance).isEqualTo(
            TtsGuidanceUi.Download(TtsVoiceLanguage.CS, "Speech Services by Google", KnownEngine.GOOGLE.packageName),
        )
        assertThat(vm.ui.tts.languages.first { it.tag == "cs-CZ" }.needsDownload).isTrue()
        assertThat(vm.ui.tts.languages.first { it.tag == "cs-CZ" }.available).isFalse()

        // Returning from voice download refreshes the engine language and promotes to Ready.
        tts.inventoryResult = TtsInventory(listOf(googleReady), googleReady.packageName)
        vm.refreshOnResume()
        advanceUntilIdle()
        assertThat(tts.languageRefreshes).isAtLeast(1)
        assertThat(vm.ui.tts.guidance).isEqualTo(TtsGuidanceUi.Ready(TtsVoiceLanguage.CS, "Speech Services by Google"))
        assertThat(vm.ui.tts.languages.first { it.tag == "cs-CZ" }.available).isTrue()
        assertThat(vm.ui.tts.languages.first { it.tag == "cs-CZ" }.needsDownload).isFalse()

        // GrapheneOS without Play Store: only F-Droid options.
        stores = StoreAvailability(play = false, fdroid = true)
        tts.inventoryResult = TtsInventory(listOf(graphene), graphene.packageName)
        vm.recheckTts()
        advanceUntilIdle()
        assertThat(vm.ui.tts.guidance).isEqualTo(
            TtsGuidanceUi.InstallEngine(
                TtsVoiceLanguage.CS,
                installed = listOf("GrapheneOS Speech Services"),
                options = listOf(
                    TtsInstallOptionUi(KnownEngine.RHVOICE.packageName, "RHVoice", TtsStore.F_DROID),
                    TtsInstallOptionUi(KnownEngine.ESPEAK_NG.packageName, "eSpeak NG", TtsStore.F_DROID),
                ),
            ),
        )

        // GrapheneOS with sandboxed Play Store and Google TTS installed -> SwitchEngine.
        stores = StoreAvailability(play = true, fdroid = true)
        tts.inventoryResult = TtsInventory(listOf(graphene, googleReady), graphene.packageName)
        vm.recheckTts()
        advanceUntilIdle()
        assertThat(vm.ui.tts.guidance).isInstanceOf(TtsGuidanceUi.SwitchEngine::class.java)
        val switch = vm.ui.tts.guidance as TtsGuidanceUi.SwitchEngine
        assertThat(switch.candidate.packageName).isEqualTo(KnownEngine.GOOGLE.packageName)
        assertThat(switch.candidateReady).isTrue()

        // GrapheneOS + RHVoice ready -> offers one-tap switch to RHVoice.
        tts.inventoryResult = TtsInventory(listOf(graphene, rhvoice), graphene.packageName)
        vm.recheckTts()
        advanceUntilIdle()
        assertThat((vm.ui.tts.guidance as TtsGuidanceUi.SwitchEngine).candidate.packageName).isEqualTo(KnownEngine.RHVOICE.packageName)

        // Samsung TTS with Czech downloadable -> Download; Slovak unsupported -> InstallEngine with Google Play first.
        tts.inventoryResult = TtsInventory(listOf(samsung), samsung.packageName)
        vm.recheckTts()
        advanceUntilIdle()
        assertThat(vm.ui.tts.guidance).isEqualTo(TtsGuidanceUi.Download(TtsVoiceLanguage.CS, samsung.label, samsung.packageName))

        settings.value = csSettings.copy(audio = csSettings.audio.copy(ttsLanguageTag = "sk-SK"))
        advanceUntilIdle()
        val skInstall = vm.ui.tts.guidance as TtsGuidanceUi.InstallEngine
        assertThat(skInstall.language).isEqualTo(TtsVoiceLanguage.SK)
        assertThat(skInstall.options.first()).isEqualTo(TtsInstallOptionUi(KnownEngine.GOOGLE.packageName, "Speech Services by Google", TtsStore.PLAY))
    }

    @Test fun ttsFailureStillProbesOtherInstalledEngines() = runTest(dispatcher) {
        val rhvoice = EngineVoices(
            KnownEngine.RHVOICE.packageName, "RHVoice",
            mapOf(SpeechLanguage.EN to VoiceSupport.READY, SpeechLanguage.CS to VoiceSupport.READY, SpeechLanguage.SK to VoiceSupport.READY),
        )
        val tts = FakeTts().apply {
            inventoryResult = TtsInventory(listOf(rhvoice), "broken.engine", currentFailed = true)
        }
        settings.value = settings.value.copy(audio = settings.value.audio.copy(ttsLanguageTag = "cs-CZ"))
        val vm = vm(destination = SettingsDestination.SOUND, tts = tts)
        tts.state.value = AnnouncerState(failed = true, enginePackage = "broken.engine")
        advanceUntilIdle()
        assertThat(vm.ui.tts.error).isEqualTo("TTS failed")
        assertThat(vm.ui.tts.guidance).isInstanceOf(TtsGuidanceUi.SwitchEngine::class.java)
        assertThat((vm.ui.tts.guidance as TtsGuidanceUi.SwitchEngine).candidate.packageName).isEqualTo(KnownEngine.RHVOICE.packageName)
    }

    @Test fun ttsFailureIsReported() = runTest(dispatcher) {
        val tts = FakeTts().apply { state.value = AnnouncerState(failed = true) }
        val vm = vm(destination = SettingsDestination.SOUND, tts = tts)
        assertThat(vm.ui.tts.error).isEqualTo("TTS failed")
    }

    @Test fun selectingAnEngineIsPersisted() = runTest(dispatcher) {
        var saved: String? = "none"
        val vm = SettingsViewModel(
            SettingsDestination.SOUND,
            SettingsDeps(settings, { }, CoroutineScope(dispatcher), survey, saveTtsEngine = { saved = it }, io = dispatcher),
        )
        vm.selectTtsEngine("com.github.olga_yakovleva.rhvoice.android")
        assertThat(saved).isEqualTo("com.github.olga_yakovleva.rhvoice.android")
        vm.selectTtsEngine(null)
        assertThat(saved).isNull()
    }

    // ---- root -------------------------------------------------------------------------------

    @Test fun setupSummaryCountsTheChecklistsOpenItemsIncludingTheWatch() {
        val allSet = app.fieldtick.ui.onboarding.SetupSnapshot(
            sdkInt = 36, bluetoothGranted = true, bluetoothOn = true, notificationPermission = true, notificationsEnabled = true,
            fineLocation = true, coarseLocation = true, ignoringBatteryOptimisations = true, canPostPromoted = true,
        )
        val watchOk = WatchInfo(nodes = listOf("Example Watch"), reachable = true)
        assertThat(openSetupItems(allSet, watchOk, null, pingAnswered = false)).isEqualTo(0)
        // Everything granted but the watch app never answered: not "Everything is set up".
        assertThat(openSetupItems(allSet, WatchInfo(), null, pingAnswered = false)).isEqualTo(1)
        assertThat(openSetupItems(allSet, WatchInfo(nodes = listOf("w")), null, pingAnswered = false)).isEqualTo(1)
        assertThat(openSetupItems(allSet, WatchInfo(nodes = listOf("w")), null, pingAnswered = true)).isEqualTo(0)
        assertThat(openSetupItems(allSet, WatchInfo(), WatchProbeResult(connectedNodes = listOf("w"), appNodes = listOf("w")), false)).isEqualTo(0)
        // Missing permissions count too.
        assertThat(openSetupItems(allSet.copy(bluetoothGranted = false, ignoringBatteryOptimisations = false), watchOk, null, false)).isEqualTo(2)
    }

    @Test fun detectorSummaryAndSetupIssues() = runTest(dispatcher) {
        val vm = vm(missing = 2, saved = Target.Ble("AA:BB", "RC-110 #1234"))
        assertThat(vm.ui.setupIssues).isEqualTo(2)
        assertThat(vm.ui.detectorSummary?.model).isEqualTo("RC-110 #1234")
        assertThat(vm.ui.detectorSummary?.link).isEqualTo(LinkState.DISCONNECTED)

        survey.value = SurveyState(
            phase = SurveyPhase.RUNNING,
            link = LinkInfo(state = LinkState.CONNECTED),
            device = DeviceInfo(serial = "RC-110-0042", model = "RC-110", firmware = "4.15", firmwareBuild = "1", cpsPerMicroSvH = 77.0, batteryPct = 81),
        )
        val d = vm.ui.detectorSummary!!
        assertThat(d.model).isEqualTo("RC-110")
        assertThat(d.serial).isEqualTo("RC-110-0042")
        assertThat(d.batteryPct).isEqualTo(81)
        assertThat(d.link).isEqualTo(LinkState.CONNECTED)
    }

    @Test fun simulatorTargetIsLabelled() = runTest(dispatcher) {
        val vm = vm(saved = Target.Simulator)
        assertThat(vm.ui.detectorSummary?.model).isEqualTo("Simulator")
    }

    @Test fun clearingTheViewModelCancelsItsAudition() = runTest(dispatcher) {
        val audition = FakeAudition()
        val store = androidx.lifecycle.ViewModelStore()
        val vm = vm(destination = SettingsDestination.SOUND, audition = audition)
        store.put("vm", vm)
        vm.auditionSound(SoundMode.MIXED)
        store.clear()
        assertThat(audition.cancels).isEqualTo(1)
    }
}

private const val NOW = 1_798_034_400_000L

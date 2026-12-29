package app.fieldtick.ui.settings

import app.fieldtick.designsystem.FtSnackbarHost
import app.fieldtick.feedback.BugReportSheet
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.provider.Settings
import android.speech.tts.TextToSpeech
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.fieldtick.R
import app.fieldtick.app
import app.fieldtick.feedback.openFeedbackLink
import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.model.feedback.FeedbackLink
import app.fieldtick.data.settings.AppSettingsJson
import app.fieldtick.importer.IncomingImportUri
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AppSettings
import app.fieldtick.model.SoundMode
import app.fieldtick.settings.AboutActions
import app.fieldtick.settings.QuickTile
import app.fieldtick.qstile.QuickAccess
import app.fieldtick.settings.AboutUiState
import app.fieldtick.settings.SettingsActions
import app.fieldtick.settings.TtsGuidanceUi
import app.fieldtick.settings.TtsInstallOptionUi
import app.fieldtick.settings.FolderBackupUi
import app.fieldtick.backup.BackupNaming
import app.fieldtick.backup.BackupShare
import androidx.core.content.FileProvider
import androidx.lifecycle.repeatOnLifecycle
import app.fieldtick.settings.SettingsDestination
import app.fieldtick.settings.WatchLinkStatus
import app.fieldtick.settings.ui.AboutScreen
import app.fieldtick.settings.ui.SettingsSection
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import app.fieldtick.notify.AlarmVibration
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton

/**
 * Settings root and sections (ALARMS, SOUND, DISPLAY, WATCH, MAP, SHARING, BACKUP).
 * CONTRACT with the navigation graph — keep the signatures.
 */
@Composable
fun SettingsRoute(
    destination: SettingsDestination,
    onNavigate: (SettingsDestination) -> Unit,
    onBack: () -> Unit,
    onOpenOfflineMaps: () -> Unit,
    modifier: Modifier = Modifier,
    /** ROOT: the "Records" row opens the Records destination (hidden when null). */
    onOpenRecords: (() -> Unit)? = null,
    /** ROOT: the "Dose log" row opens the personal dose log (hidden when null). */
    onOpenDoseLog: (() -> Unit)? = null,
    /** "Request support for a detector" (Help and feedback) opens the in-app flow instead of a web form. */
    onOpenDetectorRequest: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val app = context.app
    val detectorRequest by rememberUpdatedState(onOpenDetectorRequest)
    val vm: SettingsViewModel = viewModel(factory = SettingsViewModel.factory(app, destination))
    val state by vm.state.collectAsStateWithLifecycle()
    val restartPending by vm.restartPending.collectAsStateWithLifecycle()
    // One-time tip on the root list: from the third app start, until dismissed or used.
    val tipPrefs by app.graph.uiPrefs.prefs.collectAsStateWithLifecycle(initialValue = null)
    val showTip = destination == SettingsDestination.ROOT && tipPrefs?.let { !it.feedbackTipDismissed && it.appStarts >= 3 } == true
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var bugReportOpen by remember { mutableStateOf(false) }
    // "Install the watch app from the phone" (inert in Google Play builds): installers are process-wide so a
    // transfer survives navigating away.
    val watchInstall = rememberWatchInstall { res -> scope.launch { snackbar.showSnackbar(resources.getString(res)) } }

    LaunchedEffect(vm) {
        vm.messages.collect { m ->
            val text = resources.getString(m.res, *m.args.map { if (it is StringArg) resources.getString(it.res) else it }.toTypedArray())
            val result = snackbar.showSnackbar(
                message = text,
                actionLabel = m.actionRes?.let { resources.getString(it) },
                // An Undo gets the long duration (10 s), not the short 4 s of a plain message.
                duration = if (m.onAction != null) SnackbarDuration.Long else SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed) {
                if (m.actionRes == R.string.ft_settings_action_stop_survey) vm.stopSurvey()
                m.onAction?.invoke()
            }
        }
    }
    LifecycleResumeEffect(vm) {
        vm.refreshOnResume()
        onPauseOrDispose { }
    }

    val signIn = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r -> vm.onDriveSignInResult(r.data) }
    val exportDoc = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) vm.exportLocal(uri)
    }
    val importDoc = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importLocal(uri)
    }
    val exportAppSettingsDoc = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            scope.launch {
                val ok = runCatchingCancellable {
                    val data = context.app.graph.dataAsync()
                    val cur = data.settings.current()
                    val json = AppSettingsJson.encode(
                        settings = cur,
                        createdAtWallMs = System.currentTimeMillis(),
                        appVersion = state?.appVersion.orEmpty(),
                    )
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                            ?: error("Cannot open output stream")
                    }
                }.isSuccess
                vm.showMessage(
                    SettingsMessage(
                        if (ok) R.string.ft_settings_msg_app_settings_exported
                        else R.string.ft_settings_msg_export_failed,
                        if (ok) emptyList() else listOf("write failed"),
                    ),
                )
            }
        }
    }
    val importAnyFileDoc = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            context.app.graph.pendingImportUris.value = listOf(
                IncomingImportUri(uri = uri, declaredMime = context.contentResolver.getType(uri)),
            )
        }
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) vm.onBackupFolderPicked(uri)
    }

    // A backup ZIP is ready: open the share sheet (only while started; the channel keeps the request).
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(vm, lifecycle) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            vm.shareRequests.collect { b ->
                val ok = runCatching {
                    val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", b.file)
                    val send = BackupShare.sendIntent(uri, b.file.name, resources.getString(R.string.ft_settings_share_subject))
                    context.startActivity(
                        BackupShare.chooser(context, send, resources.getString(R.string.ft_settings_share_title), b.sizeBytes, b.manifest.createdAt),
                    )
                }.onFailure { android.util.Log.w("Settings", "backup share failed", it) }.isSuccess
                if (!ok) vm.showMessage(SettingsMessage(R.string.ft_settings_msg_no_app))
            }
        }
    }

    // Stop a running survey cleanly (recording finished, watch told the session ended — otherwise the watch
    // guard keeps alarming), record the confirmation, then restart so the restore applies before the DB opens.
    val restartForRestore: () -> Unit = remember(vm, context) {
        {
            vm.prepareRestart()
            scope.launch {
                val wasRunning = context.app.graph.state.value.isRunning
                if (wasRunning) {
                    kotlinx.coroutines.withTimeoutOrNull(RESTART_STOP_TIMEOUT_MS) { context.app.graph.engine.stopSurvey().join() }
                    delay(RESTART_GRACE_MS)
                }
                vm.confirmPendingRestore()
                restartProcess(context)
            }
            Unit
        }
    }

    val navigate by rememberUpdatedState(onNavigate)
    val back by rememberUpdatedState(onBack)
    val openMaps by rememberUpdatedState(onOpenOfflineMaps)
    val current by rememberUpdatedState(state)

    val actions = remember(vm, context) {
        object : SettingsActions {
            fun launch(intent: Intent) {
                if (!context.startSafely(intent)) vm.showMessage(SettingsMessage(R.string.ft_settings_msg_no_app))
            }

            override fun onSettingsChange(settings: AppSettings) = vm.onSettingsChange(settings)
            override fun onPrivacyChange(next: app.fieldtick.settings.PrivacyUiState) = vm.onPrivacyChange(next)
            override fun onOpenUrl(url: String) {
                if (!context.startSafely(Intent(Intent.ACTION_VIEW, Uri.parse(url)))) vm.showMessage(SettingsMessage(R.string.ft_settings_msg_no_app))
            }
            override fun onNavigate(destination: SettingsDestination) = navigate(destination)
            override fun onBack() = back()
            override fun onRestoreDefaults(page: SettingsDestination) = vm.restoreDefaults(page)

            override fun onTestAlarm(level: AlarmLevel) = vm.testAlarm(level, (current?.settings ?: AppSettings()).alarm)
            override fun onTestVibration(level: AlarmLevel) = AlarmVibration.playTest(context, level)
            override fun onAuditionSound(mode: SoundMode) = vm.auditionSound(mode)
            override fun onPauseAudition() = vm.pauseAudition()
            override fun onResumeAudition() = vm.resumeAudition()
            override fun onTestVoice() = vm.testVoice()
            override fun onStopSurvey() = vm.stopSurvey()
            override fun onSelectTtsEngine(packageName: String?) = vm.selectTtsEngine(packageName)
            override fun onOpenSystemTtsSettings() {
                if (!TtsLinks.openTtsSettings(context)) vm.showMessage(SettingsMessage(R.string.ft_settings_msg_no_app))
            }

            override fun onInstallTtsVoice(languageTag: String) {
                val pkg = (current?.tts?.guidance as? TtsGuidanceUi.Download)?.enginePackage
                    ?: vm.currentTtsEnginePackage(current?.tts?.selectedEngine)
                // Engines without the install activity: the system TTS screen has the voice downloads.
                if (!TtsLinks.installVoice(context, pkg)) {
                    vm.showMessage(SettingsMessage(R.string.ft_settings_msg_no_app))
                }
            }

            override fun onInstallTtsEngine(option: TtsInstallOptionUi) {
                if (!TtsLinks.openStore(context, option)) vm.showMessage(SettingsMessage(R.string.ft_settings_msg_no_app))
            }

            override fun onRecheckTts() = vm.recheckTts()

            override fun onPingWatch() = vm.pingWatch()
            override fun onInstallWatchApp() = watchInstall.requestInstall(current?.watch?.status)

            override fun onOpenAppPermissions(packageName: String) {
                val ok = context.startSafely(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
                if (!ok) vm.showMessage(SettingsMessage(R.string.ft_settings_msg_app_not_installed))
            }

            override fun onOpenOfflineMaps() = openMaps()

            override fun onOpenFeedback(link: app.fieldtick.model.feedback.FeedbackLink) {
                val request = detectorRequest
                if (link == FeedbackLink.REQUEST_DETECTOR && request != null) {
                    request()
                } else if (link == FeedbackLink.REPORT_PROBLEM) {
                    bugReportOpen = true // a short in-app step first: what is included, alternatives to GitHub
                } else if (!context.openFeedbackLink(link)) vm.showMessage(SettingsMessage(R.string.ft_gh_no_browser))
            }

            override fun onDismissFeedbackTip() {
                scope.launch { runCatchingCancellable { app.graph.uiPrefs.update { it.copy(feedbackTipDismissed = true) } } }
            }

            override fun onAddQuickTile(tile: QuickTile) =
                QuickAccess.requestTile(context, tile) { vm.showMessage(SettingsMessage(it)) }

            override fun onAddHomeWidget() {
                QuickAccess.requestWidget(context)?.let { vm.showMessage(SettingsMessage(it)) }
            }

            override fun onDriveConnect() {
                val intent = vm.driveSignInIntent() ?: return
                try {
                    signIn.launch(intent)
                } catch (_: ActivityNotFoundException) {
                    vm.showMessage(SettingsMessage(R.string.ft_settings_msg_no_app))
                }
            }

            override fun onDriveDisconnect() = vm.disconnectDrive()
            override fun onBackupNow() = vm.backupNow()
            override fun onRefreshBackups() = vm.refreshBackups()
            override fun onRestoreBackup(id: String) = vm.restoreBackup(id)
            override fun onAutoBackupChange(enabled: Boolean) = vm.setAutoBackup(enabled)

            override fun onShareBackup() = vm.shareBackup()
            override fun onCancelBackupTask() = vm.cancelLocalTask()
            override fun onChooseBackupFolder() {
                try {
                    pickFolder.launch(null)
                } catch (_: ActivityNotFoundException) {
                    vm.showMessage(SettingsMessage(R.string.ft_settings_msg_no_app))
                }
            }

            override fun onRemoveBackupFolder() = vm.removeBackupFolder()
            override fun onFolderBackupChange(folder: FolderBackupUi) = vm.updateFolderBackup(folder)
            override fun onFolderBackupNow() = vm.folderBackupNow()
            override fun onBackupReminderChange(days: Int) = vm.setBackupReminder(days)

            override fun onExportLocal() {
                try {
                    exportDoc.launch(BackupNaming.fileName(System.currentTimeMillis(), current?.appVersion))
                } catch (_: ActivityNotFoundException) {
                    vm.showMessage(SettingsMessage(R.string.ft_settings_msg_no_app))
                }
            }

            override fun onApplyPendingRestore() = restartForRestore()
            override fun onDiscardPendingRestore() = vm.discardPendingRestore()

            override fun onImportLocal() {
                try {
                    // Drive and other providers label ZIPs inconsistently; */* keeps every backup pickable (validated on restore).
                    importDoc.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream", "*/*"))
                } catch (_: ActivityNotFoundException) {
                    vm.showMessage(SettingsMessage(R.string.ft_settings_msg_no_app))
                }
            }

            override fun onExportAppSettings() {
                try {
                    val day = java.time.LocalDate.now()
                    exportAppSettingsDoc.launch("fieldtick-$day.${AppSettingsJson.FILE_EXTENSION}")
                } catch (_: ActivityNotFoundException) {
                    vm.showMessage(SettingsMessage(R.string.ft_settings_msg_no_app))
                }
            }

            override fun onImportAppSettings() {
                try {
                    importAnyFileDoc.launch(arrayOf("*/*"))
                } catch (_: ActivityNotFoundException) {
                    vm.showMessage(SettingsMessage(R.string.ft_settings_msg_no_app))
                }
            }
        }
    }

    Box(modifier.fillMaxSize()) {
        // Nothing until the stored settings are read: an edit made on defaults would overwrite them.
        val locale = androidx.compose.ui.platform.LocalConfiguration.current
        val searchEntries = remember(locale, destination) {
            if (destination == SettingsDestination.ROOT) settingsSearchEntries(resources, context.packageName) else emptyList()
        }
        state?.let { s -> SettingsSection(destination, s.copy(showFeedbackTip = showTip), actions, onOpenRecords = onOpenRecords, onOpenDoseLog = onOpenDoseLog, searchEntries = searchEntries) }
        FtSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(16.dp))
        if (bugReportOpen) BugReportSheet({ bugReportOpen = false }, onNoBrowser = { vm.showMessage(SettingsMessage(R.string.ft_gh_no_browser)) })
    }

    if (restartPending) {
        AlertDialog(
            onDismissRequest = vm::dismissRestart,
            title = { Text(stringResource(R.string.ft_settings_restart_title)) },
            text = { Text(stringResource(R.string.ft_settings_restart_body)) },
            confirmButton = { FtDialogConfirmButton(onClick = restartForRestore) { Text(stringResource(R.string.ft_settings_restart_now)) } },
            // No "Later": a restore left staged could apply at any cold start (even mid-survey). Dismissing keeps
            // it staged with a banner in Settings; it is applied only by "Restart now" / the banner.
            dismissButton = { FtDialogDismissButton(onClick = vm::discardPendingRestore) { Text(stringResource(R.string.ft_settings_restart_discard)) } },
        )
    }

    // Install-on-watch dialogs (sideload builds): method choice, Data Layer progress, Wireless-debugging wizard.
    watchInstall.Dialogs()
}

/** About screen. CONTRACT. */
@Composable
fun AboutRoute(onBack: () -> Unit, onOpenSafety: () -> Unit, onOpenDetectorRequest: (() -> Unit)? = null) {
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val state = remember(context) { aboutState(context) }
    val back by rememberUpdatedState(onBack)
    val safety by rememberUpdatedState(onOpenSafety)
    val detectorRequest by rememberUpdatedState(onOpenDetectorRequest)
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var bugReportOpen by remember { mutableStateOf(false) }
    val actions = remember(context) {
        object : AboutActions {
            override fun onBack() = back()
            override fun onOpenSafety() = safety()
            override fun onOpenFeedback(link: app.fieldtick.model.feedback.FeedbackLink) {
                val request = detectorRequest
                if (link == FeedbackLink.REQUEST_DETECTOR && request != null) {
                    request()
                } else if (link == FeedbackLink.REPORT_PROBLEM) {
                    bugReportOpen = true
                } else if (!context.openFeedbackLink(link)) {
                    scope.launch { snackbar.showSnackbar(resources.getString(R.string.ft_gh_no_browser)) }
                }
            }

            override fun onOpenUrl(url: String) {
                if (!context.startSafely(Intent(Intent.ACTION_VIEW, Uri.parse(url)))) {
                    scope.launch { snackbar.showSnackbar(resources.getString(R.string.ft_settings_msg_no_app)) }
                }
            }
        }
    }
    Box(Modifier.fillMaxSize()) {
        AboutScreen(state, actions)
        FtSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(16.dp))
        if (bugReportOpen) BugReportSheet({ bugReportOpen = false }, onNoBrowser = { scope.launch { snackbar.showSnackbar(resources.getString(R.string.ft_gh_no_browser)) } })
    }
}

/** Version and build type of the installed app. */
internal fun aboutState(context: Context): AboutUiState {
    val info = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
    val debuggable = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    return AboutUiState(
        versionName = info?.versionName.orEmpty(),
        versionCode = info?.longVersionCode ?: 0L,
        buildType = if (debuggable) "debug" else "release",
    )
}

private const val RESTART_GRACE_MS = 1_500L
private const val RESTART_STOP_TIMEOUT_MS = 8_000L

/** Starts [intent]; false if no activity handles it (or the start was refused). */
internal fun Context.startSafely(intent: Intent): Boolean = try {
    startActivity(intent)
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}

/**
 * Restarts the app so a staged restore is applied before the database opens: relaunch the launcher
 * activity in a fresh task, then end this process (the system starts a new one for the pending launch).
 */
internal fun restartProcess(context: Context) {
    val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
    val component = launch?.component
    if (component != null) context.startActivity(Intent.makeRestartActivityTask(component))
    Runtime.getRuntime().exit(0)
}

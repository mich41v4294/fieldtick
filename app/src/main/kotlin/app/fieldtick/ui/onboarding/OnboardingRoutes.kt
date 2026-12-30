@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.ui.onboarding

import app.fieldtick.designsystem.FtAlertDialog
import app.fieldtick.designsystem.FtSnackbarHost
import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.fieldtick.FieldTickApp
import app.fieldtick.R
import app.fieldtick.app
import app.fieldtick.settings.PermissionsActions
import app.fieldtick.settings.SetupItem
import app.fieldtick.settings.TtsInstallOptionUi
import app.fieldtick.settings.ui.PermissionsScreen
import app.fieldtick.settings.ui.SafetyScreen
import app.fieldtick.settings.ui.WelcomeScreen
import app.fieldtick.ui.connect.BatteryExemption
import app.fieldtick.ui.connect.SurveyPermissions
import app.fieldtick.ui.connect.findActivity
import app.fieldtick.ui.connect.rememberBluetoothGate
import app.fieldtick.ui.connect.startActivitySafely
import app.fieldtick.ui.device.showGateMessage
import app.fieldtick.ui.settings.TtsLinks
import kotlinx.coroutines.launch
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtTonalButton

private enum class Step { WELCOME, SAFETY, SETUP, READY }

/**
 * First run: Welcome → Safety → "What FieldTick may ask for, and why" → Ready (+ "Try with simulator"). CONTRACT.
 * Onboarding never shows a system permission dialog: the explainer only describes what may be asked later, each
 * permission at the moment its feature is first used. "Try with simulator" asks for nothing but, as a survey
 * starts, notifications (see [BluetoothGate.run]).
 * @param onFinished onboarding done (persist + show the app).
 * @param onTrySimulator the user wants to try the app without a detector (the host starts the simulator).
 */
@Composable
fun OnboardingRoute(onFinished: () -> Unit, onTrySimulator: () -> Unit) {
    val context = LocalContext.current
    val vm: PermissionsViewModel = viewModel(factory = PermissionsViewModel.factory(context.app))
    val safetyAccepted by vm.safetyAccepted.collectAsStateWithLifecycle()
    var step by rememberSaveable { mutableStateOf(Step.WELCOME) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val finished by rememberUpdatedState(onFinished)
    val trySimulator by rememberUpdatedState(onTrySimulator)
    // The simulator needs no Bluetooth: only the notification question of a survey start (just in time).
    val gate = rememberBluetoothGate { msg -> scope.launch { showGateMessage(snackbar, context, msg) } }

    LaunchedEffect(vm) { vm.messages.collect { snackbar.showSnackbar(it) } }

    val skipSafety = safetyAccepted == true
    BackHandler(enabled = step != Step.WELCOME) {
        step = when (step) {
            Step.READY -> Step.SETUP
            Step.SETUP -> if (skipSafety) Step.WELCOME else Step.SAFETY
            else -> Step.WELCOME
        }
    }

    Box(Modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = step,
            transitionSpec = {
                val forward = targetState.ordinal > initialState.ordinal
                (slideInHorizontally { w -> if (forward) w / 4 else -w / 4 } + fadeIn()) togetherWith
                    (slideOutHorizontally { w -> if (forward) -w / 4 else w / 4 } + fadeOut())
            },
            label = "onboarding",
        ) { s ->
            when (s) {
                Step.WELCOME -> WelcomeScreen(onNext = { step = if (skipSafety) Step.SETUP else Step.SAFETY })
                Step.SAFETY -> SafetyScreen(
                    onAccept = { vm.acceptSafety(); step = Step.SETUP },
                    onBack = { step = Step.WELCOME },
                )
                Step.SETUP -> PermissionsExplainerScreen(
                    onContinue = { step = Step.READY },
                    onBack = { step = if (skipSafety) Step.WELCOME else Step.SAFETY },
                )
                Step.READY -> ReadyScreen(
                    onFinish = { finished() },
                    onTrySimulator = { gate.run(simulator = true, startsSurvey = true) { trySimulator() } },
                    onBack = { step = Step.SETUP },
                )
            }
        }
        FtSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 72.dp))
    }
}

/** Setup checklist re-opened from Settings. CONTRACT. */
@Composable
fun PermissionsRoute(onBack: () -> Unit) {
    val context = LocalContext.current
    val vm: PermissionsViewModel = viewModel(factory = PermissionsViewModel.factory(context.app))
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val back by rememberUpdatedState(onBack)
    val fixer = rememberSetupFixer(vm)

    LaunchedEffect(vm) { vm.messages.collect { snackbar.showSnackbar(it) } }
    LifecycleResumeEffect(vm) {
        vm.refresh()
        onPauseOrDispose { }
    }
    val actions = remember(vm, fixer) {
        object : PermissionsActions {
            override fun onFix(item: SetupItem) = fixer.fix(item)
            override fun onRefresh() = vm.refresh()
            override fun onSafetyAccepted() = vm.acceptSafety()
            override fun onFinished() = back()
            override fun onBack() = back()
            override fun onSelectTtsEngine(packageName: String?) = vm.selectTtsEngine(packageName)
            override fun onInstallTtsVoice(languageTag: String) = fixer.installVoice()
            override fun onInstallTtsEngine(option: TtsInstallOptionUi) = fixer.installEngine(option)
            override fun onOpenSystemTtsSettings() = fixer.openTtsSettings()
            override fun onRecheckTts() = vm.recheckTts()
        }
    }
    Box(Modifier.fillMaxSize()) {
        PermissionsScreen(state = state, actions = actions, showBack = true)
        FtSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
    }
    fixer.Dialogs()
}

/** Safety note re-opened from About/Settings (read-only once accepted). CONTRACT. */
@Composable
fun SafetyRoute(onBack: () -> Unit) {
    SafetyScreen(onAccept = null, onBack = onBack)
}

/** Last onboarding step: finish, or try the app with the simulated detector. */
@Composable
internal fun ReadyScreen(onFinish: () -> Unit, onTrySimulator: () -> Unit, onBack: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(color = cs.surfaceContainer, modifier = Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                // Edge-to-edge like the rest of the app: keep the hero clear of the status bar and
                // the display cutout above, the navigation bar below, then add the screen's margin.
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 24.dp)
                .padding(top = 48.dp, bottom = 24.dp),
        ) {
        // Actions are pinned below the scrolling text.
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Surface(
                shape = MaterialShapes.SoftBurst.toShape(),
                color = cs.primaryContainer,
                contentColor = cs.onPrimaryContainer,
                modifier = Modifier.size(112.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.CheckCircle, contentDescription = null, modifier = Modifier.size(56.dp))
                }
            }
            Spacer(Modifier.size(32.dp))
            Text(stringResource(R.string.ft_setup_ready_title), style = MaterialTheme.typography.displaySmall, modifier = Modifier.semantics { heading() })
            Spacer(Modifier.size(12.dp))
            Text(stringResource(R.string.ft_setup_ready_body), style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant)
        }
            Spacer(Modifier.size(16.dp))
            Button(onClick = onFinish, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ft_setup_ready_finish)) }
            Spacer(Modifier.size(12.dp))
            FilledTonalButton(onClick = onTrySimulator, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Rounded.Science, null, Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.ft_setup_ready_simulator))
            }
            Spacer(Modifier.size(8.dp))
            Text(stringResource(R.string.ft_setup_ready_sim_note), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            Spacer(Modifier.size(8.dp))
            FtTonalButton(onClick = onBack, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text(stringResource(app.fieldtick.designsystem.R.string.ft_ds_back)) }
        }
    }
}

/** Fixes checklist items: permission requests, system settings screens, the watch instructions dialog. */
@Stable
internal class SetupFixer(
    private val context: Context,
    private val vm: PermissionsViewModel,
    private val requestPermissions: (Array<String>) -> Unit,
    private val enableBluetooth: () -> Unit,
) {
    var showWatchHelp by mutableStateOf(false)

    fun fix(item: SetupItem) {
        val s = vm.snapshot.value
        val activity = context.findActivity()
        when (item) {
            SetupItem.BLUETOOTH -> when {
                s?.bluetoothGranted != true -> requestOrSettings(SurveyPermissions.bluetooth)
                s.bluetoothOn.not() -> enableBluetooth()
                else -> vm.refresh()
            }
            SetupItem.NOTIFICATIONS -> when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && s?.notificationPermission != true &&
                    !SurveyPermissions.permanentlyDenied(activity, Manifest.permission.POST_NOTIFICATIONS) ->
                    requestOrSettings(SurveyPermissions.notifications)
                s != null && s.notificationsEnabled && !s.alarmChannelEnabled -> open(
                    Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                        .putExtra(Settings.EXTRA_CHANNEL_ID, FieldTickApp.CHANNEL_ALARM),
                )
                else -> openNotificationSettings()
            }
            SetupItem.LOCATION -> when {
                s?.fineLocation == true && !s.locationEnabled -> open(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                else -> requestOrSettings(SurveyPermissions.location, key = Manifest.permission.ACCESS_FINE_LOCATION)
            }
            SetupItem.BATTERY_OPTIMISATION -> if (!BatteryExemption.request(context)) noApp()
            SetupItem.LIVE_UPDATES -> {
                val opened = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && context.startActivitySafely(
                    Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                )
                if (!opened) openNotificationSettings()
            }
            SetupItem.WATCH_FULL_SCREEN_ALARMS -> showWatchHelp = true
            SetupItem.WATCH_APP -> vm.pingWatch()
            SetupItem.TTS_LANGUAGE -> openTtsSettings()
        }
    }

    fun installVoice() {
        if (!TtsLinks.installVoice(context, vm.currentTtsEnginePackage())) noApp()
    }

    fun installEngine(option: TtsInstallOptionUi) {
        if (!TtsLinks.openStore(context, option)) noApp()
    }

    fun openTtsSettings() {
        if (!TtsLinks.openTtsSettings(context)) noApp()
    }

    /** Asks for [permissions], or opens the app's settings page when the system would no longer ask. */
    private fun requestOrSettings(permissions: List<String>, key: String = permissions.first()) {
        if (permissions.isEmpty()) return vm.refresh()
        if (SurveyPermissions.permanentlyDenied(context.findActivity(), key)) {
            SurveyPermissions.openAppSettings(context)
            return
        }
        SurveyPermissions.markAsked(permissions)
        runCatching { requestPermissions(permissions.toTypedArray()) }.onFailure { SurveyPermissions.openAppSettings(context) }
    }

    private fun openNotificationSettings() =
        open(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))

    private fun open(intent: Intent) {
        if (!context.startActivitySafely(intent)) noApp()
    }

    private fun noApp() = vm.message(context.getString(R.string.ft_setup_no_app))

    @Composable
    fun Dialogs() {
        if (showWatchHelp) {
            FtAlertDialog(
                onDismissRequest = { showWatchHelp = false },
                title = { Text(stringResource(R.string.ft_setup_watch_fs_title)) },
                text = { Text(stringResource(R.string.ft_setup_watch_fs_body)) },
                confirmButton = { FtDialogConfirmButton(onClick = { showWatchHelp = false }) { Text(stringResource(R.string.ft_setup_ok)) } },
            )
        }
    }
}

@Composable
private fun rememberSetupFixer(vm: PermissionsViewModel): SetupFixer {
    val context = LocalContext.current
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { vm.refresh() }
    val enable = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { vm.refresh() }
    return remember(context, vm) {
        SetupFixer(
            context = context,
            vm = vm,
            requestPermissions = { permissions.launch(it) },
            enableBluetooth = {
                val ok = runCatching { enable.launch(Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE)) }.isSuccess
                if (!ok) vm.refresh()
            },
        )
    }
}

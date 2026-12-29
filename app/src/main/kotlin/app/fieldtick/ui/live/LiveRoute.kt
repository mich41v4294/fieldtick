package app.fieldtick.ui.live

import app.fieldtick.designsystem.FtSnackbarHost
import app.fieldtick.ui.connect.SurveyPermissions
import app.fieldtick.ui.permissions.rememberPermissionGate
import app.fieldtick.ui.permissions.rememberPermissionRevokedNotice
import app.fieldtick.ui.permissions.JitFeature
import app.fieldtick.live.StatusChipKind
import app.fieldtick.settings.SettingsDestination
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDefaults
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.fieldtick.R
import app.fieldtick.ui.car.CarModeActivity
import app.fieldtick.ui.car.CarSuggestionBanner
import app.fieldtick.app
import app.fieldtick.live.LiveScreen
import app.fieldtick.session.SurveyResumeNotice
import kotlinx.coroutines.launch
import app.fieldtick.live.LiveSnackbarBottomOffset
import app.fieldtick.live.liveSnackbarInset
import androidx.compose.ui.unit.isSpecified
import app.fieldtick.live.LocalLiveSnackbarHeight
import app.fieldtick.live.LocalLiveDockedHeight
import androidx.compose.ui.layout.onSizeChanged
import app.fieldtick.live.LocalLiveGroupStrip
import app.fieldtick.live.LocalLiveRecommendation
import app.fieldtick.groupui.ui.GroupStrip
import app.fieldtick.ui.map.MapFocus
import app.fieldtick.ui.map.NavTargets
import app.fieldtick.designsystem.FtTonalButton

/**
 * The Live tab: the feature/live screen over [LiveViewModel], plus snackbars and the quick-capture panel that opens
 * after Mark find (photo, voice note, name and visibility without leaving Live; Undo for 10 s).
 */
@Composable
fun LiveRoute(
    onConnect: () -> Unit,
    onOpenDevice: () -> Unit,
    onNavigateTo: (MapFocus) -> Unit,
    onOpenFind: (Long) -> Unit,
    onOpenRockWizard: () -> Unit = {},
    onScanLabel: () -> Unit = {},
    onOpenGroup: (groupId: String) -> Unit = {},
    onShowMember: (memberId: String) -> Unit = {},
    /** Opens a Settings page (the watch and sound status chips lead there). */
    onOpenSettings: (SettingsDestination) -> Unit = {},
) {
    val context = LocalContext.current
    val app = context.app
    val vm: LiveViewModel = viewModel(factory = LiveViewModel.factory(app))
    val state by vm.state.collectAsStateWithLifecycle()
    val connect by rememberUpdatedState(onConnect)
    val device by rememberUpdatedState(onOpenDevice)
    val navigate by rememberUpdatedState(onNavigateTo)
    val rockWizard by rememberUpdatedState(onOpenRockWizard)
    val scanLabel by rememberUpdatedState(onScanLabel)
    val detectorLabel = androidx.compose.ui.res.stringResource(R.string.ft_detector_last_seen)
    val peakLabel = androidx.compose.ui.res.stringResource(R.string.ft_nav_name_peak)
    val settingsPage by rememberUpdatedState(onOpenSettings)
    val locationGate = rememberPermissionGate()
    val gate by rememberUpdatedState(locationGate)
    val actions = remember(vm) {
        vm.actions(
            onConnect = { connect() },
            onOpenDevice = { device() },
            onNavigateToDetector = { fix -> fix?.let { navigate(MapFocus.Target(it.lat, it.lon, detectorLabel, isDetector = true)) } },
            onFixAlarmNotifications = { AlarmNotificationAccess.openSettings(context) },
            onOpenRockWizard = { rockWizard() },
            onScanLabel = { scanLabel() },
            onOpenCarMode = { context.startActivity(CarModeActivity.intent(context)) },
            onNavigateToPeak = { lat, lon -> navigate(NavTargets.peak(lat, lon, peakLabel)) },
            onOpenStatusChip = { kind ->
                when (kind) {
                    StatusChipKind.WATCH -> settingsPage(SettingsDestination.WATCH)
                    StatusChipKind.SOUND -> settingsPage(SettingsDestination.SOUND)
                    StatusChipKind.GPS -> openLocationSettings(context) { gate.ask(JitFeature.LOCATION) {} }
                }
            },
        )
    }
    LifecycleResumeEffect(vm) {
        vm.refreshSystemState()
        onPauseOrDispose { }
    }
    val snackbar = remember { SnackbarHostState() }
    // The quick-capture panel (opened by Mark find below); survives rotation and process death for the same find.
    val quick: QuickCaptureViewModel = viewModel(factory = QuickCaptureViewModel.factory(app))
    val res = androidx.compose.ui.platform.LocalResources.current
    val openFind by rememberUpdatedState(onOpenFind)
    LaunchedEffect(vm) {
        suspend fun show(text: String, findId: Long? = null) {
            val result = snackbar.showSnackbar(
                message = text,
                actionLabel = findId?.let { res.getString(R.string.ft_action_open) },
                withDismissAction = findId == null,
                duration = SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed && findId != null) openFind(findId)
        }
        launch {
            SurveyResumeNotice.pending.collect { pending ->
                if (pending) {
                    SurveyResumeNotice.consume()
                    show(res.getString(R.string.ft_live_survey_resumed))
                }
            }
        }
        vm.messages.collect { m ->
            // A snackbar suspends until it is dismissed: each one runs on its own, so a find marked while one is up
            // (e.g. "no detector data yet", then Mark find again) opens its panel at once instead of seconds later.
            when (m) {
                // A find marked here opens the quick-capture panel (finds from the tile, watch or earbuds stay one-touch).
                is LiveMessage.FindSaved -> quick.open(m.findId, m.number)
                LiveMessage.FindUndone -> launch { show(res.getString(R.string.ft_live_find_undone)) }
                LiveMessage.FindNotSaved -> launch { show(res.getString(R.string.ft_live_find_not_saved)) }
                is LiveMessage.RockSaved -> launch { show(res.getString(R.string.ft_live_rock_saved), m.findId) }
                LiveMessage.RockDiscarded -> launch { show(res.getString(R.string.ft_live_rock_discarded)) }
                is LiveMessage.Error -> launch { show(res.getString(R.string.ft_live_error, m.text)) }
                is LiveMessage.PeakLocator -> launch { show(res.getString(if (m.on) R.string.ft_live_peak_on else R.string.ft_live_peak_off)) }
            }
        }
    }
    // Height of the panel and snackbars on screen (0 when none): the Live content makes room for them so Record stays reachable.
    var snackbarPx by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
    // The quick-capture panel alone: the hero shrinks to stay above it.
    var panelPx by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
    // Measured height of the floating toolbar stack: the snackbar sits right above it (larger with glove mode and big fonts).
    var toolbarHeight by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(androidx.compose.ui.unit.Dp.Unspecified) }
    Box(Modifier.fillMaxSize()) {
        val strip by app.graph.groupUi.liveStrip.collectAsStateWithLifecycle(initialValue = null)
        val stripContent: (@Composable () -> Unit)? = strip?.let { s ->
            { GroupStrip(s, onOpenMember = onShowMember, onOpenGroup = { onOpenGroup(s.groupId) }) }
        }
        val batteryCard = rememberBatteryRecommendation()
        // A permission turned off in the system settings while the app was away: one notice, with a "Fix" that asks again.
        val revokedCard = rememberPermissionRevokedNotice(locationGate)
        // The detector is paired in Bluetooth settings although it uses no pairing: the link drops every 30 s.
        val pairingCard = rememberUnneededPairingNotice()
        // The Bluetooth LE link keeps dropping: offer the guide to the system Bluetooth logs.
        val btDebugCard = rememberBluetoothDebugHint()
        // The car-mode suggestion lives in the Live card column (above the battery card), never as an overlay.
        val contextSlot: @Composable () -> Unit = {
            pairingCard?.invoke()
            btDebugCard?.invoke()
            revokedCard?.invoke()
            CarSuggestionBanner(onOpen = { context.startActivity(CarModeActivity.intent(context)) })
            batteryCard?.invoke()
        }
        androidx.compose.runtime.CompositionLocalProvider(
            LocalLiveGroupStrip provides stripContent,
            LocalLiveRecommendation provides contextSlot,
            LocalLiveSnackbarHeight provides with(androidx.compose.ui.platform.LocalDensity.current) { snackbarPx.toDp() },
            LocalLiveDockedHeight provides with(androidx.compose.ui.platform.LocalDensity.current) { panelPx.toDp() },
        ) {
            LiveScreen(state, actions, onToolbarHeightChange = { toolbarHeight = it })
        }
        QuickCaptureLayer(
            quick = quick,
            state = state,
            toolbarHeight = toolbarHeight,
            snackbar = snackbar,
            onOpenFind = onOpenFind,
            onPanelHeight = { panelPx = it },
            onStackHeight = { snackbarPx = it },
            snackbars = { FtSnackbarHost(snackbar) },
        )
    }
}

/**
 * Visuals of the non-blocking "Find #N saved" snackbar: Open (the action) and Undo (custom button). The host never times it
 * out ([SnackbarDuration.Indefinite]): [FindSavedSnackbarContent] does, (20 s, twice a Long snackbar, so visibility and the voice note stay reachable), but not while
 * the "Who can see this find" menu is open (a choice made late used to vanish with the snackbar).
 */
internal class FindSavedVisuals(override val message: String, val findId: Long) : SnackbarVisuals {
    override val actionLabel: String? = "open"
    override val withDismissAction: Boolean = false
    override val duration: SnackbarDuration = SnackbarDuration.Indefinite
}

/** How long the "Find saved" snackbar stays (a Long snackbar), before the accessibility setting for timeouts is applied. */
internal const val FIND_SAVED_TIMEOUT_MS = 20_000L

/**
 * Dismisses [data] after [timeoutMs] (stretched by the accessibility timeout setting like the host does), except while
 * [paused]; the full time starts again when the pause ends.
 */
@Composable
internal fun SnackbarAutoDismiss(data: SnackbarData, paused: Boolean, timeoutMs: Long = FIND_SAVED_TIMEOUT_MS) {
    val a11y = androidx.compose.ui.platform.LocalAccessibilityManager.current
    LaunchedEffect(data, paused) {
        if (paused) return@LaunchedEffect
        val ms = a11y?.calculateRecommendedTimeoutMillis(timeoutMs, containsIcons = true, containsText = true, containsControls = true) ?: timeoutMs
        kotlinx.coroutines.delay(ms)
        data.dismiss()
    }
}

/** Snackbar content shared by the Live and Map tabs: Undo and Open for [FindSavedVisuals], default otherwise. */
@Composable
internal fun FindSavedSnackbarContent(data: SnackbarData, onUndo: (Long) -> Unit, onVoiceNote: (Long) -> Unit = {}) {
    val visuals = data.visuals
    if (visuals is FindSavedVisuals) {
        var menuOpen by androidx.compose.runtime.remember(data) { androidx.compose.runtime.mutableStateOf(false) }
        SnackbarAutoDismiss(data, paused = menuOpen)
        Snackbar(
            actionOnNewLine = androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.15f,
            action = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FindVisibilityButton(visuals.findId, onMenuOpenChange = { menuOpen = it })
                    IconButton(
                        onClick = { onVoiceNote(visuals.findId); data.dismiss() },
                        colors = IconButtonDefaults.iconButtonColors(contentColor = SnackbarDefaults.actionColor),
                    ) { Icon(Icons.Rounded.Mic, androidx.compose.ui.res.stringResource(R.string.ft_action_voice_note)) }
                    app.fieldtick.designsystem.FtOnContainerOutlinedButton(
                        onClick = { onUndo(visuals.findId); data.dismiss() },
                        container = androidx.compose.material3.MaterialTheme.colorScheme.inverseSurface,
                        onContainer = androidx.compose.material3.MaterialTheme.colorScheme.inverseOnSurface,
                    ) { Text(androidx.compose.ui.res.stringResource(R.string.ft_action_undo)) }
                    app.fieldtick.designsystem.FtOnContainerButton(
                        onClick = { data.performAction() },
                        container = androidx.compose.material3.MaterialTheme.colorScheme.inverseSurface,
                        onContainer = androidx.compose.material3.MaterialTheme.colorScheme.inverseOnSurface,
                    ) { Text(androidx.compose.ui.res.stringResource(R.string.ft_action_open)) }
                }
            },
        ) { Text(visuals.message) }
    } else {
        Snackbar(data, actionOnNewLine = androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.15f)
    }
}

/**
 * "GPS off" chip: without the location permission the just-in-time rationale (then the system dialog or the app's
 * permission page) is the way out; with it, the GPS is off at system level, so the system location settings open.
 */
internal fun openLocationSettings(context: android.content.Context, askPermission: () -> Unit) {
    val granted = SurveyPermissions.location.any { SurveyPermissions.granted(context, it) }
    if (!granted) {
        askPermission()
        return
    }
    runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

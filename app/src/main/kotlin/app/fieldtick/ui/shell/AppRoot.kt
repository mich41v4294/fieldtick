package app.fieldtick.ui.shell

import app.fieldtick.model.coroutines.runCatchingCancellable
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import android.graphics.Color as AndroidColor
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.LocalActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.ime
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Diamond
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteType
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.compose.runtime.remember
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import androidx.compose.material3.adaptive.navigation.BackNavigationBehavior
import androidx.compose.material3.adaptive.navigation3.rememberListDetailSceneStrategy
import app.fieldtick.R
import app.fieldtick.ui.adaptive.LocalAdaptiveInfo
import app.fieldtick.ui.adaptive.ProvideAdaptiveInfo
import app.fieldtick.ui.adaptive.ShellNavigation
import app.fieldtick.ui.adaptive.paneDirective
import app.fieldtick.ui.adaptive.shellNavigation
import app.fieldtick.app
import app.fieldtick.importer.OpenTarget
import app.fieldtick.ui.importer.ImportHubRoute
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.designsystem.LevelColors
import app.fieldtick.designsystem.ProvideTickingNow
import app.fieldtick.model.AlarmLevel
import app.fieldtick.settings.SettingsDestination
import app.fieldtick.ui.audiopulse.AudioPulseSetupRoute
import app.fieldtick.ui.connect.ConnectFlow
import app.fieldtick.ui.connect.ConnectFlowHost
import app.fieldtick.ui.connect.rememberConnectFlow
import app.fieldtick.ui.device.DeviceRoute
import app.fieldtick.ui.detectoradd.DetectorRequestRoute
import app.fieldtick.ui.diagnostics.DebugRoute
import app.fieldtick.ui.diagnostics.DiagnosticsRoute
import app.fieldtick.ui.live.LiveRoute
import app.fieldtick.ui.map.MapFocus
import app.fieldtick.ui.map.MapRoute
import app.fieldtick.ui.map.NavTargets
import app.fieldtick.ui.map.OfflineMapsRoute
import app.fieldtick.ui.nav.AppNavigator
import app.fieldtick.ui.nav.NavAction
import app.fieldtick.ui.nav.Route
import app.fieldtick.ui.nav.Tab
import app.fieldtick.ui.nav.rememberAppNavigator
import app.fieldtick.ui.nav.toRoute
import app.fieldtick.ui.nav.withPageShown
import app.fieldtick.ui.onboarding.OnboardingRoute
import app.fieldtick.ui.onboarding.PermissionsRoute
import app.fieldtick.ui.onboarding.SafetyRoute
import app.fieldtick.ui.labels.LabelNotHereDialog
import app.fieldtick.ui.labels.ScanLabelRoute
import app.fieldtick.ui.records.FindDetailRoute
import app.fieldtick.ui.records.RecordsRoute
import app.fieldtick.ui.rock.RockHelpRoute
import app.fieldtick.ui.rock.RockWizardRoute
import app.fieldtick.ui.records.SessionDetailRoute
import app.fieldtick.ui.records.SpectrumListRoute
import app.fieldtick.ui.records.SpectrumRoute
import app.fieldtick.ui.settings.AboutRoute
import app.fieldtick.ui.settings.SettingsRoute
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first

/** Requests from outside the composition (notification taps, deep links). */
sealed interface AppRequest {
    /** Show the Live tab with every tab at its root. */
    data object OpenLive : AppRequest
    /** Show the map guiding to a point. */
    data class NavigateTo(val focus: MapFocus) : AppRequest
    /** Open the Share / Open-With Import Hub. */
    data object OpenImport : AppRequest

    /** Launcher quick action: open the QR label scanner. */
    data object OpenScanLabel : AppRequest

    /** A `fieldtick://find/<uuid>` deep link (already validated): open that find, or say it is not on this phone. */
    data class OpenFindLink(val link: app.fieldtick.qr.FindLink) : AppRequest

    /** A friend's find from a group notification: show its callout on the map, or (navigate) guide to it. */
    data class OpenGroupFind(val uuid: String, val navigate: Boolean) : AppRequest

    /** "Alex started an outing" (group notification): open that group, where the outing can be joined. */
    data class OpenGroup(val groupId: String) : AppRequest

    /** A location handed over by another app (geo: link, GeoShare, shared map link or coordinates). */
    data class OpenLocation(val result: app.fieldtick.geosearch.GeoLinkResult) : AppRequest
}

/**
 * The whole phone UI: theme (from the display settings) → ticking clock → first-run gate → adaptive
 * navigation suite with one back stack per tab.
 *
 * @param requests one-shot requests from the activity (intents).
 * @param onMapFocus called for [AppRequest.NavigateTo] and in-app "navigate to" actions (the Map ViewModel holds it).
 */
@Composable
fun FieldTickAppRoot(
    shell: ShellViewModel,
    requests: Flow<AppRequest> = emptyFlow(),
    onMapFocus: (MapFocus) -> Unit = {},
) {
    val state by shell.state.collectAsStateWithLifecycle()
    val inPictureInPicture = app.fieldtick.ui.pip.rememberInPictureInPicture()
    FieldTickTheme(display = state.display) {
        SystemBarsFollowTheme()
        app.fieldtick.designsystem.SyncWindowBackground()
        ProvideTickingNow {
            Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }, color = MaterialTheme.colorScheme.surface) {
                when {
                    !state.loaded -> Box(Modifier.fillMaxSize())
                    !state.onboardingDone -> OnboardingRoute(onFinished = shell::finishOnboarding, onTrySimulator = shell::trySimulator)
                    else -> ProvideAdaptiveInfo {
                        app.fieldtick.ui.location.ShareLocationHost(hidden = inPictureInPicture) { AppShell(state, requests, onMapFocus, inPictureInPicture = inPictureInPicture) }
                    }
                }
            }
        }
    }
}

/** Localized description of the alarm represented by the Live navigation badge. */
@Composable
private fun alarmBadgeDescription(level: AlarmLevel): String = stringResource(
    when (level) {
        AlarmLevel.NONE -> R.string.ft_notif_alarm_normal
        AlarmLevel.NOTICE -> R.string.ft_notif_alarm_notice
        AlarmLevel.WARNING -> R.string.ft_notif_alarm_warning
        AlarmLevel.DANGER -> R.string.ft_notif_alarm_danger
        AlarmLevel.CONNECTION_LOST -> R.string.ft_notif_alarm_lost
    },
)

/**
 * Edge-to-edge system bars whose icons follow FieldTick's own theme. `enableEdgeToEdge()` alone picks
 * light or dark icons from the *system* night mode, but the app can differ from it: sunlight mode is
 * always light, so in a dark system the status-bar icons were white on white. The status bar stays
 * transparent (every screen draws its top app bar or background behind it, see StatusBarTest); the
 * gesture bar too, and the 3-button bar keeps the platform's scrim in the matching tone.
 */
@Composable
internal fun SystemBarsFollowTheme() {
    val activity = LocalActivity.current as? ComponentActivity ?: return
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    DisposableEffect(activity, dark) {
        activity.enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT) { dark },
            navigationBarStyle = SystemBarStyle.auto(LIGHT_SCRIM, DARK_SCRIM) { dark },
        )
        onDispose {}
    }
}

/** The scrims `enableEdgeToEdge()` uses by default for the 3-button navigation bar. */
private val LIGHT_SCRIM = AndroidColor.argb(0xe6, 0xFF, 0xFF, 0xFF)
private val DARK_SCRIM = AndroidColor.argb(0x80, 0x1b, 0x1b, 0x1b)

@Composable
internal fun AppShell(
    state: ShellState,
    requests: Flow<AppRequest> = emptyFlow(),
    onMapFocus: (MapFocus) -> Unit = {},
    navigator: AppNavigator = rememberAppNavigator(),
    connectFlow: ConnectFlow = rememberConnectFlow(),
    /**
     * The activity is shown in a picture-in-picture window: only the compact live view is drawn, without navigation,
     * dialogs or sheets. The navigator, the pages' saved state and their ViewModels stay as they were, so expanding the
     * window returns to the same screen.
     */
    inPictureInPicture: Boolean = false,
) {
    val focus by rememberUpdatedState(onMapFocus)
    val context = androidx.compose.ui.platform.LocalContext.current
    val pendingImports by context.app.graph.pendingImportUris.collectAsStateWithLifecycle()
    var unknownLabel by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf<String?>(null) }
    var incomingLocation by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<app.fieldtick.geosearch.GeoLinkResult?>(null) }
    var sweepAt by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<app.fieldtick.geosearch.ReceivedLocation?>(null) }
    LaunchedEffect(pendingImports, navigator) {
        // Cold-start share intents wait in AppGraph until onboarding completes and AppShell mounts.
        if (pendingImports.isNotEmpty() && navigator.current != Route.ImportHub) {
            navigator.navigate(Route.ImportHub)
        }
    }
    LaunchedEffect(requests, navigator) {
        requests.collect { r ->
            when (r) {
                AppRequest.OpenLive -> navigator.resetToLive()
                is AppRequest.NavigateTo -> {
                    focus(r.focus)
                    navigator.navigateIn(Tab.MAP, Route.Map)
                }
                AppRequest.OpenImport -> if (navigator.current != Route.ImportHub) navigator.navigate(Route.ImportHub)
                AppRequest.OpenScanLabel -> if (navigator.current != Route.ScanLabel) navigator.navigateIn(Tab.RECORDS, Route.ScanLabel)
                is AppRequest.OpenLocation -> incomingLocation = r.result
                is AppRequest.OpenGroupFind -> {
                    val graph = context.app.graph
                    val find = runCatchingCancellable { graph.groupMap.first().finds.firstOrNull { it.id == r.uuid } }.getOrNull()
                    if (r.navigate && find != null) {
                        focus(NavTargets.find(find.lat, find.lon, find.title))
                    } else {
                        graph.pendingGroupFind.value = r.uuid
                    }
                    navigator.navigateIn(Tab.MAP, Route.Map)
                }
                is AppRequest.OpenGroup -> navigator.navigateIn(Tab.SETTINGS, Route.GroupDetail(r.groupId))
                is AppRequest.OpenFindLink -> {
                    val id = context.app.graph.data.finds.idForUuid(r.link.uuid)
                    if (id != null) navigator.navigateIn(Tab.RECORDS, Route.FindDetail(id)) else unknownLabel = r.link.labelId
                }
            }
        }
    }
    // The pages' decorators (saved state, ViewModels) live here, outside the picture-in-picture switch below: dropping the
    // NavDisplay while the window is small keeps every page's state, as on a tab switch.
    val shown = rememberAppEntries(navigator, connectFlow, onMapFocus = focus)
    // While a survey runs (when Home can shrink the app) the window's Live model stays subscribed: the window opens on
    // the current reading, not on an empty start state.
    val pipContext = androidx.compose.ui.platform.LocalContext.current
    val surveyRunning by androidx.compose.runtime.remember(pipContext) {
        pipContext.app.graph.state.map { it.isRunning }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = false)
    if (surveyRunning || inPictureInPicture) app.fieldtick.ui.pip.PipLiveWarmUp()
    if (inPictureInPicture) {
        app.fieldtick.ui.pip.LivePipRoute()
        return
    }
    // Bar on phones in portrait; a rail from the medium width (landscape phone, foldable, small tablet), so a
    // short landscape window keeps its height for the reading; a labelled rail on large windows.
    val adaptive = LocalAdaptiveInfo.current
    // List-detail pairs show their detail beside the list in a wide window (the navigator swaps the detail then).
    LaunchedEffect(navigator, adaptive.twoPane) { navigator.twoPane = adaptive.twoPane }
    val alarmDescription = alarmBadgeDescription(state.alarm)
    NavigationSuiteScaffold(
        layoutType = when (shellNavigation(adaptive)) {
            ShellNavigation.BAR -> NavigationSuiteType.ShortNavigationBarCompact
            ShellNavigation.RAIL -> NavigationSuiteType.NavigationRail
            ShellNavigation.WIDE_RAIL -> NavigationSuiteType.WideNavigationRailExpanded
        },
        navigationSuiteItems = {
            Tab.entries.forEach { tab ->
                val selected = navigator.tab == tab
                item(
                    selected = selected,
                    onClick = { navigator.selectTab(tab) },
                    icon = {
                        Icon(if (selected) tab.selectedIcon else tab.icon, contentDescription = null)
                    },
                    // Five labels share the bar width: at font scale 2.0 "Records" broke mid-word ("Recor/ds"). The label
                    // stops growing at 1.15x and never wraps (the icons and the screen titles keep the full scale).
                    label = {
                        app.fieldtick.designsystem.FtCapFontScale(1.15f) {
                            Text(stringResource(tab.label), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        }
                    },
                    badge = if (tab == Tab.LIVE && state.alarm != AlarmLevel.NONE && !selected) {
                        {
                            Badge(
                                containerColor = LevelColors.of(state.alarm),
                                modifier = Modifier.semantics { contentDescription = alarmDescription },
                            )
                        }
                    } else {
                        null
                    },
                    modifier = Modifier.semantics { testTag = "tab_${tab.name.lowercase()}" },
                )
            }
        },
    ) {
        Box(Modifier.fillMaxSize().keyboardOverlapPadding().shellKeyboardShortcuts(navigator)) {
            AppNavDisplay(navigator, shown)
            app.fieldtick.crash.CrashPromptHost(Modifier.align(androidx.compose.ui.Alignment.BottomCenter))
        }
    }
    unknownLabel?.let { LabelNotHereDialog(it, onScanAgain = null, onClose = { unknownLabel = null }) }
    incomingLocation?.let { result ->
        val showOnMap = { loc: app.fieldtick.geosearch.ReceivedLocation, name: String ->
            focus(MapFocus.Target(loc.lat, loc.lon, name, kind = app.fieldtick.ui.map.NavKind.PLACE))
            navigator.navigateIn(Tab.MAP, Route.Map)
        }
        app.fieldtick.ui.location.IncomingLocationFlow(
            result,
            app.fieldtick.ui.location.IncomingLocationHandlers(
                onShowOnMap = showOnMap,
                onSaveFind = { loc, name, note ->
                    runCatchingCancellable {
                        context.app.graph.dataAsync().finds.create(app.fieldtick.ui.location.findFromReceived(loc, name, note, System.currentTimeMillis()))
                    }.isSuccess
                },
                onPlanSweep = { loc -> showOnMap(loc, loc.label ?: app.fieldtick.geosearch.LocationLinks.decimal(loc.lat, loc.lon, 5)); sweepAt = loc },
                onClose = { incomingLocation = null },
            ),
        )
    }
    // The coverage tool is created only when a sweep is asked for (it owns a ViewModel).
    sweepAt?.let { loc ->
        val coverage = app.fieldtick.ui.map.coverageController()
        LaunchedEffect(loc) {
            coverage.startCircle()
            coverage.setCircleCentre(app.fieldtick.model.coverage.GeoPoint(loc.lat, loc.lon))
            sweepAt = null
        }
    }
    ConnectFlowHost(
        flow = connectFlow,
        onOpenAudioSetup = {
            connectFlow.close()
            navigator.navigateIn(Tab.SETTINGS, Route.AudioInputSetup)
        },
        onRequestDetectorSupport = {
            connectFlow.close()
            navigator.navigateIn(Tab.SETTINGS, Route.DetectorRequest)
        },
    )
}

/** Every tab's decorated pages (see [rememberShownEntries]) for [AppNavDisplay]. */
@Composable
private fun rememberAppEntries(nav: AppNavigator, connectFlow: ConnectFlow, onMapFocus: (MapFocus) -> Unit): List<NavEntry<Route>> {
    val back: () -> Unit = { nav.back() }
    val provider = appEntryProvider(nav, connectFlow, onMapFocus, back)
    // Pages that close themselves wait for their opening transition first (navigation3 1.2.2 crash, see PageShown.kt).
    val paneProvider = remember(nav, provider) { withPageShown(withPaneMetadata(nav, provider)) }
    return rememberShownEntries(nav, paneProvider)
}

@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
private fun AppNavDisplay(navigator: AppNavigator, shown: List<NavEntry<Route>>) {
    val nav = navigator
    // "Add a printer" in the label sheet jumps to Settings › Printers.
    val printContext = androidx.compose.ui.platform.LocalContext.current
    DisposableEffect(nav) {
        val graph = printContext.app.graph
        graph.openPrintersHandler = { nav.navigateIn(Tab.SETTINGS, Route.Printers) }
        onDispose { graph.openPrintersHandler = null }
    }
    val tabSwitch: () -> ContentTransform = {
        fadeIn(tween(220, delayMillis = 60)) togetherWith fadeOut(tween(90))
    }
    // Wide windows: a list and its detail share one pane scaffold (Records, Settings, Group); narrow ones ignore it.
    val listDetail = rememberListDetailSceneStrategy<Route>(
        // One entry per back: the detail pane may fall back to its placeholder, which is not a "value change" for the scaffold.
        backNavigationBehavior = BackNavigationBehavior.PopLatest,
        directive = LocalAdaptiveInfo.current.paneDirective(),
    )
    // Rotating across the one-pane / two-pane boundary makes NavDisplay swap its scene inside an AnimatedContent. Compose then
    // measures lazy rows holding a Material Slider (Settings › Alarms and the like) before their lookahead pass exists and
    // crashes with a NullPointerException in `LookaheadDelegate.getAlignmentLinesOwner`. So the display is dropped for one
    // frame and rebuilt for the new layout instead of animating the swap; page state survives (saveable-state and
    // ViewModel decorators live in `shown`).
    if (rememberPaneModeSettled(LocalAdaptiveInfo.current.twoPane)) {
        NavDisplay(
            entries = shown,
            sceneStrategies = listOf(listDetail),
            onBack = { nav.back() },
            transitionSpec = {
                if (nav.lastAction == NavAction.TAB) tabSwitch()
                else (slideInHorizontally(tween(300)) { it / 6 } + fadeIn(tween(300))) togetherWith fadeOut(tween(120))
            },
            popTransitionSpec = {
                if (nav.lastAction == NavAction.TAB) tabSwitch()
                else fadeIn(tween(220)) togetherWith (slideOutHorizontally(tween(260)) { it / 6 } + fadeOut(tween(200)))
            },
            predictivePopTransitionSpec = {
                fadeIn(tween(220)) togetherWith (slideOutHorizontally(tween(260)) { it / 6 } + fadeOut(tween(200)))
            },
        )
    }
}

/**
 * False for the one composition in which [twoPane] has just changed (rotation, folding, resizing), true again from the
 * next frame: the caller drops its `NavDisplay` for that frame so the new layout is built from scratch instead of
 * through the old scene's `AnimatedContent` (see the comment in [AppNavDisplay]).
 */
@Composable
internal fun rememberPaneModeSettled(twoPane: Boolean): Boolean {
    var builtFor by remember { mutableStateOf(twoPane) }
    LaunchedEffect(twoPane) { builtFor = twoPane }
    return builtFor == twoPane
}

/**
 * Each tab's stack is decorated on its own and stays decorated while another tab shows, so switching
 * tabs keeps the sub-pages' ViewModels (running exports, device commands) and saved state; only popping
 * a page clears it. Returns what to display: the Live root + the selected tab's pages.
 */
@Composable
internal fun rememberShownEntries(nav: AppNavigator, provider: (Route) -> NavEntry<Route>): List<NavEntry<Route>> {
    val decorators = listOf(
        rememberSaveableStateHolderNavEntryDecorator<Route>(),
        rememberViewModelStoreNavEntryDecorator<Route>(),
    )
    val tabEntries = Tab.entries.associateWith { t -> rememberDecoratedNavEntries(nav.stackOf(t), decorators, provider) }
    val live = tabEntries.getValue(Tab.LIVE)
    return live.take(1) + if (nav.tab == Tab.LIVE) live.drop(1) else tabEntries.getValue(nav.tab)
}

@Composable
private fun appEntryProvider(
    nav: AppNavigator,
    connectFlow: ConnectFlow,
    onMapFocus: (MapFocus) -> Unit,
    back: () -> Unit,
): (Route) -> NavEntry<Route> = remember(nav, connectFlow, onMapFocus) {
    entryProvider {
            // ---- tabs ------------------------------------------------------------------------------
            entry<Route.Live> {
                // Half-open foldable (tabletop): readout above the hinge, chart and controls below.
                val adaptive = LocalAdaptiveInfo.current
                val hinge = adaptive.hinge?.takeIf { adaptive.isTabletop }
                androidx.compose.runtime.CompositionLocalProvider(
                    app.fieldtick.live.LocalLiveTabletop provides hinge?.let { app.fieldtick.live.LiveTabletop(it.top, it.bottom) },
                ) {
                LiveRoute(
                    onConnect = connectFlow::open,
                    onOpenDevice = { nav.navigateIn(Tab.SETTINGS, Route.Device) },
                    onNavigateTo = { f -> onMapFocus(f); nav.navigateIn(Tab.MAP, Route.Map) },
                    onOpenFind = { id -> nav.navigateIn(Tab.RECORDS, Route.FindDetail(id)) },
                    onOpenRockWizard = { nav.navigate(Route.RockWizard) },
                    onScanLabel = { nav.navigate(Route.ScanLabel) },
                    onOpenGroup = { id -> nav.navigateIn(Tab.SETTINGS, Route.GroupDetail(id)) },
                    // the map frames that member and opens their callout (it used to open wherever the camera was)
                    onShowMember = { id -> onMapFocus(MapFocus.Member(id)); nav.navigateIn(Tab.MAP, Route.Map) },
                    onOpenSettings = { d -> nav.navigateIn(Tab.SETTINGS, Route.SettingsSection(d)) },
                )
                }
            }
            entry<Route.Map> {
                MapRoute(
                    onOpenFind = { id -> nav.navigateIn(Tab.RECORDS, Route.FindDetail(id)) },
                    onOpenOfflineMaps = { nav.navigate(Route.OfflineMaps) },
                    onOpenImport = { nav.navigate(Route.ImportHub) },
                    onOpenGroup = { id -> nav.navigateIn(Tab.SETTINGS, Route.GroupDetail(id)) },
                )
            }
            entry<Route.Records> {
                RecordsRoute(
                    tab = nav.recordsTab,
                    onTabSelected = nav::selectRecordsTab,
                    onOpenSession = { nav.openDetail(Route.SessionDetail(it)) },
                    onOpenFind = { nav.openDetail(Route.FindDetail(it)) },
                    onOpenRockHelp = { nav.navigate(Route.RockHelp()) },
                    onOpenRockWizard = { nav.navigate(Route.RockWizard) },
                    onScanLabel = { nav.navigate(Route.ScanLabel) },
                    onOpenDoseLog = { nav.navigate(Route.DoseLog) },
                )
            }
            entry<Route.DoseLog> {
                app.fieldtick.ui.doselog.DoseLogRoute(onBack = back, onOpenSession = { nav.navigateIn(Tab.RECORDS, Route.SessionDetail(it)) })
            }
            entry<Route.ScanLabel> { key ->
                ScanLabelRoute(
                    onOpenFind = { id -> nav.pop(key); nav.navigateIn(Tab.RECORDS, Route.FindDetail(id)) },
                    onClose = back,
                )
            }
            entry<Route.Spectrum> {
                SpectrumRoute(snapshotId = null, onBack = null, onOpenSnapshots = { nav.navigate(Route.SpectrumList) }, onOpenCalibration = { nav.navigate(Route.EnergyCalibration) })
            }
            entry<Route.Settings> {
                SettingsRoute(
                    destination = SettingsDestination.ROOT,
                    onNavigate = { nav.openDetail(it.toRoute()) },
                    onBack = back,
                    onOpenOfflineMaps = { nav.openDetail(Route.OfflineMaps) },
                    onOpenRecords = { nav.navigateIn(Tab.RECORDS, Route.Records) },
                    onOpenDoseLog = { nav.openDetail(Route.DoseLog) },
                    onOpenDetectorRequest = { nav.openDetail(Route.DetectorRequest) },
                )
            }

            // ---- records detail ----------------------------------------------------------------------
            entry<Route.SessionDetail> { key ->
                SessionDetailRoute(
                    key.sessionId, onBack = back, onOpenFind = { nav.openDetail(Route.FindDetail(it)) },
                    onShowCommunityNearby = { lat, lon -> onMapFocus(MapFocus.Community(lat, lon)); nav.navigateIn(Tab.MAP, Route.Map) },
                    onOpenGroupLeaderboard = { outingHex -> nav.navigateIn(Tab.SETTINGS, Route.GroupLeaderboard(null, app.fieldtick.model.board.ArchiveKeys.outing(outingHex))) },
                    onOpenSpectrum = { nav.navigate(Route.SpectrumSnapshot(it)) },
                )
            }
            entry<Route.FindDetail> { key ->
                FindDetailRoute(
                    findId = key.findId,
                    onBack = back,
                    onOpenSession = { nav.openDetail(Route.SessionDetail(it)) },
                    onOpenSpectrum = { nav.navigate(Route.SpectrumSnapshot(it)) },
                    onNavigateTo = { lat, lon, name ->
                        onMapFocus(MapFocus.Target(lat, lon, name, kind = app.fieldtick.ui.map.NavKind.FIND))
                        nav.navigateIn(Tab.MAP, Route.Map)
                    },
                    onShowCommunityNearby = { lat, lon -> onMapFocus(MapFocus.Community(lat, lon)); nav.navigateIn(Tab.MAP, Route.Map) },
                    onStartRockMeasurement = { nav.navigate(Route.FindRockMeasurement(key.findId)) },
                )
            }
            entry<Route.RockWizard> {
                RockWizardRoute(
                    onClose = back,
                    onOpenHelp = { nav.navigate(Route.RockHelp(canStart = false)) },
                    // The wizard is done once its find opens: leave it, so deleting the find does not return to a dead result page.
                    onOpenFind = { nav.pop(Route.RockWizard); nav.navigateIn(Tab.RECORDS, Route.FindDetail(it)) },
                )
            }
            entry<Route.FindRockMeasurement> { key ->
                RockWizardRoute(
                    onClose = back,
                    onOpenHelp = { nav.navigate(Route.RockHelp(canStart = false)) },
                    onOpenFind = { nav.pop(key); nav.navigateIn(Tab.RECORDS, Route.FindDetail(it)) },
                    findId = key.findId,
                )
            }
            entry<Route.RockHelp> { key ->
                RockHelpRoute(onBack = back, onStart = if (key.canStart) ({ nav.navigate(Route.RockWizard) }) else null)
            }
            entry<Route.SpectrumSnapshot> { key ->
                SpectrumRoute(snapshotId = key.snapshotId, onBack = back, onOpenSnapshots = { nav.navigate(Route.SpectrumList) })
            }
            entry<Route.EnergyCalibration> {
                app.fieldtick.ui.calibration.CalibrationRoute(onBack = back)
            }
            entry<Route.SpectrumList> {
                SpectrumListRoute(onBack = back, onOpenSnapshot = { nav.navigate(Route.SpectrumSnapshot(it)) })
            }

            // ---- map ---------------------------------------------------------------------------------
            entry<Route.OfflineMaps> {
                OfflineMapsRoute(
                    onBack = back,
                    onShowOnMap = { bounds ->
                        onMapFocus(MapFocus.Area(bounds))
                        nav.navigateIn(Tab.MAP, Route.Map)
                    },
                )
            }

            // ---- settings area -----------------------------------------------------------------------
            entry<Route.SettingsSection> { key ->
                SettingsRoute(
                    destination = key.destination,
                    onNavigate = { nav.navigate(it.toRoute()) },
                    onBack = back,
                    onOpenOfflineMaps = { nav.navigate(Route.OfflineMaps) },
                    onOpenDetectorRequest = { nav.navigate(Route.DetectorRequest) },
                )
            }
            entry<Route.Device> {
                DeviceRoute(
                    onBack = back, onOpenDiagnostics = { nav.navigate(Route.Diagnostics) },
                    onOpenDetectorDetails = { nav.navigate(Route.DetectorDetails) },
                    onOpenDetectorRequest = { nav.navigate(Route.DetectorRequest) },
                    onOpenCheckSource = { nav.navigate(Route.CheckSource) },
                )
            }
            entry<Route.CheckSource> {
                app.fieldtick.ui.checksource.CheckSourceRoute(
                    sourceId = null, onBack = back,
                    onOpenSource = { nav.navigate(Route.CheckSourceDetail(it)) },
                    onRun = { nav.navigate(Route.CheckSourceRun(it)) },
                )
            }
            entry<Route.CheckSourceDetail> { key ->
                app.fieldtick.ui.checksource.CheckSourceRoute(
                    sourceId = key.sourceId, onBack = back,
                    onOpenSource = {}, onRun = { nav.navigate(Route.CheckSourceRun(it)) },
                )
            }
            entry<Route.CheckSourceRun> { key ->
                app.fieldtick.ui.checksource.CheckRunRoute(
                    sourceId = key.sourceId, onBack = back,
                    onOpenHistory = { nav.navigate(Route.CheckSourceDetail(it)) },
                )
            }
            entry<Route.GroupHome> {
                app.fieldtick.ui.group.GroupHomeRoute(
                    onBack = back, onCreate = { nav.openDetail(Route.GroupCreate) }, onJoin = { nav.openDetail(Route.GroupJoin) },
                    onOpenGroup = { nav.openDetail(Route.GroupDetail(it)) }, onOpenSettings = { nav.openDetail(Route.GroupSettings) },
                    onOpenGroupLeaderboard = { key -> nav.navigate(Route.GroupLeaderboard(key, null)) },
                )
            }
            entry<Route.GroupCreate> {
                app.fieldtick.ui.group.GroupCreateRoute(onBack = back, onCreated = { id -> nav.pop(Route.GroupCreate); nav.navigate(Route.GroupDetail(id)) })
            }
            entry<Route.GroupJoin> {
                app.fieldtick.ui.group.GroupJoinRoute(onBack = back, onOpenGroup = { id -> nav.pop(Route.GroupJoin); nav.navigate(Route.GroupDetail(id)) })
            }
            entry<Route.GroupSettings> { app.fieldtick.ui.group.GroupSettingsRoute(onBack = back) }
            entry<Route.GroupDetail> { key ->
                app.fieldtick.ui.group.GroupDetailRoute(
                    groupId = key.groupId, onBack = back, onInvite = { nav.navigate(Route.GroupInvite(key.groupId)) },
                    // a member: framed with their callout; null (declined proposals): the coverage tool has set the camera already
                    onShowOnMap = { memberId -> memberId?.let { onMapFocus(MapFocus.Member(it)) }; nav.navigateIn(Tab.MAP, Route.Map) },
                    onOpenSession = { nav.navigateIn(Tab.RECORDS, Route.SessionDetail(it)) },
                    onOpenLeaderboard = { outingHex ->
                        nav.navigate(Route.GroupLeaderboard(app.fieldtick.model.board.ArchiveKeys.group(key.groupId), outingHex?.let(app.fieldtick.model.board.ArchiveKeys::outing)))
                    },
                )
            }
            entry<Route.GroupLeaderboard> { key ->
                app.fieldtick.ui.group.GroupLeaderboardRoute(
                    groupKey = key.groupKey, outingKey = key.outingKey, onBack = back,
                    onOpenFind = { id -> nav.navigateIn(Tab.RECORDS, Route.FindDetail(id)) },
                    onOpenMap = { nav.navigateIn(Tab.MAP, Route.Map) },
                )
            }
            entry<Route.GroupInvite> { key -> app.fieldtick.ui.group.GroupInviteRoute(groupId = key.groupId, onBack = back) }
            entry<Route.Integrations> {
                app.fieldtick.ui.integrations.IntegrationsRoute(onBack = back)
            }
            entry<Route.Printers> {
                app.fieldtick.ui.printers.PrintersRoute(onBack = back)
            }
            entry<Route.Notifications> {
                app.fieldtick.ui.notifications.NotificationsRoute(onBack = back)
            }
            entry<Route.AudioInputSetup> {
                AudioPulseSetupRoute(
                    onBack = back,
                    onOpenSoundSettings = { nav.navigate(Route.SettingsSection(SettingsDestination.SOUND)) },
                )
            }
            entry<Route.Diagnostics> {
                DiagnosticsRoute(
                    onBack = back, onOpenDebug = { nav.navigate(Route.Debug) },
                    onOpenDetectorDetails = { nav.navigate(Route.DetectorDetails) },
                    onOpenDetectorRequest = { nav.navigate(Route.DetectorRequest) },
                )
            }
            entry<Route.DetectorDetails> { app.fieldtick.ui.detectorinfo.DetectorInfoRoute(onBack = back) }
            entry<Route.Debug> { DebugRoute(onBack = back) }
            entry<Route.DetectorRequest> {
                DetectorRequestRoute(onBack = back, onOpenConnect = connectFlow::open)
            }
            entry<Route.Permissions> { PermissionsRoute(onBack = back) }
            entry<Route.About> { AboutRoute(
                    onBack = back,
                    onOpenSafety = { nav.navigate(Route.Safety) },
                    onOpenDetectorRequest = { nav.navigate(Route.DetectorRequest) },
                ) }
            entry<Route.Safety> { SafetyRoute(onBack = back) }
            entry<Route.ImportHub> {
                ImportHubRoute(
                    onClose = back,
                    onOpenTarget = { target ->
                        nav.pop(Route.ImportHub)
                        when (target) {
                            OpenTarget.BackupSettings ->
                                nav.navigateIn(Tab.SETTINGS, Route.SettingsSection(SettingsDestination.BACKUP))
                            is OpenTarget.DetectorPreview ->
                                nav.navigateIn(Tab.SETTINGS, Route.Device)
                            is OpenTarget.Session ->
                                nav.navigateIn(Tab.RECORDS, Route.SessionDetail(target.sessionId))
                            OpenTarget.Map ->
                                nav.navigateIn(Tab.MAP, Route.Map)
                            is OpenTarget.Spectrum ->
                                nav.navigateIn(Tab.SPECTRUM, Route.SpectrumSnapshot(target.snapshotId))
                            OpenTarget.SpectrumList ->
                                nav.navigateIn(Tab.SPECTRUM, Route.SpectrumList)
                            is OpenTarget.Find ->
                                nav.navigateIn(Tab.RECORDS, Route.FindDetail(target.findId))
                            OpenTarget.Settings ->
                                nav.navigateIn(Tab.SETTINGS, Route.Settings)
                            OpenTarget.DetectorScreen ->
                                nav.navigateIn(Tab.SETTINGS, Route.Device)
                        }
                    },
                )
            }
    }
}

private val Tab.label: Int
    get() = when (this) {
        Tab.LIVE -> R.string.ft_tab_live
        Tab.MAP -> R.string.ft_tab_map
        Tab.RECORDS -> R.string.ft_tab_records
        Tab.SPECTRUM -> R.string.ft_tab_spectrum
        Tab.SETTINGS -> R.string.ft_tab_settings
    }

private val Tab.icon: ImageVector
    get() = when (this) {
        Tab.LIVE -> Icons.Rounded.Sensors
        Tab.MAP -> Icons.Rounded.Map
        Tab.RECORDS -> Icons.Rounded.Diamond
        Tab.SPECTRUM -> Icons.Rounded.Equalizer
        Tab.SETTINGS -> Icons.Rounded.Settings
    }

private val Tab.selectedIcon: ImageVector
    get() = when (this) {
        Tab.LIVE -> Icons.Rounded.Sensors
        Tab.MAP -> Icons.Rounded.Map
        Tab.RECORDS -> Icons.Rounded.Diamond
        Tab.SPECTRUM -> Icons.Rounded.Equalizer
        Tab.SETTINGS -> Icons.Rounded.Settings
    }

/**
 * Keeps full-screen text fields visible above the on-screen keyboard. The activity is edge-to-edge, so
 * `adjustResize` no longer shrinks the content; this pads the content by however far it overlaps the keyboard
 * (the navigation bar below it already covers part of that) and tells the inner scaffolds that inset is used.
 */
@Composable
private fun Modifier.keyboardOverlapPadding(): Modifier {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val windowHeightPx = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.height
    val imePx = androidx.compose.foundation.layout.WindowInsets.Companion.ime.getBottom(density)
    var bottomPx by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val overlap = with(density) { (bottomPx - (windowHeightPx - imePx)).coerceAtLeast(0).toDp() }
    return this
        .onBottomChanged { bottomPx = it }
        .padding(bottom = overlap)
        .consumeWindowInsets(PaddingValues(bottom = overlap))
}

private fun Modifier.onBottomChanged(onBottom: (Int) -> Unit): Modifier =
    this.onGloballyPositioned { onBottom((it.positionInWindow().y + it.size.height).toInt()) }

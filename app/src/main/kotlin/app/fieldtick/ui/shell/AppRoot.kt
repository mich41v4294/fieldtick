package app.fieldtick.ui.shell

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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Diamond
import androidx.compose.material.icons.outlined.Equalizer
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material.icons.outlined.Settings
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
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteType
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import app.fieldtick.R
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
import app.fieldtick.ui.detectoradd.DetectorGuideRoute
import app.fieldtick.ui.diagnostics.DebugRoute
import app.fieldtick.ui.diagnostics.DiagnosticsRoute
import app.fieldtick.ui.live.LiveRoute
import app.fieldtick.ui.map.MapFocus
import app.fieldtick.ui.map.MapRoute
import app.fieldtick.ui.map.OfflineMapsRoute
import app.fieldtick.ui.nav.AppNavigator
import app.fieldtick.ui.nav.NavAction
import app.fieldtick.ui.nav.Route
import app.fieldtick.ui.nav.Tab
import app.fieldtick.ui.nav.rememberAppNavigator
import app.fieldtick.ui.nav.toRoute
import app.fieldtick.ui.onboarding.OnboardingRoute
import app.fieldtick.ui.onboarding.PermissionsRoute
import app.fieldtick.ui.onboarding.SafetyRoute
import app.fieldtick.ui.records.FindDetailRoute
import app.fieldtick.ui.records.FindsRoute
import app.fieldtick.ui.records.RockRankingRoute
import app.fieldtick.ui.rock.RockHelpRoute
import app.fieldtick.ui.rock.RockWizardRoute
import app.fieldtick.ui.records.SessionDetailRoute
import app.fieldtick.ui.records.SessionsRoute
import app.fieldtick.ui.records.SpectrumListRoute
import app.fieldtick.ui.records.SpectrumRoute
import app.fieldtick.ui.settings.AboutRoute
import app.fieldtick.ui.settings.SettingsRoute
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/** Requests from outside the composition (notification taps, deep links). */
sealed interface AppRequest {
    /** Show the Live tab with every tab at its root. */
    data object OpenLive : AppRequest
    /** Show the map guiding to a point. */
    data class NavigateTo(val focus: MapFocus) : AppRequest
    /** Open the Share / Open-With Import Hub. */
    data object OpenImport : AppRequest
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
    FieldTickTheme(display = state.display) {
        SystemBarsFollowTheme()
        ProvideTickingNow {
            Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }, color = MaterialTheme.colorScheme.surface) {
                when {
                    !state.loaded -> Box(Modifier.fillMaxSize())
                    !state.onboardingDone -> OnboardingRoute(onFinished = shell::finishOnboarding, onTrySimulator = shell::trySimulator)
                    else -> AppShell(state, requests, onMapFocus)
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
) {
    val focus by rememberUpdatedState(onMapFocus)
    val context = androidx.compose.ui.platform.LocalContext.current
    val pendingImports by context.app.graph.pendingImportUris.collectAsStateWithLifecycle()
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
            }
        }
    }
    // Bar on phones in portrait; rail whenever the window is wide (landscape phone, foldable, tablet),
    // so a short landscape window keeps its height for the reading.
    val windowWidthPx = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.width
    val wide = with(androidx.compose.ui.platform.LocalDensity.current) { windowWidthPx.toDp() } >= 600.dp
    val alarmDescription = alarmBadgeDescription(state.alarm)
    NavigationSuiteScaffold(
        layoutType = if (wide) NavigationSuiteType.NavigationRail else NavigationSuiteType.ShortNavigationBarCompact,
        navigationSuiteItems = {
            Tab.entries.forEach { tab ->
                val selected = navigator.tab == tab
                item(
                    selected = selected,
                    onClick = { navigator.selectTab(tab) },
                    icon = {
                        Icon(if (selected) tab.selectedIcon else tab.icon, contentDescription = null)
                    },
                    label = { Text(stringResource(tab.label)) },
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
        AppNavDisplay(navigator, connectFlow, onMapFocus = focus)
    }
    ConnectFlowHost(
        flow = connectFlow,
        onOpenAudioSetup = {
            connectFlow.close()
            navigator.navigateIn(Tab.SETTINGS, Route.AudioInputSetup)
        },
    )
}

@Composable
private fun AppNavDisplay(navigator: AppNavigator, connectFlow: ConnectFlow, onMapFocus: (MapFocus) -> Unit) {
    val nav = navigator
    val back: () -> Unit = { nav.back() }
    val tabSwitch: () -> ContentTransform = {
        fadeIn(tween(220, delayMillis = 60)) togetherWith fadeOut(tween(90))
    }
    val provider = appEntryProvider(nav, connectFlow, onMapFocus, back)
    val shown = rememberShownEntries(nav, provider)
    NavDisplay(
        entries = shown,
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
                LiveRoute(
                    onConnect = connectFlow::open,
                    onOpenDevice = { nav.navigateIn(Tab.SETTINGS, Route.Device) },
                    onNavigateTo = { f -> onMapFocus(f); nav.navigateIn(Tab.MAP, Route.Map) },
                    onOpenFind = { id -> nav.navigateIn(Tab.FINDS, Route.FindDetail(id)) },
                    onOpenRockWizard = { nav.navigate(Route.RockWizard) },
                )
            }
            entry<Route.Map> {
                MapRoute(
                    onOpenFind = { id -> nav.navigateIn(Tab.FINDS, Route.FindDetail(id)) },
                    onOpenOfflineMaps = { nav.navigate(Route.OfflineMaps) },
                    onOpenImport = { nav.navigate(Route.ImportHub) },
                )
            }
            entry<Route.Finds> {
                FindsRoute(
                    onOpenFind = { nav.navigate(Route.FindDetail(it)) },
                    onOpenRocks = { nav.navigateToRecords(Route.RockRanking) },
                    onOpenSessions = { nav.navigateToRecords(Route.Sessions) },
                    onOpenRockHelp = { nav.navigate(Route.RockHelp()) },
                )
            }
            entry<Route.Spectrum> {
                SpectrumRoute(snapshotId = null, onBack = null, onOpenSnapshots = { nav.navigate(Route.SpectrumList) })
            }
            entry<Route.Settings> {
                SettingsRoute(
                    destination = SettingsDestination.ROOT,
                    onNavigate = { nav.navigate(it.toRoute()) },
                    onBack = back,
                    onOpenOfflineMaps = { nav.navigate(Route.OfflineMaps) },
                    onOpenSessions = { nav.navigateToRecords(Route.Sessions) },
                )
            }

            // ---- records ---------------------------------------------------------------------------
            entry<Route.Sessions> {
                SessionsRoute(
                    onOpenSession = { nav.navigate(Route.SessionDetail(it)) },
                    onOpenFinds = { nav.navigateToRecords(Route.Finds) },
                    onOpenRocks = { nav.navigateToRecords(Route.RockRanking) },
                    onBack = back,
                )
            }
            entry<Route.SessionDetail> { key ->
                SessionDetailRoute(
                    key.sessionId, onBack = back, onOpenFind = { nav.navigate(Route.FindDetail(it)) },
                    onShowCommunityNearby = { lat, lon -> onMapFocus(MapFocus.Community(lat, lon)); nav.navigateIn(Tab.MAP, Route.Map) },
                )
            }
            entry<Route.FindDetail> { key ->
                FindDetailRoute(
                    findId = key.findId,
                    onBack = back,
                    onOpenSession = { nav.navigate(Route.SessionDetail(it)) },
                    onOpenSpectrum = { nav.navigate(Route.SpectrumSnapshot(it)) },
                    onNavigateTo = { lat, lon, name ->
                        onMapFocus(MapFocus.Target(lat, lon, name))
                        nav.navigateIn(Tab.MAP, Route.Map)
                    },
                    onShowCommunityNearby = { lat, lon -> onMapFocus(MapFocus.Community(lat, lon)); nav.navigateIn(Tab.MAP, Route.Map) },
                    onStartRockMeasurement = { nav.navigate(Route.FindRockMeasurement(key.findId)) },
                )
            }
            entry<Route.RockRanking> {
                RockRankingRoute(
                    onBack = back,
                    onOpenFind = { nav.navigate(Route.FindDetail(it)) },
                    onOpenFinds = { nav.navigateToRecords(Route.Finds) },
                    onOpenSessions = { nav.navigateToRecords(Route.Sessions) },
                )
            }
            entry<Route.RockWizard> {
                RockWizardRoute(
                    onClose = back,
                    onOpenHelp = { nav.navigate(Route.RockHelp(canStart = false)) },
                    onOpenFind = { nav.navigateIn(Tab.FINDS, Route.FindDetail(it)) },
                )
            }
            entry<Route.FindRockMeasurement> { key ->
                RockWizardRoute(
                    onClose = back,
                    onOpenHelp = { nav.navigate(Route.RockHelp(canStart = false)) },
                    onOpenFind = { nav.navigateIn(Tab.FINDS, Route.FindDetail(it)) },
                    findId = key.findId,
                )
            }
            entry<Route.RockHelp> { key ->
                RockHelpRoute(onBack = back, onStart = if (key.canStart) ({ nav.navigate(Route.RockWizard) }) else null)
            }
            entry<Route.SpectrumSnapshot> { key ->
                SpectrumRoute(snapshotId = key.snapshotId, onBack = back, onOpenSnapshots = { nav.navigate(Route.SpectrumList) })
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
                )
            }
            entry<Route.Device> {
                DeviceRoute(
                    onBack = back, onOpenDiagnostics = { nav.navigate(Route.Diagnostics) },
                    onOpenDetectorDetails = { nav.navigate(Route.DetectorDetails) },
                    onOpenDetectorGuide = { nav.navigate(Route.DetectorGuide) },
                )
            }
            entry<Route.Integrations> {
                app.fieldtick.ui.integrations.IntegrationsRoute(onBack = back)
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
                    onOpenDetectorGuide = { nav.navigate(Route.DetectorGuide) },
                )
            }
            entry<Route.DetectorDetails> { app.fieldtick.ui.detectorinfo.DetectorInfoRoute(onBack = back) }
            entry<Route.Debug> { DebugRoute(onBack = back) }
            entry<Route.DetectorGuide> {
                DetectorGuideRoute(onBack = back, onOpenConnectionSetup = connectFlow::open)
            }
            entry<Route.Permissions> { PermissionsRoute(onBack = back) }
            entry<Route.About> { AboutRoute(onBack = back, onOpenSafety = { nav.navigate(Route.Safety) }) }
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
                                nav.navigateIn(Tab.FINDS, Route.SessionDetail(target.sessionId))
                            OpenTarget.Map ->
                                nav.navigateIn(Tab.MAP, Route.Map)
                            is OpenTarget.Spectrum ->
                                nav.navigateIn(Tab.SPECTRUM, Route.SpectrumSnapshot(target.snapshotId))
                            OpenTarget.SpectrumList ->
                                nav.navigateIn(Tab.SPECTRUM, Route.SpectrumList)
                            is OpenTarget.Find ->
                                nav.navigateIn(Tab.FINDS, Route.FindDetail(target.findId))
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
        Tab.FINDS -> R.string.ft_tab_finds
        Tab.SPECTRUM -> R.string.ft_tab_spectrum
        Tab.SETTINGS -> R.string.ft_tab_settings
    }

private val Tab.icon: ImageVector
    get() = when (this) {
        Tab.LIVE -> Icons.Outlined.Sensors
        Tab.MAP -> Icons.Outlined.Map
        Tab.FINDS -> Icons.Outlined.Diamond
        Tab.SPECTRUM -> Icons.Outlined.Equalizer
        Tab.SETTINGS -> Icons.Outlined.Settings
    }

private val Tab.selectedIcon: ImageVector
    get() = when (this) {
        Tab.LIVE -> Icons.Rounded.Sensors
        Tab.MAP -> Icons.Rounded.Map
        Tab.FINDS -> Icons.Rounded.Diamond
        Tab.SPECTRUM -> Icons.Rounded.Equalizer
        Tab.SETTINGS -> Icons.Rounded.Settings
    }

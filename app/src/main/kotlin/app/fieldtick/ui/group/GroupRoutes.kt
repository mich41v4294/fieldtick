package app.fieldtick.ui.group

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import app.fieldtick.group.transport.nearby.NearbyPermissions
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.fieldtick.app
import app.fieldtick.groupui.model.GroupSettingsUi
import app.fieldtick.groupui.port.GroupSettingsPort
import app.fieldtick.groupui.ui.CreateGroupScreen
import app.fieldtick.groupui.ui.GroupDetailActions
import app.fieldtick.groupui.ui.GroupDetailScreen
import app.fieldtick.groupui.ui.GroupHomeScreen
import app.fieldtick.groupui.ui.GroupSettingsScreen
import app.fieldtick.groupui.ui.InviteScreen
import app.fieldtick.groupui.ui.JoinScreen
import app.fieldtick.groupui.ui.LeaderboardActions
import app.fieldtick.groupui.ui.LeaderboardScreen
import app.fieldtick.groupui.vm.LeaderboardViewModel
import app.fieldtick.model.coroutines.runCatchingCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.fieldtick.groupui.vm.CreateGroupViewModel
import app.fieldtick.groupui.vm.GroupDetailViewModel
import app.fieldtick.groupui.vm.GroupHomeViewModel
import app.fieldtick.groupui.vm.GroupSettingsViewModel
import app.fieldtick.groupui.vm.InviteViewModel
import app.fieldtick.groupui.vm.JoinViewModel
import app.fieldtick.prefs.UiPrefs
import app.fieldtick.prefs.UiPrefsStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Group settings persisted in the (not backed up) UI preferences; `group.*` descriptors in SettingsRegistry. */
class UiPrefsGroupSettings(private val store: UiPrefsStore) : GroupSettingsPort {
    override val settings: Flow<GroupSettingsUi> = store.prefs.map { it.toGroupSettings() }

    override suspend fun update(transform: (GroupSettingsUi) -> GroupSettingsUi) {
        store.update { p -> p.withGroupSettings(transform(p.toGroupSettings())) }
    }
}

internal fun UiPrefs.toGroupSettings() = GroupSettingsUi(
    displayName = groupDisplayName, colourArgb = groupColour, autoShareFinds = groupAutoShareFinds,
    shareAlarms = groupShareAlarms, notifyMemberAlarms = groupNotifyMemberAlarms, mirrorToWatch = groupMirrorToWatch,
    transportNearby = groupTransportNearby, transportLan = groupTransportLan, allowPublicSharing = groupAllowPublicSharing, fetchThumbnails = groupFetchThumbnails, developerMode = developerMode,
)

internal fun UiPrefs.withGroupSettings(s: GroupSettingsUi) = copy(
    groupDisplayName = s.displayName, groupColour = s.colourArgb, groupAutoShareFinds = s.autoShareFinds,
    groupShareAlarms = s.shareAlarms, groupNotifyMemberAlarms = s.notifyMemberAlarms, groupMirrorToWatch = s.mirrorToWatch,
    groupTransportNearby = s.transportNearby, groupTransportLan = s.transportLan, groupAllowPublicSharing = s.allowPublicSharing, groupFetchThumbnails = s.fetchThumbnails,
)

/** While a Group screen is visible the phone syncs the group's control log (how "outing started" reaches idle phones). */
@Composable
private fun ControlSync() {
    val graph = LocalContext.current.app.graph
    DisposableEffect(Unit) {
        val rt = runCatching { graph.groupRuntime }.getOrNull()
        runCatching { rt?.setControlSyncWanted(true) }
        onDispose { runCatching { rt?.setControlSyncWanted(false) } }
    }
}

/**
 * Asks for the Nearby permissions (Bluetooth, nearby Wi-Fi) just in time (explanation first) and restarts the
 * transports when they were granted; [onDone] runs either way (the LAN transport still works without them).
 */
@Composable
private fun rememberNearbyPermissionRequest(withNotifications: Boolean = false, withLocation: Boolean = false): (onDone: (restarted: Boolean) -> Unit) -> Unit {
    val context = LocalContext.current
    val graph = context.app.graph
    val gate = app.fieldtick.ui.permissions.rememberPermissionGate()
    return { onDone ->
        val features = buildList {
            add(app.fieldtick.ui.permissions.JitFeature.NEARBY)
            // In an outing, friends' finds and alarms arrive as notifications: offered once with the outing (never again after
            // a plain "no", like at survey start), so a phone that never ran a survey is not left silently without them.
            if (withNotifications && app.fieldtick.ui.permissions.PermissionLogic.status(
                    app.fieldtick.ui.permissions.JitFeature.NOTIFICATIONS, Build.VERSION.SDK_INT, app.fieldtick.ui.permissions.AndroidPermissionProbe(context),
                ) == app.fieldtick.ui.permissions.PermissionStatus.NOT_ASKED
            ) add(app.fieldtick.ui.permissions.JitFeature.NOTIFICATIONS)
            // G-3: friends see my position only with location; a simulator survey never asks for it, so starting or joining an
            // outing offers it once (explained first, like at survey start; never again after a plain "no").
            if (withLocation && app.fieldtick.ui.permissions.PermissionLogic.status(
                    app.fieldtick.ui.permissions.JitFeature.LOCATION, Build.VERSION.SDK_INT, app.fieldtick.ui.permissions.AndroidPermissionProbe(context),
                ) == app.fieldtick.ui.permissions.PermissionStatus.NOT_ASKED
            ) add(app.fieldtick.ui.permissions.JitFeature.LOCATION)
        }
        gate.ask(*features.toTypedArray()) { out ->
            // a restart re-attaches the engine (ending an open invite or join): onDone runs once it is attached again
            if (!out.has(app.fieldtick.ui.permissions.JitFeature.NEARBY)) onDone(false)
            else runCatching { graph.groupRuntime.restartTransports(onDone) }.onFailure { onDone(false) }
        }
    }
}

@Composable
fun GroupHomeRoute(
    onBack: () -> Unit, onCreate: () -> Unit, onJoin: () -> Unit, onOpenGroup: (String) -> Unit, onOpenSettings: () -> Unit,
    /** A past group's leaderboards, by the group's pseudonymous key. */
    onOpenGroupLeaderboard: (groupKey: String) -> Unit = {},
) {
    ControlSync()
    val g = LocalContext.current.app.graph
    val vm: GroupHomeViewModel = viewModel(factory = viewModelFactory { initializer { GroupHomeViewModel(g.groupUi) } })
    val state by vm.state.collectAsStateWithLifecycle()
    GroupHomeScreen(
        state, onBack, onCreate, onJoin, onOpenGroup, onOpenSettings,
        onOpenPast = onOpenGroupLeaderboard, onKeepFriendsData = vm::keepFriendsData, onDeleteFriendsData = vm::deleteFriendsData,
    )
}

@Composable
fun GroupCreateRoute(onBack: () -> Unit, onCreated: (String) -> Unit) {
    val g = LocalContext.current.app.graph
    val vm: CreateGroupViewModel = viewModel(factory = viewModelFactory { initializer { CreateGroupViewModel(g.groupUi, g.groupSettings) } })
    val state by vm.state.collectAsStateWithLifecycle()
    CreateGroupScreen(
        state, onBack, vm::setGroupName, vm::setDisplayName, vm::setColour, vm::create,
        onCreated = { id -> vm.consumeCreated(); onCreated(id) },
    )
}

@Composable
fun GroupDetailRoute(
    groupId: String,
    onBack: () -> Unit,
    onInvite: () -> Unit,
    onShowOnMap: (String?) -> Unit,
    onOpenSession: (Long) -> Unit,
    onOpenLeaderboard: (outingId: String?) -> Unit = {},
) {
    ControlSync()
    val g = LocalContext.current.app.graph
    val vm: GroupDetailViewModel = viewModel(key = "group-$groupId", factory = viewModelFactory { initializer { GroupDetailViewModel(g.groupUi, groupId) } })
    val state by vm.state.collectAsStateWithLifecycle()
    val gone by vm.gone.collectAsStateWithLifecycle()
    // A group left elsewhere closes its page, once the page has finished sliding in (see LocalAwaitPageShown).
    val awaitShown = app.fieldtick.ui.nav.LocalAwaitPageShown.current
    LaunchedEffect(gone) { if (gone) { awaitShown(); onBack() } }
    val askNearby = rememberNearbyPermissionRequest(withNotifications = true)
    val askForOuting = rememberNearbyPermissionRequest(withNotifications = true, withLocation = true)
    val surveying by g.engine.state.collectAsStateWithLifecycle()
    val observing by app.fieldtick.service.GroupPositionService.active.collectAsStateWithLifecycle()
    val context = LocalContext.current
    fun startObserver() { runCatching { app.fieldtick.service.GroupPositionService.start(context) } }
    val locationGate = app.fieldtick.ui.permissions.rememberPermissionGate()
    // "Share my position" needs location: explained first, asked only when the user turns it on.
    val onObserver: (Boolean) -> Unit = { on ->
        if (!on) runCatching { app.fieldtick.service.GroupPositionService.stop(context) }
        else locationGate.require(app.fieldtick.ui.permissions.JitFeature.LOCATION) { startObserver() }
    }
    // Sweep proposals of this group's running outing answered "Not now": a row that opens them on the map (the coverage controller
    // is the map's own, activity-scoped, so the list and its expanded state are the ones the map shows).
    val sweep = app.fieldtick.ui.map.coverageController()
    val declined = proposalsRowCount(state.detail?.outing, app.fieldtick.ui.map.DeclinedProposalsEntry.acceptable(sweep.ui))
    GroupDetailScreen(
        state = if (declined == (state.detail?.declinedProposals ?: 0)) state else state.copy(detail = state.detail?.copy(declinedProposals = declined)),
        actions = GroupDetailActions(
            onBack = onBack, onInvite = onInvite, onShowOnMap = onShowOnMap,
            onStartOuting = { name, link -> askForOuting { vm.startOuting(name, link) } }, onJoinOuting = { id, link -> askForOuting { vm.joinOuting(id, link) } }, onLeaveOuting = vm::leaveOuting,
            onOpenSession = onOpenSession, onSharing = vm::setSharing, onConfirmMember = vm::confirmMember, onObserver = onObserver, onRemoveMember = vm::removeMember,
            onPromote = vm::promote, onDemote = vm::demote, onHandOver = vm::handOver, onEndOutingForEveryone = vm::endOutingForEveryone,
            onLeaveGroup = vm::leaveGroup, onDissolve = vm::dissolve, onOpenLeaderboard = onOpenLeaderboard,
            onRetry = vm::retry, onDismissFailure = vm::dismissFailure,
            onAllowNearby = { askNearby {} },
            onOpenProposals = { sweep.openDeclined(); onShowOnMap(null) },
        ),
        messages = vm.messages,
        suggestedOutingName = defaultOutingName(context, System.currentTimeMillis()),
        sessionRunning = surveying.isRunning,
        observerActive = observing,
    )
}

/**
 * The name a new outing is offered with: "Outing · 27 Dec, 14:05" (the phone's 12/24-hour setting), so two outings on one day are
 * told apart (e2e round 2: both were "Dec 27, 2026"). No place name: that would need an online lookup, and nothing leaves the phone.
 */
internal fun defaultOutingName(context: android.content.Context, nowMs: Long): String {
    val locale = context.resources.configuration.locales[0] ?: java.util.Locale.getDefault()
    val skeleton = if (android.text.format.DateFormat.is24HourFormat(context)) "dMMMHHmm" else "dMMMhmma"
    val pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, skeleton)
    val time = java.time.format.DateTimeFormatter.ofPattern(pattern, locale)
        .format(java.time.Instant.ofEpochMilli(nowMs).atZone(java.time.ZoneId.systemDefault()))
    return context.getString(app.fieldtick.groupui.R.string.ft_grp_outing_default_name, time)
}

/**
 * The "Declined sweep proposals" row counts the map's declined proposals only for the outing this phone takes part in: the sweep
 * helper follows that outing, so another group's screen must not show them.
 */
internal fun proposalsRowCount(outing: app.fieldtick.groupui.model.OutingUi?, acceptable: Int): Int =
    if (outing != null && outing.joined && outing.phase == app.fieldtick.groupui.model.OutingPhase.ACTIVE) acceptable else 0

@Composable
fun GroupInviteRoute(groupId: String, onBack: () -> Unit) {
    ControlSync()
    // Showing the invite is the first time friends' phones must be found: explain and ask now.
    val askNearby = rememberNearbyPermissionRequest()
    // granting the permissions restarts the transports, which ends the invitation opened meanwhile: open a new one then
    var generation by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableIntStateOf(0) }
    LaunchedEffect(Unit) { askNearby { restarted -> if (restarted) generation++ } }
    val g = LocalContext.current.app.graph
    val vm: InviteViewModel = viewModel(key = "invite-$groupId-$generation", factory = viewModelFactory { initializer { InviteViewModel(g.groupUi, groupId) } })
    val state by vm.state.collectAsStateWithLifecycle()
    val nameFlow = androidx.compose.runtime.remember(g, groupId) { g.groupUi.group(groupId).map { it?.name.orEmpty() } }
    val name by nameFlow.collectAsStateWithLifecycle(initialValue = "")
    val history by vm.history.collectAsStateWithLifecycle()
    val canShareHistory by vm.canShareHistory.collectAsStateWithLifecycle()
    InviteScreen(state, name, onBack, vm::approve, vm::decline, onNewInvite = vm::renew, history = history, onHistory = vm::setHistory, canShareHistory = canShareHistory)
}

@Composable
fun GroupJoinRoute(onBack: () -> Unit, onOpenGroup: (String) -> Unit) {
    ControlSync()
    val askNearby = rememberNearbyPermissionRequest()
    val g = LocalContext.current.app.graph
    val vm: JoinViewModel = viewModel(factory = viewModelFactory { initializer { JoinViewModel(g.groupUi, g.groupSettings) } })
    val state by vm.state.collectAsStateWithLifecycle()
    JoinScreen(
        state, onBack, vm::setDisplayName, vm::setColour, vm::setCode, { code -> app.fieldtick.groupui.model.InviteQr.looksLikeInvite(code).also { ok -> if (ok) askNearby { vm.onScanned(code) } } }, { askNearby { vm.joinWithTypedCode() } },
        onRetry = vm::reset, onOpenGroup = onOpenGroup, onSearchAgain = vm::searchAgain,
    )
}

@Composable
fun GroupSettingsRoute(onBack: () -> Unit) {
    val onRequestNearbyPermission = rememberNearbyPermissionRequest()
    ControlSync()
    val g = LocalContext.current.app.graph
    val vm: GroupSettingsViewModel = viewModel(factory = viewModelFactory { initializer { GroupSettingsViewModel(g.groupSettings, g.groupUi) } })
    val state by vm.state.collectAsStateWithLifecycle()
    val manual by vm.manualResult.collectAsStateWithLifecycle()
    GroupSettingsScreen(
        state, onBack, vm::update, onRequestNearbyPermission = { onRequestNearbyPermission {} }, onManualConnect = vm::manualConnect, manualResult = manual,
        onClearPhotos = vm::clearPhotos, lanDiagnostics = { runCatching { g.groupRuntime.lan.diagnostics.snapshot() }.getOrDefault(emptyList()) },
    )
}

/** Outing and group leaderboards. Exports (CSV and image) contain shared finds only and go through the system share sheet. */
@Composable
fun GroupLeaderboardRoute(groupKey: String?, outingKey: String?, onBack: () -> Unit, onOpenFind: (Long) -> Unit, onOpenMap: () -> Unit) {
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val g = context.app.graph
    val vm: LeaderboardViewModel = viewModel(key = "lb-$groupKey-$outingKey", factory = viewModelFactory { initializer { LeaderboardViewModel(g.leaderboards, groupKey, outingKey) } })
    val state by vm.state.collectAsStateWithLifecycle()
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    fun share(kind: String) {
        val payload = vm.exportable() ?: return
        scope.launch {
            val ok = runCatchingCancellable {
                val intent = withContext(Dispatchers.IO) {
                    val files = g.data.files
                    val base = LeaderboardShare.safeName(LeaderboardShare.title(context, payload))
                    val (file, mime) = if (kind == "csv") {
                        LeaderboardShare.writeCsv(context, payload, files.newExportFile("$base.csv")) to "text/csv"
                    } else {
                        val bmp = LeaderboardShare.renderCard(context, payload)
                        try {
                            val f = files.newExportFile("$base.png")
                            f.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                            f to "image/png"
                        } finally { bmp.recycle() }
                    }
                    val uri = files.uriFor(file)
                    android.content.Intent(android.content.Intent.ACTION_SEND).setType(mime)
                        .putExtra(android.content.Intent.EXTRA_STREAM, uri)
                        .putExtra(android.content.Intent.EXTRA_SUBJECT, resources.getString(app.fieldtick.groupui.R.string.ft_grp_lb_share_subject, LeaderboardShare.title(context, payload)))
                        .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        .also { it.clipData = android.content.ClipData.newRawUri(file.name, uri) }
                }
                context.startActivity(app.fieldtick.ui.share.ShareChooser.create(context, intent))
            }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.isSuccess
            if (!ok) android.widget.Toast.makeText(context, app.fieldtick.groupui.R.string.ft_grp_lb_export_failed, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    LeaderboardScreen(
        state = state,
        actions = LeaderboardActions(
            onBack = onBack, onScope = vm::selectScope, onKind = vm::selectKind, onRange = vm::selectRange, onCustomRange = vm::setCustomRange,
            onIncludePrivate = vm::setIncludePrivate, onOpenOuting = vm::openOuting,
            onOpenFind = { uuid -> scope.launch { vm.localFindId(uuid)?.let(onOpenFind) ?: onOpenMap() } },
            onOpenMember = { onOpenMap() },
            onSave = vm::saveResults, onShareCsv = { share("csv") }, onShareImage = { share("png") },
        ),
        messages = vm.messages,
    )
}

package app.fieldtick.ui.group

import app.fieldtick.prefs.SharedPreferencesKeyValueStore
import app.fieldtick.prefs.PrefsFiles
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import app.fieldtick.data.FieldTickData
import app.fieldtick.data.group.AndroidGroupIdentityWiper
import app.fieldtick.data.group.GroupDataGuard
import app.fieldtick.data.group.GroupDirs
import app.fieldtick.data.group.GroupIdentityWiper
import app.fieldtick.data.group.createIdentityKeyHolder
import app.fieldtick.data.group.createGroupCrypto
import app.fieldtick.data.group.createGroupStore
import app.fieldtick.group.GroupClock
import app.fieldtick.group.GroupEngine
import app.fieldtick.group.GroupSettings
import app.fieldtick.group.GroupTransport
import app.fieldtick.group.OutingId
import app.fieldtick.group.PeerRef
import app.fieldtick.group.TransportId
import app.fieldtick.group.TransportStatus
import app.fieldtick.group.transport.lan.LanConfig
import app.fieldtick.group.transport.lan.LanTransport
import app.fieldtick.group.transport.lan.LanTransports
import app.fieldtick.group.transport.nearby.GmsNearbyBackend
import app.fieldtick.group.transport.nearby.GmsPlayServicesCheck
import app.fieldtick.group.transport.nearby.NearbyConnectionsTransport
import app.fieldtick.group.transport.nearby.NearbyPermissions
import app.fieldtick.groupui.model.TransportKind
import app.fieldtick.groupui.model.TransportProblem
import app.fieldtick.groupui.model.TransportStatusUi
import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.prefs.UiPrefs
import app.fieldtick.prefs.UiPrefsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import java.io.File

/**
 * Builds and runs group mode in the app process: the real [GroupEngine] (Room store, Keystore identity), both
 * transports, and the lifecycle that attaches them only while there is something to do (design 3.6):
 * an outing this phone takes part in, or the Group screen open ("control sync"). Without either, no radio is used.
 *
 * The engine is attached in the app scope (not inside the service) so it works the same with or without a running
 * survey; the survey's foreground service is what keeps the process alive during an outing.
 */
class GroupRuntime(
    private val context: Context,
    private val scope: CoroutineScope,
    private val data: () -> FieldTickData,
    private val prefs: UiPrefsStore,
    /** The id of the survey session that is recording now, or null. */
    private val currentSessionId: Flow<Long?>,
    /** Photo copies for the finds [sendUnsentFinds] sends (null: without photos). */
    private val photos: () -> GroupPhotoSender? = { null },
) {
    private val debuggable = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

    /** One identity holder for the engine and the start-up check, so a wipe also drops the cached keys. */
    private val identityHolder by lazy { createIdentityKeyHolder(context) }

    /** Opened once the start-up check ([checkGroupDataOnStart]) has looked at the identity; see [IdentityGate]. */
    private val startChecked = IdentityGate()

    private val store by lazy { createGroupStore(context, data().database) }

    val engine: GroupEngine by lazy {
        // Any identity access (the engine's first load, a create or join from the UI) is held back until the start-up check has
        // run: the check decides on "is there an identity?" and must see the state before anything creates one (GROUP_MODE.md 2.6).
        // On the main thread it never waits (GroupNotReadyException, shown as "Try again"); elsewhere it waits, bounded.
        val crypto = createGroupCrypto(context, identityHolder, startChecked::beforeIdentity)
        GroupEngine(store, crypto).also { e ->
            e.findKeeper = GroupFindKeeper { data().finds }
        }
    }

    /** The debug peers file the LAN transport polls (debuggable builds only): `host:port` per line. */
    val debugPeersFile: File? = if (debuggable) File(context.filesDir, LanConfig.DEBUG_PEERS_FILE_NAME) else null

    val lan: LanTransport by lazy {
        LanTransports.create(
            context,
            LanConfig(fixedPort = if (debuggable) LanConfig.DEBUG_PORT else 0, debugPeersFile = debugPeersFile),
        )
    }

    val nearby: NearbyConnectionsTransport by lazy {
        NearbyConnectionsTransport(
            backend = GmsNearbyBackend(context),
            playServices = GmsPlayServicesCheck(context),
            missingPermissions = {
                NearbyPermissions.missing(Build.VERSION.SDK_INT) { ContextCompat.checkSelfPermission(context, it) == android.content.pm.PackageManager.PERMISSION_GRANTED }
            },
        )
    }

    private val screens = MutableStateFlow(0)
    private val restartTick = MutableStateFlow(0)
    private var started = false

    /** Call with true when a Group screen becomes visible and false when it goes away (counted). */
    fun setControlSyncWanted(wanted: Boolean) {
        screens.value = (screens.value + if (wanted) 1 else -1).coerceAtLeast(0)
        engine.setControlSyncWanted(screens.value > 0)
    }

    /** True while the engine is attached (it drops feed calls before that: see [sendUnsentFinds]). */
    private val attached = MutableStateFlow(false)

    /** The restart tick the engine was last attached with (see [restartTransports]). */
    private val attachedTick = MutableStateFlow(-1)

    /**
     * Starts the transports again after the Nearby permissions were granted, then runs [then] (on the main thread) once
     * the engine is attached again; `restarted` says whether it was re-attached. A restart re-attaches the engine,
     * which ends an open invite or join attempt, so it only happens when Nearby is actually waiting for permissions
     * (opening the invite screen with the permissions already granted used to void the invitation at once).
     */
    fun restartTransports(then: (restarted: Boolean) -> Unit = {}) {
        if (nearby.status.value !is TransportStatus.PermissionsMissing) { then(false); return }
        val want = restartTick.updateAndGet { it + 1 }
        scope.launch(Dispatchers.Main) {
            withTimeoutOrNull(RESTART_WAIT_MS) { attachedTick.first { it >= want } }
            then(true)
        }
    }

    /** Dials `host:port` on the LAN transport (developer options and the two-emulator test). */
    suspend fun manualConnect(host: String, port: Int): Boolean = runCatching {
        lan.connect(PeerRef(TransportId.LAN, "$host:$port")); true
    }.getOrDefault(false)

    /** What the transports report, in the UI's terms. */
    val transportStatus: Flow<List<TransportStatusUi>> by lazy {
        combine(engine.transports, prefs.prefs.map { it.groupTransportNearby to it.groupTransportLan }.distinctUntilChanged()) { st, (nearbyOn, lanOn) ->
            listOf(
                TransportStatusUi(TransportKind.NEARBY, transportProblem(st[TransportId.NEARBY], nearbyOn)),
                TransportStatusUi(TransportKind.LAN, transportProblem(st[TransportId.LAN], lanOn)),
            )
        }
    }

    fun start() {
        if (started) return
        started = true
        scope.launch(Dispatchers.IO) {
            try {
                runCatchingCancellable { checkGroupDataOnStart() }.onFailure { Log.w(TAG, "group data check failed", it) }
            } finally {
                startChecked.open()
            }
            // Loads the stored groups so an outing that was running before a restart is seen below.
            runCatchingCancellable { engine.compact(OutingId("0".repeat(32))) }
            launch { syncSettings() }
            launch { linkSessions() }
            launch { lifecycle() }
            launch { archiveEndedOutings() }
            if (debuggable) launch { logLinkFailures() }
        }
    }

    /** Debuggable builds only: the engine's link failure reasons go to logcat (tag `FtGroupLink`) for device tests. */
    private suspend fun logLinkFailures() {
        var seen = emptyList<String>()
        while (true) {
            val now = engine.linkLog.toList()
            now.filter { it !in seen }.forEach { Log.i("FtGroupLink", it) }
            seen = now
            kotlinx.coroutines.delay(2_000)
        }
    }

    /** Saves the non-secret results of every outing that ended into the (backed-up) archive table. */
    private suspend fun archiveEndedOutings() {
        runCatchingCancellable {
            val d = data()
            val store = createGroupStore(context, d.database)
            val builder = GroupArchiveBuilder(engine, coverageOf = { id -> runCatchingCancellable { store.coverage(id, app.fieldtick.model.coverage.CoverageGrid.GRID_ID) }.getOrDefault(emptyMap()) }, viewerFinds = { emptyList() })
            OutingArchiveKeeper(engine, builder, d.outingArchives).run()
        }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; Log.w(TAG, "outing archive failed", it) }
    }

    /**
     * Group data without the identity that wrote it (a database carried over by a device transfer or an old adb backup) is purged;
     * an identity without group data (a cleared database) is deleted. Runs before the identity is loaded (asserted).
     */
    private suspend fun checkGroupDataOnStart() {
        val dirs = GroupDirs(context)
        val wiper = GroupIdentityWiper { identityHolder.wipe(); AndroidGroupIdentityWiper(dirs).wipeIdentity() }
        val result = GroupDataGuard.checkOnStart(
            groupDataExists = { store.groups().isNotEmpty() || store.hasFriendData() },
            identity = { GroupDataGuard.androidIdentityPresence(dirs) },
            identityLoaded = { identityHolder.loaded },
            purgeGroupData = { purgeGroupData(dirs) },
            wiper = wiper,
        )
        if (result != GroupDataGuard.StartCheck.NOTHING) Log.i(TAG, "group data check: $result")
        // After a restore (or a cleared database) the app's group preferences name outings and plans that no longer exist.
        // The answers about past groups stay: they label leaderboards that came back with the backup.
        if (!store.groups().any() && !store.hasFriendData()) for (name in GROUP_PREFS - PrefsFiles.GROUP_PAST.name) runCatching { context.deleteSharedPreferences(name) }
    }

    /** Everything of group mode on this phone: tables, friends' cells, group files and the app's group preferences. */
    private suspend fun purgeGroupData(dirs: GroupDirs) {
        store.wipeAll()
        GroupDataGuard.purgeLiveDatabase(data().database.openHelper.writableDatabase)
        dirs.deleteAll()
        for (name in GROUP_PREFS) runCatching { context.deleteSharedPreferences(name) }
    }

    /**
     * "Delete friends' data from this group": the results of its outings are saved first (running ones as they are now, so the
     * leaderboards stay), then the group's data goes; friends' finds in the saved results lose their positions.
     */
    suspend fun deleteGroupData(group: app.fieldtick.group.GroupId) {
        val d = data()
        val s = engine.groups.value.firstOrNull { it.group.id == group }
        val builder = GroupArchiveBuilder(engine, coverageOf = { id -> runCatchingCancellable { store.coverage(id, app.fieldtick.model.coverage.CoverageGrid.GRID_ID) }.getOrDefault(emptyMap()) }, viewerFinds = { emptyList() })
        // Members of this group who are in no other group of this phone: their ids must not outlive the group's data.
        val elsewhere = engine.groups.value.filter { it.group.id != group }.flatMap { o -> o.members.map { it.id.hex } }.toSet()
        val onlyHere = s?.members?.map { it.id.hex }?.filter { it !in elsewhere }.orEmpty()
        GroupDataDeletion.run(
            group = group,
            // every running outing (a split group runs two at once), not only the one this phone takes part in
            outings = s?.let { it.pastOutings + (it.runningOutings + listOfNotNull(it.activeOuting)).distinctBy { o -> o.id } }.orEmpty(),
            hasArchive = { o -> d.outingArchives.get(app.fieldtick.model.board.ArchiveKeys.outing(o.id.hex)) != null },
            build = { o -> s?.let { builder.build(it, o, withViewer = false) } },
            archivesOfGroup = { key -> d.outingArchives.all().filter { it.groupKey == key } },
            save = { d.outingArchives.save(it) },
            unlinkAreas = { d.coverage.unlinkGroupProposers(onlyHere) },
            deleteEngineData = { engine.deleteGroupData(group) },
            forgetPrefs = { forgetGroupPrefs(s) },
        )
    }

    /** The deleted group's outings and finds in the app's group preferences ("already notified", "already offered"). */
    private fun forgetGroupPrefs(s: app.fieldtick.group.GroupSummary?) {
        s ?: return
        val outings = (s.pastOutings + s.runningOutings + listOfNotNull(s.activeOuting)).map { it.id.hex }.toSet()
        runCatching {
            val notified = SharedPreferencesKeyValueStore.open(context, PrefsFiles.GROUP_FIND_NOTIFIED)
            val seenKeys = notified.all().keys
            notified.edit { for (k in seenKeys) if (k in outings) remove(k) }
            val offers = SharedPreferencesKeyValueStore.open(context, PrefsFiles.GROUP_OUTING_OFFERS)
            offers.edit {
                for (key in listOf("offered", "shown")) if (offers.contains(key)) putStringSet(key, offers.getStringSet(key).filterNot { it in outings }.toSet())
            }
        }
    }

    /** The group is still in the database (read directly, so it is known before the engine has loaded). */
    suspend fun stored(group: app.fieldtick.group.GroupId): Boolean = store.groups().any { it.id == group }

    /** Groups with saved leaderboards: pseudonymous key to group name. */
    val archivedGroups: Flow<Map<String, String>> = kotlinx.coroutines.flow.flow {
        emitAll(data().outingArchives.observeAll().map { list -> list.associate { it.groupKey to it.groupName } })
    }

    private suspend fun syncSettings(): Unit = kotlinx.coroutines.coroutineScope {
        // The name is written through on every keystroke in Group settings; each profile change is a signed event that every
        // friend's phone keeps, so only the name the user settled on is published (cleaned like the create and join screens do).
        launch {
            prefs.prefs.map { app.fieldtick.groupui.model.GroupFormat.cleanName(it.groupDisplayName) to it.groupColour }
                .distinctUntilChanged().debounce(PROFILE_SETTLE_MS)
                .collect { (name, colour) ->
                    if (name.isNotBlank() && engine.profile.value.let { it.name != name || it.colourArgb != colour }) {
                        runCatchingCancellable { engine.setProfile(name, colour) }
                    }
                }
        }
        prefs.prefs.distinctUntilChanged().collect { p ->
            engine.updateSettings(GroupSettings(autoShareFinds = p.groupAutoShareFinds, shareAlarms = p.groupShareAlarms, fetchThumbnails = p.groupFetchThumbnails))
            runCatchingCancellable { engine.setAllowsPublicSharing(p.groupAllowPublicSharing) }
        }
    }

    /** A survey that runs during an outing becomes the outing's session of this phone (Records shows it with a Group chip). */
    private suspend fun linkSessions() {
        combine(engine.activeOuting, currentSessionId) { o, id -> o?.takeIf { it.participating }?.id?.hex to id }
            .distinctUntilChanged()
            .collect { (outing, sessionId) ->
                if (outing == null || sessionId == null) return@collect
                runCatchingCancellable {
                    val d = data()
                    d.sessions.getSession(sessionId)?.let { d.sessions.linkGroupOuting(it.uuid, outing) }
                }
                // waits for the engine to attach: on its own, so linking the next session is not held up
                scope.launch(Dispatchers.IO) { runCatchingCancellable { sendUnsentFinds(sessionId) }.onFailure { Log.w(TAG, "unsent finds check failed", it) } }
            }
    }

    /**
     * The first send of a new find is held back for a few seconds (GroupFeedSink.onFind); a process death in that window
     * would lose it. So when the outing's session is (re)linked, e.g. after a restart, every Group find of the session made
     * during the outing and older than the hold goes to the engine, which skips the ones it shared already and does
     * nothing with automatic sharing off.
     */
    private suspend fun sendUnsentFinds(sessionId: Long) {
        val o = engine.activeOuting.value?.takeIf { it.participating } ?: return
        // after a restart the session is linked as soon as the stored outing loads, which can be before the engine is attached
        withTimeoutOrNull(ATTACH_WAIT_MS) { attached.first { it } } ?: return
        val now = System.currentTimeMillis()
        val rows = data().finds.observeSessionFinds(sessionId).first().map { it.find }
        for (row in GroupFeedSink.unsentCandidates(rows, o.startMs, now)) engine.onFind(GroupFeedSink.snapshot(row, photos()))
    }

    private suspend fun lifecycle() {
        data class Plan(val wanted: Boolean, val nearby: Boolean, val lan: Boolean, val tick: Int)
        val plan: Flow<Plan> = combine(
            screens, engine.activeOuting.map { it?.participating == true }.distinctUntilChanged(),
            prefs.prefs.map { it.groupTransportNearby to it.groupTransportLan }.distinctUntilChanged(), restartTick,
        ) { n, inOuting, t, tick -> Plan(n > 0 || inOuting, t.first, t.second, tick) }.distinctUntilChanged()
        // Going from one Group screen to the next (detail -> invite) briefly counts no screen at all: without the grace
        // period that gap detached the engine and closed the invitation the new screen had just opened.
        @OptIn(kotlinx.coroutines.FlowPreview::class)
        val settled = plan.debounce { if (it.wanted) 0L else UNWANTED_GRACE_MS }.distinctUntilChanged()
        settled.collectLatest { p ->
            engine.detach()
            if (!p.wanted) return@collectLatest
            val transports = buildList<GroupTransport> { if (p.lan) add(lan); if (p.nearby) add(nearby) }
            val s = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                engine.attach(s, transports, GroupClock { System.currentTimeMillis() })
                attachedTick.value = p.tick
                attached.value = true
                kotlinx.coroutines.awaitCancellation()
            } finally {
                attached.value = false
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { engine.detach() }
                s.cancel()
            }
        }
    }

    private companion object {
        const val TAG = "GroupRuntime"
        const val UNWANTED_GRACE_MS = 3_000L
        const val RESTART_WAIT_MS = 5_000L
        /** How long the unsent-finds check waits for the engine to attach. */
        const val ATTACH_WAIT_MS = 60_000L
        /** How long the display name must stay unchanged before it is published to the groups. */
        const val PROFILE_SETTLE_MS = 1_500L

        /** App preferences that hold group data (outing, find and plan ids): purged with the group data. */
        val GROUP_PREFS = listOf(PrefsFiles.GROUP_FIND_NOTIFIED, PrefsFiles.GROUP_OUTING_OFFERS, PrefsFiles.SWEEP_PROPOSALS, PrefsFiles.GROUP_PAST).map { it.name }
    }
}

/**
 * What a transport's status means for the user. Every reason the transports report is told: a radio switched off, no network or a
 * network that keeps phones apart used to show as "no problem", so the screens said "nobody in range" without saying why.
 */
internal fun transportProblem(s: TransportStatus?, enabled: Boolean): TransportProblem = when {
    !enabled -> TransportProblem.OFF_IN_SETTINGS
    s is TransportStatus.PermissionsMissing -> TransportProblem.NEEDS_PERMISSION
    s is TransportStatus.Unavailable -> when (s.reason) {
        TransportStatus.Unavailable.Reason.PLAY_SERVICES_MISSING, TransportStatus.Unavailable.Reason.NEARBY_API_UNAVAILABLE,
        TransportStatus.Unavailable.Reason.NOT_IMPLEMENTED, TransportStatus.Unavailable.Reason.FAILED -> TransportProblem.NOT_AVAILABLE
        TransportStatus.Unavailable.Reason.BLUETOOTH_OFF, TransportStatus.Unavailable.Reason.LOCATION_OFF, TransportStatus.Unavailable.Reason.WIFI_OFF -> TransportProblem.RADIO_OFF
        TransportStatus.Unavailable.Reason.NO_NETWORK -> TransportProblem.NO_NETWORK
        TransportStatus.Unavailable.Reason.CLIENT_ISOLATION_SUSPECTED -> TransportProblem.ISOLATED
    }
    else -> TransportProblem.NONE
}

/**
 * The order of "Delete friends' data" (privacy): friends' exact find positions leave the saved results BEFORE the group's data is
 * deleted, so a crash at any step never leaves positions behind with nothing to retry (the group, and with it the Past groups entry
 * that would offer Delete again, is gone after the engine delete). Every step before the engine delete is idempotent.
 */
internal object GroupDataDeletion {
    suspend fun run(
        group: app.fieldtick.group.GroupId,
        outings: List<app.fieldtick.group.Outing>,
        hasArchive: suspend (app.fieldtick.group.Outing) -> Boolean,
        build: suspend (app.fieldtick.group.Outing) -> app.fieldtick.model.board.OutingArchive?,
        archivesOfGroup: suspend (String) -> List<app.fieldtick.model.board.OutingArchive>,
        save: suspend (app.fieldtick.model.board.OutingArchive) -> Unit,
        deleteEngineData: suspend () -> Unit,
        forgetPrefs: () -> Unit = {},
        /** Saved areas adopted from plans of the group's members lose the proposer's id (needs the roster, so before the delete). */
        unlinkAreas: suspend () -> Unit = {},
    ) {
        // 1. results of outings without a saved summary (running ones as they are now), already without friends' positions
        for (o in outings) {
            if (o.state == app.fieldtick.group.OutingState.ENDED && hasArchive(o)) continue
            runCatching { build(o)?.let { save(GroupDataGuard.dropFriendsPositions(it)) } }
        }
        // 2. every saved summary of the group loses friends' positions
        val key = app.fieldtick.model.board.ArchiveKeys.group(group.hex)
        for (a in archivesOfGroup(key)) save(GroupDataGuard.dropFriendsPositions(a))
        // 3. saved areas no longer name a friend as the proposer of their plan
        unlinkAreas()
        // 4. only now the group's data itself
        deleteEngineData()
        forgetPrefs()
    }
}

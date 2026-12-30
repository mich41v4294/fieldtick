package app.fieldtick.ui.group

import app.fieldtick.group.Group
import app.fieldtick.group.GroupAlarm
import app.fieldtick.group.GroupFind
import app.fieldtick.group.GroupFindId
import app.fieldtick.group.GroupId
import app.fieldtick.group.GroupRepository
import app.fieldtick.group.InviteSession
import app.fieldtick.group.InviteState
import app.fieldtick.group.JoinFailure as CoreJoinFailure
import app.fieldtick.group.JoinSession
import app.fieldtick.group.JoinState
import app.fieldtick.group.Member
import app.fieldtick.group.MemberId
import app.fieldtick.group.MemberState
import app.fieldtick.group.Outing
import app.fieldtick.group.OutingId
import app.fieldtick.group.OutingState
import app.fieldtick.group.Presence
import app.fieldtick.group.Role
import app.fieldtick.group.SharingState
import app.fieldtick.group.SyncStatus
import app.fieldtick.groupui.model.GroupAvailability
import app.fieldtick.groupui.model.GroupDetailUi
import app.fieldtick.groupui.model.GroupFormat
import app.fieldtick.groupui.model.GroupStripUi
import app.fieldtick.groupui.model.GroupSummaryUi
import app.fieldtick.groupui.model.InviteFailure
import app.fieldtick.groupui.model.InviteUiState
import app.fieldtick.groupui.model.JoinFailure
import app.fieldtick.groupui.model.JoinUiState
import app.fieldtick.groupui.model.MemberStanding
import app.fieldtick.groupui.model.MemberSync
import app.fieldtick.groupui.model.MemberUi
import app.fieldtick.groupui.model.OutingPhase
import app.fieldtick.groupui.model.OutingUi
import app.fieldtick.groupui.model.PastGroupUi
import app.fieldtick.groupui.model.PastReason
import app.fieldtick.model.board.ArchiveKeys
import app.fieldtick.groupui.model.SyncUi
import app.fieldtick.groupui.model.TransportStatusUi
import app.fieldtick.groupui.port.GroupActionResult
import app.fieldtick.groupui.port.GroupUiRepository
import app.fieldtick.groupui.port.InviteHandle
import app.fieldtick.groupui.port.JoinHandle
import app.fieldtick.map.GeoMath
import app.fieldtick.map.GroupMapAlarm
import app.fieldtick.map.GroupMapFind
import app.fieldtick.map.GroupMapMember
import app.fieldtick.map.GroupMapState
import app.fieldtick.map.LatLon
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Adapts `:core:group`'s [GroupRepository] to the plain models of the group screens ([GroupUiRepository]) and to the
 * map's [GroupMapState]. All mapping is here so the UI module has no crypto/transport dependency.
 *
 * @param transports what the transports report (Nearby needs Play services, LAN needs a network)
 * @param currentSessionUuid the uuid of the survey session running now, or null; linked to an outing when asked
 * @param nowMs wall clock, injectable for tests
 */
class CoreGroupUiRepository(
    private val core: GroupRepository,
    private val scope: CoroutineScope,
    override val transports: Flow<List<TransportStatusUi>>,
    private val currentSessionUuid: suspend () -> String? = { null },
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val maxMembers: Int = 8,
    private val dial: suspend (String, Int) -> Boolean = { _, _ -> false },
    private val blobs: GroupBlobApi = NoGroupBlobs,
    /** After a group was left or dissolved on this phone: wipe group data kept outside the group store (declined sweep proposals). */
    private val onGroupGone: () -> Unit = {},
    /** My local survey session (Records id) of each outing, by outing id (hex): "Open my survey record" on the outing card. */
    private val outingSessions: Flow<Map<String, Long>> = flowOf(emptyMap()),
    /** The answers to "Delete friends' data from this group?" (persisted by the app). */
    private val past: PastGroupRecords = InMemoryPastGroupRecords(),
    /** Deletes the group's local data (the app saves the outing results first; `GroupEngine.deleteGroupData`). */
    private val deleteGroupData: suspend (GroupId) -> Unit = {},
    /** The group row is still in the store (read from the database, so it is known before the engine has loaded). */
    private val stored: suspend (GroupId) -> Boolean = { true },
    /** Groups that have saved leaderboards (pseudonymous key to name), so a past group whose data was deleted stays listed. */
    private val archivedGroups: Flow<Map<String, String>> = flowOf(emptyMap()),
    private val pendingPollMs: Long = 15_000,
    /** Attempts (every [INVITE_RETRY_MS]) to open an invitation while group mode is still starting. */
    private val inviteStartTries: Int = 40,
    /** Where the actions run: they sign with the Keystore identity, which must not happen on the main thread. */
    private val actionDispatcher: kotlinx.coroutines.CoroutineDispatcher = kotlinx.coroutines.Dispatchers.Default,
) : GroupUiRepository {
    override val photoCacheBytes: Flow<Long> get() = blobs.cacheBytes
    override suspend fun clearPhotoCache() = blobs.clearCache()

    override val availability: StateFlow<GroupAvailability> = MutableStateFlow(GroupAvailability.READY)

    /**
     * A group this phone still belongs to. The engine keeps a group it left (and a dissolved one) as local data (Records,
     * leaderboards); the group screens must not offer it as a working group with "Start an outing" and "Invite".
     */
    /**
     * My own member record must be there and active: after a process start the engine cannot read the roster of a group whose keys
     * it dropped (my leave was handed on, or I was removed), so my record is missing and `left` is not set (cross-area, core); such
     * a group came back as a working group with only the organizer in it (GroupFlowsR2Test).
     */
    private fun stillMember(s: app.fieldtick.group.GroupSummary): Boolean =
        // core's own "I am an active member of a working group" (round 2), and my record in the roster at hand (the detail screen
        // passes the freshest roster) must agree
        s.active && !s.group.dissolved && s.members.firstOrNull { it.id == s.group.me }?.state == MemberState.ACTIVE

    init {
        scope.launch { runPendingDeletes() }
        scope.launch { watchGroupsEnding() }
    }

    private fun reasonOf(s: app.fieldtick.group.GroupSummary): PastReason = when {
        s.group.dissolved -> PastReason.DISSOLVED
        s.members.firstOrNull { it.id == s.group.me }?.state == MemberState.REVOKED -> PastReason.REMOVED
        // my record could not be read back (see [stillMember]): the reason is the one remembered with the answer, if any
        s.members.none { it.id == s.group.me } && !s.leaving -> PastReason.UNKNOWN
        else -> PastReason.LEFT
    }

    override val pastGroups: Flow<List<PastGroupUi>> = combine(core.groups, past.records, archivedGroups) { gs, recs, archived ->
        val present = gs.filter { !stillMember(it) }.map { s ->
            val key = ArchiveKeys.group(s.group.id.hex)
            val reason = reasonOf(s).let { r -> if (r == PastReason.UNKNOWN) recs[key]?.reason ?: r else r }
            // An answer given for an earlier end of this group (I left or was removed, then was invited back, also with a new
            // identity after deleting the data) does not answer this one: ask again (e2e round 2, GroupFlowsR2Test).
            val rec = recs[key]?.takeIf { it.reason == reason }
            PastGroupUi(
                id = s.group.id.hex, groupKey = key, name = s.group.name, reason = reason, friendsData = true,
                // Asked on the device that left or dissolved before the action; a group that ended without my doing asks here.
                decisionPending = rec == null && reason != PastReason.LEFT,
                deletePending = rec?.decision == PastDecision.DELETE,
            )
        }
        val presentKeys = gs.map { ArchiveKeys.group(it.group.id.hex) }.toSet()
        // Deleted here: only the leaderboards are left (only groups this phone deleted itself, so a group whose engine has not
        // loaded yet right after a start is never shown as past).
        val deleted = recs.values.filter { it.decision == PastDecision.DELETED && it.groupKey !in presentKeys && it.groupKey in archived }.map { r ->
            PastGroupUi(null, r.groupKey, archived[r.groupKey] ?: r.name, r.reason, friendsData = false)
        }
        (present + deleted).sortedBy { it.name.lowercase() }
    }

    override suspend fun deleteFriendsData(groupId: String): GroupActionResult = guarded {
        val s = core.groups.value.firstOrNull { it.group.id.hex == groupId }
        past.put(PastGroupRecord(ArchiveKeys.group(groupId), groupId, s?.group?.name.orEmpty(), s?.let(::reasonOf) ?: PastReason.UNKNOWN, PastDecision.DELETE))
        GroupActionResult.Done()
    }

    override suspend fun keepFriendsData(groupId: String) {
        val s = core.groups.value.firstOrNull { it.group.id.hex == groupId }
        past.put(PastGroupRecord(ArchiveKeys.group(groupId), groupId, s?.group?.name.orEmpty(), s?.let(::reasonOf) ?: PastReason.UNKNOWN, PastDecision.KEEP))
    }

    /**
     * Runs the "Delete" answers. A group is deleted only once it is no longer a working group and my leave has been handed on
     * (deleting at once would drop the `MemberLeft` before any friend has it: a ghost member and no rekey).
     */
    private suspend fun runPendingDeletes() {
        past.records.collectLatest { recs ->
            while (true) {
                val pending = recs.values.filter { it.decision == PastDecision.DELETE }
                if (pending.isEmpty()) break
                for (r in pending) tryDelete(r)
                kotlinx.coroutines.delay(pendingPollMs)
            }
        }
    }

    private suspend fun tryDelete(r: PastGroupRecord) {
        try {
            val gid = r.groupHex?.let { runCatching { GroupId(it) }.getOrNull() }
            if (gid == null || !stored(gid)) { past.put(r.copy(decision = PastDecision.DELETED)); return }
            val s = core.groups.value.firstOrNull { it.group.id == gid } ?: return // the engine has not loaded it yet
            // `leaving`: my leave (or dissolve) has not reached a friend yet; the engine keeps the event, keys and a link until then
            if (stillMember(s) || s.leaving) return
            // a "Delete" given for an earlier end of the group (left, invited back, now removed or dissolved) is not an answer
            // for this end: the banner asks again instead of deleting unasked
            if (reasonOf(s).let { it != PastReason.UNKNOWN && it != r.reason }) return
            deleteGroupData(gid)
            // (no onGroupGone here: it already ran when the group stopped being a working group, and it clears the declined
            // proposals of every group, so running it again would also drop those of a group I am still in)
            past.put(r.copy(name = s.group.name, decision = PastDecision.DELETED))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // tried again on the next round
        }
    }

    /**
     * A group that stops being a working group without a local leave (dissolved by the organizer, or I was removed) takes the
     * group data kept outside the store with it (declined sweep proposals), like a local leave does. Only a change seen while
     * the app runs counts: the wipe clears the declined proposals of every group, so a group that was already past at start
     * must not clear those of a group I am still in on every start (the declined details expire within a day anyway).
     */
    private suspend fun watchGroupsEnding() {
        val working = HashMap<GroupId, Boolean>()
        core.groups.collect { gs ->
            for (s in gs) {
                val now = stillMember(s)
                val before = working.put(s.group.id, now)
                if (!now && before == true) runCatching { onGroupGone() }
                // Invited back after a leave: the answer to that leave ("Keep" / "Delete friends' data") must not stand for the next
                // end of the group. Kept, a later removal or dissolve showed no banner and a "Delete" deleted the data unasked.
                // On the change past -> working, and when a group is first seen as working (after a restart the group may be new
                // to this phone: its data was deleted, or the identity was reset); never while it stays working: right after a
                // leave the answer is recorded before the engine reports the group as left.
                if (now && before != true) runCatching { past.forget(ArchiveKeys.group(s.group.id.hex)) }
            }
        }
    }

    override val groups: Flow<List<GroupSummaryUi>> = combine(core.groups, core.syncStatus) { gs, sync ->
        gs.filter(::stillMember).map { s ->
            // a split group runs two outings at once: the list names both (mine first)
            val running = (listOfNotNull(s.activeOuting) + s.runningOutings).distinctBy { it.id }
            GroupSummaryUi(s.group.id.hex, s.group.name, s.memberCount, running.takeIf { it.isNotEmpty() }?.joinToString(", ") { it.name }, reachable(sync, s.members, s.group.me, s.group.id))
        }
    }

    override fun group(id: String): Flow<GroupDetailUi?> {
        val gid = runCatching { GroupId(id) }.getOrNull() ?: return flowOf(null)
        return combine(
            core.groups, core.members(gid), core.syncStatus, core.presence, core.activeOuting,
        ) { groups, members, sync, presence, active -> Inputs(groups.firstOrNull { it.group.id == gid }, members, sync, presence, active) }
            .combine(core.sharing) { i, sharing -> i to sharing }
            .combine(core.rekeyNeeded(gid)) { (i, sharing), rekey -> detail(i, sharing, rekey) }
            .combine(core.suspectMembers(gid)) { d, sus -> d?.copy(suspects = d.members.filter { m -> sus.any { it.hex == m.id } }) }
            .combine(transports) { d, t -> d?.copy(sync = d.sync.copy(transports = t)) }
            .combine(outingSessions) { d, sessions -> d?.copy(outing = d.outing?.let { o -> o.copy(localSessionId = sessions[o.id]) }) }
            .combine(memberOutingLabels(gid)) { d, labels -> if (d == null || labels.isEmpty()) d else d.copy(members = d.members.map { it.copy(outingName = labels[it.id]) }) }
    }

    /**
     * While [gid] runs two or more outings at once (a split group): member id (hex) to the label of the outing that member is on
     * ([memberOutings]; me: the outing I take part in). Empty in the usual case, so nothing extra is collected then.
     */
    private fun memberOutingLabels(gid: GroupId): Flow<Map<String, String>> =
        core.groups.map { gs -> gs.firstOrNull { it.group.id == gid }?.runningOutings.orEmpty().takeIf { it.size > 1 }.orEmpty() }
            .distinctUntilChanged { a, b -> a.map { it.id to it.participating } == b.map { it.id to it.participating } }
            .flatMapLatest { running ->
                if (running.isEmpty()) flowOf(emptyMap())
                else combine(running.map { o -> core.outing(o.id).map<app.fieldtick.group.OutingSnapshot, app.fieldtick.group.OutingSnapshot?> { it }.onStart { emit(null) } }) { arr ->
                    val snaps = arr.filterNotNull()
                    val members = snaps.firstOrNull()?.members.orEmpty()
                    val labels = outingLabels(running, members)
                    val me = core.groups.value.firstOrNull { it.group.id == gid }?.group?.me
                    val on = memberOutings(snaps).toMutableMap()
                    if (me != null) running.firstOrNull { it.participating }?.let { on[me] = it.id } ?: on.remove(me)
                    on.mapNotNull { (m, o) -> labels[o]?.let { m.hex to it } }.toMap()
                }
            }

    /** Names of running outings as the screens show them; two outings with the same name get the starter's name added. */
    private fun outingLabels(outings: List<Outing>, members: List<Member>): Map<OutingId, String> {
        val dup = outings.groupBy { it.name }.filterValues { it.size > 1 }.keys
        return outings.associate { o ->
            o.id to if (o.name in dup) "${o.name} (${members.firstOrNull { it.id == o.startedBy }?.name.orEmpty()})" else o.name
        }
    }

    private class Inputs(val summary: app.fieldtick.group.GroupSummary?, val members: List<Member>, val sync: SyncStatus, val presence: Map<MemberId, Presence>, val active: Outing?)

    private fun detail(i: Inputs, sharing: SharingState, rekey: Boolean): GroupDetailUi? {
        val s = i.summary ?: return null
        val g = s.group
        if (!stillMember(s.copy(members = i.members))) return null
        val myPresence = i.presence[g.me]
        val colours = memberColours(i.members)
        val ui = i.members.map { memberUi(it, g, i.presence[it.id], myPresence, i.sync, colours[it.id]) }
        val (active, former) = ui.partition { it.standing == MemberStanding.ACTIVE }
        val otherMembers = active.count { !it.isMe }
        val primary = i.active?.takeIf { it.group == g.id } ?: s.activeOuting
        val outing = primary?.let { outingUi(it, i.members) }
        val labels = outingLabels((listOfNotNull(primary) + s.runningOutings).distinctBy { it.id }, i.members)
        val others = s.runningOutings.filter { it.id != primary?.id && it.state == OutingState.ACTIVE }
            .map { outingUi(it, i.members).copy(name = labels[it.id] ?: it.name) }
        return GroupDetailUi(
            id = g.id.hex, name = g.name, members = active.sortedBy { !it.isMe }, iAmOrganizer = i.members.any { it.id == g.me && it.role == Role.ORGANIZER && it.state == MemberState.ACTIVE },
            outing = outing, sharing = sharing == SharingState.ON,
            sync = SyncUi(reachable(i.sync, i.members, g.me, g.id), otherMembers, i.sync.queued, i.sync.lastSyncMs),
            rekeyNeeded = rekey, formerMembers = former, maxMembers = maxMembers,
            otherOutings = others,
        )
    }

    /**
     * Other active members reachable now: linked in the running outing, or (outside an outing, e.g. the control sync while the
     * Group screen is open) with a live link of this group. Per-member sync status exists only for the outing.
     */
    private fun reachable(sync: SyncStatus, members: List<Member>, me: MemberId, group: GroupId? = null): Int {
        val active = members.filter { it.state == MemberState.ACTIVE && it.id != me }.map { it.id }.toSet()
        val linked = sync.members.filter { it.linked && it.member in active }.map { it.member }.toMutableSet()
        if (group != null) sync.links.filter { it.group == group && it.state == LIVE_LINK }.mapNotNullTo(linked) { l -> l.peer?.takeIf { it in active } }
        return linked.size
    }

    /** [colour]: the member's colour in this group ([memberColours]: never two members in one colour); the roster colour if absent. */
    private fun memberUi(m: Member, g: Group, p: Presence?, mine: Presence?, sync: SyncStatus, colour: Int? = null): MemberUi {
        val isMe = m.id == g.me
        val ms = sync.members.firstOrNull { it.member == m.id }
        val dist = if (!isMe && p != null && mine != null) GeoMath.distanceMeters(mine.lat, mine.lon, p.lat, p.lon) else null
        val bearing = if (!isMe && p != null && mine != null) GeoMath.bearingDeg(mine.lat, mine.lon, p.lat, p.lon) else null
        val active = m.state == MemberState.ACTIVE
        // G-5: linked right now (outing or the Group screen's control sync): "last seen" must not say minutes ago while the strip says synced
        val linkedNow = active && !isMe && sync.links.any { it.group == g.id && it.state == LIVE_LINK && it.peer == m.id }
        return MemberUi(
            id = m.id.hex, name = m.name, colourArgb = colour ?: m.colourArgb, isMe = isMe, isOrganizer = m.role == Role.ORGANIZER,
            standing = when (m.state) { MemberState.ACTIVE -> MemberStanding.ACTIVE; MemberState.LEFT -> MemberStanding.LEFT; MemberState.REVOKED -> MemberStanding.REMOVED },
            lastHeardMs = if (isMe || linkedNow) nowMs() else p?.lastHeardMs ?: m.lastHeardMs,
            // G-5: a former member's last presence (distance, battery, dose) is not news any more
            batteryPct = p?.batteryPct?.takeIf { active }, hasDetector = p?.linkedDetector == true,
            // G-3: without any presence the detector state is unknown (no position shared yet), not "No detector"
            detectorKnown = p != null,
            doseMicroSvH = p?.doseMicroSvH?.takeIf { active }, distanceM = dist?.takeIf { active }, bearingDeg = bearing?.takeIf { active },
            sync = when { ms == null -> MemberSync.UNKNOWN; ms.complete -> MemberSync.COMPLETE; else -> MemberSync.INCOMPLETE },
            ghost = p?.sharing == SharingState.GHOST,
            allowsPublicSharing = m.allowsPublicSharing,
        )
    }

    private fun outingUi(o: Outing, members: List<Member>) = OutingUi(
        id = o.id.hex, name = o.name, phase = if (o.state == OutingState.ACTIVE) OutingPhase.ACTIVE else OutingPhase.ENDED,
        startedMs = o.startMs, startedByName = members.firstOrNull { it.id == o.startedBy }?.name.orEmpty(),
        joined = o.participating, localSessionId = null,
    )

    override val liveStrip: Flow<GroupStripUi?> = core.activeOuting.flatMapLatest { o ->
        if (o == null || !o.participating) flowOf(null)
        else combine(core.groups, core.members(o.group), core.presence, core.syncStatus, memberOutingLabels(o.group)) { gs, members, presence, sync, labels ->
            val s = gs.firstOrNull { it.group.id == o.group } ?: return@combine null
            val mine = presence[s.group.me]
            // a split group: presence is group-wide, so friends on the other outing show too, marked with that outing
            val myLabel = labels[s.group.me.hex]
            val colours = memberColours(members)
            val ui = members.filter { it.state == MemberState.ACTIVE }.map { m ->
                memberUi(m, s.group, presence[m.id], mine, sync, colours[m.id]).let { u -> u.copy(outingName = labels[m.id.hex]?.takeIf { it != myLabel }) }
            }
            GroupStripUi(
                groupId = s.group.id.hex, groupName = s.group.name, outingName = o.name,
                members = ui.sortedWith(compareBy({ it.isMe }, { it.distanceM ?: Double.MAX_VALUE })),
                sync = SyncUi(reachable(sync, members, s.group.me), ui.count { !it.isMe }, sync.queued, sync.lastSyncMs),
            )
        }
    }

    // ---- actions -----------------------------------------------------------------------------------------------

    private suspend fun guarded(block: suspend () -> GroupActionResult): GroupActionResult =
        // Off the main thread: every action signs events with the Keystore identity (binder + disk, flagged by StrictMode in QA pass 1).
        try { kotlinx.coroutines.withContext(actionDispatcher) { block() } } catch (e: CancellationException) { throw e } catch (_: app.fieldtick.group.LastOrganizerException) { GroupActionResult.LastOrganizer }
        catch (_: IllegalStateException) { GroupActionResult.NotAllowed } catch (_: Exception) { GroupActionResult.Failed }

    private fun gid(s: String) = GroupId(s)

    override suspend fun createGroup(name: String, displayName: String, colourArgb: Int) = guarded {
        core.setProfile(displayName, colourArgb)
        GroupActionResult.Done(core.createGroup(name).id.hex)
    }

    /**
     * Opens an invitation. Called on the main thread by the invite screen's view model, which may be created before group mode has
     * started (the invite screen restored after a process death: transports not attached, groups not loaded, the identity gate
     * still closed): then the screen shows [InviteUiState.Starting] and the invitation opens as soon as group mode is up, or
     * [InviteUiState.Failed] after [inviteStartTries] attempts (a group I can no longer invite to). Never throws.
     */
    override fun beginInvite(groupId: String): InviteHandle {
        val g = runCatching { gid(groupId) }.getOrNull()
        val current = MutableStateFlow<InviteSession?>(null)
        val out = MutableStateFlow<InviteUiState>(if (g == null) InviteUiState.Failed(InviteFailure.UNKNOWN) else InviteUiState.Starting)
        var closed = false
        // every attempt runs in [scope] (the app scope: off the main thread; it may load the identity)
        val job = scope.launch {
            if (g == null) return@launch
            var session = tryBeginInvite(g)
            var tries = 1
            while (session == null) {
                if (tries++ >= inviteStartTries) { out.value = InviteUiState.Failed(InviteFailure.UNKNOWN); return@launch }
                kotlinx.coroutines.delay(INVITE_RETRY_MS)
                session = tryBeginInvite(g)
            }
            if (closed) { session.close(); return@launch }
            current.value = session
            out.value = InviteUiState.Waiting(session.payload, session.code, session.expiresAtMs, nearbyAvailable = true, lanAvailable = true)
            // The joiner's name as the request showed it: the roster may not hold the new member yet when "approved" arrives.
            var requestName = ""
            // The waiting screen says "local network only" when Nearby cannot work here (no Play services, permission, switched off).
            combine(session.state, transports, session.typedCodeVoided, session.joinNotCompleted) { s, t, voided, notCompleted ->
                if (s is InviteState.Request) requestName = s.name
                mapInvite(session, g, s, t, requestName, voided, notCompleted)
            }.collect { out.value = it }
        }
        return object : InviteHandle {
            override val state: StateFlow<InviteUiState> = out
            override fun approve() { current.value?.approve() }
            override fun approve(history: app.fieldtick.groupui.model.HistoryChoice) {
                current.value?.approve(when (history) {
                    app.fieldtick.groupui.model.HistoryChoice.None -> app.fieldtick.group.HistoryShare.None
                    app.fieldtick.groupui.model.HistoryChoice.All -> app.fieldtick.group.HistoryShare.All
                    is app.fieldtick.groupui.model.HistoryChoice.Days -> app.fieldtick.group.HistoryShare.Days(history.days)
                    is app.fieldtick.groupui.model.HistoryChoice.Outings -> app.fieldtick.group.HistoryShare.Outings(history.count)
                })
            }
            override fun decline() { current.value?.decline() }
            override fun close() { closed = true; job.cancel(); current.value?.close() }
        }
    }

    private fun tryBeginInvite(g: GroupId): InviteSession? =
        try { core.beginInvite(g) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }

    private fun usable(t: List<TransportStatusUi>, kind: app.fieldtick.groupui.model.TransportKind): Boolean =
        t.firstOrNull { it.kind == kind }?.let { it.problem == app.fieldtick.groupui.model.TransportProblem.NONE } ?: false

    private suspend fun mapInvite(
        session: InviteSession, g: GroupId, s: InviteState, t: List<TransportStatusUi>, requestName: String = "", typedCodeVoided: Boolean = false,
        joinNotCompleted: String? = null,
    ): InviteUiState = when (s) {
        // Voided is no longer emitted (three wrong typed codes void only the typed code: [InviteSession.typedCodeVoided]); an old
        // core that still sends it gets the same waiting screen with the typed code withdrawn.
        InviteState.Waiting, InviteState.Voided -> InviteUiState.Waiting(
            session.payload, session.code, session.expiresAtMs,
            nearbyAvailable = t.isEmpty() || usable(t, app.fieldtick.groupui.model.TransportKind.NEARBY),
            lanAvailable = t.isEmpty() || usable(t, app.fieldtick.groupui.model.TransportKind.LAN),
            typedCodeVoided = typedCodeVoided || s == InviteState.Voided,
            joinNotCompleted = joinNotCompleted,
        )
        is InviteState.Request -> InviteUiState.Request(
            s.name, s.colourArgb, s.confirmationCode, session.expiresAtMs,
            // a removed install can never get back in, but the same person with a new identity can (design 2.4): say so (e2e round 2)
            sameNameRemoved = GroupFormat.cleanName(s.name).let { asked ->
                asked.isNotEmpty() && core.members(g).first().any { it.state == MemberState.REVOKED && GroupFormat.cleanName(it.name).equals(asked, ignoreCase = true) }
            },
        )
        is InviteState.Approved -> InviteUiState.Approved(
            (core.members(g).first().firstOrNull { it.id == s.member }?.name ?: core.groups.value.firstOrNull { it.group.id == g }?.members?.firstOrNull { it.id == s.member }?.name)
                .orEmpty().ifBlank { requestName },
        )
        InviteState.Declined -> InviteUiState.Declined
        InviteState.Expired -> InviteUiState.Expired
        is InviteState.Failed -> InviteUiState.Failed(if (s.reason.contains("full", ignoreCase = true)) InviteFailure.GROUP_FULL else InviteFailure.UNKNOWN)
    }

    override fun joinWithQr(payload: String, displayName: String, colourArgb: Int): JoinHandle =
        startJoin(displayName, colourArgb, runCatching { app.fieldtick.group.InvitePayload.parse(payload)?.groupId }.getOrNull()) { core.joinFromQr(payload) }

    override fun joinWithCode(code: String, displayName: String, colourArgb: Int): JoinHandle =
        startJoin(displayName, colourArgb, null) { core.joinFromCode(code) }

    /**
     * What this phone already knows about the invitation's group decides before any radio work: a removed install is refused for
     * good (also after a restart, when the core no longer remembers it as gone), and an invitation to a group I am in is not a join.
     */
    private fun knownRefusal(group: GroupId?): JoinFailure? {
        val s = group?.let { g -> core.groups.value.firstOrNull { it.group.id == g } } ?: return null
        return when {
            s.members.firstOrNull { it.id == s.group.me }?.state == MemberState.REVOKED -> JoinFailure.REMOVED
            // after a restart the roster no longer says so, the answer to "Delete friends' data?" still does
            past.records.value[ArchiveKeys.group(s.group.id.hex)]?.reason == PastReason.REMOVED -> JoinFailure.REMOVED
            stillMember(s) -> JoinFailure.ALREADY_MEMBER
            // a past group the core does not treat as left (my leave still being handed on, or any left group after a restart,
            // cross-area C1) refuses the invitation; deleting its data (Past groups) clears the way
            !s.left -> JoinFailure.PAST_GROUP
            else -> null
        }
    }

    private fun startJoin(displayName: String, colourArgb: Int, group: GroupId?, begin: suspend () -> JoinSession): JoinHandle {
        val state = MutableStateFlow<JoinUiState>(JoinUiState.Connecting)
        var session: JoinSession? = null
        val job: Job = scope.launch {
            try {
                knownRefusal(group)?.let { state.value = JoinUiState.Failed(it); return@launch }
                core.setProfile(displayName, colourArgb)
                val s = begin()
                session = s
                s.state.collect { state.value = mapJoin(it, group) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: IllegalArgumentException) {
                state.value = JoinUiState.Failed(JoinFailure.NOT_AN_INVITE)
            } catch (_: Exception) {
                state.value = JoinUiState.Failed(JoinFailure.UNKNOWN)
            }
        }
        return object : JoinHandle {
            override val state: StateFlow<JoinUiState> = state
            override fun close() { job.cancel(); session?.close() }
        }
    }

    private fun mapJoin(s: JoinState, group: GroupId? = null): JoinUiState = when (s) {
        JoinState.Searching, JoinState.Connecting -> JoinUiState.Connecting
        is JoinState.WaitingForApproval -> JoinUiState.WaitingForApproval(s.confirmationCode, null)
        is JoinState.Joined -> JoinUiState.Joined(s.group.hex, core.groups.value.firstOrNull { it.group.id == s.group }?.group?.name.orEmpty())
        JoinState.Declined -> JoinUiState.Failed(JoinFailure.DECLINED)
        is JoinState.Failed -> JoinUiState.Failed(
            when (s.reason) {
                CoreJoinFailure.INVALID_CODE -> JoinFailure.WRONG_CODE
                CoreJoinFailure.EXPIRED -> JoinFailure.EXPIRED
                CoreJoinFailure.NOT_FOUND, CoreJoinFailure.TIMEOUT -> JoinFailure.NOT_FOUND
                // the inviter refused a member the organizer removed (removal is final for this install identity)
                CoreJoinFailure.REJECTED -> JoinFailure.REMOVED
                CoreJoinFailure.GROUP_FULL -> JoinFailure.GROUP_FULL
                // the core says so for a group it still holds; for a group I left that is not true (cross-area, see GroupFlowsR2Test)
                CoreJoinFailure.ALREADY_MEMBER -> knownRefusal(group) ?: when {
                    group != null -> JoinFailure.UNKNOWN
                    // typed code: the group is not known here; only when every group the core still holds is a working one is
                    // "already a member" certain, when every one is past the way back is through Past groups
                    core.groups.value.filter { !it.left }.all(::stillMember) -> JoinFailure.ALREADY_MEMBER
                    core.groups.value.filter { !it.left }.none(::stillMember) -> JoinFailure.PAST_GROUP
                    else -> JoinFailure.UNKNOWN
                }
                CoreJoinFailure.PROTOCOL -> JoinFailure.UNKNOWN
                // the other phone runs another group protocol (group-decisions): "update both" instead of "unknown error"
                CoreJoinFailure.VERSION -> JoinFailure.VERSION
            },
        )
    }

    override suspend fun startOuting(groupId: String, name: String, linkLocalSession: Boolean) = guarded {
        val o = core.startOuting(gid(groupId), name)
        core.joinOuting(o.id, if (linkLocalSession) currentSessionUuid() else null)
        GroupActionResult.Done(o.id.hex)
    }

    override suspend fun joinOuting(outingId: String, linkLocalSession: Boolean) = guarded {
        core.joinOuting(OutingId(outingId), if (linkLocalSession) currentSessionUuid() else null)
        GroupActionResult.Done()
    }

    override suspend fun leaveOuting(outingId: String) = guarded { core.leaveOuting(OutingId(outingId)); GroupActionResult.Done() }
    override suspend fun setSharing(sharing: Boolean) { core.setSharing(if (sharing) SharingState.ON else SharingState.GHOST) }
    override suspend fun removeMember(groupId: String, memberId: String) = guarded { core.removeMember(gid(groupId), MemberId(memberId)); GroupActionResult.Done() }
    override suspend fun leaveGroup(groupId: String) = guarded { core.leaveGroup(gid(groupId)); onGroupGone(); GroupActionResult.Done() }
    override suspend fun dissolveGroup(groupId: String) = guarded { core.dissolve(gid(groupId)); onGroupGone(); GroupActionResult.Done() }
    override suspend fun manualConnect(host: String, port: Int) = if (dial(host, port)) GroupActionResult.Done() else GroupActionResult.Failed
    override suspend fun confirmMember(groupId: String, memberId: String) = guarded { core.confirmMember(gid(groupId), MemberId(memberId)); GroupActionResult.Done() }
    // several organizers (GROUP_MODE.md 16): the last organizer is told to hand over first instead of a generic "not allowed"
    override suspend fun promote(groupId: String, memberId: String) = guarded { core.promote(gid(groupId), MemberId(memberId)); GroupActionResult.Done() }
    override suspend fun demote(groupId: String, memberId: String) = guarded { core.demote(gid(groupId), MemberId(memberId)); GroupActionResult.Done() }
    override suspend fun handOver(groupId: String, memberId: String) = guarded { core.handOver(gid(groupId), MemberId(memberId)); GroupActionResult.Done() }
    override suspend fun endOutingForEveryone(outingId: String) = guarded { core.endOutingForEveryone(OutingId(outingId)); GroupActionResult.Done() }
    override suspend fun keepFind(findId: String) = guarded { core.keepFind(GroupFindId(findId)); GroupActionResult.Done() }
}

private const val LIVE_LINK = "LIVE"
private const val INVITE_RETRY_MS = 500L

/**
 * The map's view of the running outing: members' last positions with their tracks, the shared finds and the
 * alarms. [fillFor] turns a find's peak dose rate (µSv/h) into its fill colour (the app's dose colour scale).
 * Presence belongs to the group, so a split group's members on its other running outing show too, marked with that outing's
 * name ([GroupMapMember.outingName]); their tracks and finds stay with their own outing. Colours come from [memberColours], so
 * two members never share one.
 */
fun GroupRepository.mapState(nowMs: () -> Long, fillFor: (Double) -> Int, hideAfterMin: Int = 60): Flow<GroupMapState> =
    activeOuting.flatMapLatest { o ->
        if (o == null || !o.participating) flowOf(GroupMapState.EMPTY)
        else combine(outing(o.id), otherRunningOutings(o)) { snap, others -> mapStateOf(snap, others, nowMs(), fillFor, hideAfterMin) }
    }

/** Snapshots of the other outings of [mine]'s group that are running now (a split group); empty in the usual case. */
internal fun GroupRepository.otherRunningOutings(mine: app.fieldtick.group.Outing): Flow<List<app.fieldtick.group.OutingSnapshot>> =
    groups.map { gs -> gs.firstOrNull { it.group.id == mine.group }?.runningOutings.orEmpty().map { it.id }.filter { it != mine.id } }
        .distinctUntilChanged()
        .flatMapLatest { ids ->
            if (ids.isEmpty()) flowOf(emptyList())
            else combine(ids.map { id -> outing(id).map<app.fieldtick.group.OutingSnapshot, app.fieldtick.group.OutingSnapshot?> { it }.onStart { emit(null) } }) { arr -> arr.filterNotNull() }
        }

/** Group-map helpers other map code uses (the coverage adapter). */
internal object MapStateAccess {
    /** Members on another running outing of [mine]'s group right now (a split group); empty in the usual case. */
    fun GroupRepository.membersOnOtherOutings(mine: app.fieldtick.group.Outing): Flow<Set<MemberId>> =
        otherRunningOutings(mine).flatMapLatest { others ->
            if (others.isEmpty()) flowOf(emptySet())
            else outing(mine.id).map { snap -> memberOutings(listOf(snap) + others).filterValues { it != mine.id }.keys }
        }
}

internal fun GroupRepository.mapStateOf(
    snap: app.fieldtick.group.OutingSnapshot, others: List<app.fieldtick.group.OutingSnapshot>, now: Long, fillFor: (Double) -> Int, hideAfterMin: Int,
): GroupMapState {
    val me = snap.outing.let { groups.value.firstOrNull { g -> g.group.id == it.group }?.group?.me }
    val byId = snap.members.associateBy { it.id }
    val colours = memberColours(snap.members)
    fun colourOf(m: Member) = colours[m.id] ?: m.colourArgb
    // which outing each member is on: only the other outings' names are shown (null = on mine or not known to be elsewhere)
    val on = if (others.isEmpty()) emptyMap() else memberOutings(listOf(snap) + others)
    val otherNames = others.associate { it.outing.id to it.outing.name }
    fun outingNameOf(id: MemberId): String? = on[id]?.takeIf { it != snap.outing.id }?.let { otherNames[it] }
    val members = snap.presence.values.filter { it.member != me && byId[it.member]?.state == MemberState.ACTIVE }.mapNotNull { p ->
        val m = byId[p.member] ?: return@mapNotNull null
        GroupMapMember(
            id = m.id.hex, name = m.name, colourArgb = colourOf(m), lat = p.lat, lon = p.lon, accuracyM = p.accM,
            headingDeg = p.headingDeg, lastHeardMs = p.lastHeardMs, doseMicroSvH = p.doseMicroSvH, batteryPct = p.batteryPct,
            track = snap.tracks[p.member].orEmpty().map { LatLon(it.lat, it.lon) },
            outingName = outingNameOf(m.id),
        )
    }
    // Live positions are not stored, so after a process start (or before a friend's first live position arrives) a member
    // with a stored track is shown at its last point, with the age of that point (dimmed and later hidden like any old news).
    val live = members.map { it.id }.toSet()
    val lastKnown = snap.members.filter { it.id != me && it.state == MemberState.ACTIVE && it.id.hex !in live }.mapNotNull { m ->
        val pts = snap.tracks[m.id].orEmpty().sortedBy { it.tMs }
        val last = pts.lastOrNull() ?: return@mapNotNull null
        // a member who moved on to the other outing is no longer at the end of the track they left here
        if (outingNameOf(m.id) != null) return@mapNotNull null
        GroupMapMember(
            id = m.id.hex, name = m.name, colourArgb = colourOf(m), lat = last.lat, lon = last.lon, accuracyM = last.accDm / 10f,
            // The age of the point itself on my clock, never "heard just now": a linked friend in Ghost, or one who left the
            // outing, must not look live at an old place.
            lastHeardMs = last.tMs - m.clockOffsetMs, doseMicroSvH = last.doseNSvH?.let { it / 1000.0 },
            track = pts.map { LatLon(it.lat, it.lon) },
        )
    }
    val finds = snap.finds.filter { !it.deleted && it.member != me }.mapNotNull { f -> findUi(f, byId, colours, fillFor) }
    val alarms = snap.alarms.filter { !it.cleared && it.member != me }.mapNotNull { a -> alarmUi(a, byId, colours) }
    return GroupMapState(members + lastKnown, finds, alarms, nowMs = now, hideAfterMin = hideAfterMin)
}

private fun findUi(f: GroupFind, byId: Map<MemberId, Member>, colours: Map<MemberId, Int>, fillFor: (Double) -> Int): GroupMapFind? {
    val lat = f.lat ?: return null
    val lon = f.lon ?: return null
    val m = byId[f.member] ?: return null
    return GroupMapFind(f.findUuid, m.id.hex, m.name, colours[m.id] ?: m.colourArgb, lat, lon, f.name, fillFor(f.peakDoseNSvH / 1000.0), f.peakDoseNSvH / 1000.0, kept = f.savedFindId != null,
        photoThumbId = f.photoBlobs.firstOrNull()?.blobId, photoFullId = f.photoBlobs.firstOrNull()?.let { PhotoRefs.fullId(it) }, photoFullBytes = f.photoBlobs.firstOrNull()?.let { PhotoRefs.fullBytes(it) } ?: 0L)
}

private fun alarmUi(a: GroupAlarm, byId: Map<MemberId, Member>, colours: Map<MemberId, Int>): GroupMapAlarm? {
    val m = byId[a.member] ?: return null
    val lat = a.latE7?.let { it / 1e7 } ?: return null
    val lon = a.lonE7?.let { it / 1e7 } ?: return null
    return GroupMapAlarm("${a.outing.hex}:${a.member.hex}:${a.seq}", m.id.hex, m.name, colours[m.id] ?: m.colourArgb, lat, lon, a.tMs, "")
}

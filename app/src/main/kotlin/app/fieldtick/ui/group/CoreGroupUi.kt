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
) : GroupUiRepository {
    override val photoCacheBytes: Flow<Long> get() = blobs.cacheBytes
    override suspend fun clearPhotoCache() = blobs.clearCache()

    override val availability: StateFlow<GroupAvailability> = MutableStateFlow(GroupAvailability.READY)

    /**
     * A group this phone still belongs to. The engine keeps a group it left (and a dissolved one) as local data (Records,
     * leaderboards); the group screens must not offer it as a working group with "Start an outing" and "Invite".
     */
    private fun stillMember(s: app.fieldtick.group.GroupSummary): Boolean =
        !s.left && !s.leaving && !s.group.dissolved && s.members.firstOrNull { it.id == s.group.me }?.state.let { it == null || it == MemberState.ACTIVE }

    init {
        scope.launch { runPendingDeletes() }
        scope.launch { watchGroupsEnding() }
    }

    private fun reasonOf(s: app.fieldtick.group.GroupSummary): PastReason = when {
        s.group.dissolved -> PastReason.DISSOLVED
        s.members.firstOrNull { it.id == s.group.me }?.state == MemberState.REVOKED -> PastReason.REMOVED
        else -> PastReason.LEFT
    }

    override val pastGroups: Flow<List<PastGroupUi>> = combine(core.groups, past.records, archivedGroups) { gs, recs, archived ->
        val present = gs.filter { !stillMember(it) }.map { s ->
            val key = ArchiveKeys.group(s.group.id.hex)
            val rec = recs[key]
            val reason = reasonOf(s)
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
            }
        }
    }

    override val groups: Flow<List<GroupSummaryUi>> = combine(core.groups, core.syncStatus) { gs, sync ->
        gs.filter(::stillMember).map { s ->
            GroupSummaryUi(s.group.id.hex, s.group.name, s.memberCount, s.activeOuting?.name, reachable(sync, s.members, s.group.me, s.group.id))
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
    }

    private class Inputs(val summary: app.fieldtick.group.GroupSummary?, val members: List<Member>, val sync: SyncStatus, val presence: Map<MemberId, Presence>, val active: Outing?)

    private fun detail(i: Inputs, sharing: SharingState, rekey: Boolean): GroupDetailUi? {
        val s = i.summary ?: return null
        val g = s.group
        if (g.dissolved || i.members.firstOrNull { it.id == g.me }?.state.let { it != null && it != MemberState.ACTIVE }) return null
        val myPresence = i.presence[g.me]
        val ui = i.members.map { memberUi(it, g, i.presence[it.id], myPresence, i.sync) }
        val (active, former) = ui.partition { it.standing == MemberStanding.ACTIVE }
        val others = active.count { !it.isMe }
        val outing = (i.active?.takeIf { it.group == g.id } ?: s.activeOuting)?.let { outingUi(it, i.members) }
        return GroupDetailUi(
            id = g.id.hex, name = g.name, members = active.sortedBy { !it.isMe }, iAmOrganizer = g.organizer == g.me,
            outing = outing, sharing = sharing == SharingState.ON,
            sync = SyncUi(reachable(i.sync, i.members, g.me, g.id), others, i.sync.queued, i.sync.lastSyncMs),
            rekeyNeeded = rekey, formerMembers = former, maxMembers = maxMembers,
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

    private fun memberUi(m: Member, g: Group, p: Presence?, mine: Presence?, sync: SyncStatus): MemberUi {
        val isMe = m.id == g.me
        val ms = sync.members.firstOrNull { it.member == m.id }
        val dist = if (!isMe && p != null && mine != null) GeoMath.distanceMeters(mine.lat, mine.lon, p.lat, p.lon) else null
        val bearing = if (!isMe && p != null && mine != null) GeoMath.bearingDeg(mine.lat, mine.lon, p.lat, p.lon) else null
        return MemberUi(
            id = m.id.hex, name = m.name, colourArgb = m.colourArgb, isMe = isMe, isOrganizer = m.role == Role.ORGANIZER,
            standing = when (m.state) { MemberState.ACTIVE -> MemberStanding.ACTIVE; MemberState.LEFT -> MemberStanding.LEFT; MemberState.REVOKED -> MemberStanding.REMOVED },
            lastHeardMs = if (isMe) nowMs() else p?.lastHeardMs ?: m.lastHeardMs,
            batteryPct = p?.batteryPct, hasDetector = p?.linkedDetector == true,
            doseMicroSvH = p?.doseMicroSvH, distanceM = dist, bearingDeg = bearing,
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
        else combine(core.groups, core.members(o.group), core.presence, core.syncStatus) { gs, members, presence, sync ->
            val s = gs.firstOrNull { it.group.id == o.group } ?: return@combine null
            val mine = presence[s.group.me]
            val ui = members.filter { it.state == MemberState.ACTIVE }.map { memberUi(it, s.group, presence[it.id], mine, sync) }
            GroupStripUi(
                groupId = s.group.id.hex, groupName = s.group.name, outingName = o.name,
                members = ui.sortedWith(compareBy({ it.isMe }, { it.distanceM ?: Double.MAX_VALUE })),
                sync = SyncUi(reachable(sync, members, s.group.me), ui.count { !it.isMe }, sync.queued, sync.lastSyncMs),
            )
        }
    }

    // ---- actions -----------------------------------------------------------------------------------------------

    private suspend fun guarded(block: suspend () -> GroupActionResult): GroupActionResult =
        try { block() } catch (e: CancellationException) { throw e } catch (_: IllegalStateException) { GroupActionResult.NotAllowed } catch (_: Exception) { GroupActionResult.Failed }

    private fun gid(s: String) = GroupId(s)

    override suspend fun createGroup(name: String, displayName: String, colourArgb: Int) = guarded {
        core.setProfile(displayName, colourArgb)
        GroupActionResult.Done(core.createGroup(name).id.hex)
    }

    override fun beginInvite(groupId: String): InviteHandle {
        val g = gid(groupId)
        val session: InviteSession = core.beginInvite(g)
        // The joiner's name as the request showed it: the roster may not hold the new member yet when "approved" arrives.
        var requestName = ""
        // The waiting screen says "local network only" when Nearby cannot work here (no Play services, permission, switched off).
        val state = combine(session.state, transports, session.typedCodeVoided) { s, t, voided ->
            if (s is InviteState.Request) requestName = s.name
            mapInvite(session, g, s, t, requestName, voided)
        }
            .stateIn(scope, SharingStarted.Eagerly, InviteUiState.Waiting(session.payload, session.code, session.expiresAtMs, nearbyAvailable = true, lanAvailable = true))
        return object : InviteHandle {
            override val state = state
            override fun approve() = session.approve()
            override fun decline() = session.decline()
            override fun close() = session.close()
        }
    }

    private fun usable(t: List<TransportStatusUi>, kind: app.fieldtick.groupui.model.TransportKind): Boolean =
        t.firstOrNull { it.kind == kind }?.let { it.problem == app.fieldtick.groupui.model.TransportProblem.NONE } ?: false

    private suspend fun mapInvite(
        session: InviteSession, g: GroupId, s: InviteState, t: List<TransportStatusUi>, requestName: String = "", typedCodeVoided: Boolean = false,
    ): InviteUiState = when (s) {
        // Voided is no longer emitted (three wrong typed codes void only the typed code: [InviteSession.typedCodeVoided]); an old
        // core that still sends it gets the same waiting screen with the typed code withdrawn.
        InviteState.Waiting, InviteState.Voided -> InviteUiState.Waiting(
            session.payload, session.code, session.expiresAtMs,
            nearbyAvailable = t.isEmpty() || usable(t, app.fieldtick.groupui.model.TransportKind.NEARBY),
            lanAvailable = t.isEmpty() || usable(t, app.fieldtick.groupui.model.TransportKind.LAN),
            typedCodeVoided = typedCodeVoided || s == InviteState.Voided,
        )
        is InviteState.Request -> InviteUiState.Request(s.name, s.colourArgb, s.confirmationCode, session.expiresAtMs)
        is InviteState.Approved -> InviteUiState.Approved(
            (core.members(g).first().firstOrNull { it.id == s.member }?.name ?: core.groups.value.firstOrNull { it.group.id == g }?.members?.firstOrNull { it.id == s.member }?.name)
                .orEmpty().ifBlank { requestName },
        )
        InviteState.Declined -> InviteUiState.Declined
        InviteState.Expired -> InviteUiState.Expired
        is InviteState.Failed -> InviteUiState.Failed(if (s.reason.contains("full", ignoreCase = true)) InviteFailure.GROUP_FULL else InviteFailure.UNKNOWN)
    }

    override fun joinWithQr(payload: String, displayName: String, colourArgb: Int): JoinHandle =
        startJoin(displayName, colourArgb) { core.joinFromQr(payload) }

    override fun joinWithCode(code: String, displayName: String, colourArgb: Int): JoinHandle =
        startJoin(displayName, colourArgb) { core.joinFromCode(code) }

    private fun startJoin(displayName: String, colourArgb: Int, begin: suspend () -> JoinSession): JoinHandle {
        val state = MutableStateFlow<JoinUiState>(JoinUiState.Connecting)
        var session: JoinSession? = null
        val job: Job = scope.launch {
            try {
                core.setProfile(displayName, colourArgb)
                val s = begin()
                session = s
                s.state.collect { state.value = mapJoin(it) }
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

    private fun mapJoin(s: JoinState): JoinUiState = when (s) {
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
                CoreJoinFailure.ALREADY_MEMBER, CoreJoinFailure.PROTOCOL -> JoinFailure.UNKNOWN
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
    override suspend fun keepFind(findId: String) = guarded { core.keepFind(GroupFindId(findId)); GroupActionResult.Done() }
}

private const val LIVE_LINK = "LIVE"

/**
 * The map's view of the running outing: members' last positions with their tracks, the shared finds and the
 * alarms. [fillFor] turns a find's peak dose rate (µSv/h) into its fill colour (the app's dose colour scale).
 */
fun GroupRepository.mapState(nowMs: () -> Long, fillFor: (Double) -> Int, hideAfterMin: Int = 60): Flow<GroupMapState> =
    activeOuting.flatMapLatest { o ->
        if (o == null || !o.participating) flowOf(GroupMapState.EMPTY)
        else outing(o.id).map { snap ->
            val me = snap.outing.let { groups.value.firstOrNull { g -> g.group.id == it.group }?.group?.me }
            val byId = snap.members.associateBy { it.id }
            val members = snap.presence.values.filter { it.member != me && byId[it.member]?.state == MemberState.ACTIVE }.mapNotNull { p ->
                val m = byId[p.member] ?: return@mapNotNull null
                GroupMapMember(
                    id = m.id.hex, name = m.name, colourArgb = m.colourArgb, lat = p.lat, lon = p.lon, accuracyM = p.accM,
                    headingDeg = p.headingDeg, lastHeardMs = p.lastHeardMs, doseMicroSvH = p.doseMicroSvH, batteryPct = p.batteryPct,
                    track = snap.tracks[p.member].orEmpty().map { LatLon(it.lat, it.lon) },
                )
            }
            // Live positions are not stored, so after a process start (or before a friend's first live position arrives) a member
            // with a stored track is shown at its last point, with the age of that point (dimmed and later hidden like any old news).
            val live = members.map { it.id }.toSet()
            val lastKnown = snap.members.filter { it.id != me && it.state == MemberState.ACTIVE && it.id.hex !in live }.mapNotNull { m ->
                val pts = snap.tracks[m.id].orEmpty().sortedBy { it.tMs }
                val last = pts.lastOrNull() ?: return@mapNotNull null
                GroupMapMember(
                    id = m.id.hex, name = m.name, colourArgb = m.colourArgb, lat = last.lat, lon = last.lon, accuracyM = last.accDm / 10f,
                    // The age of the point itself on my clock, never "heard just now": a linked friend in Ghost, or one who left the
                    // outing, must not look live at an old place.
                    lastHeardMs = last.tMs - m.clockOffsetMs, doseMicroSvH = last.doseNSvH?.let { it / 1000.0 },
                    track = pts.map { LatLon(it.lat, it.lon) },
                )
            }
            val finds = snap.finds.filter { !it.deleted && it.member != me }.mapNotNull { f -> findUi(f, byId, fillFor) }
            val alarms = snap.alarms.filter { !it.cleared && it.member != me }.mapNotNull { a -> alarmUi(a, byId) }
            GroupMapState(members + lastKnown, finds, alarms, nowMs = nowMs(), hideAfterMin = hideAfterMin)
        }
    }

private fun findUi(f: GroupFind, byId: Map<MemberId, Member>, fillFor: (Double) -> Int): GroupMapFind? {
    val lat = f.lat ?: return null
    val lon = f.lon ?: return null
    val m = byId[f.member] ?: return null
    return GroupMapFind(f.findUuid, m.id.hex, m.name, m.colourArgb, lat, lon, f.name, fillFor(f.peakDoseNSvH / 1000.0), f.peakDoseNSvH / 1000.0, kept = f.savedFindId != null,
        photoThumbId = f.photoBlobs.firstOrNull()?.blobId, photoFullId = f.photoBlobs.firstOrNull()?.let { PhotoRefs.fullId(it) }, photoFullBytes = f.photoBlobs.firstOrNull()?.let { PhotoRefs.fullBytes(it) } ?: 0L)
}

private fun alarmUi(a: GroupAlarm, byId: Map<MemberId, Member>): GroupMapAlarm? {
    val m = byId[a.member] ?: return null
    val lat = a.latE7?.let { it / 1e7 } ?: return null
    val lon = a.lonE7?.let { it / 1e7 } ?: return null
    return GroupMapAlarm("${a.outing.hex}:${a.member.hex}:${a.seq}", m.id.hex, m.name, m.colourArgb, lat, lon, a.tMs, "")
}

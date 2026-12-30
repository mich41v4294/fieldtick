package app.fieldtick.ui.group

import app.fieldtick.group.Group
import app.fieldtick.group.GroupId
import app.fieldtick.group.GroupRepository
import app.fieldtick.group.GroupSummary
import app.fieldtick.group.InviteSession
import app.fieldtick.group.JoinSession
import app.fieldtick.group.JoinState
import app.fieldtick.group.LinkInfo
import app.fieldtick.group.Member
import app.fieldtick.group.MemberId
import app.fieldtick.group.MemberState
import app.fieldtick.group.MemberSync
import app.fieldtick.group.Outing
import app.fieldtick.group.OutingId
import app.fieldtick.group.OutingSnapshot
import app.fieldtick.group.OutingState
import app.fieldtick.group.Presence
import app.fieldtick.group.Role
import app.fieldtick.group.SharingState
import app.fieldtick.group.SyncStatus
import app.fieldtick.groupui.model.JoinFailure
import app.fieldtick.groupui.model.JoinUiState
import app.fieldtick.groupui.model.MemberStanding
import app.fieldtick.groupui.model.OutingPhase
import app.fieldtick.groupui.port.GroupActionResult
import app.fieldtick.group.Outing as CoreOuting
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** The adapter from `:core:group` to the group screens: roster, sync counts, outing, join failures. Synthetic data only. */
@OptIn(ExperimentalCoroutinesApi::class)
class CoreGroupUiRepositoryTest {
    private fun id(n: Int) = "%032x".format(n)
    private val gid = GroupId(id(1))
    private val me = MemberId(id(10))
    private val petr = MemberId(id(11))
    private val jana = MemberId(id(12))
    private val gone = MemberId(id(13))
    private val keys = ByteArray(65)
    private fun member(m: MemberId, name: String, role: Role = Role.MEMBER, state: MemberState = MemberState.ACTIVE, heard: Long? = null) =
        Member(m, keys, keys, name, 0xFF56B4E9.toInt(), role, state, lastHeardMs = heard)

    private val members = listOf(
        member(me, "Alex"), member(petr, "Petr", Role.ORGANIZER, heard = 9_000), member(jana, "Jana", heard = 1_000), member(gone, "Tomáš", state = MemberState.LEFT),
    )
    private val group = Group(gid, "Sunday walkers", me, petr, 0, 0)
    private val outing = CoreOuting(OutingId(id(2)), gid, "Walk", 0, null, petr, 0, OutingState.ACTIVE, participating = true)

    private class Fake(
        val summary: List<GroupSummary>, val memberList: List<Member>, sync: SyncStatus, presence: Map<MemberId, Presence>, active: Outing?,
    ) : GroupRepository {
        override val groups: StateFlow<List<GroupSummary>> = MutableStateFlow(summary)
        override val presence: StateFlow<Map<MemberId, Presence>> = MutableStateFlow(presence)
        override val syncStatus: StateFlow<SyncStatus> = MutableStateFlow(sync)
        override val activeOuting: StateFlow<Outing?> = MutableStateFlow(active)
        override val sharing: StateFlow<SharingState> = MutableStateFlow(SharingState.GHOST)
        var joinCodeState: JoinState = JoinState.Failed(app.fieldtick.group.JoinFailure.INVALID_CODE)
        override fun members(group: GroupId) = flowOf(memberList)
        override fun outing(id: OutingId): kotlinx.coroutines.flow.Flow<OutingSnapshot> = TODO()
        override suspend fun createGroup(name: String): Group = TODO()
        var invite: InviteSession? = null
        override fun beginInvite(group: GroupId): InviteSession = invite ?: TODO()
        override suspend fun joinFromQr(payload: String): JoinSession = TODO()
        override suspend fun joinFromCode(code: String): JoinSession = object : JoinSession {
            override val state = MutableStateFlow(joinCodeState)
            override fun close() {}
        }
        override suspend fun startOuting(group: GroupId, name: String): Outing = TODO()
        override suspend fun joinOuting(id: OutingId, mySessionUuid: String?) {}
        override suspend fun leaveOuting(id: OutingId) {}
        override suspend fun setSharing(sharing: SharingState) {}
        override suspend fun removeMember(group: GroupId, member: MemberId) { throw IllegalStateException("organizer only") }
        override suspend fun leaveGroup(group: GroupId) {}
        override suspend fun dissolve(group: GroupId) {}
        override suspend fun keepFind(id: app.fieldtick.group.GroupFindId): Long = 5
    }

    private fun fake(queued: Int = 0, linked: Boolean = true): Fake {
        val sync = SyncStatus(
            links = listOf(LinkInfo(app.fieldtick.group.LinkId("l1"), app.fieldtick.group.TransportId.LAN, petr, gid, "LIVE")),
            members = listOf(MemberSync(petr, true, 0, linked, 9_000), MemberSync(jana, false, 40, false, 1_000)),
            queued = queued, lastSyncMs = 8_000,
        )
        val presence = mapOf(
            me to Presence(me, 1, 0, 50.0, 14.0, 5f, null, null, 0.1, 80, 10_000),
            petr to Presence(petr, 1, 0, 50.0, 14.001, 5f, null, 90f, 0.3, 61, 9_000, linkedDetector = true),
        )
        return Fake(listOf(GroupSummary(group, members, outing, active = true)), members, sync, presence, outing)
    }

    private fun repo(f: Fake, scope: TestScope) = CoreGroupUiRepository(f, scope.backgroundScope, flowOf(emptyList()), nowMs = { 20_000 }, actionDispatcher = kotlinx.coroutines.Dispatchers.Unconfined)

    @Test fun `detail maps roster sync outing and ghost`() = runTest {
        val d = repo(fake(queued = 3), this).group(gid.hex).first()!!
        assertThat(d.members.map { it.name }).containsExactly("Alex", "Petr", "Jana").inOrder()
        assertThat(d.formerMembers.single().standing).isEqualTo(MemberStanding.LEFT)
        assertThat(d.iAmOrganizer).isFalse()
        assertThat(d.members.first { it.name == "Petr" }.isOrganizer).isTrue()
        assertThat(d.members.first { it.name == "Petr" }.hasDetector).isTrue()
        assertThat(d.members.first { it.name == "Petr" }.distanceM!!).isWithin(20.0).of(71.5)
        assertThat(d.sync.reachableMembers).isEqualTo(1)
        assertThat(d.sync.otherMembers).isEqualTo(2)
        assertThat(d.sync.pendingEvents).isEqualTo(3)
        assertThat(d.outing!!.phase).isEqualTo(OutingPhase.ACTIVE)
        assertThat(d.outing!!.joined).isTrue()
        assertThat(d.outing!!.startedByName).isEqualTo("Petr")
        assertThat(d.sharing).isFalse()
    }

    @Test fun `the outing card links my survey record of that outing`() = runTest {
        val none = repo(fake(), this).group(gid.hex).first()!!
        assertThat(none.outing!!.localSessionId).isNull()
        val r = CoreGroupUiRepository(fake(), backgroundScope, flowOf(emptyList()), nowMs = { 20_000 }, actionDispatcher = kotlinx.coroutines.Dispatchers.Unconfined, outingSessions = flowOf(mapOf(outing.id.hex to 42L, id(99) to 7L)))
        assertThat(r.group(gid.hex).first()!!.outing!!.localSessionId).isEqualTo(42L)
    }

    @Test fun `a group I left or that was dissolved is not offered as a working group`() = runTest {
        val left = members.map { if (it.id == me) it.copy(state = MemberState.LEFT) else it }
        val f = Fake(listOf(GroupSummary(group, left, outing)), left, SyncStatus(), emptyMap(), null)
        val r = repo(f, this)
        assertThat(r.groups.first()).isEmpty()
        assertThat(r.group(gid.hex).first()).isNull()
        val gone = Fake(listOf(GroupSummary(group.copy(dissolved = true), members, null)), members, SyncStatus(), emptyMap(), null)
        assertThat(repo(gone, this).groups.first()).isEmpty()
    }

    @Test fun `leaving or dissolving a group wipes the group data kept elsewhere, a refused action does not`() = runTest {
        var wiped = 0
        val r = CoreGroupUiRepository(fake(), backgroundScope, flowOf(emptyList()), nowMs = { 20_000 }, actionDispatcher = kotlinx.coroutines.Dispatchers.Unconfined, onGroupGone = { wiped++ })
        assertThat(r.leaveGroup(gid.hex)).isInstanceOf(GroupActionResult.Done::class.java)
        assertThat(wiped).isEqualTo(1)
        assertThat(r.dissolveGroup(gid.hex)).isInstanceOf(GroupActionResult.Done::class.java)
        assertThat(wiped).isEqualTo(2)
        assertThat(r.removeMember(gid.hex, petr.hex)).isEqualTo(GroupActionResult.NotAllowed)
        assertThat(wiped).isEqualTo(2)
    }

    private fun withMe(state: MemberState) = members.map { if (it.id == me) it.copy(state = state) else it }

    @Test fun `past groups say why they ended and ask only when it was not my doing`() = runTest {
        val left = GroupSummary(group, withMe(MemberState.LEFT), null)
        val g2 = Group(GroupId(id(3)), "Ore hunters", me, petr, 0, 0, dissolved = true)
        val g3 = Group(GroupId(id(4)), "Old walkers", me, petr, 0, 0)
        val f = Fake(listOf(left, GroupSummary(g2, members, null), GroupSummary(g3, withMe(MemberState.REVOKED), null)), members, SyncStatus(), emptyMap(), null)
        val past = repo(f, this).pastGroups.first().associateBy { it.name }
        assertThat(past.keys).containsExactly("Sunday walkers", "Ore hunters", "Old walkers")
        assertThat(past.getValue("Sunday walkers").reason).isEqualTo(app.fieldtick.groupui.model.PastReason.LEFT)
        assertThat(past.getValue("Sunday walkers").decisionPending).isFalse() // asked before leaving
        assertThat(past.getValue("Ore hunters").reason).isEqualTo(app.fieldtick.groupui.model.PastReason.DISSOLVED)
        assertThat(past.getValue("Ore hunters").decisionPending).isTrue()
        assertThat(past.getValue("Old walkers").reason).isEqualTo(app.fieldtick.groupui.model.PastReason.REMOVED)
        assertThat(past.getValue("Old walkers").decisionPending).isTrue()
        assertThat(past.values.all { it.friendsData && it.id != null && it.groupKey == app.fieldtick.model.board.ArchiveKeys.group(it.id!!) }).isTrue()
    }

    @Test fun `delete waits until my leave was handed on, then deletes once and keeps the leaderboards listed`() = runTest {
        // the engine reports `leaving` until a friend has my leave (or the linger time is over), then `left`
        val f = Fake(listOf(GroupSummary(group, withMe(MemberState.LEFT), null, leaving = true)), members, SyncStatus(), emptyMap(), null)
        val deleted = mutableListOf<GroupId>(); var gone = 0
        val records = InMemoryPastGroupRecords()
        val key = app.fieldtick.model.board.ArchiveKeys.group(gid.hex)
        val r = CoreGroupUiRepository(
            f, backgroundScope, flowOf(emptyList()), nowMs = { 20_000 }, actionDispatcher = kotlinx.coroutines.Dispatchers.Unconfined, onGroupGone = { gone++ }, past = records,
            deleteGroupData = { deleted += it; (f.groups as MutableStateFlow).value = emptyList() },
            stored = { g -> f.groups.value.any { it.group.id == g } }, archivedGroups = flowOf(mapOf(key to "Sunday walkers")), pendingPollMs = 1_000,
        )
        assertThat(r.deleteFriendsData(gid.hex)).isInstanceOf(GroupActionResult.Done::class.java)
        testScheduler.advanceTimeBy(5_000); testScheduler.runCurrent()
        assertThat(deleted).isEmpty() // the leave has not reached anyone yet: keys and the event stay
        assertThat(r.pastGroups.first().single().deletePending).isTrue()
        (f.groups as MutableStateFlow).value = listOf(GroupSummary(group, withMe(MemberState.LEFT), null, leaving = false, left = true))
        testScheduler.advanceTimeBy(2_000); testScheduler.runCurrent()
        assertThat(deleted).containsExactly(gid)
        assertThat(records.records.value.getValue(key).decision).isEqualTo(PastDecision.DELETED)
        assertThat(gone).isEqualTo(0) // already wiped when the group was left (leaveGroup), never again by the delete
        // only the leaderboards are left: still listed, without data, opened by its key
        val p = r.pastGroups.first().single()
        assertThat(p.id).isNull(); assertThat(p.friendsData).isFalse(); assertThat(p.groupKey).isEqualTo(key); assertThat(p.name).isEqualTo("Sunday walkers")
        testScheduler.advanceTimeBy(60_000); testScheduler.runCurrent()
        assertThat(deleted).hasSize(1)
    }

    @Test fun `keep records the answer and a working group is never deleted`() = runTest {
        val deleted = mutableListOf<GroupId>()
        val records = InMemoryPastGroupRecords()
        val r = CoreGroupUiRepository(fake(), backgroundScope, flowOf(emptyList()), nowMs = { 20_000 }, actionDispatcher = kotlinx.coroutines.Dispatchers.Unconfined, past = records, deleteGroupData = { deleted += it }, pendingPollMs = 1_000)
        r.keepFriendsData(gid.hex)
        assertThat(records.records.value.values.single().decision).isEqualTo(PastDecision.KEEP)
        r.deleteFriendsData(gid.hex) // still a member (e.g. the leave failed): nothing happens
        testScheduler.advanceTimeBy(5_000); testScheduler.runCurrent()
        assertThat(deleted).isEmpty()
    }

    @Test fun `a group dissolved elsewhere or a removal wipes the group data kept outside the store`() = runTest {
        val f = fake()
        var gone = 0
        CoreGroupUiRepository(f, backgroundScope, flowOf(emptyList()), nowMs = { 20_000 }, actionDispatcher = kotlinx.coroutines.Dispatchers.Unconfined, onGroupGone = { gone++ })
        testScheduler.runCurrent()
        assertThat(gone).isEqualTo(0)
        (f.groups as MutableStateFlow).value = listOf(GroupSummary(group.copy(dissolved = true), members, null))
        testScheduler.runCurrent()
        assertThat(gone).isEqualTo(1)
        // a group that is already past at start does not wipe again on every start (the wipe is not per group: it would also
        // drop the declined proposals of a group I am still in)
        val f2 = Fake(listOf(GroupSummary(group, withMe(MemberState.REVOKED), null)), members, SyncStatus(), emptyMap(), null)
        var gone2 = 0
        CoreGroupUiRepository(f2, backgroundScope, flowOf(emptyList()), nowMs = { 20_000 }, actionDispatcher = kotlinx.coroutines.Dispatchers.Unconfined, onGroupGone = { gone2++ })
        testScheduler.runCurrent()
        assertThat(gone2).isEqualTo(0)
    }

    @Test fun `member rows - no presence is not No detector, former members show no live fields, linked means live`() = runTest {
        // G-3: Jana has sent no presence (no location): her detector state is unknown, not "no detector"
        // G-5: Tomáš left; his last presence (distance, battery) is not news any more; Petr is linked now (control sync)
        val sync = SyncStatus(links = listOf(LinkInfo(app.fieldtick.group.LinkId("l1"), app.fieldtick.group.TransportId.LAN, petr, gid, "LIVE")))
        val presence = mapOf(
            me to Presence(me, 1, 0, 50.0, 14.0, 5f, null, null, 0.1, 80, 10_000),
            petr to Presence(petr, 1, 0, 50.0, 14.001, 5f, null, 90f, 0.3, 61, 1_000, linkedDetector = true),
            gone to Presence(gone, 1, 0, 50.0, 14.002, 5f, null, 90f, 0.3, 87, 1_000, linkedDetector = true),
        )
        val d = repo(Fake(listOf(GroupSummary(group, members, null, active = true)), members, sync, presence, null), this).group(gid.hex).first()!!
        val jana = d.members.first { it.name == "Jana" }
        assertThat(jana.detectorKnown).isFalse()
        assertThat(jana.hasDetector).isFalse()
        val petrRow = d.members.first { it.name == "Petr" }
        assertThat(petrRow.detectorKnown).isTrue()
        assertThat(petrRow.lastHeardMs).isEqualTo(20_000) // linked now: not "last seen 19 s ago"
        val former = d.formerMembers.single()
        assertThat(former.distanceM).isNull()
        assertThat(former.batteryPct).isNull()
        assertThat(former.doseMicroSvH).isNull()
    }

    @Test fun `friends linked outside an outing count as reachable`() = runTest {
        // e2e #10: the Group screen's control sync links phones without an outing; per-member status exists only in an outing
        val sync = SyncStatus(links = listOf(LinkInfo(app.fieldtick.group.LinkId("l1"), app.fieldtick.group.TransportId.LAN, petr, gid, "LIVE")))
        val f = Fake(listOf(GroupSummary(group, members, null, active = true)), members, sync, emptyMap(), null)
        val r = repo(f, this)
        assertThat(r.group(gid.hex).first()!!.sync.reachableMembers).isEqualTo(1)
        assertThat(r.groups.first().single().reachableMembers).isEqualTo(1)
        val handshake = SyncStatus(links = listOf(LinkInfo(app.fieldtick.group.LinkId("l1"), app.fieldtick.group.TransportId.LAN, petr, gid, "AUTH")))
        assertThat(repo(Fake(listOf(GroupSummary(group, members, null, active = true)), members, handshake, emptyMap(), null), this).group(gid.hex).first()!!.sync.reachableMembers).isEqualTo(0)
    }

    @Test fun `an approved joiner keeps the name of the request when the roster has not caught up`() = runTest {
        // e2e #8: "approved" can arrive before the new member is in the members flow
        val f = fake()
        val states = MutableStateFlow<app.fieldtick.group.InviteState>(app.fieldtick.group.InviteState.Waiting)
        f.invite = object : InviteSession {
            override val payload = "ft-grp1:x"; override val code = "ABCD2345"; override val expiresAtMs = 99_000L
            override val state = states
            override fun approve() {}; override fun decline() {}; override fun close() {}
        }
        val h = repo(f, this).beginInvite(gid.hex)
        states.value = app.fieldtick.group.InviteState.Request("Ben", 1, "1234")
        testScheduler.runCurrent()
        states.value = app.fieldtick.group.InviteState.Approved(MemberId(id(77)))
        testScheduler.runCurrent()
        assertThat((h.state.value as app.fieldtick.groupui.model.InviteUiState.Approved).joinerName).isEqualTo("Ben")
    }

    @Test fun `unknown group id yields null and groups list counts active members`() = runTest {
        val r = repo(fake(), this)
        assertThat(r.group("not-hex").first()).isNull()
        val g = r.groups.first().single()
        assertThat(g.memberCount).isEqualTo(3)
        assertThat(g.activeOutingName).isEqualTo("Walk")
    }

    @Test fun `a group I am leaving or have left is past even before the roster says so`() = runTest {
        for (s in listOf(GroupSummary(group, members, null, leaving = true), GroupSummary(group, members, null, left = true))) {
            val r = repo(Fake(listOf(s), members, SyncStatus(), emptyMap(), null), this)
            assertThat(r.groups.first()).isEmpty()
            assertThat(r.group(gid.hex).first()).isNull()
            assertThat(r.pastGroups.first().single().id).isEqualTo(gid.hex)
        }
    }

    @Test fun `a voided typed code keeps the invite open and says the QR still works`() = runTest {
        val f = fake()
        val states = MutableStateFlow<app.fieldtick.group.InviteState>(app.fieldtick.group.InviteState.Waiting)
        val voided = MutableStateFlow(false)
        f.invite = object : InviteSession {
            override val payload = "ft-grp1:x"; override val code = "ABCD2345"; override val expiresAtMs = 99_000L
            override val state = states
            override val typedCodeVoided = voided
            override fun approve() {}; override fun decline() {}; override fun close() {}
        }
        val h = repo(f, this).beginInvite(gid.hex)
        testScheduler.runCurrent()
        assertThat((h.state.value as app.fieldtick.groupui.model.InviteUiState.Waiting).typedCodeVoided).isFalse()
        voided.value = true
        testScheduler.runCurrent()
        val w = h.state.value as app.fieldtick.groupui.model.InviteUiState.Waiting
        assertThat(w.typedCodeVoided).isTrue()
        assertThat(w.qrPayload).isEqualTo("ft-grp1:x")
        // an older core that still sends Voided gets the same open invite, never a dead end
        voided.value = false; states.value = app.fieldtick.group.InviteState.Voided
        testScheduler.runCurrent()
        assertThat((h.state.value as app.fieldtick.groupui.model.InviteUiState.Waiting).typedCodeVoided).isTrue()
    }

    @Test fun `a removed member who tries to rejoin is told so`() = runTest {
        val f = fake().apply { joinCodeState = JoinState.Failed(app.fieldtick.group.JoinFailure.REJECTED) }
        val h = repo(f, this).joinWithCode("ABCD2345", "Alex", 1)
        kotlinx.coroutines.yield()
        testScheduler.advanceUntilIdle()
        assertThat(h.state.value).isEqualTo(JoinUiState.Failed(JoinFailure.REMOVED))
    }

    @Test fun `core refusals become not allowed and join failures map`() = runTest {
        val f = fake()
        val r = repo(f, this)
        assertThat(r.removeMember(gid.hex, petr.hex)).isEqualTo(GroupActionResult.NotAllowed)
        assertThat(r.keepFind("uuid")).isInstanceOf(GroupActionResult.Done::class.java)
        val h = r.joinWithCode("ABCD2345", "Alex", 1)
        val job = kotlinx.coroutines.CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        kotlinx.coroutines.yield()
        testScheduler.advanceUntilIdle()
        assertThat(h.state.value).isEqualTo(JoinUiState.Failed(JoinFailure.WRONG_CODE))
        job.hashCode()
    }
}

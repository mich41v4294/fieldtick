package app.fieldtick.ui.group

import app.fieldtick.group.Scenario
import app.fieldtick.group.SimNetwork
import app.fieldtick.group.SimNode
import app.fieldtick.groupui.model.GroupDetailUi
import app.fieldtick.groupui.model.GroupSettingsUi
import app.fieldtick.groupui.model.InviteUiState
import app.fieldtick.groupui.model.JoinUiState
import app.fieldtick.groupui.model.MemberStanding
import app.fieldtick.groupui.model.TransportKind
import app.fieldtick.groupui.model.TransportProblem
import app.fieldtick.groupui.model.TransportStatusUi
import app.fieldtick.groupui.port.GroupSettingsPort
import app.fieldtick.groupui.vm.CreateGroupViewModel
import app.fieldtick.groupui.vm.GroupDetailViewModel
import app.fieldtick.groupui.vm.GroupMessage
import app.fieldtick.groupui.vm.InviteViewModel
import app.fieldtick.groupui.vm.JoinViewModel
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.coroutines.ContinuationInterceptor

/**
 * The group screens' view models and the app's adapter ([CoreGroupUiRepository]) on top of the REAL group engine over a
 * simulated network (three phones): create, invite, join (QR), approve, start / join / leave an outing, remove a member,
 * leave and dissolve. Only the UI models are asserted (what the screens show).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GroupFlowsRealCoreTest {
    private lateinit var net: SimNetwork
    private lateinit var a: SimNode
    private lateinit var b: SimNode
    private lateinit var c: SimNode
    private val jobs = ArrayList<Job>()

    private class Settings : GroupSettingsPort {
        val flow = MutableStateFlow(GroupSettingsUi())
        override val settings: Flow<GroupSettingsUi> = flow
        override suspend fun update(transform: (GroupSettingsUi) -> GroupSettingsUi) = flow.update(transform)
    }

    private val transports = MutableStateFlow(listOf(TransportStatusUi(TransportKind.NEARBY), TransportStatusUi(TransportKind.LAN)))

    /** Actions run on the simulation's virtual-time dispatcher (production uses Dispatchers.Default for Keystore signing). */
    private fun simDispatcher() = net.scopeFor().coroutineContext[kotlin.coroutines.ContinuationInterceptor] as kotlinx.coroutines.CoroutineDispatcher

    private fun ui(n: SimNode) = CoreGroupUiRepository(n.repo, net.scopeFor(), transports, nowMs = { net.wallNow() }, actionDispatcher = simDispatcher())

    @Before fun setUp() {
        net = SimNetwork(31)
        kotlinx.coroutines.Dispatchers.setMain(net.scopeFor().coroutineContext[ContinuationInterceptor] as CoroutineDispatcher)
        a = net.node("a"); b = net.node("b"); c = net.node("c")
        Scenario.linkAll(net, listOf(a, b, c))
        for (n in listOf(a, b, c)) n.repo.setControlSyncWanted(true)
    }

    @After fun tearDown() {
        jobs.forEach { it.cancel() }
        kotlinx.coroutines.Dispatchers.resetMain()
    }

    private fun <T> keep(flow: Flow<T>) { jobs += net.scopeFor().launch { flow.collect {} } }
    private fun detail(n: SimNode, ui: CoreGroupUiRepository, gid: String): GroupDetailUi? = n.exec { ui.group(gid).first() }

    /** Create through the screen's VM, then invite + join through the invite and join VMs; returns the group id. */
    private fun createAndJoin(uiA: CoreGroupUiRepository, joiners: List<Pair<SimNode, String>>): String {
        val create = CreateGroupViewModel(uiA, Settings())
        create.setGroupName("Sunday walkers"); create.setDisplayName("Alex")
        net.advance(100)
        create.create()
        assertThat(net.until(10_000) { create.state.value.createdGroupId != null }).isTrue()
        val gid = create.state.value.createdGroupId!!
        for ((node, name) in joiners) {
            val invite = InviteViewModel(uiA, gid)
            assertThat(net.until(10_000) { invite.state.value is InviteUiState.Waiting }).isTrue()
            val waiting = invite.state.value as InviteUiState.Waiting
            val join = JoinViewModel(ui(node), Settings())
            join.setDisplayName(name)
            net.advance(100)
            assertThat(join.onScanned(waiting.qrPayload)).isTrue()
            assertThat(net.until(120_000) { invite.state.value is InviteUiState.Request }).isTrue()
            val req = invite.state.value as InviteUiState.Request
            assertThat(req.joinerName).isEqualTo(name)
            val shown = join.state.value.join as JoinUiState.WaitingForApproval
            assertThat(shown.confirmationCode).isEqualTo(req.confirmationCode)
            invite.approve()
            assertThat(net.until(60_000) { join.state.value.join is JoinUiState.Joined }).isTrue()
            val joined = join.state.value.join as JoinUiState.Joined
            assertThat(joined.groupId).isEqualTo(gid)
            // The joined screen says which group was joined: the name must not be blank.
            assertThat(joined.groupName).isEqualTo("Sunday walkers")
            assertThat(net.until(30_000) { invite.state.value is InviteUiState.Approved }).isTrue()
            assertThat((invite.state.value as InviteUiState.Approved).joinerName).isEqualTo(name)
            net.advance(2_000)
        }
        return gid
    }

    @Test fun createInviteJoinApproveThenOutingLeaveRemoveLeaveAndDissolve() {
        val uiA = ui(a); val uiB = ui(b); val uiC = ui(c)
        val gid = createAndJoin(uiA, listOf(b to "Jana", c to "Petr"))
        net.settle(app.fieldtick.group.GroupId(gid))

        val onA = detail(a, uiA, gid)!!
        assertThat(onA.iAmOrganizer).isTrue()
        assertThat(onA.members.map { it.name }).containsExactly("Alex", "Jana", "Petr")
        assertThat(onA.members.first().isMe).isTrue()
        val onB = detail(b, uiB, gid)!!
        assertThat(onB.iAmOrganizer).isFalse()
        assertThat(onB.members.single { it.isOrganizer }.name).isEqualTo("Alex")

        // ---- outing: A starts, B joins, both see the live strip; B leaves -> B's strip goes away
        val vmA = GroupDetailViewModel(uiA, gid); keep(vmA.state)
        val vmB = GroupDetailViewModel(uiB, gid); keep(vmB.state)
        val msgA = ArrayList<GroupMessage>(); jobs += net.scopeFor().launch { vmA.messages.collect { msgA += it } }
        val msgB = ArrayList<GroupMessage>(); jobs += net.scopeFor().launch { vmB.messages.collect { msgB += it } }
        vmA.startOuting("Hřebeny", linkSession = false)
        assertThat(net.until(10_000) { GroupMessage.OUTING_STARTED in msgA }).isTrue()
        assertThat(net.until(180_000) { vmB.state.value.detail?.outing != null }).isTrue()
        val outingOnB = vmB.state.value.detail!!.outing!!
        assertThat(outingOnB.name).isEqualTo("Hřebeny")
        assertThat(outingOnB.joined).isFalse()
        assertThat(outingOnB.startedByName).isEqualTo("Alex")
        assertThat(b.exec { uiB.liveStrip.first() }).isNull()
        vmB.joinOuting(outingOnB.id, linkSession = false)
        assertThat(net.until(10_000) { GroupMessage.OUTING_JOINED in msgB }).isTrue()
        assertThat(vmB.state.value.detail!!.outing!!.joined).isTrue()
        val strip = b.exec { uiB.liveStrip.first() }!!
        assertThat(strip.outingName).isEqualTo("Hřebeny")
        assertThat(strip.groupName).isEqualTo("Sunday walkers")
        vmB.leaveOuting(outingOnB.id)
        assertThat(net.until(10_000) { GroupMessage.OUTING_LEFT in msgB }).isTrue()
        assertThat(b.exec { uiB.liveStrip.first() }).isNull()
        assertThat(vmB.state.value.detail!!.outing?.joined).isNotEqualTo(true)

        // ---- organizer removes Petr: A lists him as a former member (removed); Petr's phone no longer shows an active group
        vmA.removeMember(onA.members.single { it.name == "Petr" }.id)
        assertThat(net.until(10_000) { GroupMessage.MEMBER_REMOVED in msgA }).isTrue()
        assertThat(net.until(30_000) { vmA.state.value.detail!!.members.none { it.name == "Petr" } }).isTrue()
        assertThat(vmA.state.value.detail!!.formerMembers.single { it.name == "Petr" }.standing).isEqualTo(MemberStanding.REMOVED)

        // ---- a member cannot remove anyone: the screen gets "not allowed", nothing changes
        vmB.removeMember(onB.members.single { it.name == "Alex" }.id)
        assertThat(net.until(10_000) { GroupMessage.NOT_ALLOWED in msgB }).isTrue()

        // ---- Jana leaves: her screen closes, Alex sees her as a former member
        vmB.leaveGroup()
        assertThat(net.until(10_000) { vmB.gone.value }).isTrue()
        // the group I left is no longer offered as a working group (its data stays for Records)
        assertThat(net.until(30_000) { b.exec { uiB.groups.first() }.none { it.id == gid } }).isTrue()
        assertThat(detail(b, uiB, gid)).isNull()
        assertThat(net.until(120_000) { vmA.state.value.detail!!.formerMembers.any { it.name == "Jana" && it.standing == MemberStanding.LEFT } }).isTrue()

        // ---- the organizer dissolves the group: the detail screen closes
        vmA.dissolve()
        assertThat(net.until(10_000) { vmA.gone.value }).isTrue()
        assertThat(detail(a, uiA, gid)).isNull()
        assertThat(a.exec { uiA.groups.first() }.map { it.id }).doesNotContain(gid)
    }

    /**
     * CROSS-AREA (core): a removed member is never told. Links refuse a revoked peer, so the `Revoke` never reaches the removed phone:
     * its Group screen keeps showing everyone (itself included) as active, with "Start an outing", indefinitely.
     */
    @Test fun aRemovedMemberSeesThatTheyWereRemoved() {
        // e2e #9 / core protocol fix: the removal reaches the removed phone, which then lists the group under Past groups with
        // the "You were removed" question instead of offering it as a working group.
        val g = Scenario.formGroup(net, a, listOf(b, c))
        net.settle(g.id)
        a.exec { a.repo.removeMember(g.id, c.id) }
        net.advance(600_000)
        val uiC = ui(c)
        assertThat(detail(c, uiC, g.id.hex)).isNull()
        assertThat(c.exec { uiC.groups.first() }).isEmpty()
        val past = c.exec { uiC.pastGroups.first() }.single()
        assertThat(past.reason).isEqualTo(app.fieldtick.groupui.model.PastReason.REMOVED)
        assertThat(past.decisionPending).isTrue()
        assertThat(past.friendsData).isTrue()
    }

    @Test fun aFriendsFindReachesMapAndRecordsAndItsEditsAndDeleteFollow() {
        val g = Scenario.formGroup(net, a, listOf(b))
        val o = Scenario.outing(net, a, g.id, listOf(b))
        val uuid = "0000000a-0000-4000-8000-00000000000a"
        fun map() = a.exec { a.repo.mapState({ net.wallNow() }, { 0 }).first() }
        fun records() = app.fieldtick.ui.records.GroupRecordsMapper.outing(a.exec { a.repo.outing(o.id).first() }, a.repo.groups.value)
        b.walk(Scenario.straight(net, 50.0, 14.0, 6), 10_000)
        net.advance(60_000)
        b.feed.onFind(app.fieldtick.group.FindSnapshot(uuid, net.wallNow(), 50.0005, 14.0, 5f, "Pitchblende", "", 4_200, 300, 3.0, 2))
        net.advance(30_000)
        val f = map().finds.single()
        assertThat(f.title).isEqualTo("Pitchblende")
        assertThat(f.memberName).isEqualTo("Jana")
        assertThat(f.doseMicroSvH).isWithin(1e-9).of(4.2)
        assertThat(map().members.single().name).isEqualTo("Jana")
        assertThat(records().finds.single().name).isEqualTo("Pitchblende")

        // renamed on Jana's phone: the callout and Records show the new name, not the old one
        b.feed.onFindEdited(app.fieldtick.group.FindSnapshot(uuid, net.wallNow(), 50.0005, 14.0, 5f, "Uraninite", "vein", 4_200, 300, 3.0, 2))
        net.advance(30_000)
        assertThat(map().finds.single().title).isEqualTo("Uraninite")
        assertThat(records().finds.single().name).isEqualTo("Uraninite")

        // made Private on Jana's phone: withdrawn everywhere
        b.feed.onFindEdited(app.fieldtick.group.FindSnapshot(uuid, net.wallNow(), 50.0005, 14.0, 5f, "Uraninite", "vein", 4_200, 300, 3.0, 2, isPrivate = true))
        net.advance(30_000)
        assertThat(map().finds).isEmpty()
        assertThat(records().finds).isEmpty()
    }

    @Test fun processDeathMidOutingRestoresTheScreenAndTheEndedOutingStaysInRecords() {
        val g = Scenario.formGroup(net, a, listOf(b))
        val o = Scenario.outing(net, a, g.id, listOf(b))
        b.walk(Scenario.straight(net, 50.0, 14.0, 6), 10_000)
        net.advance(60_000)
        val lastFixWall = net.wallNow() - 10_000 // the sixth fix was written ~10 s ago
        net.advance(120_000) // Jana stands still for two minutes (no live positions)

        // Alex's app process dies and comes back: a new engine on the same store, a new adapter and a new screen view model
        a.crash(); a.restart()
        val uiA = ui(a)
        val vm = GroupDetailViewModel(uiA, g.id.hex); keep(vm.state)
        assertThat(net.until(30_000) { vm.state.value.detail?.outing != null }).isTrue()
        val d = vm.state.value.detail!!
        assertThat(d.outing!!.id).isEqualTo(o.id.hex)
        assertThat(d.outing!!.joined).isTrue()
        assertThat(d.members.map { it.name }).containsExactly("Alex", "Jana")
        assertThat(a.exec { uiA.liveStrip.first() }?.outingName).isEqualTo("Walk")
        assertThat(net.until(120_000) { a.exec { a.repo.mapState({ net.wallNow() }, { 0 }).first() }.members.any { it.name == "Jana" } }).isTrue()
        // shown at her last point with the age of that point (dimmed as old news), not as if heard just now
        val jana = a.exec { a.repo.mapState({ net.wallNow() }, { 0 }).first() }.members.single { it.name == "Jana" }
        assertThat(jana.lastHeardMs!!).isAtMost(lastFixWall + 15_000)
        assertThat(net.wallNow() - jana.lastHeardMs!!).isAtLeast(100_000)

        // everyone leaves: the outing ends, and Records keeps its Group chip (the session of the outing stays a group session)
        a.exec { a.repo.leaveOuting(o.id) }; b.exec { b.repo.leaveOuting(o.id) }
        net.advance(120_000)
        assertThat(a.exec { uiA.liveStrip.first() }).isNull()
        val chips = app.fieldtick.ui.records.GroupRecordsMapper.chips(a.repo.groups.value)
        assertThat(chips[o.id.hex]?.outingName).isEqualTo("Walk")
        assertThat(chips[o.id.hex]?.people).isEqualTo(2)
    }

    @Test fun inviteScreenSaysLanOnlyWhenNearbyCannotWork() {
        val uiA = ui(a)
        Scenario.profile(a, "Alex")
        val g = a.exec { a.repo.createGroup("G") }
        transports.value = listOf(TransportStatusUi(TransportKind.NEARBY, TransportProblem.NOT_AVAILABLE), TransportStatusUi(TransportKind.LAN))
        val invite = InviteViewModel(uiA, g.id.hex)
        keep(invite.state)
        net.advance(1_000)
        val w = invite.state.value as InviteUiState.Waiting
        assertThat(w.nearbyAvailable).isFalse()
        assertThat(w.lanAvailable).isTrue()
    }
}

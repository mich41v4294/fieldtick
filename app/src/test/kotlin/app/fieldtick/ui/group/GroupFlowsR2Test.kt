package app.fieldtick.ui.group

import app.fieldtick.group.Scenario
import app.fieldtick.group.SimNetwork
import app.fieldtick.group.SimNode
import app.fieldtick.groupui.model.GroupSettingsUi
import app.fieldtick.groupui.model.InviteUiState
import app.fieldtick.groupui.model.JoinFailure
import app.fieldtick.groupui.model.JoinUiState
import app.fieldtick.groupui.model.TransportKind
import app.fieldtick.groupui.model.TransportStatusUi
import app.fieldtick.groupui.port.GroupSettingsPort
import app.fieldtick.groupui.vm.GroupDetailViewModel
import app.fieldtick.groupui.vm.InviteViewModel
import app.fieldtick.groupui.vm.JoinViewModel
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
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
 * Round-2 verification of the group flows through the screens' view models and the app adapter, on the REAL engine over the
 * simulated network: paths the first suite does not walk (typed code, decline, invite while group mode is still starting,
 * rejoining after a leave or a removal, also after a process start).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GroupFlowsR2Test {
    private lateinit var net: SimNetwork
    private lateinit var a: SimNode
    private lateinit var b: SimNode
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
        net = SimNetwork(77)
        kotlinx.coroutines.Dispatchers.setMain(net.scopeFor().coroutineContext[ContinuationInterceptor] as CoroutineDispatcher)
        a = net.node("a"); b = net.node("b")
        Scenario.linkAll(net, listOf(a, b))
        for (n in listOf(a, b)) n.repo.setControlSyncWanted(true)
    }

    @After fun tearDown() {
        jobs.forEach { it.cancel() }
        kotlinx.coroutines.Dispatchers.resetMain()
    }

    private fun <T> keep(flow: Flow<T>) { jobs += net.scopeFor().launch { flow.collect {} } }

    /** Invite on A's screen, B scans the QR (or types the code) on the join screen; returns the two view models at the request. */
    private fun request(uiA: CoreGroupUiRepository, uiB: CoreGroupUiRepository, gid: String, typed: Boolean = false): Pair<InviteViewModel, JoinViewModel> {
        val invite = InviteViewModel(uiA, gid); keep(invite.state)
        net.advance(500)
        val waiting = invite.state.value as InviteUiState.Waiting
        val join = JoinViewModel(uiB, Settings())
        join.setDisplayName("Jana")
        net.advance(100)
        if (typed) { join.setCode(waiting.typedCode); join.joinWithTypedCode() } else assertThat(join.onScanned(waiting.qrPayload)).isTrue()
        assertThat(net.until(120_000) { invite.state.value is InviteUiState.Request || join.state.value.join is JoinUiState.Failed }).isTrue()
        return invite to join
    }

    private fun joinThroughScreens(uiA: CoreGroupUiRepository, uiB: CoreGroupUiRepository, gid: String, typed: Boolean = false): JoinUiState {
        val (invite, join) = request(uiA, uiB, gid, typed)
        if (invite.state.value is InviteUiState.Request) {
            invite.approve()
            net.until(60_000) { join.state.value.join is JoinUiState.Joined || join.state.value.join is JoinUiState.Failed }
        }
        val out = join.state.value.join
        join.reset()
        net.advance(2_000)
        return out
    }

    @Test fun theTypedCodePathJoinsAndTheConfirmationCodesMatch() {
        val uiA = ui(a); val uiB = ui(b)
        Scenario.profile(a, "Alex")
        val g = a.exec { a.repo.createGroup("Ridge") }
        val (invite, join) = request(uiA, uiB, g.id.hex, typed = true)
        val req = invite.state.value as InviteUiState.Request
        assertThat((join.state.value.join as JoinUiState.WaitingForApproval).confirmationCode).isEqualTo(req.confirmationCode)
        invite.approve()
        assertThat(net.until(60_000) { join.state.value.join is JoinUiState.Joined }).isTrue()
        assertThat((join.state.value.join as JoinUiState.Joined).groupName).isEqualTo("Ridge")
    }

    @Test fun aDeclinedRequestIsShownOnBothPhones() {
        val uiA = ui(a); val uiB = ui(b)
        Scenario.profile(a, "Alex")
        val g = a.exec { a.repo.createGroup("Ridge") }
        val (invite, join) = request(uiA, uiB, g.id.hex)
        invite.decline()
        assertThat(net.until(60_000) { join.state.value.join is JoinUiState.Failed }).isTrue()
        assertThat(join.state.value.join).isEqualTo(JoinUiState.Failed(JoinFailure.DECLINED))
        assertThat(invite.state.value).isEqualTo(InviteUiState.Declined)
        assertThat(b.exec { uiB.groups.first() }).isEmpty()
    }

    /**
     * The invite screen is the top of the back stack after a process death: its view model is created on the main thread before group
     * mode has attached its transports (and before the engine has loaded its groups). That must not crash the app.
     */
    @Test fun theInviteScreenDoesNotCrashWhileGroupModeIsStillStarting() {
        Scenario.profile(a, "Alex")
        val g = a.exec { a.repo.createGroup("Ridge") }
        a.exec { a.engine.detach() }
        val uiA = ui(a)
        val invite = InviteViewModel(uiA, g.id.hex) // threw "group mode is not running"
        keep(invite.state)
        // group mode comes up: the invitation opens by itself
        a.engine.attach(a.scope, a.transports, a.clock)
        assertThat(net.until(30_000) { invite.state.value is InviteUiState.Waiting }).isTrue()
        val uiB = ui(b)
        val join = JoinViewModel(uiB, Settings()); join.setDisplayName("Jana")
        assertThat(join.onScanned((invite.state.value as InviteUiState.Waiting).qrPayload)).isTrue()
        assertThat(net.until(120_000) { invite.state.value is InviteUiState.Request }).isTrue()
    }

    @Test fun anInviteForAGroupThatCannotInviteFailsInsteadOfCrashing() {
        Scenario.profile(a, "Alex")
        val uiA = ui(a)
        val invite = InviteViewModel(uiA, "0123456789abcdef0123456789abcdef") // unknown group
        keep(invite.state)
        assertThat(net.until(60_000) { invite.state.value is InviteUiState.Failed }).isTrue()
    }

    @Test fun aMemberWhoLeftCanRejoinWithANewInvite() {
        val g = Scenario.formGroup(net, a, listOf(b))
        net.settle(g.id)
        val uiA = ui(a); val uiB = ui(b)
        val vmB = GroupDetailViewModel(uiB, g.id.hex); keep(vmB.state)
        net.advance(1_000)
        vmB.leaveGroup(deleteFriendsData = false)
        assertThat(net.until(60_000) { vmB.gone.value }).isTrue()
        net.advance(120_000)
        assertThat(joinThroughScreens(uiA, uiB, g.id.hex)).isInstanceOf(JoinUiState.Joined::class.java)
        assertThat(net.until(60_000) { b.exec { uiB.groups.first() }.any { it.id == g.id.hex } }).isTrue()
    }

    /**
     * CROSS-AREA (core, LinkManager.joinFromQr + GroupEngine load): after a restart `rt.left` is recomputed as
     * `keys empty && dissolved`, so a group I left is "not left" again and `joinFromQr` refuses the new invitation locally with
     * ALREADY_MEMBER before contacting anyone. Rejoining after a leave works only until the app restarts.
     * Fixed in core (group-r2-protocol): `rt.left` is now "no control key", whatever the reason.
     */
    @Test fun aMemberWhoLeftCanRejoinAfterTheAppRestarted() {
        val g = Scenario.formGroup(net, a, listOf(b))
        net.settle(g.id)
        b.exec { b.repo.leaveGroup(g.id) }
        net.advance(120_000)
        b.crash(); b.restart(); b.repo.setControlSyncWanted(true)
        Scenario.linkAll(net, listOf(a, b))
        net.advance(5_000)
        val uiA = ui(a); val uiB = ui(b)
        assertThat(joinThroughScreens(uiA, uiB, g.id.hex)).isInstanceOf(JoinUiState.Joined::class.java)
    }

    @Test fun aRemovedMemberIsToldSoAlsoAfterTheAppRestarted() {
        val g = Scenario.formGroup(net, a, listOf(b))
        net.settle(g.id)
        a.exec { a.repo.removeMember(g.id, b.id) }
        net.advance(600_000)
        // Jana answered "Keep" to the removal notice
        val past = InMemoryPastGroupRecords()
        val before = CoreGroupUiRepository(b.repo, net.scopeFor(), transports, nowMs = { net.wallNow() }, actionDispatcher = simDispatcher(), past = past)
        b.exec { before.keepFriendsData(g.id.hex) }
        b.crash(); b.restart(); b.repo.setControlSyncWanted(true)
        net.advance(5_000)
        Scenario.linkAll(net, listOf(a, b))
        net.advance(5_000)
        val uiA = ui(a); val uiB = CoreGroupUiRepository(b.repo, net.scopeFor(), transports, nowMs = { net.wallNow() }, actionDispatcher = simDispatcher(), past = past)
        assertThat(joinThroughScreens(uiA, uiB, g.id.hex)).isEqualTo(JoinUiState.Failed(JoinFailure.REMOVED))
    }

    /**
     * A member who left, and whose leave reached the group, rejoins after an app restart with a new invitation, by QR and by typed
     * code, without deleting anything first (core keeps a group without a control key as left, design 2.4). The join screen used to
     * say "delete friends' data first" here (PAST_GROUP, round-2 app C1); core fixed C1.
     */
    @Test fun aMemberWhoLeftRejoinsAfterARestartByQrAndByTypedCode() {
        for (typed in listOf(false, true)) {
            val n = net.node("j$typed")
            Scenario.linkAll(net, listOf(a, b, n))
            n.repo.setControlSyncWanted(true)
            val g = Scenario.formGroup(net, a, listOf(b))
            Scenario.profile(n, "Eva")
            check(Scenario.join(net, a, n, g.id))
            net.settle(g.id)
            n.exec { n.repo.leaveGroup(g.id) }
            net.advance(120_000)
            n.crash(); n.restart(); n.repo.setControlSyncWanted(true)
            for (m in listOf(a, b)) net.link(m, n)
            net.advance(5_000)
            val uiA = ui(a); val uiN = ui(n)
            assertWithMessage("typed=$typed").that(joinThroughScreens(uiA, uiN, g.id.hex, typed)).isInstanceOf(JoinUiState.Joined::class.java)
            assertThat(net.until(60_000) { n.exec { uiN.groups.first() }.any { it.id == g.id.hex } }).isTrue()
        }
    }

    /**
     * The same in a group whose keys were renewed before (another member left and came back): CROSS-AREA, core. My leave is handed on
     * and the keys are dropped (`left`), but after a restart the group loads with a control key again (likely a stored KeyGrant re-read
     * by `registerGrant` at load) and my own record unreadable: neither left nor leaving nor active. Core then refuses the invitation
     * as ALREADY_MEMBER. Until that is fixed the app must still say how to get back in (PAST_GROUP: delete friends' data under Past
     * groups), and that way must work. Once core is fixed the first join simply succeeds, which this test also accepts.
     */
    @Test fun aMemberWhoLeftARekeyedGroupCanAlwaysGetBackInAfterARestart() {
        for (typed in listOf(false, true)) {
            val n = net.node("k$typed")
            Scenario.linkAll(net, listOf(a, b, n))
            n.repo.setControlSyncWanted(true)
            val g = Scenario.formGroup(net, a, listOf(b))
            // history: another member leaves and is admitted again (the organizer renews the keys in between)
            val x = net.node("x$typed")
            Scenario.linkAll(net, listOf(a, b, n, x))
            x.repo.setControlSyncWanted(true)
            Scenario.profile(x, "Ota")
            check(Scenario.join(net, a, x, g.id))
            net.settle(g.id)
            x.exec { x.repo.leaveGroup(g.id) }
            net.advance(120_000)
            a.exec { a.repo.rekey(g.id) }
            net.settle(g.id)
            Scenario.profile(n, "Eva")
            check(Scenario.join(net, a, n, g.id))
            net.settle(g.id)
            n.exec { n.repo.leaveGroup(g.id) }
            net.advance(120_000)
            n.crash(); n.restart(); n.repo.setControlSyncWanted(true)
            for (m in listOf(a, b, x)) net.link(m, n)
            net.advance(5_000)
            val uiA = ui(a); val uiN = ui(n)
            val first = joinThroughScreens(uiA, uiN, g.id.hex, typed)
            if (first !is JoinUiState.Joined) {
                assertWithMessage("typed=$typed").that(first).isEqualTo(JoinUiState.Failed(JoinFailure.PAST_GROUP))
                // "Delete friends' data" under Past groups ends in GroupEngine.deleteGroupData (GroupRuntime.deleteGroupData)
                n.exec { n.engine.deleteGroupData(g.id) }
                net.advance(2_000)
                assertWithMessage("typed=$typed after delete").that(joinThroughScreens(uiA, uiN, g.id.hex, typed)).isInstanceOf(JoinUiState.Joined::class.java)
            }
            assertThat(net.until(60_000) { n.exec { uiN.groups.first() }.any { it.id == g.id.hex } }).isTrue()
        }
    }

    @Test fun scanningAnInviteToAGroupIAmInSaysSo() {
        val g = Scenario.formGroup(net, a, listOf(b))
        net.settle(g.id)
        val uiA = ui(a); val uiB = ui(b)
        val out = joinThroughScreens(uiA, uiB, g.id.hex)
        assertThat(out).isEqualTo(JoinUiState.Failed(JoinFailure.ALREADY_MEMBER))
    }

    /**
     * After a process start the engine cannot read the roster of a group whose keys it dropped (I was removed, or my leave was
     * handed on): my own member record is missing. The group must stay a past group, never come back as a working group with
     * "Start an outing" and "Invite".
     */
    @Test fun aGroupIWasRemovedFromStaysPastAfterARestart() {
        val g = Scenario.formGroup(net, a, listOf(b))
        net.settle(g.id)
        a.exec { a.repo.removeMember(g.id, b.id) }
        net.advance(600_000)
        b.crash(); b.restart()
        net.advance(5_000)
        val uiB = ui(b)
        assertThat(b.exec { uiB.groups.first() }).isEmpty()
        assertThat(detail(b, uiB, g.id.hex)).isNull()
        assertThat(b.exec { uiB.pastGroups.first() }.map { it.id }).containsExactly(g.id.hex)
    }

    @Test fun aGroupILeftStaysPastAfterARestart() {
        val g = Scenario.formGroup(net, a, listOf(b))
        net.settle(g.id)
        // left through the screen, which records the answer about friends' data (kept across the restart)
        val past = InMemoryPastGroupRecords()
        val vmB = GroupDetailViewModel(CoreGroupUiRepository(b.repo, net.scopeFor(), transports, nowMs = { net.wallNow() }, actionDispatcher = simDispatcher(), past = past), g.id.hex)
        keep(vmB.state); net.advance(1_000)
        vmB.leaveGroup(deleteFriendsData = false)
        assertThat(net.until(60_000) { vmB.gone.value }).isTrue()
        net.advance(120_000)
        b.crash(); b.restart()
        net.advance(5_000)
        val uiB = CoreGroupUiRepository(b.repo, net.scopeFor(), transports, nowMs = { net.wallNow() }, actionDispatcher = simDispatcher(), past = past)
        assertThat(b.exec { uiB.groups.first() }).isEmpty()
        assertThat(b.exec { uiB.pastGroups.first() }.single().decisionPending).isFalse()
        assertThat(b.exec { uiB.pastGroups.first() }.single().reason).isEqualTo(app.fieldtick.groupui.model.PastReason.LEFT)
    }

    /**
     * e2e round 2: B left (answered "Keep"), was invited again, and was then removed. The answer to the old leave must not
     * stand for the removal: B is asked about friends' data again (the removal banner) and the group is listed as removed.
     * It used to stay "left, kept" with no banner, and a "Delete" answer to the old leave would have deleted the group's data
     * after the removal without asking.
     */
    @Test fun aRemovalAfterRejoiningIsAskedAboutAgain() {
        val g = Scenario.formGroup(net, a, listOf(b))
        net.settle(g.id)
        for (oldAnswer in listOf(false, true)) {
            val n = net.node("r$oldAnswer")
            Scenario.linkAll(net, listOf(a, b, n))
            n.repo.setControlSyncWanted(true)
            Scenario.profile(n, "Eva")
            check(Scenario.join(net, a, n, g.id))
            net.settle(g.id)
            val past = InMemoryPastGroupRecords()
            val uiN = CoreGroupUiRepository(n.repo, net.scopeFor(), transports, nowMs = { net.wallNow() }, actionDispatcher = simDispatcher(), past = past)
            val vmN = GroupDetailViewModel(uiN, g.id.hex); keep(vmN.state)
            net.advance(1_000)
            vmN.leaveGroup(deleteFriendsData = oldAnswer)
            assertThat(net.until(60_000) { vmN.gone.value }).isTrue()
            net.advance(120_000)
            assertThat(joinThroughScreens(ui(a), uiN, g.id.hex)).isInstanceOf(JoinUiState.Joined::class.java)
            assertThat(net.until(60_000) { n.exec { uiN.groups.first() }.any { it.id == g.id.hex } }).isTrue()
            net.advance(30_000) // a pending "Delete" from the old leave would run now (pendingPollMs)
            // Deterministic (group-decisions): the removed phone learns of its removal from the remover, which hands it the news and
            // then cuts the link. A phone that is not linked to the remover at that moment hears it only from a peer that still links
            // it, and B may already hold the removal and refuse it: then it never hears it in this test. Remove once A links N.
            assertThat(net.until(300_000) { a.repo.syncStatus.value.links.any { it.state == "LIVE" && it.peer == n.id } }).isTrue()
            a.exec { a.repo.removeMember(g.id, n.id) }
            assertThat(net.until(600_000) { n.exec { uiN.pastGroups.first() }.any { it.id == g.id.hex } }).isTrue()
            net.advance(30_000)
            val p = n.exec { uiN.pastGroups.first() }.single { it.id == g.id.hex }
            assertThat(p.reason).isEqualTo(app.fieldtick.groupui.model.PastReason.REMOVED)
            assertThat(p.decisionPending).isTrue()
            assertThat(p.friendsData).isTrue()
        }
    }

    /**
     * The same after a restart: left with "Delete" (the data is gone), the app restarted, invited back. The group is first seen
     * as a working group after the restart, so the old answer must be dropped then too (otherwise a second removal of a new
     * identity, which has the same reason, would stand on it and never ask).
     */
    @Test fun anOldAnswerIsDroppedWhenRejoiningAfterARestart() {
        val g = Scenario.formGroup(net, a, listOf(b))
        net.settle(g.id)
        val n = net.node("rr")
        Scenario.linkAll(net, listOf(a, b, n))
        n.repo.setControlSyncWanted(true)
        Scenario.profile(n, "Eva")
        check(Scenario.join(net, a, n, g.id))
        net.settle(g.id)
        val past = InMemoryPastGroupRecords()
        val key = app.fieldtick.model.board.ArchiveKeys.group(g.id.hex)
        val uiN = CoreGroupUiRepository(n.repo, net.scopeFor(), transports, nowMs = { net.wallNow() }, actionDispatcher = simDispatcher(), past = past)
        val vmN = GroupDetailViewModel(uiN, g.id.hex); keep(vmN.state)
        net.advance(1_000)
        vmN.leaveGroup(deleteFriendsData = true)
        assertThat(net.until(60_000) { vmN.gone.value }).isTrue()
        assertThat(net.until(600_000) { past.records.value[key]?.decision == PastDecision.DELETED }).isTrue()
        n.crash(); n.restart(); n.repo.setControlSyncWanted(true)
        Scenario.linkAll(net, listOf(a, b, n))
        net.advance(5_000)
        val uiN2 = CoreGroupUiRepository(n.repo, net.scopeFor(), transports, nowMs = { net.wallNow() }, actionDispatcher = simDispatcher(), past = past)
        keep(uiN2.pastGroups)
        net.advance(1_000)
        assertThat(joinThroughScreens(ui(a), uiN2, g.id.hex)).isInstanceOf(JoinUiState.Joined::class.java)
        assertThat(net.until(60_000) { n.exec { uiN2.groups.first() }.any { it.id == g.id.hex } }).isTrue()
        assertThat(net.until(30_000) { past.records.value[key] == null }).isTrue()
    }

    private fun detail(n: SimNode, ui: CoreGroupUiRepository, gid: String) = n.exec { ui.group(gid).first() }

    /** A radio switched off, no network or a network that keeps phones apart used to read as "no problem" on every screen. */
    @Test fun everyReasonATransportGivesIsToldToTheUser() {
        for (r in app.fieldtick.group.TransportStatus.Unavailable.Reason.entries) {
            assertThat(transportProblem(app.fieldtick.group.TransportStatus.Unavailable(r), enabled = true)).isNotEqualTo(app.fieldtick.groupui.model.TransportProblem.NONE)
        }
        assertThat(transportProblem(app.fieldtick.group.TransportStatus.Unavailable(app.fieldtick.group.TransportStatus.Unavailable.Reason.BLUETOOTH_OFF), true))
            .isEqualTo(app.fieldtick.groupui.model.TransportProblem.RADIO_OFF)
        assertThat(transportProblem(app.fieldtick.group.TransportStatus.Ready, true)).isEqualTo(app.fieldtick.groupui.model.TransportProblem.NONE)
        assertThat(transportProblem(app.fieldtick.group.TransportStatus.Ready, false)).isEqualTo(app.fieldtick.groupui.model.TransportProblem.OFF_IN_SETTINGS)
    }

    /**
     * "My record must be in the roster" (finding 2) must not hide a group I have just joined or am still in: the joiner's group must
     * be a working group from the first moment the join screen says Joined, never show up under Past groups, and an open Group
     * screen must never see it disappear (it would close itself). Also across a process start of an active member. Several seeds.
     */
    @Test fun aJustJoinedOrRestartedMemberNeverSeesTheGroupAsPast() {
        for (seed in 1..10L) {
            jobs.forEach { it.cancel() }; jobs.clear()
            net = SimNetwork(1_000 + seed)
            kotlinx.coroutines.Dispatchers.setMain(net.scopeFor().coroutineContext[ContinuationInterceptor] as CoroutineDispatcher)
            a = net.node("a"); b = net.node("b")
            Scenario.linkAll(net, listOf(a, b))
            for (n in listOf(a, b)) n.repo.setControlSyncWanted(true)
            Scenario.profile(a, "Alex")
            val g = a.exec { a.repo.createGroup("Ridge") }
            val uiA = ui(a); val uiB = ui(b)
            val seen = ArrayList<Boolean>()
            val past = ArrayList<Int>()
            jobs += net.scopeFor().launch { uiB.group(g.id.hex).collect { seen += it != null } }
            jobs += net.scopeFor().launch { uiB.pastGroups.collect { past += it.size } }
            val (invite, join) = request(uiA, uiB, g.id.hex)
            invite.approve()
            var joinedAt = -1
            for (t in 0 until 60) {
                if (join.state.value.join is JoinUiState.Joined) { joinedAt = t; break }
                net.advance(1_000)
            }
            assertThat(joinedAt).isAtLeast(0)
            assertThat(b.exec { uiB.groups.first() }.map { it.id }).containsExactly(g.id.hex)
            net.advance(60_000)
            assertThat(past.all { it == 0 }).isTrue()
            val firstShown = seen.indexOf(true)
            assertThat(firstShown).isAtLeast(0)
            assertThat(seen.drop(firstShown).all { it }).isTrue()

            b.crash(); b.restart(); b.repo.setControlSyncWanted(true)
            val uiB2 = ui(b)
            val seen2 = ArrayList<Boolean>()
            jobs += net.scopeFor().launch { uiB2.group(g.id.hex).collect { seen2 += it != null } }
            jobs += net.scopeFor().launch { uiB2.pastGroups.collect { past += it.size } }
            net.advance(30_000)
            assertThat(b.exec { uiB2.groups.first() }.map { it.id }).containsExactly(g.id.hex)
            val f2 = seen2.indexOf(true)
            assertThat(f2).isAtLeast(0)
            assertThat(seen2.drop(f2).all { it }).isTrue()
            assertThat(past.all { it == 0 }).isTrue()
        }
    }
}

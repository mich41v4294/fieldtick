package app.fieldtick.groupui

import app.fieldtick.groupui.model.GroupAvailability
import app.fieldtick.groupui.model.GroupSettingsUi
import app.fieldtick.groupui.model.InviteUiState
import app.fieldtick.groupui.model.JoinFailure
import app.fieldtick.groupui.model.JoinUiState
import app.fieldtick.groupui.model.TransportKind
import app.fieldtick.groupui.model.TransportProblem
import app.fieldtick.groupui.model.TransportStatusUi
import app.fieldtick.groupui.port.GroupActionResult
import app.fieldtick.groupui.vm.CreateGroupViewModel
import app.fieldtick.groupui.vm.GroupDetailViewModel
import app.fieldtick.groupui.vm.GroupHomeViewModel
import app.fieldtick.groupui.vm.GroupMessage
import app.fieldtick.groupui.vm.GroupSettingsViewModel
import app.fieldtick.groupui.vm.InviteViewModel
import app.fieldtick.groupui.vm.JoinViewModel
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.plus
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ViewModelsTest {
    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    private fun kotlinx.coroutines.test.TestScope.unconfined() = backgroundScope + UnconfinedTestDispatcher(testScheduler)

    private val validQr = "ft-grp1:" + "A".repeat(80)

    @Test fun `home combines availability groups and the missing Nearby hint`() = runTest {
        val repo = FakeGroupUiRepository()
        val vm = GroupHomeViewModel(repo)
        val collect = vm.state.launchIn(unconfined())
        assertThat(vm.state.value.groups).hasSize(1)
        assertThat(vm.state.value.nearbyMissing).isFalse()
        repo.transportsState.value = listOf(TransportStatusUi(TransportKind.NEARBY, TransportProblem.NOT_AVAILABLE), TransportStatusUi(TransportKind.LAN))
        assertThat(vm.state.value.nearbyMissing).isTrue()
        repo.availability.value = GroupAvailability.NOT_IN_BUILD
        assertThat(vm.state.value.availability).isEqualTo(GroupAvailability.NOT_IN_BUILD)
        collect.cancel()
    }

    @Test fun `create needs both names and stores the identity afterwards`() = runTest {
        val repo = FakeGroupUiRepository(); val settings = FakeSettings()
        val vm = CreateGroupViewModel(repo, settings)
        assertThat(vm.state.value.canCreate).isFalse()
        vm.setGroupName("  Sunday walkers "); assertThat(vm.state.value.canCreate).isFalse()
        vm.setDisplayName("Alex"); vm.setColour(0xFF009E73.toInt())
        assertThat(vm.state.value.canCreate).isTrue()
        vm.create()
        assertThat(repo.calls).contains("create:Sunday walkers:Alex:${0xFF009E73.toInt()}")
        assertThat(vm.state.value.createdGroupId).isEqualTo("g-new")
        assertThat(settings.state.value.displayName).isEqualTo("Alex")
        assertThat(settings.state.value.colourArgb).isEqualTo(0xFF009E73.toInt())
    }

    @Test fun `create prefills from settings and reports failure`() = runTest {
        val repo = FakeGroupUiRepository().apply { nextResult = GroupActionResult.Failed }
        val vm = CreateGroupViewModel(repo, FakeSettings(GroupSettingsUi(displayName = "Jana")))
        assertThat(vm.state.value.displayName).isEqualTo("Jana")
        vm.setGroupName("Club"); vm.create()
        assertThat(vm.state.value.error).isTrue()
        assertThat(vm.state.value.busy).isFalse()
        assertThat(vm.state.value.createdGroupId).isNull()
    }

    @Test fun `detail actions report messages and leaving navigates away`() = runTest {
        val repo = FakeGroupUiRepository()
        val vm = GroupDetailViewModel(repo, "g1")
        val got = mutableListOf<GroupMessage>()
        vm.messages.onEach { got += it }.launchIn(unconfined())
        vm.startOuting("  Walk ", true)
        vm.removeMember("m-jana")
        repo.nextResult = GroupActionResult.GroupFull; vm.joinOuting("o1", false)
        repo.nextResult = GroupActionResult.NotAllowed; vm.removeMember("m-x")
        repo.nextResult = GroupActionResult.Failed; vm.setSharing(false)
        assertThat(repo.calls).containsAtLeast("start:Walk:true", "remove:m-jana", "joinOuting:o1", "sharing:false").inOrder()
        assertThat(got).containsExactly(GroupMessage.OUTING_STARTED, GroupMessage.MEMBER_REMOVED, GroupMessage.GROUP_FULL, GroupMessage.NOT_ALLOWED).inOrder()
        assertThat(vm.gone.value).isFalse()
        repo.nextResult = GroupActionResult.Done(); vm.leaveGroup()
        assertThat(vm.gone.value).isTrue()
    }

    @Test fun `organizer actions go to the repository and the last organizer is told so`() = runTest {
        val repo = FakeGroupUiRepository()
        val vm = GroupDetailViewModel(repo, "g1")
        val got = mutableListOf<GroupMessage>()
        vm.messages.onEach { got += it }.launchIn(unconfined())
        repo.nextResult = GroupActionResult.Done(); vm.promote("m-jana")
        vm.handOver("m-petr")
        repo.nextResult = GroupActionResult.LastOrganizer; vm.demote("m-me")
        assertThat(repo.calls).containsAtLeast("promote:m-jana", "handOver:m-petr", "demote:m-me").inOrder()
        assertThat(got).containsExactly(GroupMessage.PROMOTED, GroupMessage.HANDED_OVER, GroupMessage.LAST_ORGANIZER).inOrder()
    }

    @Test fun `the invitation approves with the history choice`() = runTest {
        val repo = FakeGroupUiRepository()
        repo.details.value = mapOf("g1" to Samples.detail(iAmOrganizer = true))
        val vm = InviteViewModel(repo, "g1")
        assertThat(vm.canShareHistory.value).isTrue()
        vm.approve()
        assertThat(repo.invite.history).isEqualTo(app.fieldtick.groupui.model.HistoryChoice.None)
        vm.setHistory(app.fieldtick.groupui.model.HistoryChoice.Days(7))
        vm.approve()
        assertThat(repo.invite.history).isEqualTo(app.fieldtick.groupui.model.HistoryChoice.Days(7))
        assertThat(repo.invite.approved).isEqualTo(2)
    }

    @Test fun `a member who is no organizer approves from now on whatever was chosen`() = runTest {
        // group-decisions: only organizers share outings from before; the approval card shows a note instead of the choice
        val repo = FakeGroupUiRepository()
        val vm = InviteViewModel(repo, "g1")
        assertThat(vm.canShareHistory.value).isFalse()
        vm.setHistory(app.fieldtick.groupui.model.HistoryChoice.All)
        vm.approve()
        assertThat(repo.invite.history).isEqualTo(app.fieldtick.groupui.model.HistoryChoice.None)
        // promoted while the invitation is open: the choice counts
        repo.details.value = mapOf("g1" to Samples.detail(iAmOrganizer = true))
        assertThat(vm.canShareHistory.value).isTrue()
        vm.approve()
        assertThat(repo.invite.history).isEqualTo(app.fieldtick.groupui.model.HistoryChoice.All)
    }

    @Test fun `the last organizer cannot leave but can when another organizer exists`() {
        val alone = Samples.detail(iAmOrganizer = true)
        assertThat(alone.lastOrganizer).isTrue()
        val two = alone.copy(members = alone.members.map { if (it.id == "m-petr") it.copy(isOrganizer = true) else it })
        assertThat(two.lastOrganizer).isFalse()
        assertThat(two.organizers.map { it.id }).containsExactly("m-me", "m-petr")
    }

    @Test fun `leaving and dissolving pass on the answer about friends data only when the action worked`() = runTest {
        val repo = FakeGroupUiRepository()
        GroupDetailViewModel(repo, "g1").leaveGroup(deleteFriendsData = true)
        GroupDetailViewModel(repo, "g1").dissolve(deleteFriendsData = false)
        assertThat(repo.calls).containsExactly("leave:g1", "deleteData:g1", "dissolve:g1", "keepData:g1").inOrder()
        repo.calls.clear(); repo.nextResult = GroupActionResult.Failed
        GroupDetailViewModel(repo, "g1").leaveGroup(deleteFriendsData = true)
        assertThat(repo.calls).containsExactly("leave:g1")
    }

    @Test fun `a group that ends while its screen is open navigates back`() = runTest {
        // removed by the organizer, or dissolved by someone else: the list shows it under Past groups with the question
        val repo = FakeGroupUiRepository()
        val vm = GroupDetailViewModel(repo, "g1")
        assertThat(vm.gone.value).isFalse()
        repo.details.value = emptyMap()
        assertThat(vm.gone.value).isTrue()
        // a group that never loaded is not "gone" (the screen says it is not available)
        assertThat(GroupDetailViewModel(repo, "nope").gone.value).isFalse()
    }

    @Test fun `home lists past groups and asks about the ones that ended without my doing`() = runTest {
        val repo = FakeGroupUiRepository()
        val vm = GroupHomeViewModel(repo)
        vm.state.launchIn(unconfined())
        val removed = app.fieldtick.groupui.model.PastGroupUi("g2", "k2", "Ore hunters", app.fieldtick.groupui.model.PastReason.REMOVED, friendsData = true, decisionPending = true)
        val left = app.fieldtick.groupui.model.PastGroupUi("g3", "k3", "Old walkers", app.fieldtick.groupui.model.PastReason.LEFT, friendsData = true)
        val deleted = app.fieldtick.groupui.model.PastGroupUi(null, "k4", "Gone", app.fieldtick.groupui.model.PastReason.DISSOLVED, friendsData = false, decisionPending = true)
        repo.pastState.value = listOf(removed, left, deleted)
        assertThat(vm.state.value.pastGroups).hasSize(3)
        assertThat(vm.state.value.notices).containsExactly(removed)
        vm.keepFriendsData("g2"); vm.deleteFriendsData("g3")
        assertThat(repo.calls).containsExactly("keepData:g2", "deleteData:g3").inOrder()
    }

    @Test fun `a failed action stays as a banner and try again runs it once more`() = runTest {
        val repo = FakeGroupUiRepository()
        val vm = GroupDetailViewModel(repo, "g1")
        vm.state.launchIn(unconfined())
        repo.nextResult = GroupActionResult.Failed
        vm.joinOuting("o1", true)
        assertThat(vm.state.value.failed).isTrue()
        repo.nextResult = GroupActionResult.Done()
        vm.retry()
        assertThat(repo.calls.count { it == "joinOuting:o1" }).isEqualTo(2)
        assertThat(vm.state.value.failed).isFalse()
        repo.nextResult = GroupActionResult.Failed
        vm.leaveOuting("o1")
        assertThat(vm.state.value.failed).isTrue()
        vm.dismissFailure()
        assertThat(vm.state.value.failed).isFalse()
        vm.retry() // nothing to retry after dismissing
        assertThat(repo.calls.count { it.startsWith("leaveOuting") }).isEqualTo(1)
    }

    @Test fun `detail state loads and a missing group is not an error`() = runTest {
        val repo = FakeGroupUiRepository()
        val vm = GroupDetailViewModel(repo, "nope")
        vm.state.launchIn(unconfined())
        assertThat(vm.state.value.loaded).isTrue()
        assertThat(vm.state.value.detail).isNull()
        val vm2 = GroupDetailViewModel(repo, "g1"); vm2.state.launchIn(unconfined())
        assertThat(vm2.state.value.detail?.members).hasSize(4)
    }

    @Test fun `invite forwards approve decline and closes the handle when cleared`() = runTest {
        val repo = FakeGroupUiRepository()
        val vm = InviteViewModel(repo, "g1")
        assertThat(vm.state.value).isInstanceOf(InviteUiState.Waiting::class.java)
        repo.invite.state.value = InviteUiState.Request("Jana", 1, "4271", Samples.NOW)
        vm.approve(); vm.decline()
        assertThat(repo.invite.approved).isEqualTo(1)
        assertThat(repo.invite.declined).isEqualTo(1)
        val m = InviteViewModel::class.java.getDeclaredMethod("onCleared").apply { isAccessible = true }
        m.invoke(vm)
        assertThat(repo.invite.closed).isEqualTo(1)
    }

    @Test fun `join ignores foreign qr codes and needs a name`() = runTest {
        val repo = FakeGroupUiRepository(); val settings = FakeSettings()
        val vm = JoinViewModel(repo, settings)
        assertThat(vm.onScanned("https://example.org")).isFalse()
        // Valid invite but no name yet: accepted by the scanner (it stops) but nothing is joined.
        assertThat(vm.onScanned(validQr)).isTrue()
        assertThat(repo.calls.filter { it.startsWith("join") }).isEmpty()
        vm.setDisplayName("Alex")
        assertThat(vm.onScanned(validQr)).isTrue()
        assertThat(repo.calls).contains("joinQr:Alex")
        assertThat(vm.state.value.join).isEqualTo(JoinUiState.Connecting)
        repo.join.state.value = JoinUiState.WaitingForApproval("4271", "Petr")
        assertThat((vm.state.value.join as JoinUiState.WaitingForApproval).confirmationCode).isEqualTo("4271")
        assertThat(settings.state.value.displayName).isEqualTo("Alex")
    }

    @Test fun `join with typed code normalises it and reset closes the handle`() = runTest {
        val repo = FakeGroupUiRepository()
        val vm = JoinViewModel(repo, FakeSettings(GroupSettingsUi(displayName = "Jana")))
        vm.setCode("abcd-23o5")
        assertThat(vm.state.value.code).isEqualTo("ABCD23O5")
        assertThat(vm.state.value.codeOk).isTrue()
        vm.joinWithTypedCode()
        assertThat(repo.calls).contains("joinCode:ABCD2305:Jana")
        repo.join.state.value = JoinUiState.Failed(JoinFailure.WRONG_CODE)
        assertThat(vm.state.value.join).isEqualTo(JoinUiState.Failed(JoinFailure.WRONG_CODE))
        vm.reset()
        assertThat(repo.join.closed).isEqualTo(1)
        assertThat(vm.state.value.join).isEqualTo(JoinUiState.Idle)
        vm.setCode("12"); vm.joinWithTypedCode()
        assertThat(repo.calls.count { it.startsWith("joinCode") }).isEqualTo(1)
    }

    /** e2e round 2 (E2E-6): a mistyped code searched for 10 minutes with no way out and no hint. */
    @Test fun `a join that finds nobody says what to check after a while and keeps searching`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val repo = FakeGroupUiRepository()
        val vm = JoinViewModel(repo, FakeSettings(GroupSettingsUi(displayName = "Jana")), slowAfterMs = 60_000)
        vm.setCode("ABCD2345"); vm.joinWithTypedCode()
        assertThat(vm.state.value.join).isEqualTo(JoinUiState.Connecting)
        assertThat(vm.state.value.viaCode).isTrue()
        testScheduler.advanceTimeBy(59_000); testScheduler.runCurrent()
        assertThat(vm.state.value.slow).isFalse()
        testScheduler.advanceTimeBy(2_000); testScheduler.runCurrent()
        assertThat(vm.state.value.slow).isTrue()
        // the search is not stopped: a late inviter still moves the screen on
        assertThat(repo.join.closed).isEqualTo(0)
        // "Try again": a fresh search with the same code, the hint starts over
        vm.searchAgain()
        assertThat(repo.calls.count { it == "joinCode:ABCD2345:Jana" }).isEqualTo(2)
        assertThat(vm.state.value.slow).isFalse()
        repo.join.state.value = JoinUiState.WaitingForApproval("123456", null)
        testScheduler.advanceTimeBy(120_000); testScheduler.runCurrent()
        assertThat(vm.state.value.slow).isFalse()
        // "Edit code" / Cancel: back to the form with the code kept
        vm.reset()
        assertThat(vm.state.value.join).isEqualTo(JoinUiState.Idle)
        assertThat(vm.state.value.code).isEqualTo("ABCD2345")
    }

    @Test fun `try again after a scanned invitation found nobody scans the same invitation again`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val repo = FakeGroupUiRepository()
        val vm = JoinViewModel(repo, FakeSettings(GroupSettingsUi(displayName = "Jana")), slowAfterMs = 1_000)
        assertThat(vm.onScanned(validQr)).isTrue()
        testScheduler.advanceTimeBy(2_000); testScheduler.runCurrent()
        assertThat(vm.state.value.slow).isTrue()
        assertThat(vm.state.value.viaCode).isFalse()
        vm.searchAgain()
        assertThat(repo.calls.count { it == "joinQr:Jana" }).isEqualTo(2)
    }

    @Test fun `settings view model persists changes and debug connect reports`() = runTest {
        val repo = FakeGroupUiRepository(); val settings = FakeSettings()
        val vm = GroupSettingsViewModel(settings, repo)
        vm.state.launchIn(unconfined())
        vm.update { it.copy(notifyMemberAlarms = true, transportLan = false) }
        assertThat(settings.state.value.notifyMemberAlarms).isTrue()
        assertThat(vm.state.value.settings.transportLan).isFalse()
        vm.manualConnect(" 10.0.2.2 ", 7001)
        assertThat(repo.calls).contains("manual:10.0.2.2:7001")
        assertThat(vm.manualResult.value).isTrue()
    }

    @Test fun `member alarm notifications are opt in by default`() {
        val d = GroupSettingsUi()
        assertThat(d.notifyMemberAlarms).isFalse()
        assertThat(d.mirrorToWatch).isFalse()
        assertThat(d.autoShareFinds).isTrue()
        assertThat(d.shareAlarms).isTrue()
    }
}

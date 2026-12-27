package app.fieldtick.groupui

import app.fieldtick.groupui.model.GroupAvailability
import app.fieldtick.groupui.model.GroupDetailUi
import app.fieldtick.groupui.model.GroupSettingsUi
import app.fieldtick.groupui.model.GroupStripUi
import app.fieldtick.groupui.model.GroupSummaryUi
import app.fieldtick.groupui.model.InviteUiState
import app.fieldtick.groupui.model.JoinUiState
import app.fieldtick.groupui.model.MemberUi
import app.fieldtick.groupui.model.OutingPhase
import app.fieldtick.groupui.model.OutingUi
import app.fieldtick.groupui.model.SyncUi
import app.fieldtick.groupui.model.TransportKind
import app.fieldtick.groupui.model.TransportStatusUi
import app.fieldtick.groupui.port.GroupActionResult
import app.fieldtick.groupui.port.GroupSettingsPort
import app.fieldtick.groupui.port.GroupUiRepository
import app.fieldtick.groupui.port.InviteHandle
import app.fieldtick.groupui.port.JoinHandle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/** Synthetic data only: invented names and no real coordinates. */
object Samples {
    const val NOW = 1_800_000_000_000L
    val me = MemberUi("m-me", "Alex", 0xFF56B4E9.toInt(), isMe = true, lastHeardMs = NOW, detectorModel = "RadiaCode-110", batteryPct = 74)
    val petr = MemberUi("m-petr", "Petr", 0xFFE69F00.toInt(), isOrganizer = true, lastHeardMs = NOW - 20_000, detectorModel = "RadiaCode-110", batteryPct = 61, distanceM = 320.0, bearingDeg = 45.0)
    val jana = MemberUi("m-jana", "Jana", 0xFF009E73.toInt(), lastHeardMs = NOW - 4 * 60_000L, detectorModel = null, distanceM = 1_250.0, bearingDeg = 200.0)
    val tomas = MemberUi("m-tomas", "Tomáš", 0xFFCC79A7.toInt(), lastHeardMs = NOW - 55 * 60_000L, detectorModel = "RadiaCode-103", batteryPct = 12)

    val outing = OutingUi("o1", "Hřebeny", OutingPhase.ACTIVE, NOW - 3_600_000, "Petr", joined = true, localSessionId = 42)

    fun detail(
        iAmOrganizer: Boolean = false, withOuting: Boolean = true, members: List<MemberUi> = listOf(me, petr, jana, tomas),
        sync: SyncUi = SyncUi(2, 3, 0, NOW - 5_000, listOf(TransportStatusUi(TransportKind.NEARBY, links = 2))),
    ) = GroupDetailUi(
        id = "g1", name = "Sunday walkers",
        members = members.map { if (iAmOrganizer && it.isMe) it.copy(isOrganizer = true) else if (iAmOrganizer) it.copy(isOrganizer = false) else it },
        iAmOrganizer = iAmOrganizer, outing = if (withOuting) outing else null, sync = sync,
    )
}

class FakeGroupUiRepository : GroupUiRepository {
    override val availability = MutableStateFlow(GroupAvailability.READY)
    val groupsState = MutableStateFlow(listOf(GroupSummaryUi("g1", "Sunday walkers", 4, "Hřebeny", 2)))
    override val groups: Flow<List<GroupSummaryUi>> get() = groupsState
    val details = MutableStateFlow<Map<String, GroupDetailUi>>(mapOf("g1" to Samples.detail()))
    override fun group(id: String): Flow<GroupDetailUi?> = details.map { it[id] }
    override val liveStrip = MutableStateFlow<GroupStripUi?>(null)
    val transportsState = MutableStateFlow(listOf(TransportStatusUi(TransportKind.NEARBY), TransportStatusUi(TransportKind.LAN)))
    override val transports: Flow<List<TransportStatusUi>> get() = transportsState

    var nextResult: GroupActionResult = GroupActionResult.Done("g-new")
    val calls = mutableListOf<String>()
    var invite = FakeInvite()
    var join = FakeJoin()

    override suspend fun createGroup(name: String, displayName: String, colourArgb: Int): GroupActionResult { calls += "create:$name:$displayName:$colourArgb"; return nextResult }
    override fun beginInvite(groupId: String): InviteHandle { calls += "invite:$groupId"; return invite }
    override fun joinWithQr(payload: String, displayName: String, colourArgb: Int): JoinHandle { calls += "joinQr:$displayName"; return join }
    override fun joinWithCode(code: String, displayName: String, colourArgb: Int): JoinHandle { calls += "joinCode:$code:$displayName"; return join }
    override suspend fun startOuting(groupId: String, name: String, linkLocalSession: Boolean): GroupActionResult { calls += "start:$name:$linkLocalSession"; return nextResult }
    override suspend fun joinOuting(outingId: String, linkLocalSession: Boolean): GroupActionResult { calls += "joinOuting:$outingId"; return nextResult }
    override suspend fun leaveOuting(outingId: String): GroupActionResult { calls += "leaveOuting:$outingId"; return nextResult }
    override suspend fun setSharing(sharing: Boolean) { calls += "sharing:$sharing" }
    override suspend fun removeMember(groupId: String, memberId: String): GroupActionResult { calls += "remove:$memberId"; return nextResult }
    override suspend fun leaveGroup(groupId: String): GroupActionResult { calls += "leave:$groupId"; return nextResult }
    override suspend fun dissolveGroup(groupId: String): GroupActionResult { calls += "dissolve:$groupId"; return nextResult }
    override suspend fun manualConnect(host: String, port: Int): GroupActionResult { calls += "manual:$host:$port"; return nextResult }
    override suspend fun promote(groupId: String, memberId: String): GroupActionResult { calls += "promote:$memberId"; return nextResult }
    override suspend fun demote(groupId: String, memberId: String): GroupActionResult { calls += "demote:$memberId"; return nextResult }
    override suspend fun handOver(groupId: String, memberId: String): GroupActionResult { calls += "handOver:$memberId"; return nextResult }
    val pastState = MutableStateFlow<List<app.fieldtick.groupui.model.PastGroupUi>>(emptyList())
    override val pastGroups: Flow<List<app.fieldtick.groupui.model.PastGroupUi>> get() = pastState
    override suspend fun deleteFriendsData(groupId: String): GroupActionResult { calls += "deleteData:$groupId"; return GroupActionResult.Done() }
    override suspend fun keepFriendsData(groupId: String) { calls += "keepData:$groupId" }
}

class FakeInvite(initial: InviteUiState = InviteUiState.Waiting("ft-grp1:" + "A".repeat(60), "ABCD2345", Samples.NOW + 600_000, nearbyAvailable = true, lanAvailable = true)) : InviteHandle {
    override val state = MutableStateFlow(initial)
    var approved = 0; var declined = 0; var closed = 0
    var history: app.fieldtick.groupui.model.HistoryChoice? = null
    override fun approve() { approved++ }
    override fun approve(history: app.fieldtick.groupui.model.HistoryChoice) { this.history = history; approved++ }
    override fun decline() { declined++ }
    override fun close() { closed++ }
}

class FakeJoin(initial: JoinUiState = JoinUiState.Connecting) : JoinHandle {
    override val state = MutableStateFlow(initial)
    var closed = 0
    override fun close() { closed++ }
}

class FakeSettings(initial: GroupSettingsUi = GroupSettingsUi()) : GroupSettingsPort {
    val state = MutableStateFlow(initial)
    override val settings: Flow<GroupSettingsUi> get() = state
    override suspend fun update(transform: (GroupSettingsUi) -> GroupSettingsUi) { state.value = transform(state.value) }
}


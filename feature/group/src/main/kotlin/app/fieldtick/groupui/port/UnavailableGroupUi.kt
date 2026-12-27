package app.fieldtick.groupui.port

import app.fieldtick.groupui.model.GroupAvailability
import app.fieldtick.groupui.model.GroupDetailUi
import app.fieldtick.groupui.model.GroupSettingsUi
import app.fieldtick.groupui.model.GroupStripUi
import app.fieldtick.groupui.model.GroupSummaryUi
import app.fieldtick.groupui.model.InviteFailure
import app.fieldtick.groupui.model.InviteUiState
import app.fieldtick.groupui.model.JoinFailure
import app.fieldtick.groupui.model.JoinUiState
import app.fieldtick.groupui.model.TransportStatusUi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf

/**
 * Bound when group mode is not part of the build (or its engine is not ready): no groups, nothing can be created,
 * and the home screen says so calmly. Never invents members.
 */
object UnavailableGroupUiRepository : GroupUiRepository {
    override val availability: StateFlow<GroupAvailability> = MutableStateFlow(GroupAvailability.NOT_IN_BUILD)
    override val groups: Flow<List<GroupSummaryUi>> = flowOf(emptyList())
    override fun group(id: String): Flow<GroupDetailUi?> = flowOf(null)
    override val liveStrip: Flow<GroupStripUi?> = flowOf(null)
    override val transports: Flow<List<TransportStatusUi>> = flowOf(emptyList())

    override suspend fun createGroup(name: String, displayName: String, colourArgb: Int) = GroupActionResult.Failed
    override fun beginInvite(groupId: String): InviteHandle = object : InviteHandle {
        override val state = MutableStateFlow<InviteUiState>(InviteUiState.Failed(InviteFailure.TRANSPORT_UNAVAILABLE))
        override fun approve() = Unit
        override fun decline() = Unit
        override fun close() = Unit
    }
    override fun joinWithQr(payload: String, displayName: String, colourArgb: Int): JoinHandle = failedJoin()
    override fun joinWithCode(code: String, displayName: String, colourArgb: Int): JoinHandle = failedJoin()
    private fun failedJoin() = object : JoinHandle {
        override val state = MutableStateFlow<JoinUiState>(JoinUiState.Failed(JoinFailure.TRANSPORT_UNAVAILABLE))
        override fun close() = Unit
    }
    override suspend fun startOuting(groupId: String, name: String, linkLocalSession: Boolean) = GroupActionResult.Failed
    override suspend fun joinOuting(outingId: String, linkLocalSession: Boolean) = GroupActionResult.Failed
    override suspend fun leaveOuting(outingId: String) = GroupActionResult.Failed
    override suspend fun setSharing(sharing: Boolean) = Unit
    override suspend fun removeMember(groupId: String, memberId: String) = GroupActionResult.Failed
    override suspend fun leaveGroup(groupId: String) = GroupActionResult.Failed
    override suspend fun dissolveGroup(groupId: String) = GroupActionResult.Failed
}

/** In-memory settings, for hosts and tests that do not persist. */
class InMemoryGroupSettings(initial: GroupSettingsUi = GroupSettingsUi()) : GroupSettingsPort {
    private val state = MutableStateFlow(initial)
    override val settings: Flow<GroupSettingsUi> get() = state
    override suspend fun update(transform: (GroupSettingsUi) -> GroupSettingsUi) { state.value = transform(state.value) }
}

package app.fieldtick.groupui.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.fieldtick.groupui.model.GroupAvailability
import app.fieldtick.groupui.model.GroupDetailUi
import app.fieldtick.groupui.model.GroupFormat
import app.fieldtick.groupui.model.HistoryChoice
import app.fieldtick.groupui.model.GroupPalette
import app.fieldtick.groupui.model.GroupSettingsUi
import app.fieldtick.groupui.model.GroupSummaryUi
import app.fieldtick.groupui.model.InviteUiState
import app.fieldtick.groupui.model.InviteQr
import app.fieldtick.groupui.model.JoinCode
import app.fieldtick.groupui.model.JoinFailure
import app.fieldtick.groupui.model.JoinUiState
import app.fieldtick.groupui.model.PastGroupUi
import app.fieldtick.groupui.model.TransportKind
import app.fieldtick.groupui.model.TransportProblem
import app.fieldtick.groupui.model.TransportStatusUi
import app.fieldtick.groupui.port.GroupActionResult
import app.fieldtick.groupui.port.GroupSettingsPort
import app.fieldtick.groupui.port.GroupUiRepository
import app.fieldtick.groupui.port.InviteHandle
import app.fieldtick.groupui.port.JoinHandle
import app.fieldtick.model.coroutines.runCatchingCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

// ---- Home ---------------------------------------------------------------------------------------

data class GroupHomeUiState(
    val availability: GroupAvailability = GroupAvailability.READY,
    val groups: List<GroupSummaryUi> = emptyList(),
    /** No transport can work (no Play services and no network): the screen explains the hotspot route. */
    val nearbyMissing: Boolean = false,
    val loaded: Boolean = false,
    /** Groups I left, that were dissolved or that removed me (read-only, with their leaderboards). */
    val pastGroups: List<PastGroupUi> = emptyList(),
) {
    /** Past groups that ended without my doing (dissolved by the organizer, or I was removed) and still ask the question. */
    val notices: List<PastGroupUi> get() = pastGroups.filter { it.decisionPending && it.friendsData && it.id != null }
}

class GroupHomeViewModel(private val repo: GroupUiRepository) : ViewModel() {
    val state: StateFlow<GroupHomeUiState> = combine(repo.availability, repo.groups, repo.transports, repo.pastGroups) { a, g, t, past ->
        GroupHomeUiState(a, g, t.any { it.kind == TransportKind.NEARBY && it.problem == TransportProblem.NOT_AVAILABLE }, loaded = true, pastGroups = past)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), GroupHomeUiState())

    /** "Keep" in "Delete friends' data from this group?". */
    fun keepFriendsData(groupId: String) { viewModelScope.launch { runCatchingCancellable { repo.keepFriendsData(groupId) } } }

    /** "Delete" in "Delete friends' data from this group?". */
    fun deleteFriendsData(groupId: String) { viewModelScope.launch { runCatchingCancellable { repo.deleteFriendsData(groupId) } } }
}

// ---- Create -------------------------------------------------------------------------------------

data class CreateGroupUiState(
    val groupName: String = "",
    val displayName: String = "",
    val colourArgb: Int = GroupPalette.default,
    val busy: Boolean = false,
    val error: Boolean = false,
    val createdGroupId: String? = null,
) {
    val canCreate: Boolean get() = !busy && GroupFormat.cleanName(groupName).isNotEmpty() && GroupFormat.cleanName(displayName).isNotEmpty()
}

class CreateGroupViewModel(private val repo: GroupUiRepository, private val settings: GroupSettingsPort) : ViewModel() {
    private val _state = MutableStateFlow(CreateGroupUiState())
    val state: StateFlow<CreateGroupUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            // Prefill once with what this install already uses (name and colour are per install).
            val s = settings.settings.firstOrNull() ?: return@launch
            _state.update { it.copy(displayName = it.displayName.ifEmpty { s.displayName }, colourArgb = s.colourArgb) }
        }
    }

    fun setGroupName(v: String) = _state.update { it.copy(groupName = v.take(GroupFormat.NAME_MAX), error = false) }
    fun setDisplayName(v: String) = _state.update { it.copy(displayName = v.take(GroupFormat.NAME_MAX), error = false) }
    fun setColour(argb: Int) = _state.update { it.copy(colourArgb = argb) }

    fun create() {
        val s = _state.value
        if (!s.canCreate) return
        _state.update { it.copy(busy = true, error = false) }
        viewModelScope.launch {
            val name = GroupFormat.cleanName(s.displayName)
            when (val r = repo.createGroup(GroupFormat.cleanName(s.groupName), name, s.colourArgb)) {
                is GroupActionResult.Done -> {
                    settings.update { it.copy(displayName = name, colourArgb = s.colourArgb) }
                    _state.update { it.copy(busy = false, createdGroupId = r.id) }
                }
                else -> _state.update { it.copy(busy = false, error = true) }
            }
        }
    }

    fun consumeCreated() = _state.update { it.copy(createdGroupId = null) }
}

// ---- Detail (members + outing) ------------------------------------------------------------------

/** One-off messages the screen shows in a snackbar. */
enum class GroupMessage {
    OUTING_STARTED, OUTING_JOINED, OUTING_LEFT, MEMBER_REMOVED, MEMBER_CONFIRMED, LEFT_GROUP, GROUP_DISSOLVED, GROUP_FULL, NOT_ALLOWED, FAILED,
    PROMOTED, DEMOTED, HANDED_OVER, LAST_ORGANIZER, OUTING_ENDED,
}

data class GroupDetailScreenState(
    val detail: GroupDetailUi? = null,
    val loaded: Boolean = false,
    val busy: Boolean = false,
    /** The last action failed (start, join, leave, remove...): a banner with "Try again" until retried or dismissed. */
    val failed: Boolean = false,
)

class GroupDetailViewModel(private val repo: GroupUiRepository, val groupId: String) : ViewModel() {
    val state: StateFlow<GroupDetailScreenState>
    private val busy = MutableStateFlow(false)
    private val _messages = MutableSharedFlow<GroupMessage>(extraBufferCapacity = 8)
    val messages: SharedFlow<GroupMessage> = _messages.asSharedFlow()

    /** Set when the group stopped existing for me (left, dissolved): the screen navigates away. */
    private val _gone = MutableStateFlow(false)
    val gone: StateFlow<Boolean> = _gone.asStateFlow()

    /** The action to run again from the failure banner; null when nothing failed. */
    private val retryAction = MutableStateFlow<(() -> Unit)?>(null)

    init {
        // Removed by the organizer or dissolved by someone else while the screen is open: back to the list, where the group
        // waits in "Past groups" with the question about friends' data.
        viewModelScope.launch {
            var seen = false
            repo.group(groupId).collect { d -> if (d != null) seen = true else if (seen) _gone.value = true }
        }
        state = combine(repo.group(groupId), busy, retryAction) { d, b, r -> GroupDetailScreenState(d, loaded = true, busy = b, failed = r != null) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), GroupDetailScreenState())
    }

    /** Runs the action that failed once more (the banner's "Try again"). */
    fun retry() { val r = retryAction.value ?: return; retryAction.value = null; r() }
    fun dismissFailure() { retryAction.value = null }

    private fun act(ok: GroupMessage?, goneAfter: Boolean = false, block: suspend () -> GroupActionResult) {
        if (busy.value) return
        busy.value = true
        viewModelScope.launch {
            val r = try { block() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { GroupActionResult.Failed }
            busy.value = false
            if (r !is GroupActionResult.Failed) retryAction.value = null
            when (r) {
                is GroupActionResult.Done -> { ok?.let { _messages.tryEmit(it) }; if (goneAfter) _gone.value = true }
                GroupActionResult.GroupFull -> _messages.tryEmit(GroupMessage.GROUP_FULL)
                GroupActionResult.NotAllowed -> _messages.tryEmit(GroupMessage.NOT_ALLOWED)
                GroupActionResult.LastOrganizer -> _messages.tryEmit(GroupMessage.LAST_ORGANIZER)
                // An error stays on screen with a "Try again" pill (style guide: messages that need attention are banners).
                GroupActionResult.Failed -> retryAction.value = { act(ok, goneAfter, block) }
            }
        }
    }

    fun startOuting(name: String, linkSession: Boolean) = act(GroupMessage.OUTING_STARTED) { repo.startOuting(groupId, GroupFormat.cleanOutingName(name), linkSession) }
    fun joinOuting(outingId: String, linkSession: Boolean) = act(GroupMessage.OUTING_JOINED) { repo.joinOuting(outingId, linkSession) }
    fun leaveOuting(outingId: String) = act(GroupMessage.OUTING_LEFT) { repo.leaveOuting(outingId) }
    fun removeMember(memberId: String) = act(GroupMessage.MEMBER_REMOVED) { repo.removeMember(groupId, memberId) }
    /** [deleteFriendsData] = the answer to "Delete friends' data from this group?", asked before leaving. */
    fun leaveGroup(deleteFriendsData: Boolean = false) =
        act(GroupMessage.LEFT_GROUP, goneAfter = true) { repo.leaveGroup(groupId).also { if (it is GroupActionResult.Done) decide(deleteFriendsData) } }
    fun dissolve(deleteFriendsData: Boolean = false) =
        act(GroupMessage.GROUP_DISSOLVED, goneAfter = true) { repo.dissolveGroup(groupId).also { if (it is GroupActionResult.Done) decide(deleteFriendsData) } }

    private suspend fun decide(delete: Boolean) {
        try { if (delete) repo.deleteFriendsData(groupId) else repo.keepFriendsData(groupId) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) {}
    }
    fun setSharing(sharing: Boolean) {
        viewModelScope.launch {
            // A storage error must not crash the screen; the switch keeps showing the real state from the repository.
            try { repo.setSharing(sharing) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { retryAction.value = { setSharing(sharing) } }
        }
    }
    fun confirmMember(memberId: String) = act(GroupMessage.MEMBER_CONFIRMED) { repo.confirmMember(groupId, memberId) }
    fun promote(memberId: String) = act(GroupMessage.PROMOTED) { repo.promote(groupId, memberId) }
    /** Demote another organizer, or myself ("Step down"). */
    fun demote(memberId: String) = act(GroupMessage.DEMOTED) { repo.demote(groupId, memberId) }
    fun handOver(memberId: String) = act(GroupMessage.HANDED_OVER) { repo.handOver(groupId, memberId) }
    fun endOutingForEveryone(outingId: String) = act(GroupMessage.OUTING_ENDED) { repo.endOutingForEveryone(outingId) }
}

// ---- Invite -------------------------------------------------------------------------------------

class InviteViewModel(private val repo: GroupUiRepository, private val groupId: String) : ViewModel() {
    private val handle = MutableStateFlow(repo.beginInvite(groupId))

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val state: StateFlow<InviteUiState> = handle.flatMapLatest { it.state }.stateIn(viewModelScope, SharingStarted.Eagerly, handle.value.state.value)
    private val _history = MutableStateFlow<HistoryChoice>(HistoryChoice.None)
    /** What the next person approved here may read of the group's past (chosen on the invitation or the approval card). */
    val history: StateFlow<HistoryChoice> = _history
    fun setHistory(choice: HistoryChoice) { _history.value = choice }
    /** Only an organizer may share outings from before (group-decisions); the core enforces it too. */
    val canShareHistory: StateFlow<Boolean> = repo.group(groupId).map { it?.iAmOrganizer == true }.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    fun approve() = handle.value.approve(if (canShareHistory.value) _history.value else HistoryChoice.None)
    fun decline() = handle.value.decline()

    /** "New invitation" after this one expired, was declined or failed: the old one is closed (its secret voided) first. */
    fun renew() { handle.value.close(); handle.value = repo.beginInvite(groupId) }
    override fun onCleared() = handle.value.close()
}

// ---- Join ---------------------------------------------------------------------------------------

data class JoinScreenState(
    val displayName: String = "",
    val colourArgb: Int = GroupPalette.default,
    val code: String = "",
    val join: JoinUiState = JoinUiState.Idle,
    /**
     * The search has gone on for [JoinViewModel.slowAfterMs] without finding the inviter: the screen says what to check and offers
     * "Try again" and "Edit code" (or Cancel) while the search goes on (a join over Nearby can take most of a minute).
     */
    val slow: Boolean = false,
    /** The running join came from the typed code (a typo can never reach the inviter), not from the QR code. */
    val viaCode: Boolean = false,
) {
    val nameOk: Boolean get() = GroupFormat.cleanName(displayName).isNotEmpty()
    val codeOk: Boolean get() = JoinCode.normalize(code) != null
}

class JoinViewModel(
    private val repo: GroupUiRepository,
    private val settings: GroupSettingsPort,
    /** How long "Looking for your friend's phone…" runs before the screen says what to check (e2e: a typo searched for 10 min). */
    private val slowAfterMs: Long = SLOW_AFTER_MS,
) : ViewModel() {
    private val _state = MutableStateFlow(JoinScreenState())
    val state: StateFlow<JoinScreenState> = _state.asStateFlow()
    private var handle: JoinHandle? = null
    private var collector: kotlinx.coroutines.Job? = null
    private var timer: kotlinx.coroutines.Job? = null
    /** The scanned invitation of the running join, for "Try again" (null for the typed code). */
    private var lastQr: String? = null

    init {
        viewModelScope.launch {
            val s = settings.settings.firstOrNull() ?: return@launch
            _state.update { it.copy(displayName = it.displayName.ifEmpty { s.displayName }, colourArgb = s.colourArgb) }
        }
    }

    fun setDisplayName(v: String) = _state.update { it.copy(displayName = v.take(GroupFormat.NAME_MAX)) }
    fun setColour(argb: Int) = _state.update { it.copy(colourArgb = argb) }
    fun setCode(v: String) = _state.update { it.copy(code = JoinCode.filterInput(v)) }

    /** A scanned QR text. Returns false when it is not a FieldTick invite (the scanner keeps scanning). */
    fun onScanned(text: String): Boolean {
        if (!InviteQr.looksLikeInvite(text)) return false
        val s = _state.value
        if (!s.nameOk || s.join !is JoinUiState.Idle && s.join !is JoinUiState.Failed) return true
        lastQr = text.trim()
        attach(repo.joinWithQr(text.trim(), GroupFormat.cleanName(s.displayName), s.colourArgb), s, viaCode = false)
        return true
    }

    fun joinWithTypedCode() {
        val s = _state.value
        val code = JoinCode.normalize(s.code)
        if (code == null || !s.nameOk) return
        lastQr = null
        attach(repo.joinWithCode(code, GroupFormat.cleanName(s.displayName), s.colourArgb), s, viaCode = true)
    }

    /** "Try again" while the search finds nobody: a fresh search with the same code or the same scanned invitation. */
    fun searchAgain() {
        val s = _state.value
        val qr = lastQr
        if (qr != null) attach(repo.joinWithQr(qr, GroupFormat.cleanName(s.displayName), s.colourArgb), s, viaCode = false)
        else if (s.viaCode) joinWithTypedCode()
    }

    private fun attach(h: JoinHandle, s: JoinScreenState, viaCode: Boolean) {
        handle?.close()
        collector?.cancel()
        timer?.cancel()
        handle = h
        _state.update { it.copy(slow = false, viaCode = viaCode) }
        viewModelScope.launch {
            val name = GroupFormat.cleanName(s.displayName)
            settings.update { it.copy(displayName = name, colourArgb = s.colourArgb) }
        }
        collector = viewModelScope.launch { h.state.collect { j -> _state.update { it.copy(join = j) } } }
        // The search itself goes on (the inviter may still turn up); only the screen changes, to say what to check.
        timer = viewModelScope.launch {
            kotlinx.coroutines.delay(slowAfterMs)
            _state.update { if (it.join == JoinUiState.Connecting) it.copy(slow = true) else it }
        }
    }

    /** Cancel, "Edit code" and the failure screens' "Try again": back to the form, the typed code kept. */
    fun reset() {
        handle?.close(); handle = null; collector?.cancel(); timer?.cancel()
        _state.update { it.copy(join = JoinUiState.Idle, slow = false) }
    }

    override fun onCleared() { handle?.close() }

    companion object { const val SLOW_AFTER_MS = 60_000L }
}

// ---- Settings -----------------------------------------------------------------------------------

data class GroupSettingsScreenState(
    val settings: GroupSettingsUi = GroupSettingsUi(),
    val transports: List<TransportStatusUi> = emptyList(),
    val photoCacheBytes: Long = 0,
    /** False only until the stored settings arrived: the name field waits for them, so a first keystroke cannot replace the saved name. */
    val loaded: Boolean = true,
)

class GroupSettingsViewModel(private val port: GroupSettingsPort, private val repo: GroupUiRepository) : ViewModel() {
    val state: StateFlow<GroupSettingsScreenState> = combine(port.settings, repo.transports, repo.photoCacheBytes) { s, t, b -> GroupSettingsScreenState(s, t, b) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), GroupSettingsScreenState(loaded = false))

    private val _manual = MutableStateFlow<Boolean?>(null)
    /** Result of the last debug manual connect (true = connected). */
    val manualResult: StateFlow<Boolean?> = _manual.asStateFlow()

    fun update(transform: (GroupSettingsUi) -> GroupSettingsUi) { viewModelScope.launch { port.update(transform) } }

    fun clearPhotos() { viewModelScope.launch { repo.clearPhotoCache() } }

    fun manualConnect(host: String, port: Int) {
        viewModelScope.launch { _manual.value = repo.manualConnect(host.trim(), port) is GroupActionResult.Done }
    }
}

/** Error mapping used by the screens' text, kept here so it is unit-tested. */
fun JoinFailure.retryable(): Boolean =
    this != JoinFailure.NOT_AN_INVITE && this != JoinFailure.GROUP_FULL && this != JoinFailure.DECLINED && this != JoinFailure.REMOVED && this != JoinFailure.ALREADY_MEMBER && this != JoinFailure.PAST_GROUP

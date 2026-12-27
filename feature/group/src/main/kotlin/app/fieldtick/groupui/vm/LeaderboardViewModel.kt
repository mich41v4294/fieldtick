package app.fieldtick.groupui.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.fieldtick.groupui.port.LeaderboardSource
import app.fieldtick.model.board.BoardKind
import app.fieldtick.model.board.BoardSet
import app.fieldtick.model.board.Leaderboards
import app.fieldtick.model.board.OutingArchive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId

enum class BoardScope { OUTING, GROUP }

enum class RangePreset { ALL, LAST_30, LAST_90, YEAR, CUSTOM }

/** An outing line of the group view. */
data class OutingRow(val key: String, val name: String, val startMs: Long, val running: Boolean, val finds: Int)

data class LeaderboardUiState(
    val loaded: Boolean = false,
    /** Nothing to show: the outing or group is not known on this phone. */
    val notFound: Boolean = false,
    val groupName: String = "",
    val outingName: String? = null,
    val scope: BoardScope = BoardScope.GROUP,
    val canSwitchScope: Boolean = false,
    val kind: BoardKind = BoardKind.FAIR,
    val range: RangePreset = RangePreset.ALL,
    val customFromMs: Long? = null,
    val customToMs: Long? = null,
    val set: BoardSet? = null,
    /** The outing is still running (results change). */
    val running: Boolean = false,
    /** The viewer has private finds in these results that could be included. */
    val hasPrivate: Boolean = false,
    val includePrivate: Boolean = true,
    val outings: List<OutingRow> = emptyList(),
    /** Stored in the backed-up archive already (an outing that ended). */
    val ended: Boolean = false,
)

enum class LeaderboardMessage { SAVED, SAVE_FAILED }

/**
 * Leaderboards of one outing ([outingKey] given) or of a whole group ([groupKey]); with both, the user can switch between them.
 * All numbers come from [Leaderboards]; this class only picks the archives and the date range.
 */
class LeaderboardViewModel(
    private val source: LeaderboardSource,
    groupKey: String?,
    private val outingKey: String?,
    private val now: () -> Long = System::currentTimeMillis,
    private val zone: ZoneId = ZoneId.systemDefault(),
) : ViewModel() {
    private data class Choice(
        val scope: BoardScope, val kind: BoardKind = BoardKind.FAIR, val range: RangePreset = RangePreset.ALL,
        val from: Long? = null, val to: Long? = null, val includePrivate: Boolean = true,
        val selectedOuting: String? = null,
    )

    private val choice = MutableStateFlow(Choice(if (outingKey != null) BoardScope.OUTING else BoardScope.GROUP))
    private val explicitGroup = groupKey
    private val _messages = MutableSharedFlow<LeaderboardMessage>(extraBufferCapacity = 4)
    val messages: SharedFlow<LeaderboardMessage> = _messages.asSharedFlow()

    private var current: List<OutingArchive> = emptyList()

    /** Current public-sharing consent of the members (see [LeaderboardSource.publicConsent]); kept warm so an export reads it at once. */
    private val consent: StateFlow<Map<String, Map<String, Boolean>>> = source.publicConsent().stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    val state: StateFlow<LeaderboardUiState> = combine(source.archives(), choice) { all, c ->
        current = all
        build(all, c)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LeaderboardUiState())

    private fun resolveOuting(all: List<OutingArchive>, c: Choice): OutingArchive? =
        (c.selectedOuting ?: outingKey)?.let { k -> all.firstOrNull { it.outingKey == k } }

    private fun resolveGroupKey(all: List<OutingArchive>, c: Choice): String? =
        explicitGroup ?: resolveOuting(all, c)?.groupKey

    private fun rangeBounds(c: Choice): Pair<Long?, Long?> {
        val day = 24L * 3_600_000
        val n = now()
        return when (c.range) {
            RangePreset.ALL -> null to null
            RangePreset.LAST_30 -> (n - 30 * day) to null
            RangePreset.LAST_90 -> (n - 90 * day) to null
            RangePreset.YEAR -> Instant.ofEpochMilli(n).atZone(zone).withDayOfYear(1).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli() to null
            RangePreset.CUSTOM -> c.from to c.to
        }
    }

    private fun build(all: List<OutingArchive>, c: Choice): LeaderboardUiState {
        val outing = resolveOuting(all, c)
        val gKey = resolveGroupKey(all, c)
        val group = gKey?.let { k -> all.filter { it.groupKey == k } }.orEmpty()
        val scope = if (c.scope == BoardScope.OUTING && outing != null) BoardScope.OUTING else BoardScope.GROUP
        if (outing == null && group.isEmpty()) return LeaderboardUiState(loaded = true, notFound = true)
        val (from, to) = rangeBounds(c)
        val used = if (scope == BoardScope.OUTING) listOf(outing!!) else group
        val hasPrivate = used.any { it.viewerPrivateFinds.isNotEmpty() }
        val set = Leaderboards.compute(used, if (scope == BoardScope.GROUP) from else null, if (scope == BoardScope.GROUP) to else null, c.includePrivate && hasPrivate)
        val inRange = group.filter { (from == null || it.startMs >= from) && (to == null || it.startMs <= to) }.sortedByDescending { it.startMs }
        return LeaderboardUiState(
            loaded = true,
            groupName = (outing ?: group.first()).groupName,
            outingName = outing?.outingName,
            scope = scope,
            canSwitchScope = outing != null && group.isNotEmpty(),
            kind = c.kind, range = c.range, customFromMs = c.from, customToMs = c.to,
            set = set,
            running = scope == BoardScope.OUTING && outing?.ended == false,
            hasPrivate = hasPrivate, includePrivate = c.includePrivate,
            outings = inRange.map { OutingRow(it.outingKey, it.outingName, it.startMs, !it.ended, it.finds.size) },
            ended = scope == BoardScope.OUTING && outing?.ended == true,
        )
    }

    fun selectScope(s: BoardScope) = choice.update { it.copy(scope = s) }
    fun selectKind(k: BoardKind) = choice.update { it.copy(kind = k) }
    fun selectRange(r: RangePreset) = choice.update { it.copy(range = r) }
    fun setCustomRange(fromMs: Long, toMs: Long) = choice.update { it.copy(range = RangePreset.CUSTOM, from = fromMs, to = toMs) }
    fun setIncludePrivate(v: Boolean) = choice.update { it.copy(includePrivate = v) }
    fun openOuting(key: String) = choice.update { it.copy(selectedOuting = key, scope = BoardScope.OUTING) }

    /** The key of the outing on screen (for "Save results"), null in the group view. */
    fun shownOutingKey(): String? = state.value.takeIf { it.scope == BoardScope.OUTING }?.let { resolveOuting(current, choice.value)?.outingKey }

    fun saveResults() {
        val key = shownOutingKey() ?: return
        viewModelScope.launch { _messages.tryEmit(if (source.saveResults(key)) LeaderboardMessage.SAVED else LeaderboardMessage.SAVE_FAILED) }
    }

    /** What may leave the phone: the same boards without the viewer's private finds. Null when nothing is shown. */
    fun exportable(): Exportable? {
        val c = choice.value
        val s = state.value
        if (!s.loaded || s.notFound) return null
        val outing = resolveOuting(current, c)
        val gKey = resolveGroupKey(current, c)
        val group = gKey?.let { k -> current.filter { it.groupKey == k } }.orEmpty()
        val (from, to) = rangeBounds(c)
        // Exports may go anywhere (a public destination): a find shows its name and numbers only when its owner allows public
        // sharing AND marked it Public (ShareConsent, GROUP_MODE.md section 15.1); the others only count on the finds board.
        // The owner's consent is the one that holds now (e2e round 2: the flag saved when the outing ended was used, so a friend
        // who allowed public sharing afterwards stayed left out, and one who withdrew it would have stayed in).
        // member keys already include the group (ArchiveKeys.member), so one flat map serves every archive of the export
        val now = consent.value.values.fold(HashMap<String, Boolean>()) { acc, m -> acc.putAll(m); acc }
        val publicFind = { f: app.fieldtick.model.board.ArchivedFind, m: app.fieldtick.model.board.ArchivedMember ->
            val allows = now[m.key] ?: m.allowsPublicSharing
            app.fieldtick.groupui.model.ShareConsent.findAllowed(
                app.fieldtick.groupui.model.ShareMember(m.key, m.name, m.isMe, allows), f.publishable, app.fieldtick.groupui.model.ShareDestination.PUBLIC,
            )
        }
        val set = if (s.scope == BoardScope.OUTING) Leaderboards.compute(listOf(outing ?: return null), publicFind = publicFind)
        else Leaderboards.compute(group, from, to, publicFind = publicFind)
        return Exportable(s.groupName, s.outingName.takeIf { s.scope == BoardScope.OUTING }, set, s.kind)
    }

    suspend fun localFindId(uuid: String): Long? = source.localFindId(uuid)
}

/** A leaderboard set ready to be written to CSV or an image; it never contains private finds. */
data class Exportable(val groupName: String, val outingName: String?, val set: BoardSet, val kind: BoardKind)

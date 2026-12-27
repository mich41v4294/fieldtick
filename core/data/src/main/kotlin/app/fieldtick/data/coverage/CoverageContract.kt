package app.fieldtick.data.coverage

import app.fieldtick.group.CoverageSink
import app.fieldtick.group.CoverageSource
import app.fieldtick.group.MemberId
import app.fieldtick.group.RemoteCells
import app.fieldtick.model.coverage.GeoPolygon
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow

/*
 * Coverage is a grow-only set of cells per named grid ([app.fieldtick.model.coverage.CoverageGrid.GRID_ID]), so the union
 * across group members needs no coordination. The contract types ([CoverageSink], [CoverageSource], [RemoteCells],
 * `SweepSplit`) are group-core's (docs/design/GROUP_MODE.md, section 6.5); this file is the coverage feature's view of
 * a running outing.
 */

/** A member of the running outing as the coverage and sweep UI draws it. */
data class CoverageMember(val id: MemberId, val name: String, val colourArgb: Int, val isMe: Boolean = false)

/** The sweep plan an outing shares: the same polygon, spacing and bearing regenerate the same lines on every phone. */
data class GroupSweepPlan(
    val planId: String,
    val polygon: GeoPolygon,
    val spacingM: Int,
    val bearingDeg: Int,
    val lineCount: Int,
    /** Everything else the plan carries, as `key=value` lines (see [PlanParams]); empty for a plain straight plan. */
    val params: String = "",
    /** Member id (hex) of whoever proposed it (the plan event's writer); null when the group core does not tell. */
    val proposerHex: String? = null,
) {
    val meta: PlanParams get() = PlanParams.decode(params)
}

/**
 * Everything the coverage and sweep UI needs from group mode, while an outing runs (null otherwise). Production: an adapter
 * over `GroupRepository`; tests and development: [InMemoryGroupCoverage].
 */
interface GroupCoverage {
    /** The outing's active members including me; the sweep lines are split among exactly these. */
    val members: StateFlow<List<CoverageMember>>
    val source: CoverageSource
    val sink: CoverageSink

    /** The outing's active sweep plan (latest by the hybrid clock), null when none was published. */
    val plan: StateFlow<GroupSweepPlan?>

    /** Manual line claims (line index to member); claims win over the computed split. */
    val claims: StateFlow<Map<Int, MemberId>>

    /** Relative walking speed per member for the split (missing = 1.0). */
    val weights: StateFlow<Map<MemberId, Double>>

    /** Who the latest plan's lines are split among (its proposer and the members who accepted it); null = everybody (no consent tracking). */
    val participants: StateFlow<Set<MemberId>?> get() = MutableStateFlow(null)

    /** "Accept" / "Not now" for a proposed plan; the split follows the answers. Default: no-op (older group cores). */
    suspend fun acceptPlan(planId: String, accept: Boolean) {}

    suspend fun publishPlan(plan: GroupSweepPlan)
    suspend fun claimLine(planId: String, line: Int, claim: Boolean)

    /**
     * Every cell of the outing on [gridId] with the first member who covered it, from what this phone holds (including
     * what a reconnect has synced). Seeds the members' coverage when the screen starts after events already arrived.
     */
    suspend fun union(gridId: String): Map<Long, MemberId>
}

/**
 * In-memory implementation of both coverage directions, used until the real transport carries them and in tests:
 * whatever "me" publishes is recorded, and [emit] plays the role of a member's phone.
 */
class InMemoryCoverageHub : CoverageSource {
    private val remote = MutableSharedFlow<RemoteCells>(replay = 64, extraBufferCapacity = 256)
    private val published = ArrayList<Pair<String, LongArray>>()
    private val unionCells = java.util.concurrent.ConcurrentHashMap<Long, MemberId>()

    val sink = CoverageSink { gridId, cells -> synchronized(published) { published += gridId to cells } }

    /** Everything published through [sink] so far. */
    fun publishedCells(): List<Pair<String, LongArray>> = synchronized(published) { published.toList() }

    fun emit(memberId: MemberId, gridId: String, cells: LongArray) {
        for (c in cells) unionCells.putIfAbsent(c, memberId)
        remote.tryEmit(RemoteCells(memberId, gridId, cells))
    }

    /** What was [emit]ted so far, as a restarted screen would read it from the group store. */
    fun union(): Map<Long, MemberId> = unionCells.toMap()

    override fun remoteCells(): Flow<RemoteCells> = remote.asSharedFlow()
}

class InMemoryGroupCoverage(
    me: CoverageMember,
    others: List<CoverageMember> = emptyList(),
    private val hub: InMemoryCoverageHub = InMemoryCoverageHub(),
) : GroupCoverage {
    private val _members = MutableStateFlow(listOf(me) + others)
    override val members: StateFlow<List<CoverageMember>> = _members
    override val source: CoverageSource = hub
    override val sink: CoverageSink = hub.sink
    override val plan = MutableStateFlow<GroupSweepPlan?>(null)
    override val claims = MutableStateFlow<Map<Int, MemberId>>(emptyMap())
    override val weights = MutableStateFlow<Map<MemberId, Double>>(emptyMap())
    val publishedPlans = ArrayList<GroupSweepPlan>()

    fun setMembers(list: List<CoverageMember>) { _members.value = list }
    fun emit(memberId: MemberId, gridId: String, cells: LongArray) = hub.emit(memberId, gridId, cells)
    fun publishedCells() = hub.publishedCells()

    override suspend fun union(gridId: String): Map<Long, MemberId> = hub.union()

    /** Whom plans published through [publishPlan] come from; defaults to me. */
    var proposerHex: String? = null

    override suspend fun publishPlan(plan: GroupSweepPlan) {
        val stamped = plan.copy(proposerHex = plan.proposerHex ?: proposerHex ?: _members.value.first { it.isMe }.id.hex)
        publishedPlans += stamped
        this.plan.value = stamped
    }

    override suspend fun claimLine(planId: String, line: Int, claim: Boolean) {
        val me = _members.value.first { it.isMe }.id
        claims.value = if (claim) claims.value + (line to me) else claims.value - line
    }
}

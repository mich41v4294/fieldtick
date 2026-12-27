package app.fieldtick.ui.map

import app.fieldtick.data.coverage.CoverageMember
import app.fieldtick.data.coverage.GroupCoverage
import app.fieldtick.data.coverage.GroupSweepPlan
import app.fieldtick.group.CoverageSink
import app.fieldtick.group.CoverageSource
import app.fieldtick.group.GroupRepository
import app.fieldtick.group.MemberId
import app.fieldtick.group.MemberState
import app.fieldtick.group.SweepPlan
import app.fieldtick.model.coverage.GeoPoint
import app.fieldtick.model.coverage.GeoPolygon
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * Group mode as the coverage and sweep UI uses it: the running outing's roster, the cells of the other members, the shared
 * sweep plan and claims, over group-core's [GroupRepository]. The repository's coverage bridge is both the sink (my newly
 * covered cells go to the group, batched there) and the source (the members' cells).
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class GroupCoverageAdapter(
    private val core: GroupRepository,
    scope: CoroutineScope,
    private val nowMs: () -> Long = System::currentTimeMillis,
) : GroupCoverage {
    /** The outing this phone takes part in as [GroupCoverage], null otherwise: the one place that decides "group mode is on". */
    val active: StateFlow<GroupCoverage?> = core.activeOuting
        .map { o -> if (o != null && o.participating) this else null }
        .stateIn(scope, SharingStarted.Eagerly, null)

    /**
     * The sweepers: me, plus every member heard in the last [SILENT_MS] on the outing's live channel (presence is scoped to
     * the outing, unlike the group roster, which also lists friends who never joined it). Names and colours come from the
     * roster; a heard member the roster does not know yet still counts, in grey. A member silent for more than 10 minutes
     * drops out, so their remaining lines fall to the others without any event (design 5.3).
     * Presence belongs to the group (round 2), so in a split group the members on the group's other running outing are heard too:
     * they are not sweepers of this outing and are left out ([app.fieldtick.ui.group.memberOutings]). Colours are the group's
     * display colours ([app.fieldtick.ui.group.memberColours]), the same as on the markers.
     */
    override val members: StateFlow<List<CoverageMember>> = core.activeOuting
        .flatMapLatest { o ->
            if (o == null || !o.participating) {
                flowOf(emptyList())
            } else {
                val elsewhere: Flow<Set<MemberId>> = with(app.fieldtick.ui.group.MapStateAccess) { core.membersOnOtherOutings(o) }
                combine(core.presence, core.groups, core.members(o.group).onStart { emit(emptyList()) }, minuteTicks(), elsewhere.onStart { emit(emptySet()) }) { presence, groups, roster, now, away ->
                    val me = groups.firstOrNull { it.group.id == o.group }?.group?.me ?: return@combine emptyList()
                    val byId = roster.associateBy { it.id }
                    val colours = app.fieldtick.ui.group.memberColours(roster)
                    val ids = LinkedHashSet<MemberId>()
                    ids += me
                    for ((id, p) in presence) {
                        val state = byId[id]?.state
                        if (id != me && id !in away && now - p.lastHeardMs <= SILENT_MS && state != MemberState.REVOKED && state != MemberState.LEFT) ids += id
                    }
                    ids.map { id ->
                        val m = byId[id]
                        CoverageMember(id, m?.name.orEmpty(), colours[id] ?: m?.colourArgb ?: UNKNOWN_COLOUR, isMe = id == me)
                    }
                }
            }
        }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    override val source: CoverageSource get() = core.coverage
    override val sink: CoverageSink get() = core.coverage

    override val plan: StateFlow<GroupSweepPlan?> = core.sweep
        .map { s -> s?.let { GroupSweepPlan(it.plan.planId, it.plan.polygon.toGeoPolygon(), it.plan.spacingM, it.plan.bearingDeg, it.plan.lineCount, it.plan.params, it.planWriter.hex) } }
        .stateIn(scope, SharingStarted.Eagerly, null)

    override val claims: StateFlow<Map<Int, MemberId>> = core.sweep
        .map { it?.claims.orEmpty() }
        .stateIn(scope, SharingStarted.Eagerly, emptyMap())

    /** Equal split by default: nobody's walking speed is measured yet. */
    override val weights: StateFlow<Map<MemberId, Double>> = MutableStateFlow(emptyMap())

    override val participants: StateFlow<Set<MemberId>?> = core.sweep
        .map { it?.participants }
        .stateIn(scope, SharingStarted.Eagerly, null)

    override suspend fun acceptPlan(planId: String, accept: Boolean) = core.acceptSweepPlan(planId, accept)

    override suspend fun publishPlan(plan: GroupSweepPlan) {
        core.publishSweepPlan(
            SweepPlan(plan.planId, plan.polygon.outer.map { it.lat to it.lon }, plan.spacingM, plan.bearingDeg, plan.lineCount, plan.params),
        )
    }

    override suspend fun claimLine(planId: String, line: Int, claim: Boolean) = core.claimSweepLine(planId, line, claim)

    override suspend fun union(gridId: String): Map<Long, MemberId> = core.coverage.union(gridId)

    private fun minuteTicks(): Flow<Long> = flow {
        while (true) {
            emit(nowMs())
            delay(60_000)
        }
    }

    private fun List<Pair<Double, Double>>.toGeoPolygon() = GeoPolygon(map { GeoPoint(it.first, it.second) })

    companion object {
        /** A member out of contact this long has "left" the sweep: their lines are split among the others (design 5.3). */
        const val SILENT_MS = 10 * 60_000L
        const val UNKNOWN_COLOUR = 0xFF757575.toInt()
    }
}

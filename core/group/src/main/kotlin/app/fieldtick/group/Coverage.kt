package app.fieldtick.group

import kotlinx.coroutines.flow.Flow

/** Implemented by group-core's feed: the local coverage engine publishes its newly covered cells here. */
fun interface CoverageSink { fun publish(gridId: String, cells: LongArray) }

data class RemoteCells(val memberId: MemberId, val gridId: String, val cells: LongArray)

fun interface CoverageSource { fun remoteCells(): Flow<RemoteCells> }

/** Both directions of the coverage contract (the repository's [GroupRepository.coverage]). */
interface CoverageBridge : CoverageSink, CoverageSource {
    /** The union of all members' cells of the active outing on [gridId]: cell -> first member (colour attribution). */
    suspend fun union(gridId: String): Map<Long, MemberId>
}

/** Harmless bridge for fakes and for builds without group mode. */
object NoCoverage : CoverageBridge {
    override fun publish(gridId: String, cells: LongArray) {}
    override fun remoteCells(): Flow<RemoteCells> = kotlinx.coroutines.flow.emptyFlow()
    override suspend fun union(gridId: String): Map<Long, MemberId> = emptyMap()
}

sealed interface NavTarget {
    data class Member(val id: MemberId) : NavTarget
    data class GroupFindTarget(val id: GroupFindId) : NavTarget
}

/** A sweep area (polygon as lat/lon pairs). */
data class SweepPlan(
    val planId: String, val polygon: List<Pair<Double, Double>>, val spacingM: Int, val bearingDeg: Int,
    val lineCount: Int, val params: String = "",
)

/** The active plan, its claims and who owns which line. */
data class SweepState(
    val outing: OutingId, val plan: SweepPlan, val planHlcMs: Long, val planWriter: MemberId,
    val claims: Map<Int, MemberId>,
    /** Members who accepted THIS plan (the proposer is always included). */
    val accepted: Set<MemberId> = emptySet(),
    /** Members whose latest answer to this plan is a refusal. */
    val declined: Set<MemberId> = emptySet(),
) {
    /** Who the lines are split among: the proposer and everyone who accepted; declined and silent members are not. Sorted, so every phone agrees. */
    val participants: Set<MemberId> get() = (accepted + planWriter)
    /** [SweepSplit.assign] over [participants]; claims of non-participants are ignored. */
    fun assignment(weights: Map<MemberId, Double> = emptyMap()): Map<MemberId, List<Int>> =
        SweepSplit.assign(plan.lineCount, participants.toList(), claims.filterValues { it in participants }, weights)
}

/**
 * Cell encoding helper: `Long = (z shl 56) or (x shl 28) or y` for web-Mercator tiles up to z=24. Group-core treats
 * cells as opaque longs per gridId.
 */
object CellCodec {
    fun encode(z: Int, x: Int, y: Int): Long = (z.toLong() shl 56) or (x.toLong() shl 28) or y.toLong()
    fun z(cell: Long): Int = (cell ushr 56).toInt()
    fun x(cell: Long): Int = ((cell ushr 28) and 0xFFFFFFF).toInt()
    fun y(cell: Long): Int = (cell and 0xFFFFFFF).toInt()
}

object SweepSplit {
    /**
     * Deterministic split of `0 until lineCount` among [members]: sorted by memberId, contiguous blocks sized
     * proportionally to [weights] (default equal); [claims] (line -> member) override and the rest is split among
     * the remaining lines in order. Every phone computes the same result from the same inputs.
     */
    fun assign(
        lineCount: Int, members: List<MemberId>, claims: Map<Int, MemberId> = emptyMap(),
        weights: Map<MemberId, Double> = emptyMap(),
    ): Map<MemberId, List<Int>> {
        val sorted = members.distinct().sortedBy { it.hex }
        if (sorted.isEmpty() || lineCount <= 0) return sorted.associateWith { emptyList() }
        val owned = HashMap<MemberId, MutableList<Int>>().also { m -> sorted.forEach { m[it] = ArrayList() } }
        val claimed = HashSet<Int>()
        for ((line, m) in claims.toSortedMap()) {
            if (line !in 0 until lineCount) continue
            val list = owned[m] ?: continue
            list += line; claimed += line
        }
        val free = (0 until lineCount).filter { it !in claimed }
        val w = sorted.map { (weights[it] ?: 1.0).coerceAtLeast(0.0) }
        val total = w.sum().let { if (it <= 0.0) sorted.size.toDouble() else it }
        val share = w.map { (if (w.sum() <= 0.0) 1.0 else it) / total }
        // cumulative boundaries (largest-remainder free: boundaries are rounded cumulatively, so sizes differ by <= 1)
        var acc = 0.0
        var start = 0
        for ((i, m) in sorted.withIndex()) {
            acc += share[i]
            val end = if (i == sorted.lastIndex) free.size else Math.round(acc * free.size).toInt().coerceIn(start, free.size)
            for (k in start until end) owned.getValue(m) += free[k]
            start = end
        }
        return sorted.associateWith { owned.getValue(it).sorted() }
    }
}

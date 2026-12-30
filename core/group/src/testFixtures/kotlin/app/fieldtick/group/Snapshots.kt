package app.fieldtick.group

import app.fieldtick.codec.Hex
import kotlinx.coroutines.flow.first

/** What a node shows for one outing: everything the convergence property compares. */
data class NodeView(
    val members: Map<MemberId, String>,
    val tracks: Map<MemberId, List<TrackPoint>>,
    val finds: List<GroupFind>,
    val coverage: Map<String, Map<Long, MemberId>>,
    val sweep: SweepState?,
)

fun SimNode.view(group: GroupId, outing: OutingId, grids: List<String> = listOf("wm-z21")): NodeView = exec {
    val ms = repo.members(group).first()
    NodeView(
        ms.associate { it.id to "${it.name}/${it.state}/${it.role}" },
        ms.associate { it.id to store.trackPoints(outing, it.id) }.filterValues { it.isNotEmpty() },
        store.finds(outing).map { it.copy(savedFindId = null) },
        grids.associateWith { store.coverage(outing, it) }.filterValues { it.isNotEmpty() },
        store.sweep(outing),
    )
}

/** Live envelope bytes by (stream, seq) for [group]; used to compare stores and to assert nothing readable leaked. */
fun SimNode.liveEvents(): Map<Pair<StreamId, Long>, String> =
    store.allLive().associate { (it.stream to it.seq) to Hex.encode(it.hash) }

fun SimNode.scopesHeld(): Set<String> = store.allLive().map { it.scope }.toSet()

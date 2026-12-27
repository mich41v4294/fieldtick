package app.fieldtick.ui.group

import app.fieldtick.group.MemberId
import app.fieldtick.group.OutingId
import app.fieldtick.group.OutingSnapshot

/**
 * Which of a group's running outings each member is on (a split group can run two at once; a phone takes part in one at a time).
 * The core does not hand out an outing's participants, so this is read from what each member wrote: the outing with the member's
 * newest track point wins (both points are on that member's own clock, so they compare), and an outing's starter counts as on it
 * from its start until a newer point elsewhere says otherwise. Members with neither are not on any running outing as far as this
 * phone knows.
 */
fun memberOutings(snapshots: Collection<OutingSnapshot>): Map<MemberId, OutingId> {
    val best = HashMap<MemberId, Pair<Long, OutingId>>()
    fun offer(m: MemberId, t: Long, o: OutingId) {
        val cur = best[m]
        if (cur == null || t > cur.first || (t == cur.first && o.hex > cur.second.hex)) best[m] = t to o
    }
    for (s in snapshots) {
        offer(s.outing.startedBy, s.outing.startMs, s.outing.id)
        for ((m, pts) in s.tracks) pts.maxOfOrNull { it.tMs }?.let { offer(m, it, s.outing.id) }
    }
    return best.mapValues { it.value.second }
}

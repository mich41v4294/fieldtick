package app.fieldtick.ui.group

import app.fieldtick.group.GroupFind
import app.fieldtick.group.MemberId

/**
 * Which friends' finds get a notification of their own. Pure, so the rules can be tested without Android.
 *
 * - Only finds of other members count (never my own), and never deleted ones.
 *   (Finds a friend keeps private are never sent, so every find that arrives here was shared with the group.)
 * - The first look at an outing ([seeding]) only remembers what is already there: joining an outing with ten
 *   finds does not produce ten notifications.
 * - A find created within [FRESH_MS] of now (the writer's clock corrected by the measured clock offset) gets its own
 *   notification, at most [MAX_INDIVIDUAL] per evaluation; older finds, and the ones past the cap, are one summary
 *   ("5 finds from friends") so a sync after a long offline stretch does not flood the shade.
 * - Every find is reported once; edits (rename, photo) never repost. A find that was deleted or made Private (it leaves the
 *   snapshot) has its notification withdrawn.
 */
object FriendFindPolicy {
    const val FRESH_MS = 10 * 60_000L
    const val MAX_INDIVIDUAL = 4

    data class Plan(
        /** Finds to notify one by one, oldest first. */
        val individual: List<GroupFind>,
        /** Finds that arrive as one summary notification. */
        val summaryCount: Int,
        /** Everything now remembered as announced. */
        val seen: Set<String>,
        /** Announced finds that were deleted since: their notifications are withdrawn. */
        val withdrawn: Set<String>,
    ) {
        val isEmpty get() = individual.isEmpty() && summaryCount == 0 && withdrawn.isEmpty()
    }

    fun plan(
        finds: List<GroupFind>,
        me: MemberId,
        /** Per member: peer clock minus mine (what the engine measures); missing = 0. */
        clockOffsetMs: (MemberId) -> Long,
        seen: Set<String>,
        seeding: Boolean,
        nowMs: Long,
    ): Plan {
        // The group stores leave deleted (and withdrawn: made Private) finds out of the snapshot altogether, so an announced find
        // that is no longer there, or is there marked deleted, is withdrawn.
        val live = finds.filter { !it.deleted }.map { it.findUuid }.toSet()
        val withdrawn = seen.filter { it !in live }.toSet()
        val candidates = finds.filter { !it.deleted && it.member != me }
        val fresh = ArrayList<GroupFind>()
        var stale = 0
        val newSeen = HashSet(seen)
        for (f in candidates.sortedBy { it.tMs }) {
            if (!newSeen.add(f.findUuid)) continue
            if (seeding) continue
            val ageMs = nowMs - (f.tMs - clockOffsetMs(f.member))
            if (ageMs <= FRESH_MS) fresh += f else stale++
        }
        val shown = fresh.take(MAX_INDIVIDUAL)
        // A withdrawn find is forgotten, so the next snapshot does not withdraw it again (deleted finds are never candidates).
        return Plan(shown, stale + (fresh.size - shown.size), newSeen - withdrawn, withdrawn)
    }
}

/**
 * Per member: at most [max] notifications of their own per [windowMs] (sliding window). What is refused is counted
 * ([overflow]) so the caller coalesces it into one silent summary, instead of one notification (and one watch buzz) per event:
 * a member, buggy or malicious, must not be able to flood the shade or the watch (group alarms and friends' finds).
 */
class MemberRateLimiter(private val max: Int = MAX_PER_MEMBER, private val windowMs: Long = WINDOW_MS) {
    private val times = HashMap<String, ArrayDeque<Long>>()
    private val refused = HashMap<String, Int>()

    /** True: notify individually (counted). False: coalesce; the member's [overflow] grows by one. */
    @Synchronized
    fun admit(member: String, nowMs: Long): Boolean {
        val q = times.getOrPut(member) { ArrayDeque() }
        while (q.isNotEmpty() && nowMs - q.first() >= windowMs) q.removeFirst()
        if (q.size >= max) {
            refused[member] = (refused[member] ?: 0) + 1
            return false
        }
        q.addLast(nowMs)
        refused.remove(member)
        return true
    }

    /** Events of [member] refused since their last admitted one. */
    @Synchronized
    fun overflow(member: String): Int = refused[member] ?: 0

    companion object {
        const val MAX_PER_MEMBER = 2
        const val WINDOW_MS = 60_000L
    }
}

/** Allows at most [max] audible alerts per [windowMs]; the rest are posted silently (still visible, grouped). */
class AlertBudget(private val max: Int = 3, private val windowMs: Long = 60_000L) {
    private val times = ArrayDeque<Long>()

    fun tryAlert(nowMs: Long): Boolean {
        while (times.isNotEmpty() && nowMs - times.first() >= windowMs) times.removeFirst()
        if (times.size >= max) return false
        times.addLast(nowMs)
        return true
    }
}

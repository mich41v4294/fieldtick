package app.fieldtick.group

/** Outcome of the deterministic roster fold (section 2.4, organizers section 16). */
class RosterState(
    val members: Map<MemberId, Member>,
    /** The primary organizer (smallest id of [organizers]): the one that rotates keys first (16.3) and older single-organizer code paths. */
    val organizer: MemberId,
    /** Everybody who is or was an organizer (seed organizers and every subject of an effective promotion). */
    val organizerChain: Set<MemberId>,
    val dissolved: Boolean,
    /** Revoked member -> (scope hex -> cutoff seq); unlisted scopes have cutoff 0. */
    val cutoffs: Map<MemberId, Map<String, Long>>,
    /** subject -> writer of the endorsement that admitted them. */
    val endorsedBy: Map<MemberId, MemberId>,
    /** Subjects an organizer of the chain has endorsed (or confirmed) themselves. */
    val vouched: Set<MemberId> = emptySet(),
    /** Current organizers (16.2): active members only, never empty while anyone is active. */
    val organizers: Set<MemberId> = setOf(organizer),
    /** Authority events ([Authority.idOf]) that are ready and valid (16.2); events not listed are invalid or not ready yet. */
    val authorized: Set<String> = emptySet(),
    /** Authority events not ready yet (their past is not all here): they take effect, or not, once it is. */
    val pendingAuthority: Set<String> = emptySet(),
    /**
     * group-decisions (16.5): endorsements that name a history window ("writer hex/seq") -> whether their writer was an organizer in
     * the endorsement's own past. Absent: not judged yet (its past is not all here); the window then counts as "from now on".
     */
    val historyAuthority: Map<String, Boolean> = emptyMap(),
) {
    fun isActive(id: MemberId) = members[id]?.state == MemberState.ACTIVE
    fun isOrganizer(id: MemberId) = id in organizers
    /**
     * True when the endorsement chain that admitted [id] runs through a revoked member and the organizer has not vouched for [id]. A revoked
     * member can pre-write endorsements (seq below its cutoff) for accomplices and release them later; the engine withholds keys from such a
     * member when it appeared on the roster only after the revocation ([GroupRuntime.lateAdmits]), until the organizer confirms.
     */
    fun viaRevoked(id: MemberId): Boolean {
        if (id in vouched || id in organizerChain) return false
        var cur = id; var hops = 0
        while (hops++ < 32) {
            val by = endorsedBy[cur] ?: return false
            if (members[by]?.state == MemberState.REVOKED || by in cutoffs) return true
            if (by in vouched || by in organizerChain) return false
            cur = by
        }
        return false
    }

    fun activeMembers(): List<Member> = members.values.filter { it.state == MemberState.ACTIVE }.sortedBy { it.id.hex }

    /** Highest seq of [writer] still accepted in [scope], or null when the writer is not revoked. */
    fun cutoff(writer: MemberId, scope: String): Long? = cutoffs[writer]?.let { it[scope] ?: 0L }
}

/** Pure function of the control events: identical for every arrival order. */
object RosterFold {
    /**
     * @param seed members trusted outright (the organizer's own entry for the creator; the `JoinWelcome` roster for a joiner)
     * @param seedOrganizer organizer named by the seed
     * @param groupScope hex of the group id (control scope), the key of control-stream revocation cutoffs
     * @param maxMembers cap of active members (D9)
     * @param seedLeftHlc for seed members marked LEFT (a joiner's Welcome lists members who already left, whose `MemberLeft` it may never
     *   be able to read): an endorsement of them counts as a re-admission only above this hlc (the joiner's own endorsement's)
     */
    fun fold(
        seed: List<Member>, seedOrganizer: MemberId, groupScope: String, events: List<GroupEvent>, maxMembers: Int = Limits.MAX_GROUP_MEMBERS,
        seedLeftHlc: Long = Long.MAX_VALUE,
        /** group-orgs: all of [MemberId]'s control seqs up to the given one are held here (gapless; unknown members count as held). */
        held: (MemberId, Long) -> Boolean = { _, _ -> true },
        /** group-orgs: the Welcome's past (what the seed already reflects, per member); empty for the creator. */
        seedSeen: Map<MemberId, Long> = emptyMap(),
        /** group-orgs: key updates (of every scope), judged like the other authority events. */
        keyUpdates: List<GroupEvent.KeyUpdated> = emptyList(),
        /** This phone: a removal of it is judged at once (the remover's phone cuts the link right after handing it the news). */
        self: MemberId? = null,
    ): RosterState {
        // Leaves, from each leaver's own stream (the latest is the highest seq). Needed before anything else: a member's rights end at
        // its leave. Whatever it writes after its `MemberLeft` (it may keep the old key) admits nobody, revokes nobody and dissolves
        // nothing (round-2 security), unless another member re-admitted it (below).
        val leftHlc = HashMap<MemberId, Long>(); val leftSeq = HashMap<MemberId, Long>()
        for (l in events.filterIsInstance<GroupEvent.MemberLeft>()) {
            if (l.seq > (leftSeq[l.writer] ?: Long.MIN_VALUE)) { leftSeq[l.writer] = l.seq; leftHlc[l.writer] = l.hlcMs }
        }

        // 1-2. Authority (group-orgs, 16.2): roles, revocations, dissolves and key updates, each judged against its own causal past.
        val seedOrgs = seed.filter { it.role == Role.ORGANIZER && it.state == MemberState.ACTIVE }.map { it.id }.toSet().ifEmpty { setOf(seedOrganizer) }
        val auth = Authority(seed, seedOrgs, events, keyUpdates, held, seedSeen, groupScope, self)
        val cutoffs = HashMap<MemberId, Map<String, Long>>()
        for (r in auth.validRevokes()) cutoffs[r.subject] = mergeCutoffs(cutoffs[r.subject], r.cutoffs)
        // A member the Welcome lists as removed stays removed even when this phone cannot read the Revoke (written under a key generation
        // before its time): none of its events is accepted (cutoff 0 everywhere) unless the Revoke itself says otherwise.
        for (m in seed) if (m.state == MemberState.REVOKED && m.id !in seedOrgs && m.id !in cutoffs) cutoffs[m.id] = emptyMap()
        val chain = auth.everOrganizers()

        // 3. endorsements to a fixpoint, deterministically ordered so the member cap picks the same ones everywhere
        val valid = LinkedHashMap<MemberId, Member>()
        for (m in seed) valid[m.id] = m.copy(state = MemberState.ACTIVE)
        val endorsedBy = HashMap<MemberId, MemberId>()
        val endorsements = events.filterIsInstance<GroupEvent.Endorsed>()
            .filter { MemberId.of(java.security.MessageDigest.getInstance("SHA-256").digest(it.signPub + it.agreePub).copyOf(16)) == it.subject }
            .sortedWith(compareBy({ it.hlcMs }, { it.writer.hex }, { it.seq }))
        val candidates = endorsements.toMutableList()
        // A seed member marked LEFT whose own `MemberLeft` is not here: its leave stands until an endorsement above my own admission (the
        // seed is all I know). group-decisions: once its leave is here (plain from v4), it is judged by that leave like on every other phone;
        // the seed bar used to stay, so a re-admission my inviter had not heard of never counted here (random seeds 660, 681).
        for (m in seed) if (m.state == MemberState.LEFT && m.id !in leftSeq) leftHlc[m.id] = maxOf(leftHlc[m.id] ?: Long.MIN_VALUE, seedLeftHlc)
        val left = HashSet(leftHlc.keys)
        fun writerAllowed(e: GroupEvent.Endorsed): Boolean {
            if (e.writer !in valid) return false
            // a member who left (and is not back) admits nobody with what it writes after its leave
            if (e.writer in left && e.seq >= (leftSeq[e.writer] ?: Long.MIN_VALUE)) return false
            val cut = cutoffs[e.writer] ?: return true
            return e.seq <= (cut[groupScope] ?: 0L)
        }
        // D9 caps the members who are in the group now (round-2 protocol): members who left or were removed used to count too, so a
        // group that had ever had 8 members could never be joined again, and a joiner's Welcome seed of departed members crowded out
        // its own endorsement. Deterministic: the candidates are taken in a fixed order and `left` only shrinks.
        fun activeCount(): Int = valid.keys.count { it !in cutoffs && it !in left }
        // Admissions and re-admissions to a joint fixpoint: both only grow (valid grows, left shrinks), so the result is unique; a
        // re-admitted writer's later endorsements count from then on.
        var changed = true
        while (changed) {
            changed = false
            var progress = true
            while (progress) {
                progress = false
                val it = candidates.iterator()
                while (it.hasNext()) {
                    val e = it.next()
                    if (e.subject in valid) { it.remove(); continue }
                    if (!writerAllowed(e)) continue
                    if (activeCount() >= maxMembers) { it.remove(); continue }
                    valid[e.subject] = Member(e.subject, e.signPub, e.agreePub, e.name, e.colourArgb, Role.MEMBER, MemberState.ACTIVE)
                    endorsedBy[e.subject] = e.writer
                    it.remove(); progress = true; changed = true
                    break // restart in deterministic order
                }
            }
            // Leaving, and coming back (e2e #6): a member is LEFT after its latest `MemberLeft` unless another member endorsed it again
            // later, judged by hlc (the inviter's clock has merged the leaver's events it saw; the inviter also lifts its clock above the
            // leave before it endorses, see LinkManager.approve; and the leaver lifts its clock above every endorsement of itself before it
            // leaves, see GroupEngine.leaveGroup). A self-endorsement never counts, nor one written by a member after its own
            // still-standing leave. Removal (Revoke) is final: nothing re-admits a revoked member.
            for (m in left.toList()) {
                val since = leftHlc.getValue(m)
                // group-decisions: an endorsement whose own causal past (v5 `seen`) holds the member's latest leave re-admits it whatever the
                // clocks say (the seed's knowledge stands in for a leave not here yet); the hlc rule stays for older endorsements and for an
                // inviter that had not heard of the leave
                val leaveAt = leftSeq[m] ?: seedSeen[m] ?: Long.MAX_VALUE
                val back = endorsements.any { e ->
                    e.subject == m && e.writer != m && writerAllowed(e) && e.writer !in cutoffs &&
                        (e.hlcMs > since || (e.seen?.get(m) ?: 0L) >= leaveAt)
                }
                if (back) { left -= m; changed = true }
            }
        }

        // 4. profile (own writes only, last seq wins), dissolve
        val profile = HashMap<MemberId, GroupEvent.ProfileChanged>()
        for (p in events.filterIsInstance<GroupEvent.ProfileChanged>()) {
            if (p.writer !in valid) continue
            val cur = profile[p.writer]; if (cur == null || p.seq > cur.seq) profile[p.writer] = p
        }
        val dissolved = auth.dissolved()

        // current organizers: the role state of everything ready here, among the members who are in the group now (16.2)
        val activeIds = valid.keys.filter { it !in cutoffs && it !in left }.toSet()
        var organizers = auth.current().filter { it in activeIds }.toSet()
        if (organizers.isEmpty() && activeIds.isNotEmpty()) organizers = setOf(activeIds.minBy { it.hex })
        val primary = organizers.minByOrNull { it.hex } ?: seedOrganizer
        val out = LinkedHashMap<MemberId, Member>()
        for ((id, m) in valid) {
            val p = profile[id]
            val state = when {
                id in cutoffs -> MemberState.REVOKED
                id in left -> MemberState.LEFT
                else -> MemberState.ACTIVE
            }
            out[id] = m.copy(
                name = p?.name ?: m.name, colourArgb = p?.colourArgb ?: m.colourArgb, capabilities = p?.capabilities ?: m.capabilities,
                role = if (id in organizers) Role.ORGANIZER else Role.MEMBER, state = state,
            )
        }
        // A revoked subject who never had a valid endorsement still must be remembered (cutoffs only), skip.
        val vouched = events.filterIsInstance<GroupEvent.Endorsed>().filter { it.writer in chain }.map { it.subject }.toSet()
        val history = HashMap<String, Boolean>()
        for (e in events) if (e is GroupEvent.Endorsed && e.historyFrom != null && e.writer != e.subject) auth.endorserWasOrganizer(e)?.let { history[endorseId(e)] = it }
        return RosterState(out, primary, chain, dissolved, cutoffs, endorsedBy, vouched, organizers, auth.authorizedIds(), auth.pendingIds(), history)
    }

    /** Key of an endorsement in [RosterState.historyAuthority]. */
    fun endorseId(e: GroupEvent.Endorsed): String = e.writer.hex + "/" + e.seq

    /** Two revocations of one member: per scope the stricter (lower) cutoff, absent = 0 (so the merge only ever purges more). */
    private fun mergeCutoffs(a: Map<String, Long>?, b: Map<String, Long>): Map<String, Long> {
        if (a == null) return b
        return a.keys.intersect(b.keys).associateWith { minOf(a.getValue(it), b.getValue(it)) }
    }

    fun memberIdOf(signPub: ByteArray, agreePub: ByteArray): MemberId =
        MemberId.of(java.security.MessageDigest.getInstance("SHA-256").digest(signPub + agreePub).copyOf(16))
}


/**
 * The authority log of section 16.2: role changes, revocations, dissolves and key updates. Each event written by this build (v4) names
 * its causal past (`seen`); it is evaluated only once that past is all here (ready) and judged against the role state of that past
 * alone, so a later arrival never changes its validity. Events are taken in (hybrid time, writer, seq) order and an event's past is
 * looked at only among earlier events (honest writers lift their clock above their past before writing, 16.2), which also makes a
 * forged cyclic past harmless. Events written before v4 carry no past and follow the old single-organizer rule (the seed organizer).
 */
internal class Authority(
    private val seed: List<Member>,
    private val seedOrgs: Set<MemberId>,
    events: List<GroupEvent>,
    keyUpdates: List<GroupEvent.KeyUpdated>,
    private val held: (MemberId, Long) -> Boolean,
    private val seedSeen: Map<MemberId, Long>,
    private val controlScope: String,
    private val self: MemberId? = null,
) {
    private val order = compareBy<GroupEvent>({ it.hlcMs }, { it.writer.hex }, { it.seq })
    private val auth: List<GroupEvent> = (events.filter { it is GroupEvent.RoleChanged || it is GroupEvent.Revoked || it is GroupEvent.Dissolved } + keyUpdates)
        .distinctBy { idOf(it) }.sortedWith(order)
    private val leaves = events.filterIsInstance<GroupEvent.MemberLeft>().sortedWith(order)
    private val endorsements = events.filterIsInstance<GroupEvent.Endorsed>()
    private val ownLeaveSeq = HashMap<MemberId, Long>().also { m -> for (l in leaves) m.merge(l.writer, l.seq) { a, b -> minOf(a, b) } }
    private val ready = BooleanArray(auth.size)
    private val valid = BooleanArray(auth.size)

    private fun seenOf(e: GroupEvent): Map<MemberId, Long>? = when (e) {
        is GroupEvent.RoleChanged -> e.seen
        is GroupEvent.Revoked -> e.seen
        is GroupEvent.Dissolved -> e.seen
        is GroupEvent.KeyUpdated -> e.seen
        else -> null
    }

    /** An outing's key update sits in the outing's log: its place in the writer's control log is just after the prefix it names. */
    private fun ctlSeq(e: GroupEvent): Long = if (e is GroupEvent.KeyUpdated && e.scope != controlScope) ((e.seen?.get(e.writer) ?: 0L) + 1) else e.seq

    /** What the Welcome's seed already reflects (a joiner's past at its admission). */
    private fun covered(e: GroupEvent) = ctlSeq(e) <= (seedSeen[e.writer] ?: 0L)

    /** A set of control events: everything up to a prefix per member (an event's past), or everything held here (the frontier). */
    private inner class Past(val writer: MemberId?, val seq: Long, val seen: Map<MemberId, Long>?) {
        fun prefix(m: MemberId): Long =
            if (seen == null) Long.MAX_VALUE else maxOf(seen[m] ?: 0L, if (m == writer) seq - 1 else 0L)
        fun has(m: MemberId, s: Long) = if (seen == null) held(m, s) else s <= prefix(m)
        /** [e] is in this set and so is its own past. */
        fun holdsWithPast(e: GroupEvent): Boolean {
            if (!has(e.writer, ctlSeq(e))) return false
            val es = seenOf(e) ?: return true
            if (!has(e.writer, ctlSeq(e) - 1)) return false
            return es.all { (m, s) -> has(m, s) }
        }
    }

    init {
        for ((i, e) in auth.withIndex()) {
            val s = seenOf(e)
            // My own removal is judged on what is here: the remover's phone sends me only the news and closes the link, so I may never
            // get the rest of its past. Honest outcome is the same; a demoted organizer could only make me believe I was removed.
            ready[i] = if (s == null || (e is GroupEvent.Revoked && e.subject == self)) true else held(e.writer, ctlSeq(e) - 1) && s.all { (m, q) -> held(m, q) }
            if (!ready[i]) continue
            valid[i] = if (covered(e)) coveredValid(e) else if (s == null) legacyValid(e) else judge(i, e, s)
        }
    }

    private fun leftBefore(w: MemberId, seq: Long) = (ownLeaveSeq[w] ?: Long.MAX_VALUE) < seq

    /** The inviter applied it before its Welcome: its outcome is in the seed (a revocation shows as a REVOKED member). */
    private fun coveredValid(e: GroupEvent): Boolean = when (e) {
        is GroupEvent.Revoked -> seed.any { it.id == e.subject && it.state == MemberState.REVOKED }
        else -> true
    }

    /** Written before v4: the seed organizer is the organizer (the old rule; nothing transferred the role). */
    private fun legacyValid(e: GroupEvent): Boolean {
        if (e.writer !in seedOrgs || (e !is GroupEvent.KeyUpdated && leftBefore(e.writer, e.seq))) return false
        return when (e) {
            is GroupEvent.Revoked -> e.subject != e.writer && e.subject !in seedOrgs
            is GroupEvent.RoleChanged -> false
            else -> true
        }
    }

    private fun judge(i: Int, e: GroupEvent, seen: Map<MemberId, Long>): Boolean {
        if (leftBefore(e.writer, ctlSeq(e))) return false
        val orgs = stateAt(Past(e.writer, ctlSeq(e), seen), before = i)
        if (e.writer !in orgs) return false
        return when (e) {
            is GroupEvent.Revoked -> e.subject != e.writer && e.subject !in orgs
            else -> true
        }
    }

    /**
     * Organizers after the events of [p] (only events earlier than index [before] of the authority order count, see the class comment):
     * the seed's, then promotions and demotions (a demotion never removes the last one) and leaves in order, then revoked members out.
     * If nobody is left, the fallback: the member with the smallest id among those of the set neither revoked nor left (16.2).
     */
    private fun stateAt(p: Past, before: Int): Set<MemberId> {
        val orgs = LinkedHashSet(seedOrgs)
        val revoked = HashSet<MemberId>(); for (m in seed) if (m.state == MemberState.REVOKED) revoked += m.id
        val left = HashSet<MemberId>()
        // revocations first (a promotion of a revoked member is void whatever the order)
        for (j in 0 until before) {
            val x = auth[j]
            if (x is GroupEvent.Revoked && ready[j] && valid[j] && p.holdsWithPast(x)) revoked += x.subject
        }
        var li = 0
        fun leavesUpTo(limit: GroupEvent?) {
            while (li < leaves.size && (limit == null || order.compare(leaves[li], limit) < 0)) {
                val l = leaves[li++]
                if (!covered(l) && p.has(l.writer, l.seq)) { orgs -= l.writer; left += l.writer }
            }
        }
        for (j in 0 until before) {
            val x = auth[j] as? GroupEvent.RoleChanged ?: continue
            leavesUpTo(x)
            if (!ready[j] || !valid[j] || covered(x) || !p.holdsWithPast(x)) continue
            if (x.organizer) { if (x.subject !in revoked) orgs += x.subject }
            else if (x.subject in orgs && orgs.size > 1) orgs -= x.subject
        }
        leavesUpTo(if (before < auth.size) auth[before] else null)
        orgs.removeAll(revoked)
        if (orgs.isNotEmpty()) return orgs
        val candidates = (seed.filter { it.state == MemberState.ACTIVE }.map { it.id } + endorsements.filter { p.has(it.writer, it.seq) }.map { it.subject })
            .filter { it !in revoked && it !in left }
        return candidates.minByOrNull { it.hex }?.let { setOf(it) } ?: emptySet()
    }

    /**
     * group-decisions (16.5): was [e]'s writer an organizer in the endorsement's own past? Only then may its history window reach back
     * before the admission. null while that past is not all here. An endorsement the Welcome's seed already reflects is judged by the
     * seed (the joiner's own one: the inviter's role as its Welcome states it, R1); one written before v5 (no past) by the organizers
     * the group ever had.
     */
    fun endorserWasOrganizer(e: GroupEvent.Endorsed): Boolean? {
        val s = e.seen ?: return e.writer in everOrganizers()
        if (seedSeen.isNotEmpty() && e.seq - 1 <= (seedSeen[e.writer] ?: 0L) && s.all { (m, q) -> q <= (seedSeen[m] ?: 0L) }) return e.writer in seedOrgs
        if (!(held(e.writer, e.seq - 1) && s.all { (m, q) -> held(m, q) })) return null
        if (leftBefore(e.writer, e.seq)) return false
        val before = auth.count { order.compare(it, e) < 0 }
        return e.writer in stateAt(Past(e.writer, e.seq, s), before)
    }

    /** Organizers of everything that is ready here. */
    fun current(): Set<MemberId> = stateAt(Past(null, 0, null), auth.size)

    fun everOrganizers(): Set<MemberId> {
        val out = LinkedHashSet(seedOrgs)
        for ((i, e) in auth.withIndex()) if (e is GroupEvent.RoleChanged && e.organizer && ready[i] && valid[i]) out += e.subject
        return out + current()
    }

    fun validRevokes(): List<GroupEvent.Revoked> = auth.withIndex().filter { (i, e) -> e is GroupEvent.Revoked && ready[i] && valid[i] }.map { it.value as GroupEvent.Revoked }
    fun dissolved(): Boolean = auth.withIndex().any { (i, e) -> e is GroupEvent.Dissolved && ready[i] && valid[i] }
    fun authorizedIds(): Set<String> = auth.withIndex().filter { (i, _) -> ready[i] && valid[i] }.map { idOf(it.value) }.toSet()
    fun pendingIds(): Set<String> = auth.withIndex().filter { (i, _) -> !ready[i] }.map { idOf(it.value) }.toSet()

    companion object {
        /** Identity of an authority event: its stream (a key update's scope, else the control log) and seq. */
        fun idOf(e: GroupEvent): String = (if (e is GroupEvent.KeyUpdated) e.scope else "c") + "/" + e.writer.hex + "/" + e.seq
    }
}

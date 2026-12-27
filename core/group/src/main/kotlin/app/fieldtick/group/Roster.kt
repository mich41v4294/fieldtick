package app.fieldtick.group

/** Outcome of the deterministic roster fold (section 2.4). */
class RosterState(
    val members: Map<MemberId, Member>,
    val organizer: MemberId,
    val organizerChain: Set<MemberId>,
    val dissolved: Boolean,
    /** Revoked member -> (scope hex -> cutoff seq); unlisted scopes have cutoff 0. */
    val cutoffs: Map<MemberId, Map<String, Long>>,
    /** subject -> writer of the endorsement that admitted them. */
    val endorsedBy: Map<MemberId, MemberId>,
    /** Subjects an organizer of the chain has endorsed (or confirmed) themselves. */
    val vouched: Set<MemberId> = emptySet(),
) {
    fun isActive(id: MemberId) = members[id]?.state == MemberState.ACTIVE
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
    ): RosterState {
        // 1. organizer chain
        val transfers = events.filterIsInstance<GroupEvent.OrganizerTransferred>()
        val used = HashSet<GroupEvent.OrganizerTransferred>()
        var organizer = seedOrganizer
        val chain = linkedSetOf(seedOrganizer)
        while (true) {
            val t = transfers.filter { it.writer == organizer && it !in used }.minByOrNull { it.seq } ?: break
            used += t; organizer = t.newOrganizer; chain += organizer
        }

        // Leaves, from each leaver's own stream (the latest is the highest seq). Needed before anything else: a member's rights end at
        // its leave. Whatever it writes after its `MemberLeft` (it may keep the old key) admits nobody, revokes nobody and dissolves
        // nothing (round-2 security), unless another member re-admitted it (below).
        val leftHlc = HashMap<MemberId, Long>(); val leftSeq = HashMap<MemberId, Long>()
        for (l in events.filterIsInstance<GroupEvent.MemberLeft>()) {
            if (l.seq > (leftSeq[l.writer] ?: Long.MIN_VALUE)) { leftSeq[l.writer] = l.seq; leftHlc[l.writer] = l.hlcMs }
        }
        fun beforeOwnLeave(writer: MemberId, seq: Long) = leftSeq[writer]?.let { seq < it } ?: true

        // 2. revocations (written by an organizer of the chain, not after its own leave) win over everything
        val cutoffs = HashMap<MemberId, Map<String, Long>>()
        for (r in events.filterIsInstance<GroupEvent.Revoked>().sortedBy { it.seq }) {
            if (r.writer in chain && r.subject !in chain && beforeOwnLeave(r.writer, r.seq)) cutoffs.putIfAbsent(r.subject, r.cutoffs)
        }
        // A member the Welcome lists as removed stays removed even when this phone cannot read the Revoke (written under a key generation
        // before its time): none of its events is accepted (cutoff 0 everywhere) unless the Revoke itself says otherwise.
        for (m in seed) if (m.state == MemberState.REVOKED && m.id !in chain) cutoffs.putIfAbsent(m.id, emptyMap())

        // 3. endorsements to a fixpoint, deterministically ordered so the member cap picks the same ones everywhere
        val valid = LinkedHashMap<MemberId, Member>()
        for (m in seed) valid[m.id] = m.copy(state = MemberState.ACTIVE)
        val endorsedBy = HashMap<MemberId, MemberId>()
        val endorsements = events.filterIsInstance<GroupEvent.Endorsed>()
            .filter { MemberId.of(java.security.MessageDigest.getInstance("SHA-256").digest(it.signPub + it.agreePub).copyOf(16)) == it.subject }
            .sortedWith(compareBy({ it.hlcMs }, { it.writer.hex }, { it.seq }))
        val candidates = endorsements.toMutableList()
        for (m in seed) if (m.state == MemberState.LEFT) leftHlc[m.id] = maxOf(leftHlc[m.id] ?: Long.MIN_VALUE, seedLeftHlc)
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
                val back = endorsements.any { e ->
                    e.subject == m && e.writer != m && e.hlcMs > since && writerAllowed(e) && e.writer !in cutoffs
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
        val dissolved = events.any { it is GroupEvent.Dissolved && it.writer in chain && (it.writer !in left || beforeOwnLeave(it.writer, it.seq)) }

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
                role = if (id == organizer) Role.ORGANIZER else Role.MEMBER, state = state,
            )
        }
        // A revoked subject who never had a valid endorsement still must be remembered (cutoffs only), skip.
        val vouched = events.filterIsInstance<GroupEvent.Endorsed>().filter { it.writer in chain }.map { it.subject }.toSet()
        return RosterState(out, organizer, chain, dissolved, cutoffs, endorsedBy, vouched)
    }

    fun memberIdOf(signPub: ByteArray, agreePub: ByteArray): MemberId =
        MemberId.of(java.security.MessageDigest.getInstance("SHA-256").digest(signPub + agreePub).copyOf(16))
}

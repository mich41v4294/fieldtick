package app.fieldtick.group

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest

/**
 * Owns the transports, the link sessions (handshake, anti-entropy, relay, presence) and the join handshakes.
 * Every entry point runs under the engine's lock.
 */
internal class LinkManager(private val e: GroupEngine, private val transports: List<GroupTransport>) {
    private val cfg get() = e.config
    private val crypto get() = e.crypto
    private val kdf get() = e.kdf
    /**
     * The engine's scope, or an already cancelled one after the engine stopped: late calls (an invite screen closed
     * after group mode shut down, a transport event in flight) then launch nothing instead of crashing on a null scope.
     */
    private val stoppedScope = CoroutineScope(kotlinx.coroutines.Job().apply { cancel() })
    private val scope: CoroutineScope get() = e.scope ?: stoppedScope
    private val jobs = ArrayList<Job>()
    private val conns = HashMap<String, Conn>()
    private val invites = ArrayList<InviteImpl>()
    private val joins = ArrayList<JoinImpl>()
    private class HintRef(val group: GroupId, val gen: Int)
    private val hintIndex = HashMap<GroupHint, HintRef>()
    private val dialing = HashMap<String, Long>()
    private val peerHints = HashMap<String, GroupHint>()
    private val blocked = HashMap<String, Long>()
    private val redial = HashMap<String, Long>()
    private var advertSignature = ""
    /** Engine time ([GroupEngine.mono]) of the last drop of a live link; far in the past at start. */
    private var lastLinkDropMs = -1_000_000_000L
    private var lastAnyLiveMs = 0L
    private var stopped = false
    private companion object { const val BATCH_SECTION = 32 }
    /** Link HELLO version (group-orgs: 3; a build that speaks another one is refused at the hello, 16.6). Tests play older builds. */
    private val HELLO_VERSION get() = cfg.helloVersion
    private val CLOCK_TOLERANCE_MS = 15L * 60 * 1000
    /** While a member is missing, the advertised generation changes this often (16.3). */
    private val ADVERT_TURN_MS = 37_000L
    /** A joiner stops waiting this long after the inviter's invitation ran out by the inviter's own count (frames in flight). */
    private val INVITE_EXPIRY_GRACE_MS = 5_000L
    /** How far an inviter lifts its hybrid clock for a joiner's clock at most (a joiner must not push it hours ahead, protocol #20). */
    private val MAX_JOINER_CLOCK_LIFT_MS = 60L * 60 * 1000
    private val LINGER_MS = 3_000L
    private val BLOB_TIMEOUT_MS = 30_000L
    /** Connections draining their last frames: the transports must not be stopped (IDLE) underneath them. */
    private var flushing = 0

    private fun keyOf(tr: GroupTransport, link: LinkId) = "${tr.id}:${link.value}"

    // ------------------------------------------------------------------------------------------------
    // lifecycle
    // ------------------------------------------------------------------------------------------------

    suspend fun start() {
        for (tr in transports) jobs += scope.launch { tr.events.collect { ev -> dispatch(tr, ev) } }
        refreshTransports(force = true)
    }

    /**
     * One transport event. Production isolates a failing handler (logged, event dropped, the collector lives on); the simulator
     * (`failFast`) lets it escape so bugs surface in `net.errors`.
     */
    private suspend fun dispatch(tr: GroupTransport, ev: TransportEvent) {
        try {
            if (ev is TransportEvent.Frame) frame(tr, ev) else e.lock.withLock { if (!stopped) handleEvent(tr, ev) }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            if (e.config.failFast) throw t
            e.linkLog.add("${e.now()} event handler failed: ${t.javaClass.simpleName} ${t.message}"); if (e.linkLog.size > 50) e.linkLog.removeAt(0)
        }
    }

    /** A frame from a link. Cheap work happens under the lock; the signatures of a large batch are verified outside it and stored in short sections. */
    private suspend fun frame(tr: GroupTransport, ev: TransportEvent.Frame) {
        var pending: PreparedBatch? = null
        e.lock.withLock {
            if (stopped) return
            e.power.rx(tr.id, ev.bytes.size)
            pending = onFrame(tr, ev)
        }
        pending?.let { finishBatch(it) }
    }

    private suspend fun finishBatch(pb: PreparedBatch) {
        val s = pb.session; val rt = s.rt
        val keys = e.lock.withLock { rt.roster.members.mapValues { it.value.signPub } }
        // ECDSA verification (the expensive part of a catch-up) without holding the engine lock
        val pubs = arrayOfNulls<ByteArray>(pb.batch.items.size)
        for ((i, bytes) in pb.batch.items.withIndex()) {
            val h = EnvelopeCodec.parse(bytes) ?: continue
            val pub = keys[h.writer] ?: continue
            if (EnvelopeCodec.verify(crypto, kdf, h, pub)) pubs[i] = pub
        }
        val applied = ArrayList<Envelope>(); val acks = ArrayList<AckEntry>()
        var i = 0
        while (i < pb.batch.items.size) {
            val to = minOf(pb.batch.items.size, i + BATCH_SECTION)
            e.lock.withLock {
                if (stopped) return
                for (k in i until to) s.ingestOne(pb.batch.items[k], pubs[k], applied, acks)
            }
            i = to
        }
        e.lock.withLock { if (!stopped) s.finishBatch(pb.batch.id, applied, acks) }
    }

    /** A transport call whose failure is ignored; cancellation is not a failure and keeps propagating. */
    private suspend inline fun attempt(block: () -> Unit) {
        try { block() } catch (ce: CancellationException) { throw ce } catch (_: Exception) {}
    }

    /** Closing or stopping a transport must finish even when the scope is being cancelled, or the other transports would stay up. */
    private suspend inline fun teardown(crossinline block: suspend () -> Unit) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { try { block() } catch (_: Exception) {} }
    }

    suspend fun stop() {
        stopped = true
        for (c in conns.values.toList()) closeConn(c, "stopped", notify = false)
        for (i in invites.toList()) i.closeInternal()
        for (j in joins.toList()) j.closeInternal()
        jobs.forEach { it.cancel() }; jobs.clear()
        for (tr in transports) teardown { tr.stop() }
    }

    private suspend fun handleEvent(tr: GroupTransport, ev: TransportEvent) {
        when (ev) {
            is TransportEvent.PeerFound -> onPeerFound(tr, ev)
            is TransportEvent.LinkUp -> onLinkUp(tr, ev)
            is TransportEvent.Frame -> onFrame(tr, ev)
            is TransportEvent.LinkDown -> conns[keyOf(tr, ev.link)]?.let { closeConn(it, ev.reason, notify = false) }
        }
    }

    // ------------------------------------------------------------------------------------------------
    // hints, adverts, duty
    // ------------------------------------------------------------------------------------------------

    private fun wantLinks(rt: GroupRuntime): Boolean =
        !rt.left && (rt.leaving || e.controlSync || rt.outings.values.any { it.state == OutingState.ACTIVE && it.participating })

    private fun rebuildHintIndex() {
        hintIndex.clear()
        val b = kdf.bucket(e.now())
        for (rt in e.rts.values) {
            if (rt.left) continue
            // Every held generation, not only the two newest (round 2): a member away for two departures (two rekeys) advertises a
            // hint of a generation that old and was never found again, so it never got the `KeyUpdate`s that would bring it back.
            // A removed member's old hint gets no further: its hello is refused on the roster before anything is answered.
            val gens = rt.keys[rt.id.hex]?.keys?.sortedDescending() ?: continue
            for (g in gens) { val k = rt.key(rt.id.hex, g) ?: continue; for (d in -1L..1L) hintIndex[kdf.hint(k, b + d)] = HintRef(rt.id, g) }
        }
    }

    private fun ownHint(rt: GroupRuntime): GroupHint? = rt.currentKey(rt.id.hex)?.let { kdf.hint(it, kdf.bucket(e.now())) }

    private fun memberHintFor(rt: GroupRuntime, who: MemberId, bucket: Long, gen: Int? = null): ByteArray? =
        (if (gen == null) rt.currentKey(rt.id.hex) else rt.key(rt.id.hex, gen))?.let { kdf.memberHint(it, who, bucket) }

    /**
     * Members whose absence keeps discovery on (3.6). While this phone takes part in an outing only that outing's participants count:
     * active members who started it or wrote into it and have not left it. A member who stayed home must not keep everyone's discovery
     * duty-cycling all day. With no outing (Group screen open, a leave being handed on) every active member counts, as before.
     */
    private class Missing(val participants: Int, val maybeStranded: Int)
    /** Engine time a live direct link to each member last dropped. */
    private val directDrop = HashMap<MemberId, Long>()

    private fun missingMembers(rt: GroupRuntime): Missing {
        val linked = conns.values.flatMap { c -> c.sessions.values.filter { it.rt === rt && it.st == St.LIVE }.mapNotNull { it.peer } }.toSet()
        val mine = rt.outings.values.filter { it.state == OutingState.ACTIVE && it.participating }
        val active = rt.roster.activeMembers().filter { it.id != e.me }
        if (mine.isEmpty()) return Missing(active.count { it.id !in linked }, 0)
        // A participant reached through others (its events or presence arrive relayed) is not missing: with 5 or more phones and 4 links
        // each, not everybody can be linked to everybody.
        val m = e.mono()
        // heard since its direct link dropped, so through someone else (right after a drop it is missing: relink at once)
        fun present(id: MemberId): Boolean {
            if (id in linked) return true
            val heard = rt.lastHeardMono[id] ?: return false
            return heard > (directDrop[id] ?: Long.MIN_VALUE) && m - heard <= cfg.unheardMs
        }
        val cur = rt.currentGen(rt.id.hex) ?: 0
        var participants = 0; var stranded = 0
        for (x in active) {
            if (mine.any { o -> rt.participates(o, x.id) }) { if (!present(x.id)) participants++ }
            // not on the outing, but not known to hold the current control key: it may be stranded on an older one after a rekey (it
            // cannot discover this phone, which no longer advertises its hint), so this phone keeps looking for it, slowly
            else if ((rt.memberGen[x.id] ?: -1) < cur && x.id !in linked) stranded++
        }
        return Missing(participants, stranded)
    }

    private suspend fun refreshTransports(force: Boolean = false) {
        rebuildHintIndex()
        val t = e.now(); val b = kdf.bucket(t)
        val hints = HashSet<GroupHint>(hintIndex.keys)
        for (i in invites) hints += i.hints(b)
        for (j in joins) hints += j.hints(b)
        val wanting = e.rts.values.filter { wantLinks(it) }
        // the newest open invite is the one on screen (an older one the app did not close must not hide it)
        val activeInvite = invites.lastOrNull { !it.done }
        var advertHint: GroupHint? = null; var memberHint = ByteArray(4); var mode = DutyMode.IDLE
        if (activeInvite != null) { advertHint = activeInvite.hints(b).first { true }.let { activeInvite.currentHint(b) }; mode = DutyMode.FULL }
        else joins.firstOrNull { !it.finished }?.let { j ->
            // The real transports gate every link on the dialler's advertised hint (LAN hello, Nearby endpoint info): a
            // joiner advertising anything but the join hint is refused by the inviter, so nobody could join over them.
            advertHint = j.currentHint(b); mode = DutyMode.FULL
        }
        if (wanting.isNotEmpty()) {
            val rt = wanting.first()
            val missing = wanting.map { missingMembers(it) }
            if (advertHint == null) {
                // group-orgs (16.3): two organizers rotating apart leave the two parts on two different newest generations, each
                // advertising a hint the other cannot recognise, so they would never meet again. While somebody is missing the advert
                // takes turns (engine time) with the older generations this phone holds; the other part holds those too.
                val gens = rt.keys[rt.id.hex]?.keys?.sortedDescending().orEmpty().take(3)
                val someoneMissing = missing.any { it.participants > 0 || it.maybeStranded > 0 }
                // the current generation two turns in three (it is the one everybody up to date looks for), an older one the third; the
                // turns are 37 s (not a divisor of the 30 s discovery cycle) and phased by member id, so no two phones stay in step
                val slot = (e.mono() + (e.me.bytes()[0].toLong() and 0xFF) * 1_000L) / ADVERT_TURN_MS
                val gen = if (someoneMissing && gens.size > 1 && slot % 3 == 2L) gens[1 + ((slot / 3) % (gens.size - 1)).toInt()] else gens.firstOrNull()
                advertHint = gen?.let { g -> rt.key(rt.id.hex, g)?.let { kdf.hint(it, b) } } ?: ownHint(rt)
                // Security #9: an older generation a removed or departed member may hold is advertised without my member hint (random),
                // so that holder, listening, cannot tell who is near; the phones that need this turn dial it without resolving me
                val oldTurn = gen != null && gen != gens.firstOrNull()
                memberHint = if (oldTurn && e.genTainted(rt, gen!!)) crypto.random(4)
                    else (if (gen != null) memberHintFor(rt, e.me, b, gen) else memberHintFor(rt, e.me, b)) ?: memberHint
            }
            if (mode == DutyMode.IDLE) {
                val participants = missing.sumOf { it.participants }; val stranded = missing.sumOf { it.maybeStranded }
                val m = e.mono()
                mode = when {
                    participants == 0 && stranded == 0 && conns.size < cfg.maxLinks -> DutyMode.LOW_POWER_ADVERTISE
                    // nobody of the outing is missing, but a member may be stranded on an old key, or every link slot is taken (a phone not
                    // linked yet cannot get in on its own and link rotation needs this phone to discover it): the slow cycle
                    participants == 0 -> DutyMode.ALONE
                    m - lastLinkDropMs < 90_000 -> DutyMode.DISCOVER_BURST
                    m - lastAnyLiveMs > 10 * 60_000L -> DutyMode.ALONE
                    else -> DutyMode.DISCOVER_DUTY
                }
            }
        }
        if (mode == DutyMode.IDLE) {
            if (flushing > 0) return // a leaving member's last frames are still on their way: stop the radios when they are out
            val sig = "idle"
            if (force || sig != advertSignature) { advertSignature = sig; for (tr in transports) { e.power.mode(tr.id, DutyMode.IDLE, e.now(), restart = false); teardown { tr.stop() } } }
            return
        }
        if (advertHint == null) advertHint = GroupHint(crypto.random(GroupHint.SIZE))
        val sig = "$mode:$advertHint:${hints.map { it.toString() }.sorted().joinToString(",")}"
        if (!force && sig == advertSignature) return
        advertSignature = sig
        for (tr in transports) { e.power.mode(tr.id, mode, t, restart = true); attempt { tr.start(LocalAdvert(advertHint, memberHint), hints, mode) } }
    }

    suspend fun onGroupsChanged() { if (!stopped) { dropLeftSessions(); refreshTransports() } }
    fun onKeysChanged(rt: GroupRuntime) {
        // fresh summaries so peers push what the new key lets us read
        for (c in conns.values) for (s in c.sessions.values) if (s.rt === rt && s.st == St.LIVE) s.sendSummary()
        scope.launch { e.lock.withLock { if (!stopped) refreshTransports() } }
    }

    fun onRosterChanged(rt: GroupRuntime) {
        for (c in conns.values.toList()) for (s in c.sessions.values.toList()) {
            if (s.rt !== rt) continue
            val p = s.peer ?: continue
            // not closed on the spot: the batch that carried the news is still being acknowledged (a leaver waits for that ack)
            if (rt.roster.members[p]?.state != MemberState.ACTIVE) s.pendingFail = "peer no longer a member"
        }
    }

    private fun linkedTo(rt: GroupRuntime, id: MemberId) = conns.values.any { c -> c.sessions.values.any { it.rt === rt && it.peer == id && it.st != St.CLOSED } }

    /** Members discovered while every slot was taken and unheard of for a while: candidates for the next freed slot (engine time seen). */
    private class Waiting(val rt: GroupRuntime, val tr: GroupTransport, val ev: TransportEvent.PeerFound, val seenMs: Long)
    private val waiting = HashMap<MemberId, Waiting>()
    private val WAITING_MS = 30_000L
    private var lastBlindRotateMs = -1_000_000_000L
    private val BLIND_ROTATE_MS = 10 * 60_000L

    /** An active member (of my outing, when I take part in one) neither linked nor heard of, directly or relayed, for [BLIND_ROTATE_MS]. */
    private fun missingLong(rt: GroupRuntime, m: Long): Boolean {
        val mine = rt.outings.values.filter { it.state == OutingState.ACTIVE && it.participating }
        return rt.roster.activeMembers().any { x ->
            x.id != e.me && !linkedTo(rt, x.id) && (mine.isEmpty() || mine.any { rt.participates(it, x.id) }) &&
                m - (rt.lastHeardMono[x.id] ?: Long.MIN_VALUE / 2) > BLIND_ROTATE_MS
        }
    }
    /** A slot freed by [rotateOut] for [id]: this phone dials it from [tick] and refuses other members' hellos into that slot until [untilMs]. */
    private class Reserved(val id: MemberId, val w: Waiting, val untilMs: Long)
    private var reserved: Reserved? = null
    private val RESERVE_MS = 20_000L

    /** Members whose link this phone closed to make room: neither side relinks for [GroupConfig.rotateHoldMs] (engine time). */
    private val rotatedOut = HashMap<MemberId, Long>()
    private var lastRotateMs = -1_000_000_000L

    /**
     * Nearby carries about 4 links per phone (LAN 12) and refuses more, and the engine dials at most [GroupConfig.maxLinks]. Five phones
     * that all link to each other fill every slot, so a sixth (a late joiner, a member back in range, a joiner at an open invite) could
     * never get in. When that happens this phone closes its oldest link (its peer stays reachable through the others of a full mesh), at
     * most once per [GroupConfig.rotateMinMs], and does not relink that peer for [GroupConfig.rotateHoldMs].
     */
    private fun rotateOut(reason: String): Boolean {
        val m = e.mono()
        if (m - lastRotateMs < cfg.rotateMinMs) return false
        val victim = conns.values.filter { it.join == null && it.joinInviter == null && !it.closed && it.sessions.values.any { s -> s.st == St.LIVE } }
            .minByOrNull { it.createdMs } ?: return false
        lastRotateMs = m
        for (s in victim.sessions.values) s.peer?.let { rotatedOut[it] = m + cfg.rotateHoldMs }
        e.linkLog.add("${e.now()} rotate: $reason"); if (e.linkLog.size > 50) e.linkLog.removeAt(0)
        closeConn(victim, reason)
        return true
    }

    private fun dropLeftSessions() {
        // flush: the frames already queued (my own "left the group" event, the last acks) still reach the peer
        for (c in conns.values.toList()) for (s in c.sessions.values.toList()) if (s.rt.left || !wantLinks(s.rt)) s.fail("not syncing this group", flush = true)
    }

    // ------------------------------------------------------------------------------------------------
    // discovery and connections
    // ------------------------------------------------------------------------------------------------

    private suspend fun onPeerFound(tr: GroupTransport, ev: TransportEvent.PeerFound) {
        val pk = "${tr.id}:${ev.peer.id}"
        val t = e.now()
        val m = e.mono() // dial timers (blocked, redial, dialing) run on engine time; the hint bucket stays on the wall clock
        if ((blocked[pk] ?: Long.MIN_VALUE) > m) return
        val b = kdf.bucket(t)
        val existing = conns.values.firstOrNull { it.tr === tr && it.peer.id == ev.peer.id && !it.closed }
        if (existing != null) {
            // Round 2: a join with somebody this phone is already linked to (it invites me into a second group) runs over that
            // connection: a transport keeps one connection per peer, so a second dial never came up and the join searched for ever.
            if (existing.join == null) joins.firstOrNull { !it.finished && !it.dialed && ev.hint in it.hints(b) }?.let { j ->
                j.dialed = true; j.peerKey = pk; existing.join = j; existing.joinSinceMs = m; j.conn = existing; j.onLinkUp()
            }
            return
        }
        // join attempts dial the inviter by its join hint
        for (j in joins) if (!j.finished && !j.dialed && ev.hint in j.hints(b)) { j.dialed = true; j.peerKey = pk; attempt { tr.connect(ev.peer) }; return }
        val ref = hintIndex[ev.hint] ?: return
        val gid = ref.group
        val rt = e.rts[gid] ?: return
        if (!wantLinks(rt)) return
        // The member hint is computed with the key of the advertised hint's generation (round 2): a member on an older key advertises
        // both under that key, and with the current key nobody was recognised, so link rotation never made room for it.
        // My own advertisement shows up in discovery on some transports.
        for (d in -1L..1L) if (memberHintFor(rt, e.me, b + d, ref.gen)?.contentEquals(ev.memberHint) == true) return
        val theirs = rt.roster.members.values.firstOrNull { m -> (-1L..1L).any { d -> memberHintFor(rt, m.id, b + d, ref.gen)?.contentEquals(ev.memberHint) == true } }
        if (theirs != null && (rotatedOut[theirs.id] ?: Long.MIN_VALUE) > m) return
        // Security #9 (group-orgs): an advert under an older control generation is dialled only for an active member that may be stranded
        // on it (not known to hold the current key). A removed member keeps the old key and advertises with it; dialling it sent a hello
        // sealed under that key, so it learnt who of the group was in range. It can still copy a stranded member's member hint (it can
        // compute it with the old key): then it learns that this phone is near, until the stranded member is back (2.7).
        val curGen = rt.currentGen(rt.id.hex)
        if (curGen != null && ref.gen < curGen) {
            if (theirs != null && (theirs.state != MemberState.ACTIVE || (rt.memberGen[theirs.id] ?: -1) >= curGen)) return
            // an old generation's advert without a member hint I can resolve (16.3: phones hide theirs on such a generation) is dialled only
            // while somebody of mine is missing: then this may be the other part of a group that rotated keys apart. A removed member can
            // bait exactly this dial by advertising (accepted, 2.7); a phone with nobody missing never answers it.
            if (theirs == null && missingMembers(rt).let { it.participants == 0 && it.maybeStranded == 0 }) return
        }
        if (conns.size >= cfg.maxLinks) {
            // A member nobody has heard of for a while is in range but every slot is taken: free one (see [rotateOut]).
            if (theirs != null && theirs.state == MemberState.ACTIVE && !linkedTo(rt, theirs.id) &&
                m - (rt.lastHeardMono[theirs.id] ?: Long.MIN_VALUE / 2) > cfg.unheardMs) {
                waiting[theirs.id] = Waiting(rt, tr, ev, m)
                // Round 2: the freed slot goes to the waiting member unheard of the longest, and this phone dials it at once (whoever
                // has the smaller id). It used to go to whichever phone dialled first, and the rotation was triggered by whichever was
                // discovered first: in a star around one phone at the cap the same two members waited for an hour while the others
                // took turns.
                val target = waiting.entries.filter { (id, w) -> m - w.seenMs <= WAITING_MS && w.rt === rt && !linkedTo(rt, id) && rt.roster.isActive(id) }
                    .minByOrNull { (id, _) -> rt.lastHeardMono[id] ?: Long.MIN_VALUE } ?: return
                if (!rotateOut("room for an unlinked member")) return
                waiting.remove(target.key)
                // the freed slot is kept for the target for a moment (the transport closes the old link asynchronously): see [tick]
                reserved = Reserved(target.key, target.value, m + RESERVE_MS)
            }
            return
        }
        // a slot freed for somebody else is not taken by this one
        reserved?.let { r -> if (r.id != theirs?.id && m <= r.untilMs && conns.size >= cfg.maxLinks - 1) return }
        if (m < (redial[pk] ?: Long.MIN_VALUE)) return
        if (theirs != null && theirs.id.hex < e.me.hex) {
            // the member with the smaller id dials; if nothing arrives, dial anyway after a delay
            val since = dialing.getOrPut(pk) { m }
            if (m - since < cfg.dialDelayMs) return
        }
        dialing.remove(pk)
        peerHints[pk] = ev.hint
        redial[pk] = m + cfg.redialMinMs
        attempt { tr.connect(ev.peer) }
    }

    private suspend fun onLinkUp(tr: GroupTransport, ev: TransportEvent.LinkUp) {
        val c = Conn(tr, ev.link, ev.peer, ev.incoming, e.mono())
        conns[keyOf(tr, ev.link)] = c
        e.power.linkUp(tr.id, e.now())
        c.sender = scope.launch {
            for (f in c.outbox) {
                // a frame the transport can never carry must not be retried by dropping and redialling the link forever
                if (f.size > tr.capabilities.maxFrameBytes) { e.linkLog.add("${e.now()} dropped oversized frame ${f.size}"); continue }
                val ok = try { tr.send(ev.link, f) } catch (ce: CancellationException) { throw ce } catch (_: Exception) { false }
                if (ok) e.power.tx(tr.id, f.size)
                if (!ok) { e.lock.withLock { closeConn(c, "send failed", notify = false) }; break }
            }
            // frames still in the air (or in the transport's own buffers) get a moment before the link goes
            if (c.flushClose) {
                kotlinx.coroutines.delay(LINGER_MS); teardown { tr.close(ev.link) }
                e.lock.withLock { flushing--; if (!stopped) refreshTransports() }
            }
        }
        val pk = "${tr.id}:${ev.peer.id}"
        redial.remove(pk)
        // a pending join attempt owns this link
        val j = joins.firstOrNull { it.peerKey == pk && !it.finished }
        if (j != null) { c.join = j; j.conn = c; j.onLinkUp(); return }
        if (!ev.incoming) {
            // use the tag the peer advertised for its group (it may still be on an older key generation), else my own current tag
            val advertised = peerHints.remove(pk)
            for (rt in e.rts.values) if (wantLinks(rt)) {
                val tag = advertised?.takeIf { hintIndex[it]?.group == rt.id } ?: ownHint(rt)
                tag?.let { c.openSession(rt, it, initiator = true) }
            }
        }
        if (conns.size > cfg.maxLinks) { /* accepted anyway; extra candidates are not dialled */ }
    }

    private suspend fun onFrame(tr: GroupTransport, ev: TransportEvent.Frame): PreparedBatch? {
        val c = conns[keyOf(tr, ev.link)] ?: return null
        val f = FrameCodec.decode(ev.bytes) ?: return null
        if (FrameType.isJoin(f.type)) { onJoinFrame(c, f); return null }
        var s = c.sessions[f.tag]
        if (s == null) {
            if (f.type != FrameType.HELLO) return null
            val gid = hintIndex[f.tag]?.group ?: return null
            val rt = e.rts[gid] ?: return null
            if (!wantLinks(rt)) return null
            s = c.openSession(rt, f.tag, initiator = false)
        }
        return s.onFrame(f)
    }

    /** [flush]: let the sender drain what is queued, then close the transport link (never for a dead or hostile peer). */
    fun closeConn(c: Conn, reason: String, notify: Boolean = true, flush: Boolean = false) {
        if (c.closed) return
        c.closed = true
        e.power.linkDown(c.tr.id, e.now())
        val key = keyOf(c.tr, c.link)
        conns.remove(key)
        val hadLive = c.sessions.values.any { it.st == St.LIVE }
        for (s in c.sessions.values) { if (s.st == St.LIVE) s.peer?.let { directDrop[it] = e.mono() }; s.st = St.CLOSED; e.blobs.sessionClosed(s) }
        c.outbox.close()
        if (flush && notify && c.sender?.isActive == true) { c.flushClose = true; flushing++ } else c.sender?.cancel()
        if (hadLive) lastLinkDropMs = e.mono()
        c.join?.onLinkDown()
        c.joinInviter?.onLinkDown()
        if (!c.flushClose) scope.launch { if (notify) teardown { c.tr.close(c.link) } }
        val pk = "${c.tr.id}:${c.peer.id}"
        redial[pk] = e.mono() + cfg.redialMinMs
        scope.launch { e.lock.withLock { if (!stopped) { e.refreshState(); refreshTransports() } } }
    }

    // ------------------------------------------------------------------------------------------------
    // tick
    // ------------------------------------------------------------------------------------------------

    suspend fun tick(t: Long) {
        // link timers run on engine time: a phone clock set back or ahead must not silence or kill the links
        val m = e.mono()
        if (conns.values.any { c -> c.sessions.values.any { it.st == St.LIVE } } || lastAnyLiveMs == 0L) lastAnyLiveMs = m
        for (c in conns.values.toList()) {
            // engine time (round 2): on the wall clock a phone clock set back kept a connection that never said hello (and its link slot) for hours
            if (c.join == null && c.joinInviter == null && c.sessions.isEmpty() && m - c.createdMs > cfg.handshakeTimeoutMs) { closeConn(c, "no common group"); continue }
            for (s in c.sessions.values.toList()) s.tick(m)
            // a joiner waiting for the inviter's tap keeps its link (and so its confirmation code) for the whole approval window: the
            // invite's own expiry and JoinImpl.tick bound it; only a handshake that stalls before the request times out here
            val j = c.join
            if (j != null && j.state.value !is JoinState.WaitingForApproval && m - (c.joinSinceMs ?: c.createdMs) > cfg.joinHandshakeTimeoutMs * 2) closeConn(c, "join timeout")
        }
        // pairing timers on engine time (group-orgs; round-2 protocol cross-area 5): a clock set back kept an invitation open, a clock
        // set forward failed a join at once
        for (i in invites.toList()) i.tick(m)
        for (j in joins.toList()) j.tick(m)
        invites.removeAll { it.done && it.closed }
        joins.removeAll { it.finished && it.closed }
        redial.entries.removeAll { it.value < m - cfg.redialMaxMs }
        rotatedOut.entries.removeAll { it.value < m }
        waiting.entries.removeAll { m - it.value.seenMs > WAITING_MS }
        reserved?.let { r ->
            if (m > r.untilMs || linkedTo(r.w.rt, r.id) || r.w.rt.left) reserved = null
            else if (conns.size < cfg.maxLinks && conns.values.none { it.tr === r.w.tr && it.peer.id == r.w.ev.peer.id }) {
                val tpk = "${r.w.tr.id}:${r.w.ev.peer.id}"
                if (m >= (redial[tpk] ?: Long.MIN_VALUE)) {
                    dialing.remove(tpk); peerHints[tpk] = r.w.ev.hint; redial[tpk] = m + cfg.redialMinMs
                    attempt { r.w.tr.connect(r.w.ev.peer) }
                }
            }
        }
        blocked.entries.removeAll { it.value < m }
        dialing.entries.removeAll { m - it.value > cfg.redialMaxMs }
        // an open invite (the joiner dials in) or a running join (it dials out) needs a free slot
        if (conns.size >= cfg.maxLinks && (invites.any { !it.done && !it.closed } || joins.any { !it.finished && it.conn == null })) rotateOut("room for a join")
        // Round 2: a member missing for long while every slot is taken may be one this phone cannot even discover: after rekeys made
        // while it was away from everyone it advertises a newer key's hint (unknown here), and only it can dial. It sees this phone (it
        // accepts every older hint), so a slot is freed now and then; seen in the simulator as an organizer cut off for good from a
        // full mesh of five that had missed its rekeys.
        if (conns.size >= cfg.maxLinks && m - lastBlindRotateMs >= BLIND_ROTATE_MS && e.rts.values.any { wantLinks(it) && missingLong(it, m) } &&
            rotateOut("room for a member missing for long")) lastBlindRotateMs = m
        refreshTransports()
    }

    /** Diagnostics for tests: per live session, what this phone would still offer the peer (missing in its view of the peer's log). */
    fun offerDiagnostics(): List<String> = conns.values.flatMap { c -> c.sessions.values.filter { it.st == St.LIVE }.map { it.offerDiagnostics() } }

    /** For adversarial tests: sends an encrypted frame of [type] on the live session of [group] with [peer]; false when there is none. */
    fun sendForTest(group: GroupId, peer: MemberId, type: Int, body: ByteArray): Boolean {
        val s = conns.values.flatMap { it.sessions.values }.firstOrNull { it.rt.id == group && it.peer == peer && it.st == St.LIVE } ?: return false
        s.sendEncrypted(type, body); return true
    }

    /** For tests: streams held in the peers' version vectors of every session (bounded by the roster, not by what peers claim). */
    fun peerHaveStreamCount(): Int = conns.values.sumOf { c -> c.sessions.values.sumOf { it.peerHave.streams.size } }

    /** For tests: stored envelopes some live peer lacks in this phone's view of it (empty once every link has converged). */
    suspend fun unsentLive(): List<String> {
        val out = ArrayList<String>()
        for (c in conns.values) for (s in c.sessions.values) if (s.st == St.LIVE) out += s.unsentLive()
        return out
    }

    /**
     * Wall time of the last frame a live session received (summary, batch, ack, heartbeat): "last synced". It used to be the last
     * summary of a link that is still up, so it stood still between the 60 s summaries and vanished with the link (e2e #10).
     */
    private var lastSyncMs = 0L

    fun syncStatus(): SyncStatus {
        val links = ArrayList<LinkInfo>(); val members = ArrayList<MemberSync>()
        var queued = 0
        for (c in conns.values) for (s in c.sessions.values) {
            links += LinkInfo(c.link, c.tr.id, s.peer, s.rt.id, s.st.name)
            queued += s.queueSize()
        }
        val last = lastSyncMs.takeIf { it > 0 }
        // the group of the outing I take part in; outside an outing the group being synced (Group screen open), so the per-member
        // "linked / complete" also shows there (e2e #10: "Nobody in range" while linked through the control sync)
        val rt = e.rts.values.firstOrNull { rr -> rr.outings.values.any { it.state == OutingState.ACTIVE && it.participating } }
            ?: e.rts.values.firstOrNull { rr -> !rr.left && conns.values.any { c -> c.sessions.values.any { it.rt === rr && it.st == St.LIVE } } }
        if (rt != null) {
            for (m in rt.roster.activeMembers()) {
                if (m.id == e.me) continue
                val sess = conns.values.flatMap { it.sessions.values }.filter { it.rt === rt && it.peer == m.id && it.st == St.LIVE }
                val (miss, complete) = completeness(rt, sess)
                members += MemberSync(m.id, complete, miss, sess.isNotEmpty(), rt.lastHeard[m.id])
            }
        }
        return SyncStatus(links, members, queued, last)
    }

    /** Announced-compacted ranges of [st] that a `TrackSummary` of the stream's own writer covers (the only ones that count). */
    private fun knownEmpty(rt: GroupRuntime, st: StreamId): RangeSet {
        val announced = rt.knownEmpty[st] ?: return RangeSet.EMPTY
        var out = RangeSet.EMPTY
        for (s in rt.summaries[st].orEmpty()) {
            if (s.writer != st.member) continue
            for (r in announced.ranges) { val f = maxOf(r.first, s.fromSeq); val t = minOf(r.last, s.toSeq); if (f <= t) out = out.add(f, t) }
        }
        return out
    }

    /** Events the peers report for a member's streams that this phone lacks (skipped seqs excluded). */
    private fun completeness(rt: GroupRuntime, linked: List<Session>): Pair<Long, Boolean> {
        if (linked.isEmpty()) return 0L to false
        var missing = 0L
        for (s in linked) for (st in s.peerHave.streams) {
            if (st.scope !in rt.outings.keys.map { it.hex } && st.scope != rt.id.hex) continue
            // a writer this phone does not know (left or removed before it joined) can never be accepted: not "missing"
            if (st.member !in rt.roster.members) continue
            val mine = rt.vv.ranges(st); val skips = rt.skips[st] ?: RangeSet.EMPTY; val empty = knownEmpty(rt, st)
            for (r in s.peerHave.ranges(st).minus(mine)) for (q in RangeSet.of(r).minus(skips)) for (x in RangeSet.of(q).minus(empty)) missing += x.last - x.first + 1
        }
        return missing to (missing == 0L)
    }

    // ------------------------------------------------------------------------------------------------
    // relay, live push, presence
    // ------------------------------------------------------------------------------------------------

    fun relayApplied(rt: GroupRuntime, envs: List<Envelope>, from: Session?) {
        if (envs.isEmpty()) return
        for (c in conns.values) for (s in c.sessions.values) {
            if (s === from || s.rt !== rt || s.st != St.LIVE) continue
            // a peer that was just removed gets nothing more, except the news itself (summary or not): without it the removed phone
            // keeps showing itself as a member and never learns why nothing syncs any more (its link closes once the frame is flushed)
            if (s.pendingFail != null) { for (env in envs) if (env.type == EventType.REVOKE) s.sendLast(env); continue }
            if (!s.gotSummary) continue
            var any = false
            for (env in envs) if (s.wants(env)) { s.enqueue(env, live = true); any = true }
            if (any) s.pump()
        }
    }

    fun pushLive(rt: GroupRuntime, env: Envelope) = relayApplied(rt, listOf(env), null)

    /** A blob was requested or a new find arrived: sessions that are idle ask for it now. */
    fun pokeBlobs() {
        scope.launch { e.lock.withLock { if (!stopped) for (c in conns.values.toList()) for (s in c.sessions.values.toList()) s.maybeAskBlob() } }
    }

    /** True when a live link's peer has acknowledged (or reports having) [seq] of [stream]: used to know that my leave has been passed on. */
    fun peerHas(rt: GroupRuntime, stream: StreamId, seq: Long): Boolean =
        conns.values.any { c -> c.sessions.values.any { it.rt === rt && it.st == St.LIVE && it.peerHave.has(stream, seq) } }

    fun floodPresence(rt: GroupRuntime, bytes: ByteArray, ttl: Int, from: Any?) {
        for (c in conns.values) for (s in c.sessions.values) {
            if (s === from || s.rt !== rt || s.st != St.LIVE || s.pendingFail != null) continue
            s.sendEncrypted(FrameType.PRESENCE, byteArrayOf(ttl.toByte()) + bytes)
        }
    }

    // ------------------------------------------------------------------------------------------------
    // join
    // ------------------------------------------------------------------------------------------------

    fun beginInvite(group: GroupId): InviteSession {
        val rt = e.rts[group] ?: error("unknown group")
        check(!rt.left && rt.roster.members[e.me]?.state == MemberState.ACTIVE) { "not an active member" }
        val secret = crypto.random(16)
        val now = e.now()
        val payload = InvitePayload(group, e.me, crypto.identity().agreePub, secret, now + cfg.inviteTtlMs, InvitePayload.HINT_NEARBY or InvitePayload.HINT_LAN, rt.group.name, 0)
        val code = InviteCode.fromSecret(kdf, crypto, secret)
        val inv = InviteImpl(rt, payload, code)
        invites += inv
        scope.launch { e.lock.withLock { if (!stopped) refreshTransports() } }
        return inv
    }

    suspend fun joinFromQr(text: String): JoinSession {
        val p = InvitePayload.parse(text)
        val j = JoinImpl(secret = p?.secret, payload = p, code = null)
        if (p == null) { j.fail(JoinFailure.INVALID_CODE); return j }
        if (p.expiresAtMs + CLOCK_TOLERANCE_MS <= e.now()) { j.fail(JoinFailure.EXPIRED); return j } // the inviter enforces the real expiry on its own clock
        e.lock.withLock {
            if (e.rts[p.groupId]?.let { !it.left } == true) { j.fail(JoinFailure.ALREADY_MEMBER); return j }
            val prof = e.profile.value
            j.joiner = JoinJoiner(crypto, p, prof.name.ifBlank { "Me" }, prof.colourArgb).also { it.hlcSource = { e.hlcHighWater() } }
            joins += j
            refreshTransports()
        }
        return j
    }

    suspend fun joinFromCode(input: String): JoinSession {
        val code = InviteCode.normalize(input)
        val j = JoinImpl(secret = null, payload = null, code = code)
        if (code == null) { j.fail(JoinFailure.INVALID_CODE); return j }
        e.lock.withLock {
            val prof = e.profile.value
            j.joiner = JoinJoiner(crypto, code, prof.name.ifBlank { "Me" }, prof.colourArgb).also { it.hlcSource = { e.hlcHighWater() } }
            joins += j
            refreshTransports()
        }
        return j
    }

    private suspend fun onJoinFrame(c: Conn, f: Frame) {
        val j = c.join
        if (j != null) { j.onFrame(f); return }
        val inv = c.joinInviter ?: invites.firstOrNull { !it.done && f.tag in it.hints(kdf.bucket(e.now())) }?.also { c.joinInviter = it }
        inv?.onFrame(c, f)
    }

    // ================================================================================================
    // Connection
    // ================================================================================================

    inner class Conn(val tr: GroupTransport, val link: LinkId, val peer: PeerRef, val incoming: Boolean, val createdMs: Long) {
        val sessions = HashMap<GroupHint, Session>()
        val outbox = Channel<ByteArray>(Channel.UNLIMITED)
        /** Engine time a join started on this connection (it may be an older connection that also carries group sessions). */
        var joinSinceMs: Long? = null
        var sender: Job? = null
        var closed = false
        @Volatile var flushClose = false
        var join: JoinImpl? = null
        var joinInviter: InviteImpl? = null

        fun send(type: Int, tag: GroupHint, body: ByteArray) { outbox.trySend(FrameCodec.encode(type, tag, body)) }

        fun openSession(rt: GroupRuntime, tag: GroupHint, initiator: Boolean): Session {
            val s = Session(this, tag, rt, initiator)
            sessions[tag] = s
            if (initiator) s.sendHello()
            return s
        }
    }

    enum class St { HELLO, AUTH, LIVE, CLOSED }

    class PreparedBatch(val session: Session, val batch: Bodies.Batch)

    private class Inflight(val sentMs: Long, val items: List<Pair<StreamId, Long>>)

    /** One group over one connection: handshake, summaries, batches, presence. Every method runs under the engine lock. */
    inner class Session(val conn: Conn, val tag: GroupHint, val rt: GroupRuntime, val initiator: Boolean) {
        var st = St.HELLO
        private var nonceA: ByteArray? = null
        private var nonceB: ByteArray? = null
        var peer: MemberId? = null
        private var linkKey: ByteArray? = null
        private var sendKey: ByteArray? = null
        private var recvKey: ByteArray? = null
        private var sendCounter = 1L
        private val replay = ReplayWindow()
        private val helloKey: ByteArray? = hintIndex[tag]?.let { ref -> rt.key(rt.id.hex, ref.gen) }?.let { kdf.helloKey(it, tag) }
        private val createdMs = e.mono()
        private var lastRecvMs = e.mono()
        private var lastHeartbeatMs = -1_000_000_000L
        private var lastSummarySentMs = 0L
        var lastSummaryRecvMs = 0L
        private var foreignSinceSummary = 0
        val peerHave = VersionVector()
        private val peerGen = HashMap<String, Int>()
        var gotSummary = false
        private val sentPending = HashMap<StreamId, RangeSet>()
        /**
         * Envelopes the peer got in an acknowledged batch but neither applied nor rejected: it parked them, or its build cannot read
         * their version (a v2 phone drops v3 envelopes). Not offered again on this link until [refusedUntil] (engine time), with a
         * doubling back-off, so such a peer is not sent the same backlog on every summary for as long as the link lives.
         */
        private val refused = HashMap<StreamId, RangeSet>()
        private var refusedUntil = 0L
        private var refusedBackoff = cfg.refusedBackoffMs
        private val inflight = LinkedHashMap<Long, Inflight>()
        private var summaryRound = 0
        private var nextBatch = 1L
        private val queues = Array(6) { ArrayDeque<Envelope>() } // 0..2 control/finds/coverage, 3 live fixes, 4 backlog fixes, 5 rest
        private var lastBuildMs = 0L
        private var helloSent = false
        private var authSent = false
        private var earlyAuth: ByteArray? = null

        /** The peer left or was removed: no more data goes to it, the link closes after the ack of the batch that told us. */
        var pendingFail: String? = null

        fun failIfPending() { pendingFail?.let { fail(it, flush = true) } }

        fun queueSize() = queues.sumOf { it.size }

        /** One envelope outside the credit window, for a session that closes right after it (see [relayApplied]). */
        fun sendLast(env: Envelope) { sendEncrypted(FrameType.BATCH, Bodies.batch(nextBatch++, listOf(env))) }

        suspend fun unsentLive(): List<String> = rt.vv.missingFrom(peerHave).filter { (st, _) -> peerGen.containsKey(st.scope) }
            .flatMap { (st, r) -> e.store.envelopes(st, r.first, r.last, 10).filter { wants(it) || refused[it.stream]?.contains(it.seq) == true }
                .map { "${e.me.hex.take(4)}->${peer?.hex?.take(4)} ${st.scope.take(4)}/${st.member.hex.take(4)}#${it.seq} type=${it.type}" } }

        fun offerDiagnostics(): String {
            val miss = rt.vv.missingFrom(peerHave).filter { (st, _) -> peerGen.containsKey(st.scope) }
            return "${e.me.hex.take(4)}->${peer?.hex?.take(4)} missing=${miss.map { "${it.first.scope.take(4)}/${it.first.member.hex.take(4)}:${it.second}" }} " +
                "refused=${refused.map { "${it.key.scope.take(4)}/${it.key.member.hex.take(4)}:${it.value}" }} inflight=${inflight.size} queued=${queueSize()} peerGen=$peerGen"
        }

        // ---- sending ----
        fun sendRaw(type: Int, body: ByteArray) = conn.send(type, tag, body)

        /** v2: per-direction key, `u64 counter` in the clear (it is also the GCM nonce `u32 0 || counter`), so a replayed or reflected frame never opens. */
        fun sendEncrypted(type: Int, plain: ByteArray) {
            val k = sendKey ?: return
            val ctr = sendCounter++
            val head = ByteWriter(8).u64(ctr).toByteArray()
            sendRaw(type, head + crypto.seal(k, kdf.eventNonce(ctr), byteArrayOf(type.toByte()) + tag.bytes, plain))
        }

        /** `HELLO v2`: `[u8 2][nonce12][AES-GCM(helloKey, memberId, nonce16, optional endorsement)]`; the ids are only readable with the group's control key, not by whoever knows the advertised hint. */
        fun sendHello() {
            if (helloSent) return
            val hk = helloKey ?: run { fail("no key for hello"); return }
            helloSent = true
            val n = crypto.random(16)
            if (initiator) nonceA = n else nonceB = n
            val w = ByteWriter().raw(e.me.bytes()).raw(n)
            val end = rt.myEndorsement
            if (end == null) w.u8(0) else w.u8(1).bytes(end)
            val nonce = crypto.random(12)
            sendRaw(FrameType.HELLO, byteArrayOf(HELLO_VERSION.toByte()) + nonce + crypto.seal(hk, nonce, helloAad(), w.toByteArray()))
        }

        private fun helloAad() = byteArrayOf(FrameType.HELLO.toByte(), HELLO_VERSION.toByte()) + tag.bytes

        fun fail(reason: String, flush: Boolean = false) {
            if (st == St.CLOSED) return
            e.linkLog.add("${e.now()} ${peer?.hex?.take(4)} $reason"); if (e.linkLog.size > 50) e.linkLog.removeAt(0)
            if (st == St.LIVE) peer?.let { directDrop[it] = e.mono() }
            st = St.CLOSED
            e.blobs.sessionClosed(this)
            if (conn.sessions.values.all { it.st == St.CLOSED }) closeConn(conn, reason, flush = flush)
        }

        // ---- receiving ----
        /** Handles a frame; a `BATCH` is only decrypted and parsed here and handed back so its signatures can be checked outside the lock. */
        suspend fun onFrame(f: Frame): PreparedBatch? {
            lastRecvMs = e.mono()
            if (st == St.CLOSED) return null
            when (f.type) {
                FrameType.HELLO -> onHello(f.body)
                FrameType.AUTH -> onAuth(f.body)
                else -> {
                    val k = recvKey ?: return null
                    if (st != St.LIVE || f.body.size < 8 + 16) return null
                    val ctr = ByteReader(f.body).u64()
                    if (!replay.fresh(ctr)) return null // a duplicate or a frame older than the window: dropped silently
                    val plain = crypto.open(k, kdf.eventNonce(ctr), byteArrayOf(f.type.toByte()) + tag.bytes, f.body.copyOfRange(8, f.body.size)) ?: run { fail("bad frame"); return null }
                    replay.accept(ctr)
                    lastSyncMs = e.now()
                    if (f.type == FrameType.BATCH) { val b = Bodies.readBatch(plain) ?: return null; return PreparedBatch(this, b) }
                    handleEncrypted(f.type, plain)
                }
            }
            return null
        }

        private suspend fun onHello(body: ByteArray) {
            if (st != St.HELLO) return
            val r: ByteReader; val id: MemberId; val n: ByteArray; val end: ByteArray?
            try {
                if (body.isEmpty() || body[0].toInt() != HELLO_VERSION) { fail("protocol version"); return }
                val hk = helloKey ?: run { fail("no key for hello"); return }
                if (body.size < 1 + 12 + 16) { fail("bad hello"); return }
                val plain = crypto.open(hk, body.copyOfRange(1, 13), helloAad(), body.copyOfRange(13, body.size)) ?: run { fail("bad hello"); return }
                r = ByteReader(plain)
                id = MemberId.of(r.raw(16)); n = r.raw(16)
                end = if (r.u8() == 1) r.bytes(Limits.MAX_ENVELOPE_BYTES) else null
                if (!r.atEnd) { fail("bad hello"); return }
            } catch (ex: Exception) { fail("bad hello"); return }
            if (id == e.me) { fail("reflected"); return }
            if (initiator) { if (nonceB != null) return; nonceB = n } else { if (nonceA != null) return; nonceA = n }
            peer = id
            // a member endorsed a moment ago may not have gossiped yet: the endorsement it carries proves it
            // (only an endorsement: before authentication this slot must not feed arbitrary envelopes into the engine)
            // Round 2: also for a member this phone has as gone: a member who left and was invited back proves the re-admission the same
            // way (its inviter may be out of range, or may have lost the event); without it every phone that has only its leave
            // refuses it for good. The endorsement counts only under the roster rules (a revoked member stays out).
            if (rt.roster.members[id]?.state.let { it == null || it == MemberState.LEFT } && end != null && EnvelopeCodec.parse(end)?.type == EventType.ENDORSE) { e.ingest(end); e.afterChange(rt) }
            val m = rt.roster.members[id]
            if (m == null || m.state != MemberState.ACTIVE) { markBlocked(); fail("unknown or inactive peer"); return }
            if ((rotatedOut[id] ?: Long.MIN_VALUE) > e.mono()) { fail("rotated out"); return }
            // the slot this connection took was freed for a member waiting longer (see [rotateOut]); it will get its turn
            reserved?.let { r -> if (r.id != id && e.mono() <= r.untilMs && conns.size >= cfg.maxLinks) { fail("slot reserved"); return } }
            // The responder answers (its member id, its endorsement) only to an active member: a removed member still holds the previous
            // control key (hellos of two generations are accepted) and must not be able to probe who of the group is in range.
            if (!initiator) sendHello()
            st = St.AUTH
            sendAuth(m)
            earlyAuth?.let { earlyAuth = null; onAuth(it) }
        }

        private fun sendAuth(m: Member) {
            if (authSent) return
            authSent = true
            val aId = if (initiator) e.me else m.id; val bId = if (initiator) m.id else e.me
            val sig = crypto.sign(kdf.linkAuthSigned(rt.id, nonceA!!, nonceB!!, aId, bId))
            sendRaw(FrameType.AUTH, sig)
        }

        private suspend fun onAuth(sig: ByteArray) {
            if (st == St.HELLO) { earlyAuth = sig; return }
            if (st != St.AUTH) return
            val id = peer ?: return
            val m = rt.roster.members[id] ?: return
            val aId = if (initiator) e.me else id; val bId = if (initiator) id else e.me
            if (!crypto.verify(m.signPub, kdf.linkAuthSigned(rt.id, nonceA!!, nonceB!!, aId, bId), sig)) { markBlocked(); fail("bad signature"); return }
            val lk = kdf.linkKey(crypto.agree(m.agreePub), nonceA!!, nonceB!!, rt.id)
            linkKey = lk; sendKey = kdf.linkDirKey(lk, initiator); recvKey = kdf.linkDirKey(lk, !initiator)
            if (duplicateLink(id)) { fail("duplicate link to the same member"); return }
            st = St.LIVE
            rt.lastHeard[id] = e.now(); rt.lastHeardMono[id] = e.mono()
            sendSummary()
            e.refreshState()
        }

        /** The same member can show up over two transports: keep the link whose dialer has the smaller id (both ends agree). */
        private fun duplicateLink(id: MemberId): Boolean {
            val mineKey = (if (initiator) e.me.hex else id.hex) to conn.tr.id.ordinal
            // closing a session removes its connection from [conns]: iterate copies
            for (c in conns.values.toList()) for (o in c.sessions.values.toList()) {
                if (o === this || o.rt !== rt || o.peer != id || o.st != St.LIVE) continue
                val otherKey = (if (o.initiator) e.me.hex else id.hex) to o.conn.tr.id.ordinal
                // equal keys (same dialer, same transport) is a redial after a half-open drop: the fresh link wins, the stale one is closed
                if (compareValuesBy(mineKey, otherKey, { it.first }, { it.second }) > 0) return true
                o.fail("duplicate link to the same member")
            }
            return false
        }

        private fun markBlocked() { blocked["${conn.tr.id}:${conn.peer.id}"] = e.mono() + 30_000 }

        // ---- encrypted frames ----
        private suspend fun handleEncrypted(type: Int, body: ByteArray) {
            if (pendingFail != null && type != FrameType.ACK) return
            when (type) {
                FrameType.SUMMARY -> onSummary(body)
                FrameType.ACK -> onAck(body)
                FrameType.PRESENCE -> if (body.isNotEmpty()) e.onPresenceFrame(rt, body.copyOfRange(1, body.size), body[0].toInt() and 0xFF, this)
                FrameType.HEARTBEAT -> try { val sent = ByteReader(body).u64(); sendEncrypted(FrameType.HEARTBEAT_REPLY, ByteWriter().u64(sent).u64(e.now()).toByteArray()) } catch (_: WireException) {}
                FrameType.HEARTBEAT_REPLY -> onHeartbeatReply(body)
                FrameType.COMPACTED -> onCompacted(body)
                FrameType.BLOB_REQUEST -> onBlobRequest(body)
                FrameType.BLOB_CHUNK -> onBlobChunk(body)
                FrameType.BYE -> fail("peer closed")
            }
        }

        private fun onHeartbeatReply(body: ByteArray) {
            try {
                val r = ByteReader(body); val sent = r.u64(); val peerNow = r.u64()
                val rtt = e.now() - sent
                if (rtt < 0 || rtt > 60_000) return
                val p = peer ?: return
                val dq = rt.clockSamples.getOrPut(p) { ArrayDeque() }
                dq.addLast(peerNow - (sent + rtt / 2)); while (dq.size > 9) dq.removeFirst()
            } catch (_: WireException) {}
        }

        fun sendSummary() {
            if (st != St.LIVE || pendingFail != null) return
            val scopes = ArrayList<ScopeSummary>()
            // control + the running outings + the newest others: an old group has hundreds of outings and a summary must stay small.
            // group-orgs (16.5): half of the slots rotate over the older outings, so a member given more than 47 (history sharing) gets
            // all of them over time; a scope once listed stays known to the peer for the whole link.
            val sorted = rt.outings.values.sortedWith(compareByDescending<Outing> { it.state == OutingState.ACTIVE }.thenByDescending { it.startMs }.thenBy { it.id.hex })
            val slots = Limits.MAX_SUMMARY_SCOPES - 1
            val outs = if (sorted.size <= slots) sorted.map { it.id.hex } else {
                val fixed = sorted.take(slots / 2); val rest = sorted.drop(slots / 2)
                val start = ((summaryRound++ * (slots - fixed.size)) % rest.size)
                (fixed + List(slots - fixed.size) { rest[(start + it) % rest.size] }).map { it.id.hex }.distinct()
            }
            for (sc in listOf(rt.id.hex) + outs) {
                val gen = rt.currentGen(sc) ?: continue
                // members first: a reader takes at most [Bodies.MAX_SUMMARY_STREAMS] streams per scope (a long-lived group can have more writers)
                val streams = rt.vv.streams.filter { it.scope == sc }
                    .sortedWith(compareBy({ rt.roster.members[it.member]?.state != MemberState.ACTIVE }, { it.member !in rt.roster.members }, { it.member.hex }))
                    .take(Bodies.MAX_SUMMARY_STREAMS).map { StreamSummary(it.member, rt.vv.ranges(it), 0L) }
                scopes += ScopeSummary(sc, gen, streams)
            }
            lastSummarySentMs = e.mono(); foreignSinceSummary = 0
            // a summary larger than a frame would be dropped by the transport and stop all sync: the newest scopes that fit go
            sendEncrypted(FrameType.SUMMARY, Bodies.summary(Bodies.fitSummary(scopes, cfg.batchBytes)))
        }

        private suspend fun onSummary(body: ByteArray) {
            val list = Bodies.readSummary(body) ?: return
            lastSummaryRecvMs = e.now()
            val mine = rt.scopes().toSet()
            for (s in list) {
                if (s.scope !in mine) continue
                peerGen[s.scope] = s.gen
                if (s.scope == rt.id.hex) peer?.let { p -> rt.memberGen.merge(p, s.gen) { a, b -> maxOf(a, b) } }
                for (st in s.streams) {
                    // a stream of somebody not on the roster can never be sent or accepted here; keeping it would let a peer grow this
                    // session's memory with every summary (round 2)
                    if (st.member !in rt.roster.members) continue
                    val sid = StreamId(s.scope, st.member)
                    for (r in st.ranges.ranges) peerHave.addRange(sid, r.first, r.last)
                    if (st.member == e.me && !st.ranges.isEmpty) e.bumpSeqFloor(rt, sid, st.ranges.max)
                }
            }
            gotSummary = true
            rebuildQueue()
            pump()
            e.refreshState()
        }

        // ---- anti-entropy ----
        fun wants(env: Envelope): Boolean {
            if (!peerGen.containsKey(env.scope)) return false
            if (peerHave.has(env.stream, env.seq)) return false
            if (sentPending[env.stream]?.contains(env.seq) == true) return false
            if (refused[env.stream]?.contains(env.seq) == true) return false
            if (env.kind == EnvelopeCodec.KIND_EVENT && env.gen > (peerGen[env.scope] ?: -1)) return false
            return true
        }

        fun enqueue(env: Envelope, live: Boolean) {
            val idx = when (val p = EventType.priority(env.type)) { 0, 1, 2 -> p; 3 -> if (live) 3 else 4; else -> 5 }
            queues[idx].addLast(env)
        }

        /** True when the last rebuild stopped at [GroupConfig.queueBudget]: the next one runs as soon as the queue has drained. */
        private var truncated = false

        private suspend fun rebuildQueue() {
            lastBuildMs = e.mono(); truncated = false
            for (q in queues) q.clear()
            val missing = rt.vv.missingFrom(peerHave).filter { (s, _) -> peerGen.containsKey(s.scope) }
            if (missing.isEmpty()) return
            val wanted = HashMap<StreamId, RangeSet>()
            for ((s, r) in missing) wanted[s] = (wanted[s] ?: RangeSet.EMPTY).add(r.first, r.last)
            val seen = HashMap<StreamId, HashSet<Long>>()
            // Only a backlog bigger than the budget can starve anything; a small difference is served by the single ordered pass below.
            val twoPass = missing.sumOf { it.second.last - it.second.first + 1 } > cfg.queueBudget
            // 1. control, alarms, finds, coverage and plans first and outside the budget (they are capped per member): a
            //    long backlog of positions of an earlier stream must never delay them.
            if (twoPass) for (scope in missing.map { it.first.scope }.distinct()) {
                for (env in e.store.envelopesByType(scope, EventType.HIGH_PRIORITY_TYPES)) {
                    if (wanted[env.stream]?.contains(env.seq) != true) continue
                    seen.getOrPut(env.stream) { HashSet() } += env.seq
                    if (wants(env)) enqueue(env, live = false)
                }
            }
            // 2. positions and the rest, newest first, up to the budget
            val backlogFix = ArrayList<Envelope>()
            var budget = cfg.queueBudget
            for ((stream, range) in missing) {
                var from = range.first
                val done = seen.getOrPut(stream) { HashSet() }
                while (from <= range.last) {
                    if (budget <= 0) { truncated = true; break }
                    val page = e.store.envelopes(stream, from, range.last, 500)
                    if (page.isEmpty()) break
                    for (env in page) {
                        if (!done.add(env.seq)) continue
                        if (wants(env)) { budget--; if (EventType.priority(env.type) == 3) backlogFix += env else enqueue(env, live = false) }
                    }
                    from = page.last().seq + 1
                }
                // seqs the vector counts but that have no live row were compacted: tell the peer (it checks a summary covers them)
                val compactedBelow = e.store.compactedBelow(stream)
                if (compactedBelow > 0 && budget > 0) {
                    var runStart = -1L
                    for (q in range.first..minOf(range.last, compactedBelow) + 1) {
                        val gap = q <= minOf(range.last, compactedBelow) && q !in done
                        if (gap && runStart < 0) runStart = q
                        if (!gap && runStart >= 0) { sendCompacted(stream, runStart, q - 1); runStart = -1 }
                    }
                }
            }
            backlogFix.sortByDescending { it.hlcMs }
            for (env in backlogFix) queues[4].addLast(env)
        }

        fun pump() {
            if (st != St.LIVE || pendingFail != null) return
            val t = e.mono()
            while (inflight.size < cfg.window) {
                val items = ArrayList<Envelope>(); var bytes = 0
                outer@ for (q in queues) {
                    while (q.isNotEmpty()) {
                        val env = q.first()
                        if (peerHave.has(env.stream, env.seq) || sentPending[env.stream]?.contains(env.seq) == true) { q.removeFirst(); continue }
                        if (items.isNotEmpty() && bytes + env.bytes.size > cfg.batchBytes) break@outer
                        q.removeFirst(); items += env; bytes += env.bytes.size
                        if (bytes >= cfg.batchBytes) break@outer
                    }
                }
                if (items.isEmpty()) break
                val id = nextBatch++
                inflight[id] = Inflight(t, items.map { it.stream to it.seq })
                for (env in items) sentPending[env.stream] = (sentPending[env.stream] ?: RangeSet.EMPTY).add(env.seq)
                e.power.eventsOut.addAndGet(items.size.toLong())
                sendEncrypted(FrameType.BATCH, Bodies.batch(id, items))
            }
        }

        private fun unpend(items: List<Pair<StreamId, Long>>) {
            for ((s, q) in items) { val cur = sentPending[s] ?: continue; var r = RangeSet.EMPTY; for (x in cur.minus(RangeSet.of(q..q))) r = r.add(x.first, x.last); sentPending[s] = r }
        }

        /** One envelope of a batch (under the lock); [verifiedPub] is the key it was already verified against, outside the lock. */
        suspend fun ingestOne(bytes: ByteArray, verifiedPub: ByteArray?, applied: MutableList<Envelope>, ackEntries: MutableList<AckEntry>) {
            val r = e.ingest(bytes, verifiedPub)
            val env = r.env ?: return
            if (r.kind == GroupEngine.Ing.PARKED || r.kind == GroupEngine.Ing.DROPPED) return
            peerHave.add(env.stream, env.seq)
            when (r.kind) {
                GroupEngine.Ing.APPLIED -> { applied += env; ackEntries += AckEntry(env.stream, env.seq, env.seq, false) }
                GroupEngine.Ing.DUPLICATE -> ackEntries += AckEntry(env.stream, env.seq, env.seq, false)
                else -> ackEntries += AckEntry(env.stream, env.seq, env.seq, true)
            }
        }

        suspend fun finishBatch(batchId: Long, applied: List<Envelope>, ackEntries: List<AckEntry>) {
            foreignSinceSummary += applied.size
            if (st != St.CLOSED) sendEncrypted(FrameType.ACK, Bodies.ack(batchId, mergeAck(ackEntries)))
            e.afterChange(rt)
            if (st != St.CLOSED) relayApplied(rt, applied, this)
            if (st == St.LIVE && foreignSinceSummary >= cfg.summaryAfterForeign) sendSummary()
            failIfPending()
        }

        private fun mergeAck(entries: List<AckEntry>): List<AckEntry> {
            val out = ArrayList<AckEntry>()
            for (x in entries.sortedWith(compareBy({ it.stream.scope }, { it.stream.member.hex }, { it.rejected }, { it.from }))) {
                val last = out.lastOrNull()
                if (last != null && last.stream == x.stream && last.rejected == x.rejected && last.to + 1 == x.from) out[out.size - 1] = AckEntry(x.stream, last.from, x.to, x.rejected)
                else out += x
            }
            return out
        }

        private fun onAck(body: ByteArray) {
            val a = Bodies.readAck(body) ?: return
            val sent = inflight.remove(a.id)
            for (en in a.entries) if (en.stream.member in rt.roster.members && (en.stream.scope == rt.id.hex || rt.outings.keys.any { it.hex == en.stream.scope })) peerHave.addRange(en.stream, en.from, en.to)
            if (sent != null) {
                unpend(sent.items)
                var any = false
                for ((s, q) in sent.items) if (!peerHave.has(s, q)) { refused[s] = (refused[s] ?: RangeSet.EMPTY).add(q); any = true }
                val now = e.mono()
                if (any && refusedUntil <= now) { refusedUntil = now + refusedBackoff; refusedBackoff = minOf(refusedBackoff * 2, cfg.refusedMaxBackoffMs) }
                else if (!any && refused.isEmpty()) refusedBackoff = cfg.refusedBackoffMs // the peer takes everything again: start short next time
            }
            pump()
        }

        /**
         * A peer holds [from, to] of a stream only as compacted rows. Security C1: this used to enter the vector, so any member could
         * announce another member's range "compacted" (a summary spans that writer's finds and alarms too) and this phone would never
         * accept those events again. The marker is now only a known-empty note for the sync status, and only where a summary of the
         * stream's own writer covers it; a peer that holds the real envelopes still sends them and they are applied.
         */
        private fun onCompacted(body: ByteArray) {
            val (stream, from, to) = Bodies.readCompacted(body) ?: return
            if (from < 1 || to < from) return
            if (stream.scope == rt.id.hex || rt.outings.keys.none { it.hex == stream.scope } || stream.member !in rt.roster.members) return
            // kept even before the covering summary arrives (the marker can overtake it); only the parts a summary of the stream's own
            // writer covers ever count (see [knownEmpty]); a peer sending ever more disjoint ranges is ignored beyond a bound
            val cur = rt.knownEmpty[stream] ?: RangeSet.EMPTY
            if (cur.ranges.size < 256) rt.knownEmpty[stream] = cur.add(from, to)
        }

        /** Compaction markers already sent on this link: the receiver keeps them (in memory), so each goes once per link. */
        private val compactedSent = HashMap<StreamId, RangeSet>()

        private fun sendCompacted(stream: StreamId, from: Long, to: Long) {
            val sent = compactedSent[stream] ?: RangeSet.EMPTY
            for (r in RangeSet.of(from..to).minus(sent)) sendEncrypted(FrameType.COMPACTED, Bodies.compacted(stream, r.first, r.last))
            compactedSent[stream] = sent.add(from, to)
        }

        suspend fun tick(t: Long) {
            if (st == St.CLOSED) return
            if (pendingFail != null) { failIfPending(); return }
            if (st != St.LIVE) { if (t - createdMs > cfg.handshakeTimeoutMs) fail("handshake timeout"); return }
            if (t - lastRecvMs > cfg.heartbeatMs * cfg.missedHeartbeats) { fail("heartbeat lost"); return }
            // the body carries wall time: the peer's reply is a clock-offset sample (4.8)
            if (t - lastHeartbeatMs >= cfg.heartbeatMs) { lastHeartbeatMs = t; sendEncrypted(FrameType.HEARTBEAT, ByteWriter().u64(e.now()).toByteArray()) }
            if (t - lastSummarySentMs >= cfg.summaryIntervalMs) sendSummary()
            // batches that were never acknowledged are offered again by the next summary
            val it = inflight.entries.iterator()
            while (it.hasNext()) {
                val inf = it.next().value
                if (t - inf.sentMs > cfg.batchTimeoutMs) { unpend(inf.items); it.remove() }
            }
            if (refused.isNotEmpty() && t >= refusedUntil) refused.clear() // one more offer of what the peer refused
            if (queueSize() == 0 && inflight.isEmpty() && gotSummary && (truncated || t - lastBuildMs > cfg.summaryIntervalMs)) { rebuildQueue() }
            pump()
            if (blobAsk != null && t - blobAskMs > BLOB_TIMEOUT_MS) { e.blobs.sessionClosed(this); blobAsk = null }
            maybeAskBlob()
        }

        // ---- photo blobs (lowest priority: only asked for when nothing else is queued) ----
        private var blobAsk: Pair<String, Long>? = null
        private var blobAskMs = 0L

        val unmetered: Boolean get() = conn.tr.capabilities.bandwidthClass == BandwidthClass.HIGH

        suspend fun maybeAskBlob() {
            if (st != St.LIVE || pendingFail != null || !gotSummary || blobAsk != null || queueSize() != 0 || inflight.isNotEmpty()) return
            val n = e.blobs.next(rt, this, unmetered) ?: return
            askBlob(n)
        }

        private fun askBlob(n: Pair<String, Long>) {
            blobAsk = n; blobAskMs = e.mono()
            sendEncrypted(FrameType.BLOB_REQUEST, Bodies.blobRequest(n.first, n.second))
        }

        private suspend fun onBlobRequest(body: ByteArray) {
            val r = Bodies.readBlobRequest(body) ?: return
            // served only for outings the requester listed (it holds their key, 16.5); a request that overtook the requester's summary
            // gets no answer and is asked again after the requester's timeout
            if (!gotSummary) return
            sendEncrypted(FrameType.BLOB_CHUNK, e.blobs.serve(rt, r.blobId, r.offset, peerGen.keys))
        }

        private suspend fun onBlobChunk(body: ByteArray) {
            val c = Bodies.readBlobChunk(body) ?: return
            val asked = blobAsk
            if (asked == null || asked.first != c.blobId) return
            blobAsk = null
            val next = e.blobs.onChunk(rt, this, c)
            if (next != null) askBlob(next) else maybeAskBlob()
            e.refreshState()
        }
    }

    // ================================================================================================
    // Join sessions
    // ================================================================================================

    inner class InviteImpl(val rt: GroupRuntime, private val pl: InvitePayload, override val code: String) : InviteSession {
        private val _state = MutableStateFlow<InviteState>(InviteState.Waiting)
        override val state: StateFlow<InviteState> get() = _state.asStateFlow()
        override val payload: String get() = pl.encode()
        override val expiresAtMs: Long get() = pl.expiresAtMs
        /** Expiry on engine time ([GroupEngine.mono]); the QR's wall-clock expiry is only for the joiner. */
        val inviter = JoinInviter(crypto, rt.id, pl.secret, code, { e.mono() }, e.mono() + cfg.inviteTtlMs)
        var done = false; var closed = false
        private var conn: Conn? = null
        private var request: JoinRequestInfo? = null
        private var startedMs = 0L
        /** The tag the joiner's frames carry (answers go out with it). */
        private var joinTag: GroupHint? = null
        /** The Welcome went out with this endorsement, not yet stored: it is published when the joiner acknowledges (group-orgs). */
        private var pendingEndorse: Envelope? = null
        private var pendingHistoryFrom = Long.MAX_VALUE
        private var welcomeSentMs = 0L

        fun hints(bucket: Long): Set<GroupHint> = (-1L..1L).map { kdf.joinHint(InviteCode.password(code), bucket + it) }.toSet()
        fun currentHint(bucket: Long): GroupHint = kdf.joinHint(InviteCode.password(code), bucket)

        private fun isRemoved(id: MemberId) = rt.roster.members[id]?.state == MemberState.REVOKED || rt.roster.cutoffs.containsKey(id)

        suspend fun onFrame(c: Conn, f: Frame) {
            if (closed || done) return
            if (conn != null && conn !== c) return // one handshake at a time
            if (conn == null && f.type != FrameType.JOIN_HELLO) return
            if (conn == null) { conn = c; startedMs = e.mono() }
            joinTag = f.tag
            if (f.type == FrameType.JOIN_ACK && e.dropJoinAcksForTest) return
            if (e.rts.values.firstOrNull { it === rt }?.roster?.activeMembers()?.size?.let { it >= Limits.MAX_GROUP_MEMBERS } == true) {
                c.send(FrameType.JOIN_ERROR, f.tag, byteArrayOf(JoinInviter.ERR_FULL)); return
            }
            val step = inviter.onFrame(f.type, f.body)
            for (o in step.out) c.send(o.type, f.tag, o.body)
            if (step.pakeFailure && inviter.voided) onTypedCodeVoided()
            if (step.request != null && isRemoved(step.request.memberId)) {
                // e2e #5: removal is final for that identity (2.4, "revocations win"). Refused before anyone is asked to approve, so no
                // inviter (organizer or not) can hand a removed member the current key, and no endorsement nobody honours is written.
                c.send(FrameType.JOIN_ERROR, f.tag, byteArrayOf(JoinInviter.ERR_REMOVED)); inviter.reset(); conn = null
                e.linkLog.add("${e.now()} join refused: removed member ${step.request.memberId.hex.take(4)}"); if (e.linkLog.size > 50) e.linkLog.removeAt(0)
                return
            }
            if (step.request != null) { request = step.request; _notCompleted.value = null; _state.value = InviteState.Request(step.request.name, step.request.colourArgb, step.request.confirmationCode) }
            if (step.acked) { onAcked(); return }
            if (step.finished) { conn = null; if (!done) _state.value = InviteState.Waiting }
            // Round 2: a hello the inviter ignored (bad MAC, junk) started no handshake, so it must not hold the invite either: a stranger
            // who copied the advertised join hint could otherwise keep the real joiner out with one junk frame per handshake timeout (2.3 a).
            else if (!inviter.busy) conn = null
        }

        /** [t] is engine time. */
        suspend fun tick(t: Long) {
            if (done) return
            if (pendingEndorse != null) {
                // the Welcome's acknowledgement did not come: nothing was stored, the seq the endorsement took is declared empty
                if (t - welcomeSentMs > cfg.welcomeAckTimeoutMs || conn?.closed != false) abortWelcome("no acknowledgement")
                return
            }
            if (inviter.expired) {
                // e2e E2E-4: a joiner waiting for the tap is told at once (it used to wait for minutes and then say "not found")
                val c = conn; val tag = joinTag
                if (c != null && tag != null && !c.closed) { c.send(FrameType.JOIN_ERROR, tag, byteArrayOf(JoinInviter.ERR_EXPIRED)); closeConn(c, "invitation expired", flush = true) }
                conn = null
                _state.value = InviteState.Expired; finish(); return
            }
            if (conn != null && t - startedMs > cfg.joinHandshakeTimeoutMs && request == null) {
                if (inviter.reset() && inviter.voided) onTypedCodeVoided()
                conn?.let { closeConn(it, "join timeout") }; conn = null
            }
        }

        fun onLinkDown() {
            if (done) return
            if (pendingEndorse != null) { scope.launch { e.lock.withLock { if (!stopped) abortWelcome("link lost before the acknowledgement") } }; return }
            conn = null
            if (request != null) { request = null; inviter.reset(); _state.value = InviteState.Waiting }
            else if (inviter.busy && inviter.reset() && inviter.voided) onTypedCodeVoided()
        }

        override fun approve() = approve(HistoryShare.None)

        override fun approve(history: HistoryShare) {
            val c = conn ?: return
            val req = request ?: return
            scope.launch {
                e.lock.withLock {
                    if (done || stopped) return@withLock
                    // the typed code / QR may have expired while the user looked at the prompt
                    if (inviter.expired) { _state.value = InviteState.Expired; finish(); return@withLock }
                    // The tap was captured outside the lock: the link may have dropped (or another joiner reached its own request) in
                    // between. Endorse and welcome only the very request the user saw, on its own handshake; otherwise nothing is written
                    // (no endorsement of somebody who never gets the welcome, no keys sealed to a handshake nobody approved).
                    if (conn !== c || request !== req || c.closed || !inviter.awaitingApproval) return@withLock
                    val tag = kdf.joinHint(InviteCode.password(code), kdf.bucket(e.now()))
                    // the roster may have learned of a removal while the prompt was shown
                    if (isRemoved(req.memberId)) { c.send(FrameType.JOIN_ERROR, tag, byteArrayOf(JoinInviter.ERR_REMOVED)); inviter.reset(); request = null; conn = null; _state.value = InviteState.Waiting; return@withLock }
                    // A member who left and comes back (e2e #6): the endorsement must come after the leave in hlc order on every phone
                    rt.controlEvents.filter { it is GroupEvent.MemberLeft && it.writer == req.memberId }.maxOfOrNull { it.hlcMs }?.let { e.raiseHlc(it) }
                    // Round 2: somebody already on my roster asks to join, so it left (or lost its data) and I may not have its leave yet
                    // (it handed the leave to someone else a moment ago). Its leave carries its own clock: lift mine by the skew every
                    // phone tolerates (4.8), or a leaver whose clock runs a little ahead is folded as gone again once its leave arrives.
                    if (rt.roster.members.containsKey(req.memberId)) e.raiseHlc(e.now() + cfg.hlcMaxSkewMs)
                    val ident = crypto.identity()
                    if (rt.roster.activeMembers().size >= Limits.MAX_GROUP_MEMBERS) { c.send(FrameType.JOIN_ERROR, tag, byteArrayOf(JoinInviter.ERR_FULL)); return@withLock }
                    // Pairing (group-orgs): the joiner's clock, bounded, so that a re-admission comes after its leave in hlc order even when
                    // the leaver's clock ran ahead and this phone has not heard of the leave (round-2 protocol finding 12)
                    if (req.joinerHlc > 0) e.raiseHlc(minOf(req.joinerHlc + 1, e.now() + MAX_JOINER_CLOCK_LIFT_MS))
                    // Built and signed, not stored: it is published only when the joiner acknowledges the Welcome (no ghost member when the
                    // Welcome is lost on a half-open link). Its seq is never used for anything else.
                    // the history window (16.5) as an absolute time in the signed endorsement: any organizer's later grants respect it.
                    // group-decisions: only an organizer shares history from before now (the UI offers the choice to organizers only; a
                    // member demoted while the prompt was shown gets "from now on"). The endorsement carries my causal past, so every
                    // phone judges my role where I wrote it (16.2), and my clock is lifted above every authority event I hold first.
                    val from = e.historyFrom(rt, if (rt.roster.isOrganizer(e.me) || e.memberSharesHistoryForTest) history else HistoryShare.None)
                    e.liftForAuthority(rt)
                    val past = e.authoritySeen(rt)
                    val endorse = e.prepareOwn(rt, rt.id.hex) { s, h -> GroupEvent.Endorsed(e.me, s, h, req.memberId, req.signPub, req.agreePub, req.name, req.colourArgb, Role.MEMBER, from, past) } ?: return@withLock
                    // Active members, then members who already left or were removed (item 8): a joiner must be able to verify their
                    // events under the current key and must see them as gone, even when it cannot read their old control events.
                    val active = rt.roster.activeMembers().filter { it.id != req.memberId }
                    val departed = rt.roster.members.values.filter { it.state != MemberState.ACTIVE && it.id != req.memberId }
                        .sortedWith(compareBy({ it.state != MemberState.REVOKED }, { it.id.hex })).take(maxOf(0, Limits.MAX_ROSTER - active.size))
                    val roster = active + departed
                    val ckGen = rt.currentGen(rt.id.hex)!!
                    // every running outing, newest first: a late joiner can read all of them, not only the latest
                    val wos = rt.outings.values.filter { it.state == OutingState.ACTIVE }.sortedByDescending { it.startMs }.take(Limits.MAX_WELCOME_OUTINGS)
                        .mapNotNull { o -> rt.currentGen(o.id.hex)?.let { g -> rt.key(o.id.hex, g)?.let { k -> WelcomeOuting(o.id, o.name, o.startMs, g, k, o.startedBy) } } }
                    val w = Welcome(rt.id, rt.group.name, rt.roster.organizer, e.me, ckGen, rt.key(rt.id.hex, ckGen)!!, endorse.bytes, roster, wos, e.authoritySeen(rt))
                    val out = inviter.approve(w)
                    c.send(out.type, joinTag ?: tag, out.body)
                    pendingEndorse = endorse; welcomeSentMs = e.mono(); pendingHistoryFrom = from
                }
            }
        }

        override fun decline() {
            val c = conn ?: return
            val req = request ?: return
            scope.launch {
                e.lock.withLock {
                    // like approve: the tap was captured outside the lock; decline only the request the user saw, on its own handshake
                    if (done || stopped || conn !== c || request !== req || c.closed || !inviter.awaitingApproval) return@withLock
                    val out = inviter.decline()
                    val tag = kdf.joinHint(InviteCode.password(code), kdf.bucket(e.now()))
                    c.send(out.type, tag, out.body)
                    request = null; _state.value = InviteState.Declined
                }
            }
        }

        private fun finish() { done = true }

        /** The joiner holds the Welcome: its endorsement is stored and published now. */
        private suspend fun onAcked() {
            val env = pendingEndorse ?: return
            val req = request
            pendingEndorse = null
            e.commitPrepared(rt, env)
            // the ended outings of the window the approver chose, sealed to the new member (16.5)
            if (req != null) e.writeHistoryGrants(rt, Member(req.memberId, req.signPub, req.agreePub, req.name, req.colourArgb, Role.MEMBER, MemberState.ACTIVE), pendingHistoryFrom)
            _state.value = req?.memberId?.let { InviteState.Approved(it) } ?: InviteState.Waiting
            finish()
            conn?.let { closeConn(it, "welcomed", flush = true) }; conn = null
            e.afterChange(rt)
        }

        private suspend fun abortWelcome(reason: String) {
            val env = pendingEndorse ?: return
            pendingEndorse = null
            e.linkLog.add("${e.now()} welcome not confirmed: $reason"); if (e.linkLog.size > 50) e.linkLog.removeAt(0)
            e.abandonPrepared(rt, env)
            // G-2: the joiner never confirmed the Welcome (its phone refused it, e.g. it still holds this group's old data, or the link
            // went): the inviter's screen says so instead of silently waiting again
            _notCompleted.value = request?.name ?: ""
            inviter.abortWelcome(); request = null
            conn?.let { if (!it.closed) closeConn(it, "welcome not confirmed") }; conn = null
            if (!done) _state.value = InviteState.Waiting
            e.afterChange(rt)
        }

        private val _notCompleted = MutableStateFlow<String?>(null)
        override val joinNotCompleted: StateFlow<String?> get() = _notCompleted.asStateFlow()

        private val _typedVoided = MutableStateFlow(false)
        override val typedCodeVoided: StateFlow<Boolean> get() = _typedVoided.asStateFlow()

        /**
         * Three failed typed-code (SPAKE2) attempts void the typed code only: anyone in radio range can burn those tries without
         * knowing anything, so they must not also end the QR path of the same invite, which needs the 128-bit secret. The invite
         * keeps waiting; a typed-code hello is answered with "void" from now on.
         */
        private fun onTypedCodeVoided() { _typedVoided.value = true; if (!done) _state.value = InviteState.Waiting }

        override fun close() {
            scope.launch { e.lock.withLock { closeInternal(); if (!stopped) refreshTransports() } }
        }

        fun closeInternal() {
            done = true; closed = true
            if (_state.value == InviteState.Waiting || _state.value is InviteState.Request) _state.value = InviteState.Expired
        }
    }

    inner class JoinImpl(private val secret: ByteArray?, private val payload: InvitePayload?, private val code: String?) : JoinSession {
        private val _state = MutableStateFlow<JoinState>(JoinState.Searching)
        override val state: StateFlow<JoinState> get() = _state.asStateFlow()
        var joiner: JoinJoiner? = null
        var conn: Conn? = null
        var peerKey: String? = null
        var dialed = false
        var closed = false
        val finished: Boolean get() = _state.value.let { it is JoinState.Joined || it is JoinState.Declined || it is JoinState.Failed }
        /** Engine time ([GroupEngine.mono]) the join began; with the QR's wall-clock expiry turned into engine time once, at the start. */
        private var startedMs = e.mono()
        private val qrDeadline: Long? = payload?.let { startedMs + (it.expiresAtMs - e.now()) + CLOCK_TOLERANCE_MS }
        /** When the inviter's invitation runs out, from the remaining time in its challenge (engine time, with a little grace). */
        private var inviterDeadline: Long? = null
        private val joinCode: String? get() = code ?: secret?.let { InviteCode.fromSecret(kdf, crypto, it) }

        fun hints(bucket: Long): Set<GroupHint> { val c = joinCode ?: return emptySet(); return (-1L..1L).map { kdf.joinHint(InviteCode.password(c), bucket + it) }.toSet() }
        fun currentHint(bucket: Long): GroupHint? = joinCode?.let { kdf.joinHint(InviteCode.password(it), bucket) }

        fun fail(r: JoinFailure) { _state.value = JoinState.Failed(r) }

        fun onLinkUp() {
            _state.value = JoinState.Connecting
            val c = conn ?: return
            val tag = kdf.joinHint(InviteCode.password(joinCode!!), kdf.bucket(e.now()))
            for (o in joiner!!.start()) c.send(o.type, tag, o.body)
        }

        fun onLinkDown() { conn = null; dialed = false; if (!finished) { _state.value = JoinState.Searching } }

        fun onFrame(f: Frame) {
            val j = joiner ?: return
            val c = conn ?: return
            when (val step = j.onFrame(f.type, f.body)) {
                is JoinerStep.Send -> for (o in step.out) c.send(o.type, f.tag, o.body)
                is JoinerStep.Waiting -> {
                    step.inviterRemainingMs?.let { inviterDeadline = e.mono() + it + INVITE_EXPIRY_GRACE_MS }
                    _state.value = JoinState.WaitingForApproval(step.confirmationCode); for (o in step.out) c.send(o.type, f.tag, o.body)
                }
                is JoinerStep.Welcomed -> scope.launch { e.lock.withLock { acceptWelcome(step.welcome, f.tag) } }
                JoinerStep.Declined -> { _state.value = JoinState.Declined; closeConn(c, "declined") }
                is JoinerStep.Failed -> { _state.value = JoinState.Failed(step.reason); closeConn(c, "join failed") }
                JoinerStep.Ignore -> {}
            }
        }

        private suspend fun acceptWelcome(w: Welcome, tag: GroupHint) {
            if (finished) return
            val ok = e.acceptWelcome(w)
            _state.value = if (ok) JoinState.Joined(w.groupId) else JoinState.Failed(JoinFailure.ALREADY_MEMBER)
            // the inviter publishes my endorsement once it has this; flushed, so it goes out before the link closes
            if (ok) joiner?.ack()?.let { a -> conn?.send(a.type, tag, a.body) }
            conn?.let { closeConn(it, "joined", flush = true) }
            refreshTransports()
        }

        /** [t] is engine time. */
        fun tick(t: Long) {
            if (finished) return
            // the inviter said how long its invitation runs: past that (its "expired" may have been lost on a half-open link) waiting ends
            if (inviterDeadline?.let { t > it } == true) { _state.value = JoinState.Failed(JoinFailure.EXPIRED); conn?.let { closeConn(it, "invitation expired") }; return }
            if (qrDeadline != null && qrDeadline <= t && conn == null) { _state.value = JoinState.Failed(JoinFailure.EXPIRED); return }
            if (t - startedMs > cfg.inviteTtlMs && _state.value !is JoinState.WaitingForApproval) _state.value = JoinState.Failed(JoinFailure.NOT_FOUND)
        }

        override fun close() { scope.launch { e.lock.withLock { closeInternal(); if (!stopped) refreshTransports() } } }
        fun closeInternal() { closed = true; if (!finished) _state.value = JoinState.Failed(JoinFailure.TIMEOUT); conn?.let { closeConn(it, "closed") } }
    }
}

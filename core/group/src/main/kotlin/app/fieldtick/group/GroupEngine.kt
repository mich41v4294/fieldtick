package app.fieldtick.group

import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.Clock
import app.fieldtick.model.SystemClock
import app.fieldtick.model.GeoFix
import app.fieldtick.model.chart.Series
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The group-mode engine: replicated append-only logs, anti-entropy over any [GroupTransport], per-find/per-scope
 * projections, key management. It implements the three faces the rest of the app uses: [GroupRepository] (UI),
 * [GroupFeed] (survey -> group) and [GroupHost] (service lifecycle). All state changes happen under [lock].
 */
class GroupEngine(
    internal val store: GroupStore,
    cryptoImpl: GroupCrypto,
    internal val config: GroupConfig = GroupConfig(),
    clock: Clock = SystemClock,
) : GroupRepository, GroupFeed, GroupHost, CoverageBridge {
    internal val power = PowerCounters(clock.nowMs())
    internal val crypto: GroupCrypto = CountingCrypto(cryptoImpl, power)
    internal val kdf = Kdf(crypto)
    internal val blobs = BlobManager(this)
    internal val lock = Mutex()
    internal var clock: Clock = clock
    internal val rts = LinkedHashMap<GroupId, GroupRuntime>()
    private var loaded = false
    internal var scope: CoroutineScope? = null
    internal var links: LinkManager? = null
    /** Last link failure reasons, for diagnostics and tests. */
    val linkLog = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val jobs = ArrayList<Job>()

    internal val me: MemberId by lazy(LazyThreadSafetyMode.NONE) { crypto.identity().memberId }
    internal fun now(): Long = clock.nowMs()

    private var monoMs = 0L
    private var monoWall = Long.MIN_VALUE

    /**
     * Engine time for timers (heartbeats, batch timeouts, idle outings): follows the wall clock but never runs backwards and moves at
     * most [MONO_MAX_STEP_MS] between two readings (the engine reads it at least every tick), so a phone clock set hours ahead or back
     * neither ends a running outing nor stops heartbeats and summaries until the clock catches up. Wall time stays in events (hlc, tMs).
     */
    @Synchronized internal fun mono(): Long {
        val t = now()
        if (monoWall != Long.MIN_VALUE) monoMs += (t - monoWall).coerceIn(0L, MONO_MAX_STEP_MS)
        monoWall = t
        return monoMs
    }

    private companion object {
        /**
         * Well above the 2 s tick, below the 60 s heartbeat timeout: a clock jump of any size costs at most this much engine time. A
         * process frozen for longer (no wake lock) catches up slowly, which only delays timers; it never fires one early.
         */
        const val MONO_MAX_STEP_MS = 30_000L

        /**
         * How far an approver's hybrid clock may run ahead of its wall clock when it endorses (the joiner's clock lifts it by up to 1 h,
         * the tolerated skew by 5 min, LinkManager.approve). A non-organizer's window starts no earlier than the endorsement's hybrid time
         * less this, whatever it names (group-decisions, 16.5).
         */
        const val NON_ORGANIZER_HISTORY_SLACK_MS = 65L * 60 * 1000

        /** Ranges of unreadable-here control seqs kept per member (a gapless prefix is one range; more only with holes). */
        const val MAX_UNREADABLE_RANGES = 256
    }

    // ---- observable state ----
    private val _groups = MutableStateFlow<List<GroupSummary>>(emptyList())
    override val groups: StateFlow<List<GroupSummary>> get() = _groups.asStateFlow()
    private val _presence = MutableStateFlow<Map<MemberId, Presence>>(emptyMap())
    override val presence: StateFlow<Map<MemberId, Presence>> get() = _presence.asStateFlow()
    private val _sync = MutableStateFlow(SyncStatus())
    override val syncStatus: StateFlow<SyncStatus> get() = _sync.asStateFlow()
    private val _transports = MutableStateFlow<Map<TransportId, TransportStatus>>(emptyMap())
    override val transports: StateFlow<Map<TransportId, TransportStatus>> get() = _transports.asStateFlow()
    private var myCaps = 0
    private val _profile = MutableStateFlow(Profile("", 0))
    override val profile: StateFlow<Profile> get() = _profile.asStateFlow()
    private val _sharing = MutableStateFlow(SharingState.ON)
    override val sharing: StateFlow<SharingState> get() = _sharing.asStateFlow()
    private val _active = MutableStateFlow<Outing?>(null)
    override val activeOuting: StateFlow<Outing?> get() = _active.asStateFlow()
    private val _alarms = MutableSharedFlow<GroupAlarm>(extraBufferCapacity = 64)
    override val memberAlarms: Flow<GroupAlarm> get() = _alarms.asSharedFlow()
    private val _remoteCells = MutableSharedFlow<RemoteCells>(extraBufferCapacity = 256)
    private val _sweep = MutableStateFlow<SweepState?>(null)
    override val sweep: StateFlow<SweepState?> get() = _sweep.asStateFlow()
    private val _sweepPlans = MutableStateFlow<Map<String, SweepState>>(emptyMap())
    override val sweepPlans: StateFlow<Map<String, SweepState>> get() = _sweepPlans.asStateFlow()
    private val _equiv = MutableStateFlow<Map<GroupId, Set<MemberId>>>(emptyMap())
    private val _rekey = MutableStateFlow<Set<GroupId>>(emptySet())
    private val _suspects = MutableStateFlow<Map<GroupId, Set<MemberId>>>(emptyMap())
    private val _members = MutableStateFlow<Map<GroupId, List<Member>>>(emptyMap())
    internal val settings = MutableStateFlow(GroupSettings())

    /** Set by the app while the Group screen is open: a light control-scope sync even without a running outing (3.6). */
    @Volatile internal var controlSync: Boolean = false
    override val coverage: CoverageBridge get() = this

    fun updateSettings(s: GroupSettings) { settings.value = s }

    override fun setControlSyncWanted(wanted: Boolean) {
        controlSync = wanted
        scope?.launch { lock.withLock { links?.onGroupsChanged() } }
    }

    // ---- hybrid logical clock (persisted high-water, reserved ahead) ----
    private var hlc = 0L
    private var hlcPersisted = 0L

    internal suspend fun nextHlc(): Long {
        hlc = maxOf(hlc + 1, now())
        if (hlc >= hlcPersisted) { hlcPersisted = hlc + config.hlcReserveMs; store.saveHlc(hlcPersisted) }
        return hlc
    }

    private suspend fun mergeHlc(received: Long) {
        val v = maxOf(hlc, minOf(received, now() + config.hlcMaxSkewMs))
        if (v != hlc) { hlc = v; if (hlc >= hlcPersisted) { hlcPersisted = hlc + config.hlcReserveMs; store.saveHlc(hlcPersisted) } }
    }

    // ---- loading ----
    private suspend fun ensureLoaded() {
        if (loaded) return
        lock.withLock { if (!loaded) { loadAll(); loaded = true } }
    }

    private suspend fun loadAll() {
        hlc = maxOf(store.loadHlc(), now()); hlcPersisted = store.loadHlc()
        for (g in store.groups()) rts[g.id] = loadGroup(g).also { rt ->
            for (m in rt.roster.members.values) store.upsertMember(g.id, m)
            if (config.rebuildOnLoad) rebuildOnLoad(rt)
        }
        refreshState()
    }

    /**
     * Self-heals projections at start-up (X4): every running outing, and every ended outing that received an event since its projections
     * were last known to be complete ([markProjectionDirty]: late sync, edits after the end). An outing whose key this phone no longer
     * holds (left, removed, dissolved) is never rebuilt: its events cannot be decoded and the wipe would lose the projections for good.
     */
    private suspend fun rebuildOnLoad(rt: GroupRuntime) {
        val dirty = rt.dirtyOutings.toSet()
        for (o in rt.outings.values.toList()) {
            if (o.state != OutingState.ACTIVE && o.id.hex !in dirty) continue
            if (rt.left || rt.currentGen(o.id.hex) == null) continue
            rebuildOutingProjections(rt, o.id)
        }
        if (dirty.isNotEmpty()) { rt.dirtyOutings.clear(); saveDirty(rt) }
    }

    /** An event of an ended outing is about to be stored: until its projection is written, a crash would leave that outing stale. */
    private suspend fun markProjectionDirty(rt: GroupRuntime, outing: OutingId) {
        if (rt.dirtyOutings.add(outing.hex)) saveDirty(rt)
    }

    private suspend fun saveDirty(rt: GroupRuntime) {
        val w = ByteWriter().varint(rt.dirtyOutings.size); for (o in rt.dirtyOutings) w.raw(OutingId(o).bytes())
        store.saveKv(rt.id, "dirty", w.toByteArray())
    }

    private suspend fun saveKept(rt: GroupRuntime) {
        val w = ByteWriter().varint(rt.kept.size); for ((u, id) in rt.kept) w.str(u).svarint(id)
        store.saveKv(rt.id, "kept", w.toByteArray())
    }

    private suspend fun loadGroup(g: Group): GroupRuntime {
        val rt = GroupRuntime(g)
        rt.seed = store.seed(g.id)
        rt.seedSeen = store.loadKv(g.id, "seedseen")?.let { readSeenMap(it) } ?: emptyMap()
        rt.vv = store.versionVector(g.id)
        for (o in store.outings(g.id)) rt.outings[o.id] = o
        // compacted rows deleted by retention are still had: their seqs come from the durable note (see dropCompactedL)
        for (o in rt.outings.keys) for ((m, d) in loadDropped(g.id, o)) for (r in d.second.ranges) rt.vv.addRange(StreamId(o.hex, m), r.first, r.last)
        for (scope in rt.scopes()) for (gen in store.keyGens(g.id, scope)) store.loadKey(g.id, scope, gen)?.let { rt.keys.getOrPut(scope) { java.util.TreeMap() }[gen] = it }
        // control events (roster fold, key checks, skips, summaries)
        val grants = ArrayList<GroupEvent.KeyGranted>()
        // key material (kind 1) is not encrypted, so its header generation proves nothing about what the writer holds
        for (env in store.envelopesByType(g.id.hex, Types.CONTROL_LOAD)) decodeStored(rt, env.also { e -> if (e.kind == EnvelopeCodec.KIND_EVENT) rt.memberGen.merge(e.writer, e.gen) { a, b -> maxOf(a, b) } })?.let {
            loadEvent(rt, it)
            if (it is GroupEvent.KeyGranted) grants += it
            // history bundles are re-read like grants: one that waited for my window must not be lost with the process
            if (it is GroupEvent.HistoryGranted && it.subject == me) rt.pendingHistory += it
            if (it is GroupEvent.Endorsed && (env.kind == EnvelopeCodec.KIND_EVENT || env.gen <= (rt.keys[g.id.hex]?.lastKey() ?: -1))) rt.memberGen.merge(it.subject, env.gen) { a, b -> maxOf(a, b) }
            // keep presenting my own endorsement at link time: a peer that lost it cannot otherwise learn that I am a member
            if (it is GroupEvent.Endorsed && it.subject == me && it.writer != me) rt.myEndorsement = env.bytes
        }
        // The endorsement of my latest Welcome (group-orgs): a crash that lost the tail of the event table must not lose my re-admission,
        // or a member who left and came back finds its old leave standing at the next start and drops the keys of the group it is in.
        store.loadKv(g.id, "welcome")?.let { b -> EnvelopeCodec.parse(b)?.let { h ->
            val env = h.toEnvelope()
            if (h.group == g.id && !rt.vv.has(env.stream, env.seq) && store.putEnvelope(env) == PutResult.Inserted) {
                rt.vv.add(env.stream, env.seq)
                decodeStored(rt, env)?.let { loadEvent(rt, it); if (it is GroupEvent.Endorsed && it.subject == me) rt.myEndorsement = env.bytes }
            }
        } }
        recomputeRosterQuiet(rt)
        for (o in rt.outings.values) {
            for (env in store.envelopesByType(o.id.hex, Types.OUTING_LOAD)) decodeStored(rt, env)?.let { loadEvent(rt, it, o.id); if (it is GroupEvent.KeyGranted) grants += it }
            rt.lastEventMs[o.id] = mono()
        }
        // a key generation found dead before the restart (sweepDeadGens) stays out: nothing may be written under it before the first change
        for (scope in rt.scopes()) rt.keys[scope]?.keys?.filter { deadGen(rt, scope, it) }?.forEach { rt.keys[scope]?.remove(it) }
        // positions and covered cells are not re-read at load: their writers take part too
        for (o in rt.outings.keys) for (st in rt.vv.streams) if (st.scope == o.hex && (o to st.member) !in rt.outingWriters &&
            (store.countLive(st.scope, st.member, EventType.FIX) > 0 || store.countLive(st.scope, st.member, EventType.COVERAGE) > 0)) rt.outingWriters += o to st.member
        // No control key means no working group (see below). Decided before grants are re-read (group-orgs, app fixer item 1): a stored
        // grant of a key generation re-applied at load used to bring a control key back to a group I had left, so after a restart it was
        // neither left nor active and a new invitation was refused as "already a member".
        rt.left = rt.keys[g.id.hex].isNullOrEmpty()
        // Round 2: grants are re-read like every other key event. They used to live only in memory: each restart wrote the same grant
        // again, and a grant applied before its `KeyUpdate` (whose key check it needs) was lost with the process, leaving its subject on
        // the old key for good.
        for (gr in grants) registerGrant(rt, gr)
        if (!rt.left) retryGrants(rt)
        // bundles whose outings are all here already cost one key agreement each and change nothing
        if (!rt.left) retryHistory(rt) else rt.pendingHistory.clear()
        // the synthetic traces of track summaries may be in the table from an earlier run: a real fix arriving now must still replace them
        for ((stream, sums) in rt.summaries) for (s in sums) rt.syntheticTracks[Triple(OutingId(stream.scope), s.writer, s.seq)] = s.fromSeq..s.toSeq
        // No control key means no working group, whatever the reason (my leave was handed on, I was removed, the group was dissolved).
        // Round 2 (app C1): this used to require `dissolved` too, so after a restart a group I had left was a working group again and a
        // new invitation was refused locally as "already a member".
        rt.left = rt.keys[g.id.hex].isNullOrEmpty()
        loadKv(rt)
        if (!rt.left && rt.roster.members[me]?.state == MemberState.LEFT && !rt.keys[g.id.hex].isNullOrEmpty()) {
            // restarted while a leave was still being handed on
            rt.leaving = true; rt.leaveSince = mono()
            rt.leaveSeq = rt.controlEvents.filterIsInstance<GroupEvent.MemberLeft>().filter { it.writer == me }.maxOfOrNull { it.seq } ?: 0L
        }
        if (!rt.left && rt.roster.dissolved && !rt.keys[g.id.hex].isNullOrEmpty()) {
            // restarted while my dissolve was still being handed on (a dissolve by someone else drops the keys at once)
            val mine = rt.controlEvents.filterIsInstance<GroupEvent.Dissolved>().filter { it.writer == me }.maxOfOrNull { it.seq }
            if (mine != null) { rt.leaving = true; rt.leaveSince = mono(); rt.leaveSeq = mine } else { for (sc in rt.scopes()) { store.deleteKeys(rt.id, sc); rt.keys.remove(sc) }; rt.left = true }
        }
        for (o in rt.outings.values) recomputeSweep(rt, o.id, persist = false)
        // key updates of every scope are loaded now: judge them (16.2) and adopt those still owed to me, keep the ones waiting for their past
        recomputeRosterQuiet(rt)
        for (k in rt.keyUpdateEvents.toList()) {
            if (rt.key(k.scope, k.newGen) != null || k.wraps.none { it.member == me }) continue
            val id = Authority.idOf(k)
            if (id in rt.roster.pendingAuthority) rt.pendingKeyUpdates += k else if (id in rt.roster.authorized && !rt.left) onKeyUpdate(rt, k)
        }
        return rt
    }

    // ---- small durable state (store kv): rekeyed departures, presence high-water, late admits ----
    private suspend fun loadKv(rt: GroupRuntime) {
        store.loadKv(rt.id, "rekeyed")?.let { b -> try { val r = ByteReader(b); repeat(r.varintInt(100_000)) { rt.rekeyedDepartures += MemberId.of(r.raw(16)) to r.varint() } } catch (_: WireException) {} }
        store.loadKv(rt.id, "phw")?.let { b -> try { val r = ByteReader(b); repeat(r.varintInt(1_000)) { rt.presenceHw[MemberId.of(r.raw(16))] = r.varint() } } catch (_: WireException) {} }
        store.loadKv(rt.id, "late")?.let { b -> try { val r = ByteReader(b); repeat(r.varintInt(1_000)) { rt.lateAdmits += MemberId.of(r.raw(16)) } } catch (_: WireException) {} }
        store.loadKv(rt.id, "dirty")?.let { b -> try { val r = ByteReader(b); repeat(r.varintInt(100_000)) { rt.dirtyOutings += OutingId.of(r.raw(16)).hex } } catch (_: WireException) {} }
        store.loadKv(rt.id, "kept")?.let { b -> try { val r = ByteReader(b); repeat(r.varintInt(1_000_000)) { rt.kept[r.str(64 * 4)] = r.svarint() } } catch (_: WireException) {} }
        store.loadKv(rt.id, "unread")?.let { b -> try {
            val r = ByteReader(b)
            repeat(r.varintInt(Limits.MAX_ROSTER * 64)) {
                val m = MemberId.of(r.raw(16)); var set = RangeSet.EMPTY
                repeat(r.varintInt(MAX_UNREADABLE_RANGES)) { val f = r.varint(); val t = r.varint(); if (f in 1..t) set = set.add(f, t) }
                rt.unreadableHere[m] = set
            }
        } catch (_: WireException) {} }
    }

    private suspend fun saveRekeyed(rt: GroupRuntime) {
        val w = ByteWriter().varint(rt.rekeyedDepartures.size); for ((m, s) in rt.rekeyedDepartures) w.raw(m.bytes()).varint(s)
        store.saveKv(rt.id, "rekeyed", w.toByteArray())
    }

    private suspend fun savePresenceHw(rt: GroupRuntime) {
        val w = ByteWriter().varint(rt.presenceHw.size); for ((m, s) in rt.presenceHw) w.raw(m.bytes()).varint(s)
        store.saveKv(rt.id, "phw", w.toByteArray())
    }

    /** Records a control row of [m] rejected only because this phone cannot read it (bounded like [notePresent]; persisted in kv "unread"). */
    private suspend fun noteUnreadable(rt: GroupRuntime, m: MemberId, seq: Long) {
        val cur = rt.unreadableHere[m] ?: RangeSet.EMPTY
        if (cur.contains(seq) || cur.ranges.size >= MAX_UNREADABLE_RANGES) return
        // saved with the rejected row, so a crash right after cannot leave a row rejected but unrecorded (control rows are few)
        rt.unreadableHere[m] = cur.add(seq); rt.unreadableDirty = true
        saveUnreadable(rt)
    }

    private suspend fun saveUnreadable(rt: GroupRuntime) {
        if (!rt.unreadableDirty) return
        rt.unreadableDirty = false
        val w = ByteWriter().varint(rt.unreadableHere.size)
        for ((m, r) in rt.unreadableHere) { w.raw(m.bytes()).varint(r.ranges.size); for (x in r.ranges) w.varint(x.first).varint(x.last) }
        store.saveKv(rt.id, "unread", w.toByteArray())
    }

    private suspend fun saveLate(rt: GroupRuntime) {
        val w = ByteWriter().varint(rt.lateAdmits.size); for (m in rt.lateAdmits) w.raw(m.bytes())
        store.saveKv(rt.id, "late", w.toByteArray())
    }

    private fun decodeStored(rt: GroupRuntime, env: Envelope): GroupEvent? {
        val h = EnvelopeCodec.parse(env.bytes) ?: return null
        return decodeHeader(rt, h)
    }

    private fun decodeHeader(rt: GroupRuntime, h: EnvelopeHeader): GroupEvent? {
        val key = if (h.kind == EnvelopeCodec.KIND_KEY) null else (rt.key(h.scope, h.gen) ?: return null)
        val payload = EnvelopeCodec.open(crypto, kdf, h, key) ?: return null
        return EventCodec.decode(h.type, payload, h.writer, h.seq, h.hlcMs, h.version) ?: GroupEvent.Unknown(h.writer, h.seq, h.hlcMs, h.type)
    }

    /** Re-reads an event into the in-memory indexes (no side effects, no projections written). */
    private fun loadEvent(rt: GroupRuntime, ev: GroupEvent, outing: OutingId? = null) {
        indexEvent(rt, ev, outing)
    }

    /** In-memory indexes that every applied/loaded event updates. */
    private fun indexEvent(rt: GroupRuntime, ev: GroupEvent, outing: OutingId?) {
        if (outing != null && ev !is GroupEvent.KeyUpdated && ev !is GroupEvent.KeyGranted && ev !is GroupEvent.SeqSkipped && ev !is GroupEvent.Noop && ev !is GroupEvent.Unknown)
            rt.outingWriters += outing to ev.writer
        when (ev) {
            is GroupEvent.Endorsed, is GroupEvent.Revoked, is GroupEvent.OrganizerTransferred, is GroupEvent.Dissolved,
            is GroupEvent.MemberLeft, is GroupEvent.ProfileChanged, is GroupEvent.RoleChanged -> if (outing == null) rt.controlEvents += ev
            is GroupEvent.KeyUpdated -> {
                if (rt.keyUpdateEvents.none { it.writer == ev.writer && it.seq == ev.seq && it.scope == ev.scope }) rt.keyUpdateEvents += ev
                rt.keyChecks["${ev.scope}:${ev.newGen}"] = ev.keyCheck
                rt.updateWraps["${ev.scope}:${ev.newGen}"] = ev.wraps.map { it.member }.toSet()
                if (ev.scope == rt.id.hex) rt.lastKeyUpdateHlc = maxOf(rt.lastKeyUpdateHlc, ev.hlcMs)
            }
            // first writer wins, and an outing we already know keeps the check of its creator: a later OutingStarted for the same id
            // (any member can write one) must not replace the key check that grants are verified against
            // an unknown outing only through a claim bound to its writer (round 2): a copied id with a key of the copier's never registers
            is GroupEvent.OutingStarted -> if (rt.outings[ev.outingId]?.let { it.startedBy == ev.writer } ?: boundOuting(rt, ev)) {
                rt.keyChecks.putIfAbsent("${ev.outingId.hex}:0", ev.keyCheck)
                rt.outingStartWraps.putIfAbsent(ev.outingId.hex, ev.wraps.map { it.member }.toSet())
                if (rt.outings[ev.outingId] == null) rt.pendingStarts.putIfAbsent(ev.outingId, ev)
            }
            is GroupEvent.SeqSkipped -> { val s = StreamId(scopeOfEvent(rt, ev, outing), ev.writer); rt.skips[s] = (rt.skips[s] ?: RangeSet.EMPTY).add(ev.from, ev.to) }
            is GroupEvent.TrackSummary -> if (outing != null) rt.summaries.getOrPut(StreamId(outing.hex, ev.writer)) { ArrayList() }.add(ev)
            is GroupEvent.FindMade -> if (outing != null) { rt.findHist.getOrPut(outing to ev.findUuid) { FindHist() }.made += ev; blobs.index(rt, outing, ev.photoBlobs) }
            is GroupEvent.FindEdited -> if (outing != null) { rt.findHist.getOrPut(outing to ev.findUuid) { FindHist() }.edits += ev; ev.photoBlobs?.let { blobs.index(rt, outing, it) } }
            is GroupEvent.FindDeleted -> if (outing != null) rt.findHist.getOrPut(outing to ev.findUuid) { FindHist() }.deletes += ev
            is GroupEvent.SweepPlanned, is GroupEvent.SweepClaimed, is GroupEvent.SweepPlanPart, is GroupEvent.SweepAccepted -> if (outing != null) rt.sweepEvents.getOrPut(outing) { ArrayList() } += ev
            is GroupEvent.AlarmRaised -> if (outing != null) rt.alarms.getOrPut(outing) { ArrayList() } += GroupAlarm(ev.writer, outing, ev.seq, ev.level, ev.tMs, ev.latE7, ev.lonE7, ev.doseNSvH, ev.kind)
            is GroupEvent.AlarmCleared -> if (outing != null) rt.alarms[outing]?.let { l -> val i = l.indexOfFirst { it.member == ev.writer && it.seq == ev.refSeq }; if (i >= 0) l[i] = l[i].copy(cleared = true) }
            is GroupEvent.OutingLeft -> if (outing != null) {
                rt.outingLeft.getOrPut(outing) { HashSet() } += ev.writer
                rt.outingLeaveSeq.merge(outing to ev.writer, ev.seq) { a, b -> maxOf(a, b) }
                rt.outingLeaveHlc.merge(outing, ev.hlcMs) { a, b -> maxOf(a, b) }
            }
            is GroupEvent.OutingJoined -> if (outing != null) rt.outingJoinSeq.merge(outing to ev.writer, ev.seq) { a, b -> maxOf(a, b) }
            else -> {}
        }
    }

    private fun scopeOfEvent(rt: GroupRuntime, ev: GroupEvent, outing: OutingId?): String = outing?.hex ?: rt.group.id.hex

    // =====================================================================================================
    // Ingestion: validate, store, apply. Returns what happened so callers can ack / relay.
    // =====================================================================================================

    /** [UNREADABLE]: validly signed, but written under a key generation older than any this phone holds (a late joiner never gets old keys). */
    internal enum class Ing { APPLIED, DUPLICATE, REJECTED, PARKED, DROPPED, EQUIVOCATION, UNREADABLE }
    internal class IngResult(val kind: Ing, val env: Envelope? = null)

    private fun park(rt: GroupRuntime, bytes: ByteArray, h: EnvelopeHeader) {
        val key = "${h.scope}/${h.writer}/${h.seq}"
        if (!rt.parkedKeys.add(key)) return
        rt.parked += Parked(bytes, key); rt.parkedBytes += bytes.size
        while (rt.parked.size > Limits.PARK_MAX_ENVELOPES || rt.parkedBytes > Limits.PARK_MAX_BYTES) {
            val old = rt.parked.removeAt(0); rt.parkedBytes -= old.bytes.size; rt.parkedKeys.remove(old.key)
        }
    }

    private fun cap(type: Int): Int? = when (type) {
        EventType.FIX -> Limits.MAX_FIX_PER_MEMBER
        EventType.FIND -> Limits.MAX_FINDS_PER_MEMBER
        EventType.COVERAGE -> Limits.MAX_COVERAGE_EVENTS_PER_MEMBER
        EventType.SWEEP_PLAN, EventType.SWEEP_PART, EventType.SWEEP_ACCEPT, EventType.SWEEP_CLAIM -> Limits.MAX_SWEEP_EVENTS_PER_MEMBER
        // every applied alarm can raise a notification on every phone: a member must not be able to flood the others
        EventType.ALARM, EventType.ALARM_CLEAR -> Limits.MAX_ALARMS_PER_MEMBER
        // padding carries arbitrary bytes and nothing reads it
        EventType.NOOP -> Limits.MAX_NOOP_PER_MEMBER
        // C3: every other type a member can write is bounded too (up to 32 kB each, stored and relayed by every phone). The caps are far
        // above what an honest phone writes in one scope (one edit per user action, one summary and leave per outing it joins).
        EventType.FIND_EDIT -> Limits.MAX_FIND_EDITS_PER_MEMBER
        EventType.FIND_DELETE -> Limits.MAX_FIND_DELETES_PER_MEMBER
        EventType.TRACK_SUMMARY, EventType.OUTING_LEAVE, EventType.OUTING_JOIN -> Limits.MAX_OUTING_MARKS_PER_MEMBER
        EventType.PROFILE, EventType.DETECTOR_INFO -> Limits.MAX_PROFILE_PER_MEMBER
        EventType.ENDORSE, EventType.OUTING_START, EventType.MEMBERSHIP -> Limits.MAX_ROSTER_EVENTS_PER_MEMBER
        EventType.KEY_GRANT, EventType.KEY_UPDATE, EventType.REVOKE, EventType.ROLE, EventType.HISTORY_GRANT -> Limits.MAX_KEY_EVENTS_PER_MEMBER
        EventType.SEQ_SKIP -> Limits.MAX_SEQ_SKIPS_PER_MEMBER
        // a type this build does not know (a newer build's): stored and relayed, never interpreted, so a small budget
        else -> Limits.MAX_UNKNOWN_PER_MEMBER
    }


    /** [verifiedPub]: the signature was already verified against this key outside the lock (kept only if it is still the writer's key). */
    internal suspend fun ingest(bytes: ByteArray, verifiedPub: ByteArray? = null): IngResult {
        val h = EnvelopeCodec.parse(bytes) ?: return IngResult(Ing.DROPPED)
        if (h.version > config.readMaxVersion) return IngResult(Ing.DROPPED)
        val rt = rts[h.group] ?: return IngResult(Ing.DROPPED)
        if (rt.left) return IngResult(Ing.DROPPED)
        val isControl = h.scope == rt.group.id.hex
        val outing = if (isControl) null else rt.outings.entries.firstOrNull { it.key.hex == h.scope }?.key ?: return IngResult(Ing.DROPPED)
        val stream = StreamId(h.scope, h.writer)
        val env = h.toEnvelope()
        var vp = verifiedPub
        // The bytes were stored before the checks below ran (see the next block): a refusal must turn the row into a rejected one,
        // never leave it live and unapplied, and it cannot be parked (the vector already counts it).
        var preInserted = false

        if (rt.vv.has(stream, h.seq)) {
            // Verify before touching the store: putEnvelope must never insert unauthenticated bytes.
            val w = rt.roster.members[h.writer] ?: return IngResult(Ing.DROPPED)
            if (!(vp != null && vp.contentEquals(w.signPub)) && !EnvelopeCodec.verify(crypto, kdf, h, w.signPub)) return IngResult(Ing.DROPPED)
            when (store.putEnvelope(env)) {
                PutResult.Duplicate -> return IngResult(Ing.DUPLICATE, env)
                PutResult.Conflict -> { store.recordEquivocation(env); rt.equivocators += h.writer; refreshState(); return IngResult(Ing.EQUIVOCATION, env) }
                // The vector counts a seq this store holds no row for. Compaction markers no longer enter the vector (they once did, and an
                // envelope a forged marker covered was stored here but never applied), so this is defensive: the envelope goes through
                // every check below and is applied like any new one.
                PutResult.Inserted -> { preInserted = true; vp = w.signPub }
            }
        }
        suspend fun refused(kind: Ing): IngResult = if (preInserted) reject(rt, env) else IngResult(kind, env)

        val writer = rt.roster.members[h.writer]
        if (writer == null) {
            // Written under a generation older than any this phone holds: unreadable for good, whoever wrote it. A late joiner does
            // not know members who left or were removed before it joined, and parking their old events would get them re-sent forever.
            val lowest = rt.keys[h.scope]?.firstKey()
            if (h.kind == EnvelopeCodec.KIND_EVENT && lowest != null && h.gen < lowest) return IngResult(Ing.UNREADABLE, env)
            park(rt, bytes, h); return IngResult(Ing.PARKED, env)
        }
        if (!(vp != null && vp.contentEquals(writer.signPub)) && !EnvelopeCodec.verify(crypto, kdf, h, writer.signPub)) return refused(Ing.DROPPED)

        // Signed and by a known member from here on: refusals are permanent and recorded.
        // No honest stream gets near 2^40 events; above it the synthetic track points of a summary would collide with real ones (R7).
        if (h.seq >= MAX_SEQ) return reject(rt, env)
        val cutoff = rt.roster.cutoff(h.writer, h.scope)
        if (cutoff != null && h.seq > cutoff) return reject(rt, env)
        if (EventType.organizerOnly(h.type)) {
            // group-orgs: stored once the writer is or was an organizer here; whether the event counts is the fold's decision (16.2).
            // A writer that never was one may still be promoted by an event not here yet: parked, as before.
            // v4 events carry their own past and are judged by the fold, whoever wrote them (a writer that was an organizer only in a
            // past that a removal later cut away must not stay parked and re-offered for ever); older ones keep the old gate
            if (h.version < 4 && h.writer !in rt.roster.organizerChain) { if (preInserted) return reject(rt, env); notePresent(rt, h); park(rt, bytes, h); return IngResult(Ing.PARKED, env) }
        }
        if (h.kind == EnvelopeCodec.KIND_KEY != EventType.isPlain(h.type, h.version)) return reject(rt, env)
        // group-decisions (seed 1954): written under a key generation a removed organizer created beyond its removal's cutoff. No valid
        // key update of it can exist anywhere, so it is unreadable for good (recorded like a rejection, never re-offered)
        if (h.kind == EnvelopeCodec.KIND_EVENT && deadGen(rt, h.scope, h.gen)) return reject(rt, env)
        val key: ByteArray? = if (h.kind == EnvelopeCodec.KIND_KEY) null else {
            val k = rt.key(h.scope, h.gen)
            if (k == null) {
                val cur = rt.currentGen(h.scope)
                if (cur != null && h.gen > cur) { if (preInserted) return reject(rt, env); notePresent(rt, h); park(rt, bytes, h); return IngResult(Ing.PARKED, env) }
                // below the oldest generation held: a late joiner never gets old keys. A hole between held generations may still be filled.
                val lowest = rt.keys[h.scope]?.firstKey()
                if (lowest == null) { notePresent(rt, h); return refused(Ing.DROPPED) }
                if (h.gen >= lowest) {
                    // A hole between held generations is filled by its KeyUpdate's wrap or a grant, unless that KeyUpdate is here and wraps
                    // nothing for me: then no key of it ever comes (grants are only written for the current generation). Round 2: a
                    // member re-admitted while the organizer still had it as gone holds generations 1 and 5 but not 2 to 4; their
                    // events were refused, re-offered by every peer for as long as the group lives, and kept the sync "incomplete".
                    val wrapped = rt.updateWraps["${h.scope}:${h.gen}"]
                    if (wrapped == null || me in wrapped || rt.pendingGrants.any { it.scope == h.scope && it.gen == h.gen }) { notePresent(rt, h); return refused(Ing.DROPPED) }
                }
                // Signed by its writer and unreadable for good (no older key is ever handed out): recorded like a rejection, so no
                // peer sends it again on every new link and the sync status does not stay "incomplete" forever.
                store.putRejected(env); rt.vv.add(stream, h.seq)
                // group-decisions: in the control log such a row is unreadable *here* only (it is live on the phones that hold its key
                // and relayed from there), so it still belongs to the causal past this phone declares (authoritySeen)
                if (isControl) noteUnreadable(rt, h.writer, h.seq)
                return IngResult(Ing.UNREADABLE, env)
            }
            k
        }
        val payload = EnvelopeCodec.open(crypto, kdf, h, key) ?: return refused(Ing.DROPPED)
        if (payload.size > Limits.MAX_PAYLOAD_BYTES) return reject(rt, env)
        // a malformed payload of a type this build knows is refused, not stored as an opaque "unknown" event (C3)
        if (!decodesIfKnown(h, payload)) return reject(rt, env)
        val limit = cap(h.type)
        if (limit != null && h.writer != me && countedKey(rt, h.scope, h.writer, capKey(h.type)) >= limit) return reject(rt, env)

        if (outing != null && rt.outings[outing]?.state != OutingState.ACTIVE) markProjectionDirty(rt, outing)
        if (!preInserted) when (store.putEnvelope(env)) {
            PutResult.Duplicate -> { rt.vv.add(stream, h.seq); return IngResult(Ing.DUPLICATE, env) }
            PutResult.Conflict -> { store.recordEquivocation(env); rt.equivocators += h.writer; refreshState(); return IngResult(Ing.EQUIVOCATION, env) }
            PutResult.Inserted -> {}
        }
        rt.vv.add(stream, h.seq)
        power.eventsIn.incrementAndGet()
        if (limit != null) rt.counters.merge(Triple(h.scope, h.writer, capKey(h.type)), 1) { a, b -> a + b }
        mergeHlc(h.hlcMs)
        val ev = EventCodec.decode(h.type, payload, h.writer, h.seq, h.hlcMs, h.version) ?: GroupEvent.Unknown(h.writer, h.seq, h.hlcMs, h.type)
        apply(rt, env, ev, outing, own = false)
        return IngResult(Ing.APPLIED, env)
    }

    /** Type numbers this build interprets; anything else is stored and relayed as opaque (4.3), under one shared cap. */
    private val knownTypes = setOf(EventType.ROLE, EventType.HISTORY_GRANT, EventType.PROFILE, EventType.ENDORSE, EventType.REVOKE, EventType.KEY_UPDATE, EventType.OUTING_START,
        EventType.OUTING_LEAVE, EventType.MEMBERSHIP, EventType.FIX, EventType.TRACK_SUMMARY, EventType.FIND, EventType.FIND_EDIT,
        EventType.FIND_DELETE, EventType.ALARM, EventType.ALARM_CLEAR, EventType.COVERAGE, EventType.SWEEP_PLAN, EventType.SWEEP_CLAIM,
        EventType.DETECTOR_INFO, EventType.SEQ_SKIP, EventType.KEY_GRANT, EventType.SWEEP_ACCEPT, EventType.SWEEP_PART, EventType.OUTING_JOIN,
        EventType.NOOP)

    /** Counter key of a type: one shared key (-1) for every type this build does not know, so 230 type numbers are not 230 budgets. */
    private fun capKey(type: Int) = if (type in knownTypes) type else -1

    private fun decodesIfKnown(h: EnvelopeHeader, payload: ByteArray): Boolean =
        h.type !in knownTypes || EventCodec.decode(h.type, payload, h.writer, h.seq, h.hlcMs, h.version) != null

    private suspend fun countedKey(rt: GroupRuntime, scope: String, writer: MemberId, key: Int): Int =
        rt.counters.getOrPut(Triple(scope, writer, key)) {
            if (key >= 0) store.countLive(scope, writer, key) else (0..255).filter { it !in knownTypes }.sumOf { store.countLive(scope, writer, it) }
        }


    private suspend fun reject(rt: GroupRuntime, env: Envelope): IngResult {
        store.putRejected(env); rt.vv.add(env.stream, env.seq)
        return IngResult(Ing.REJECTED, env)
    }

    /** Re-offers parked envelopes until nothing more can be applied (after a roster or key change). */
    internal suspend fun drainParked(rt: GroupRuntime) {
        var progress = true; var rounds = 0
        // nothing parked can become acceptable without a roster or key change, and every try verifies a signature again
        while (progress && rt.parked.isNotEmpty() && rt.drainedEpoch != rt.parkEpoch && rounds++ < 8) {
            rt.drainedEpoch = rt.parkEpoch
            progress = false
            val items = rt.parked.toList(); rt.parked.clear(); rt.parkedBytes = 0; rt.parkedKeys.clear()
            for (p in items) {
                val r = ingest(p.bytes)
                if (r.kind != Ing.PARKED && r.kind != Ing.DROPPED && r.kind != Ing.UNREADABLE) { progress = true; links?.relayApplied(rt, listOfNotNull(r.env.takeIf { r.kind == Ing.APPLIED }), null) }
            }
        }
    }

    /** Test hook: runs one envelope through the full ingestion pipeline. */
    internal suspend fun ingestForTest(bytes: ByteArray): Ing = lock.withLock { val r = ingest(bytes); afterChange(); r.kind }

    // =====================================================================================================
    // Applying an event: indexes, projections, roster, keys, outings.
    // =====================================================================================================

    private val pendingTrack = HashMap<OutingId, ArrayList<TrackPoint>>()
    /** Synthetic summary points to remove because real fixes of their range arrived: (outing, writer, summary seq). */
    private val pendingSyntheticDrops = ArrayList<Triple<OutingId, MemberId, Long>>()

    // ---- incremental track cache for [outing]: loaded once, then only appended to ----
    private class TrackBuf(val pts: ArrayList<TrackPoint>) { var snap: List<TrackPoint>? = null }
    private val trackCache = HashMap<OutingId, HashMap<MemberId, TrackBuf>>()

    private fun cacheAdd(o: OutingId, list: List<TrackPoint>) {
        val m = trackCache[o] ?: return
        for (p in list) {
            val b = m.getOrPut(p.member) { TrackBuf(ArrayList()) }
            val i = java.util.Collections.binarySearch(b.pts, p, compareBy<TrackPoint> { it.seq })
            if (i >= 0) b.pts[i] = p else b.pts.add(-i - 1, p)
            b.snap = null
        }
    }

    private suspend fun tracksOf(rt: GroupRuntime, o: OutingId): Map<MemberId, List<TrackPoint>> {
        val m = trackCache.getOrPut(o) {
            HashMap<MemberId, TrackBuf>().also { map -> for (mem in rt.roster.members.keys) store.trackPoints(o, mem).takeIf { it.isNotEmpty() }?.let { map[mem] = TrackBuf(ArrayList(it)) } }
        }
        val out = HashMap<MemberId, List<TrackPoint>>()
        for ((mem, b) in m) if (b.pts.isNotEmpty()) out[mem] = b.snap ?: b.pts.toList().also { b.snap = it }
        return out
    }

    internal suspend fun apply(rt: GroupRuntime, env: Envelope, ev: GroupEvent, outing: OutingId?, own: Boolean) {
        rt.lastHeard[env.writer] = now(); rt.lastHeardMono[env.writer] = mono()
        // Only an event that opened under its generation shows the writer holds that key: a `KeyGrant` (kind 1, not encrypted) can name
        // any generation, and a departed member's inflated entry would make the organizer rekey for ever (see departedHoldsControlKey).
        if (env.scope == rt.id.hex && env.kind == EnvelopeCodec.KIND_EVENT) rt.memberGen.merge(env.writer, env.gen) { a, b -> maxOf(a, b) }
        // admitted under this generation: the Welcome handed the subject that key. A v5 endorsement is plain (its generation is a claim
        // then): never above the newest generation held here, so a claim cannot make every later rotation look tainted
        if (env.scope == rt.id.hex && ev is GroupEvent.Endorsed && (env.kind == EnvelopeCodec.KIND_EVENT || env.gen <= (rt.currentGen(rt.id.hex) ?: -1)))
            rt.memberGen.merge(ev.subject, env.gen) { a, b -> maxOf(a, b) }
        if (outing != null) rt.lastEventMs[outing] = mono()
        indexEvent(rt, ev, outing)
        when (ev) {
            is GroupEvent.Fix -> if (outing != null) queueTrack(rt, outing, ev)
            is GroupEvent.TrackSummary -> if (outing != null) projectSummary(rt, outing, ev)
            is GroupEvent.FindMade, is GroupEvent.FindEdited, is GroupEvent.FindDeleted -> if (outing != null) recomputeFind(rt, outing, findUuid(ev))
            is GroupEvent.AlarmRaised -> if (outing != null && !own) {
                val a = GroupAlarm(ev.writer, outing, ev.seq, ev.level, ev.tMs, ev.latE7, ev.lonE7, ev.doseNSvH, ev.kind)
                if (now() - ev.hlcMs < 10 * 60 * 1000) _alarms.tryEmit(a)
            }
            is GroupEvent.CoverageAdded -> if (outing != null) {
                store.addCoverage(outing, ev.gridId, ev.cells, ev.writer, ev.hlcMs)
                if (!own) _remoteCells.tryEmit(RemoteCells(ev.writer, ev.gridId, ev.cells))
            }
            is GroupEvent.SweepPlanned, is GroupEvent.SweepClaimed, is GroupEvent.SweepPlanPart, is GroupEvent.SweepAccepted -> if (outing != null) recomputeSweep(rt, outing, persist = true)
            is GroupEvent.Endorsed, is GroupEvent.Revoked, is GroupEvent.OrganizerTransferred, is GroupEvent.MemberLeft,
            is GroupEvent.ProfileChanged, is GroupEvent.Dissolved, is GroupEvent.RoleChanged -> if (outing == null) recomputeRoster(rt)
            // a key update is an authority event (16.2): the fold judges it, then it is adopted (or waits for its past)
            is GroupEvent.KeyUpdated -> { recomputeRoster(rt); onKeyUpdate(rt, ev) }
            is GroupEvent.HistoryGranted -> if (outing == null) onHistoryGrant(rt, ev)
            is GroupEvent.KeyGranted -> onKeyGrant(rt, ev)
            is GroupEvent.OutingStarted -> onOutingStarted(rt, ev, own)
            is GroupEvent.OutingLeft -> if (outing != null) {
                // an organizer (now or before, 16.1) ended it for everyone: every phone that has the event ends it at that event's time
                val o = rt.outings[outing]
                if (ev.reason == EventCodec.REASON_ENDED && ev.writer in rt.roster.organizerChain && o != null && o.state == OutingState.ACTIVE) endOuting(rt, o, ev.hlcMs)
                else onOutingLeft(rt, outing)
            }
            is GroupEvent.SeqSkipped, is GroupEvent.DetectorInfo, is GroupEvent.Noop, is GroupEvent.Unknown, is GroupEvent.AlarmCleared, is GroupEvent.OutingJoined -> {}
        }
    }

    private fun findUuid(ev: GroupEvent) = when (ev) {
        is GroupEvent.FindMade -> ev.findUuid; is GroupEvent.FindEdited -> ev.findUuid; is GroupEvent.FindDeleted -> ev.findUuid; else -> ""
    }

    private fun queueTrack(rt: GroupRuntime, outing: OutingId, f: GroupEvent.Fix) {
        // events whose own time is wildly off the writer's clock stay out of the time-based views (4.8)
        if (f.tMs > f.hlcMs + 24L * 3_600_000 || f.tMs < f.hlcMs - 7L * 24 * 3_600_000) return
        // a real fix inside a range that a track summary stands in for: the simplified trace of that summary goes
        for ((k, r) in rt.syntheticTracks.entries.toList()) if (k.first == outing && k.second == f.writer && f.seq in r) { rt.syntheticTracks.remove(k); pendingSyntheticDrops += k }
        pendingTrack.getOrPut(outing) { ArrayList() } += TrackPoint(f.writer, f.seq, f.tMs, f.latE7, f.lonE7, f.accDm, f.doseNSvH, f.cps)
        val stream = StreamId(outing.hex, f.writer)
        rt.compactedAt[stream]?.let { if (f.seq <= it) rt.compactDirty += stream }
    }

    /** Writes the queued track points (called at the end of every top-level operation). */
    internal suspend fun flushProjections() {
        // points first, then the drops: a summary and a real fix of its range applied in one go (a catch-up batch sends the newest
        // first, so the summary comes before its fixes) must not leave the summary's points behind once they are written
        if (pendingTrack.isNotEmpty()) {
            val copy = pendingTrack.entries.toList(); pendingTrack.clear()
            for ((o, pts) in copy) { store.putTrackPoints(o, pts); cacheAdd(o, pts) }
        }
        if (pendingSyntheticDrops.isNotEmpty()) {
            val drops = pendingSyntheticDrops.toList(); pendingSyntheticDrops.clear()
            for ((o, w, s) in drops) {
                val base = syntheticBase(s)
                if (base + SYNTH_SPAN - 1 >= 0) continue // never a real fix's seq (R7)
                store.deleteTrackPointRange(o, w, base, base + SYNTH_SPAN - 1)
                trackCache[o]?.get(w)?.let { b -> b.pts.removeAll { it.seq in base until base + SYNTH_SPAN }; b.snap = null }
            }
        }
    }

    private fun syntheticBase(summarySeq: Long): Long = (summarySeq - (1L shl 40)) * SYNTH_SPAN

    /**
     * A late joiner never holds the fixes a member compacted away (or wrote before this phone joined); their `TrackSummary` is all
     * there is. It is shown as synthetic points with seq `(summarySeq - 2^40) * 4096 + i` (always negative: sorted before real fixes),
     * unless this phone has real points in the summarised range; real fixes arriving later replace the simplified trace.
     */
    private suspend fun projectSummary(rt: GroupRuntime, outing: OutingId, s: GroupEvent.TrackSummary) {
        // a summary seq of 2^40 or more would put the synthetic points onto real fix seqs (and their later drop would delete real points)
        if (s.points.isEmpty() || s.fromSeq < 1 || s.seq >= MAX_SEQ) return
        flushProjections()
        val have = store.trackPoints(outing, s.writer)
        if (have.any { it.seq in s.fromSeq..s.toSeq }) return
        val base = syntheticBase(s.seq)
        if (have.any { it.seq in base until base + SYNTH_SPAN }) return
        val pts = s.points.mapIndexed { i, p -> TrackPoint(s.writer, base + i, p.tMs, p.latE7, p.lonE7, 0) }
        rt.syntheticTracks[Triple(outing, s.writer, s.seq)] = s.fromSeq..s.toSeq
        pendingTrack.getOrPut(outing) { ArrayList() } += pts
    }

    /** Per-find recompute from all of its events in the owner's seq order (section 4.1). */
    private suspend fun recomputeFind(rt: GroupRuntime, outing: OutingId, uuid: String) {
        val h = rt.findHist[outing to uuid] ?: return
        val owner = (h.made.minWithOrNull(compareBy({ it.writer.hex }, { it.seq })) ?: return).writer
        // The owner's own log in seq order decides (4.1): a `Find` written after a `FindDelete` shares a withdrawn find again (Private,
        // then Group), a `FindDelete` after the latest `Find` withdraws it; edits count from the latest `Find`, which carries every field.
        val made = h.made.filter { it.writer == owner }.maxBy { it.seq }
        // A find uuid is visible to the whole group, so any member can write a `Find` with someone else's uuid. No arrival-order-free
        // rule can tell the real owner from the copycat (writer ids are chosen, hlc is the writer's claim), so a uuid claimed by more
        // than one writer is withdrawn everywhere: never shown, never publishable. Otherwise a member with a smaller id would take over
        // another member's find (position, dose, its publishable flag) and unlock public sharing of copies friends kept of it.
        val contested = h.made.any { it.writer != owner }
        val deleted = contested || h.deletes.any { it.writer == owner && it.seq > made.seq }
        var name = made.name; var note = made.note; var photos = made.photoBlobs; var publishable = made.publishable
        for (e in h.edits.filter { it.writer == owner && it.seq > made.seq }.sortedBy { it.seq }) {
            e.name?.let { name = it }; e.note?.let { note = it }; e.photoBlobs?.let { photos = it }; e.publishable?.let { publishable = it }
        }
        store.upsertFind(GroupFind(uuid, outing, owner, made.tMs, made.latE7, made.lonE7, made.accDm, name, note,
            made.peakDoseNSvH, made.peakCps, made.ratioMilli, made.band, photos, deleted, savedFindId = rt.kept[uuid], publishable = publishable && !contested))
    }

    private class PlanCand(val plan: SweepPlan, val hlc: Long, val writer: MemberId)

    /**
     * Folds the plan events of an outing into one [SweepState] per plan id (claims and acceptances are per plan), and publishes the
     * newest plan as [sweep]. Plans split over several parts count only when complete (all-or-nothing); a plan whose clock is far
     * ahead of this phone's is not eligible yet ([GroupConfig.sweepMaxFutureMs]) and is re-evaluated on every tick.
     */
    private suspend fun recomputeSweep(rt: GroupRuntime, outing: OutingId, persist: Boolean) {
        val evs = rt.sweepEvents[outing] ?: return
        val limit = maxOf(hlc, now()) + config.sweepMaxFutureMs
        val cands = ArrayList<PlanCand>()
        for (p in evs) if (p is GroupEvent.SweepPlanned) cands += PlanCand(p.plan, p.hlcMs, p.writer)
        for ((k, ps) in evs.filterIsInstance<GroupEvent.SweepPlanPart>().groupBy { it.writer to it.planId }) {
            val count = ps.maxByOrNull { it.seq }!!.count
            val byIdx = ps.filter { it.count == count }.groupBy { it.index }.mapValues { (_, l) -> l.maxByOrNull { it.seq }!! }
            if (!(0 until count).all { it in byIdx }) continue
            val bytes = (0 until count).map { byIdx.getValue(it).chunk }.fold(ByteArray(0)) { a, c -> a + c }
            val plan = SweepPlanWire.decode(bytes)?.takeIf { it.planId == k.second } ?: continue
            cands += PlanCand(plan, byIdx.values.maxOf { it.hlcMs }, k.first)
        }
        var deferred = false
        val eligible = cands.filter { if (it.hlc > limit) { deferred = true; false } else true }
        if (deferred) rt.sweepWatch += outing else rt.sweepWatch -= outing
        val answers = HashMap<Pair<String, MemberId>, GroupEvent.SweepAccepted>()
        for (a in evs.filterIsInstance<GroupEvent.SweepAccepted>()) {
            if (rt.roster.members[a.writer]?.state != MemberState.ACTIVE) continue
            val cur = answers[a.planId to a.writer]
            if (cur == null || compareValuesBy(a, cur, { it.hlcMs }, { it.seq }) > 0) answers[a.planId to a.writer] = a
        }
        val claimEvs = evs.filterIsInstance<GroupEvent.SweepClaimed>()
        val states = LinkedHashMap<String, SweepState>()
        for ((id, group) in eligible.groupBy { it.plan.planId }) {
            val c = group.maxWithOrNull(compareBy({ it.hlc }, { it.writer.hex })) ?: continue
            val last = HashMap<Int, GroupEvent.SweepClaimed>()
            for (cl in claimEvs) {
                if (cl.planId != id) continue
                val cur = last[cl.line]
                if (cur == null || compareValuesBy(cl, cur, { it.hlcMs }, { it.writer.hex }) > 0) last[cl.line] = cl
            }
            val claims = last.filterValues { it.claim }.mapValues { it.value.writer }
            val acc = HashSet<MemberId>(); val dec = HashSet<MemberId>(); acc += c.writer
            for ((key, a) in answers) if (key.first == id && key.second != c.writer) (if (a.accept) acc else dec) += key.second
            states[id] = SweepState(outing, c.plan, c.hlc, c.writer, claims, acc, dec)
        }
        val active = states.values.maxWithOrNull(compareBy({ it.planHlcMs }, { it.planWriter.hex })) ?: return
        if (persist) store.saveSweep(outing, active)
        if (rt.outings[outing]?.state == OutingState.ACTIVE) { _sweep.value = active; _sweepPlans.value = states }
    }

    // ---- outings ----
    /**
     * [ev]'s writer was a member when it wrote it, judged from the writer's own log so that every phone decides the same whatever
     * arrived first: an outing started before its starter left the group (lower seq than the `MemberLeft`) stays valid on a phone that
     * heard of the leave first.
     */
    private fun wroteWhileMember(rt: GroupRuntime, ev: GroupEvent): Boolean {
        val m = rt.roster.members[ev.writer] ?: return false
        if (m.state == MemberState.ACTIVE) return true
        // a removed member's outing stays ignored whatever its seq: no rekey need ever have covered it, and its key is theirs
        if (m.state != MemberState.LEFT) return false
        val leftAt = rt.controlEvents.filter { it is GroupEvent.MemberLeft && it.writer == ev.writer }.minOfOrNull { it.seq } ?: return true
        return ev.seq < leftAt
    }

    private suspend fun onOutingStarted(rt: GroupRuntime, ev: GroupEvent.OutingStarted, own: Boolean) {
        if (rt.outings.containsKey(ev.outingId) || !wroteWhileMember(rt, ev) || !boundOuting(rt, ev)) return
        val scope = ev.outingId.hex
        val key = if (ev.writer == me) rt.key(scope, 0) else ev.wraps.firstOrNull { it.member == me }?.let { kdf.unwrap(it, scope, 0) }
        // no wrap for me: a grant of its first key may already be here, waiting for this start's key check (group-orgs: the grant used
        // to stay pending for good when it arrived first, so a member who joined during a split never read the other part's outing)
        if (key == null) { retryGrants(rt); return }
        if (!MessageDigest.isEqual(kdf.keyCheck(key), ev.keyCheck)) return
        registerOuting(rt, ev, key)
    }

    /** Registers the outing [ev] starts once its generation-0 [key] is here; false when its sealed metadata does not open under it. */
    private suspend fun registerOuting(rt: GroupRuntime, ev: GroupEvent.OutingStarted, key: ByteArray): Boolean {
        val (name, startMs) = outingMeta(rt.id, ev, key) ?: return false
        val scope = ev.outingId.hex
        rt.keys.getOrPut(scope) { java.util.TreeMap() }[0] = key
        store.saveKey(rt.id, scope, 0, key)
        val o = Outing(ev.outingId, rt.id, name, startMs, null, ev.writer, 0, OutingState.ACTIVE, null, ev.writer == me)
        rt.outings[o.id] = o; rt.lastEventMs[o.id] = mono(); rt.pendingStarts.remove(o.id)
        store.saveOuting(o)
        keysChanged(rt)
        return true
    }

    /** Seals an outing's name and start under its generation-0 key (envelope v5, 4.3): the control key does not read them. */
    private fun sealOutingMeta(group: GroupId, id: OutingId, outingKey: ByteArray, name: String, startMs: Long): ByteArray {
        val nonce = crypto.random(12)
        return nonce + crypto.seal(kdf.outingMetaKey(outingKey), nonce, kdf.outingMetaAad(group, id, me), EventCodec.encodeOutingMeta(name, startMs))
    }

    /** Name and start of the outing [ev] starts: in the clear before v5, else opened with its generation-0 [key] (null if that fails). */
    private fun outingMeta(group: GroupId, ev: GroupEvent.OutingStarted, key: ByteArray): Pair<String, Long>? {
        val meta = ev.sealedMeta ?: return ev.name to ev.startMs
        val plain = try {
            crypto.open(kdf.outingMetaKey(key), meta.copyOfRange(0, 12), kdf.outingMetaAad(group, ev.outingId, ev.writer), meta.copyOfRange(12, meta.size))
        } catch (_: Exception) { null } ?: return null
        return EventCodec.decodeOutingMeta(plain)
    }

    /**
     * Round-2 security: an outing id is `H(group, starter, key check, start)` ([Kdf.outingId]). Any member sees an `OutingStarted` and
     * could copy its id into a claim of its own with its own key; the first claim to arrive used to win, so phones disagreed on the key
     * and the copier's receivers encrypted their outing data under the copier's key. A copy cannot be bound to the copier.
     * v5 (sealed name and start): `H(group, starter, key check)` ([Kdf.sealedOutingId]), checkable without the outing's key.
     */
    private fun boundOuting(rt: GroupRuntime, ev: GroupEvent.OutingStarted): Boolean =
        ev.outingId == (if (ev.sealedMeta != null) kdf.sealedOutingId(rt.id, ev.writer, ev.keyCheck) else kdf.outingId(rt.id, ev.writer, ev.keyCheck, ev.startMs))

    private fun wroteLeave(rt: GroupRuntime, outing: OutingId): Boolean = rt.outingLeft[outing]?.contains(me) == true

    private suspend fun onOutingLeft(rt: GroupRuntime, outing: OutingId) {
        val o = rt.outings[outing] ?: return
        if (o.state != OutingState.ACTIVE) {
            // a leave that arrives after this phone ended the outing (it had not yet heard that the leaver took part) moves the end
            // time to where the other phones have it
            val last = rt.outingLeaveHlc[outing]
            if (last != null && o.endMs != null && last > o.endMs) { val n = o.copy(endMs = last); rt.outings[outing] = n; store.saveOuting(n) }
            return
        }
        if (rt.outingLeft[outing] == null) return // no leave of this outing known yet (an early return, not a lost assignment)
        // Round 2 (concurrent outings): ended when nobody active takes part any more (every participant left), no longer when every
        // member of the group left: a group that split into two outings never left the other one, so both ran on for 12 h. The end
        // time is the last leave's own time, the same on every phone that has the leaves.
        if (rt.roster.activeMembers().none { rt.participates(o, it.id) }) endOuting(rt, o, rt.outingLeaveHlc[outing])
    }

    internal suspend fun endOuting(rt: GroupRuntime, o: Outing, endAt: Long? = null) {
        // An outing that ends here without my leave (idle auto-close) still gets my own track summary: only a stream's writer can
        // summarise it, and compaction needs the summary (4.6). After a dissolve the keys are already gone and nothing is written.
        if (o.participating && !rt.left && !rt.roster.dissolved && rt.currentGen(o.id.hex) != null && !wroteLeave(rt, o.id)) writeTrackSummaryAndLeave(rt, o, EventCodec.REASON_DONE)
        val ended = (rt.outings[o.id] ?: o).copy(state = OutingState.ENDED, endMs = o.endMs ?: endAt ?: now(), participating = false)
        rt.outings[o.id] = ended; store.saveOuting(ended)
    }

    // ---- keys ----
    /** Adopts [key] for ([scope], [gen]) after it matched the published check (if any). */
    private suspend fun adoptKey(rt: GroupRuntime, scope: String, gen: Int, key: ByteArray) {
        // a group I left (or was removed from, or that was dissolved) never gets a key again: rejoining needs a new Welcome
        if (rt.key(scope, gen) != null || rt.left || deadGen(rt, scope, gen)) return
        rt.keys.getOrPut(scope) { java.util.TreeMap() }[gen] = key
        store.saveKey(rt.id, scope, gen, key)
        // an outing known only from its start (no wrap for me there) becomes readable through a grant of its first key
        rt.pendingStarts.entries.firstOrNull { it.key.hex == scope }?.let { (_, ev) ->
            if (gen == 0 && rt.outings[ev.outingId] == null && wroteWhileMember(rt, ev) && MessageDigest.isEqual(kdf.keyCheck(key), ev.keyCheck) &&
                registerOuting(rt, ev, key)) return
        }
        if (scope == rt.id.hex) { if (gen > rt.group.controlGen) { rt.group = rt.group.copy(controlGen = gen); store.saveGroup(rt.group) } }
        else rt.outings.entries.firstOrNull { it.key.hex == scope }?.let { (id, o) -> if (gen > o.gen) { val n = o.copy(gen = gen); rt.outings[id] = n; store.saveOuting(n) } }
        keysChanged(rt)
    }

    private fun keysChanged(rt: GroupRuntime) { rt.parkEpoch++; links?.onKeysChanged(rt) }

    private suspend fun onKeyUpdate(rt: GroupRuntime, ev: GroupEvent.KeyUpdated) {
        val w = rt.roster.members[ev.writer] ?: return
        // group-orgs (16.2): any organizer may rotate; the update must be valid in its own past, and waits while that past is missing
        val id = Authority.idOf(ev)
        if (id in rt.roster.pendingAuthority) { if (rt.pendingKeyUpdates.none { Authority.idOf(it) == id }) rt.pendingKeyUpdates += ev; return }
        if (id !in rt.roster.authorized) return
        // an organizer that left keeps no power to hand out keys it chose (it would read everything the members then write)
        if (!wroteWhileMember(rt, ev)) return
        if (!isKnownScope(rt, ev.scope)) return
        if (w.id == me && rt.key(ev.scope, ev.newGen) != null) { retryGrants(rt); return }
        val wrap = ev.wraps.firstOrNull { it.member == me }
        if (wrap != null) {
            val key = kdf.unwrap(wrap, ev.scope, ev.newGen)
            if (key != null && MessageDigest.isEqual(kdf.keyCheck(key), ev.keyCheck)) adoptKey(rt, ev.scope, ev.newGen, key)
        }
        retryGrants(rt)
    }

    private fun isKnownScope(rt: GroupRuntime, scope: String) = scope == rt.id.hex || rt.outings.keys.any { it.hex == scope }

    private suspend fun onKeyGrant(rt: GroupRuntime, ev: GroupEvent.KeyGranted) { if (registerGrant(rt, ev)) retryGrants(rt) }

    /** Notes a grant (applied now, or re-read at load); true when it carries a key this phone still lacks. */
    private fun registerGrant(rt: GroupRuntime, ev: GroupEvent.KeyGranted): Boolean {
        if (rt.roster.members[ev.writer]?.state != MemberState.ACTIVE) return false
        // only a writer who may grant (the organizer, or the one who endorsed the subject) and a well-formed wrap count: otherwise any member could suppress an honest grant
        if (ev.wrap.member != ev.subject || !(ev.writer in rt.roster.organizerChain || rt.roster.endorsedBy[ev.subject] == ev.writer)) return false
        // Only the organizer's grant (or my own) stops this phone from granting too: an endorser's wrap cannot be checked by anyone but
        // the subject, and a garbage one used to stop the organizer's real grant, leaving the subject on the old key for good.
        if (rt.roster.isOrganizer(ev.writer) || ev.writer == me) rt.grantedKeys += "${ev.scope}:${ev.gen}:${ev.subject}"
        if (ev.subject != me || rt.key(ev.scope, ev.gen) != null) return false
        if (rt.pendingGrants.none { it.writer == ev.writer && it.seq == ev.seq }) rt.pendingGrants += ev
        return true
    }

    private suspend fun retryGrants(rt: GroupRuntime) {
        val it = rt.pendingGrants.iterator()
        val todo = ArrayList<GroupEvent.KeyGranted>()
        while (it.hasNext()) { val g = it.next(); if (rt.keyChecks.containsKey("${g.scope}:${g.gen}") && !beforeMyWindow(rt, g)) { todo += g; it.remove() } }
        for (g in todo) {
            val key = kdf.unwrap(g.wrap, g.scope, g.gen) ?: continue
            if (MessageDigest.isEqual(kdf.keyCheck(key), rt.keyChecks.getValue("${g.scope}:${g.gen}"))) adoptKey(rt, g.scope, g.gen, key)
        }
    }

    // =====================================================================================================
    // Roster
    // =====================================================================================================

    private fun seedOrganizer(rt: GroupRuntime): MemberId =
        rt.seed.firstOrNull { it.role == Role.ORGANIZER }?.id ?: rt.group.organizer

    private fun foldRoster(rt: GroupRuntime): RosterState {
        // members my Welcome listed as already gone come back only through an endorsement written after mine
        val mine = rt.controlEvents.filterIsInstance<GroupEvent.Endorsed>().filter { it.subject == me && it.writer != me }.maxOfOrNull { it.hlcMs }
        val known = HashSet<MemberId>().apply { rt.seed.forEach { add(it.id) }; rt.controlEvents.forEach { add(it.writer); if (it is GroupEvent.Endorsed) add(it.subject) } }
        val prefixes = HashMap<MemberId, Long>()
        val held = { m: MemberId, seq: Long -> seq <= 0 || m !in known || prefixes.getOrPut(m) { heldPrefix(rt, m) } >= seq }
        return RosterFold.fold(rt.seed, seedOrganizer(rt), rt.id.hex, rt.controlEvents, seedLeftHlc = mine ?: Long.MAX_VALUE,
            held = held, seedSeen = rt.seedSeen, keyUpdates = rt.keyUpdateEvents, self = me)
    }

    private fun notePresent(rt: GroupRuntime, h: EnvelopeHeader) {
        if (h.scope != rt.id.hex) return
        val st = StreamId(h.scope, h.writer)
        val cur = rt.presentUnread[st] ?: RangeSet.EMPTY
        if (cur.ranges.size < 256) rt.presentUnread[st] = cur.add(h.seq)
    }

    /** How far [m]'s control log is held here without a gap (rejected, unreadable and `SeqSkip`-declared seqs count). */
    internal fun heldPrefix(rt: GroupRuntime, m: MemberId): Long {
        val st = StreamId(rt.id.hex, m)
        var r = rt.vv.ranges(st)
        rt.skips[st]?.let { sk -> for (x in sk.ranges) r = r.add(x.first, x.last) }
        rt.presentUnread[st]?.let { p -> for (x in p.ranges) r = r.add(x.first, x.last) }
        val first = r.ranges.firstOrNull() ?: return 0L
        return if (first.first <= 1) first.last else 0L
    }

    /**
     * The causal past of an authority event I write now (16.2): per member, how far I hold its control log without a gap in **live** rows
     * (and `SeqSkip`-declared holes). Rows I rejected (over a cap, beyond a removal's cutoff, unreadable) are never sent on, so a phone
     * that did not get them from their writer could never hold that past: they end the prefix (a lower bound of what I saw).
     */
    internal suspend fun authoritySeen(rt: GroupRuntime): Map<MemberId, Long> {
        val ids = LinkedHashSet<MemberId>(); rt.seed.forEach { ids += it.id }; ids += rt.roster.members.keys; ids += me
        for (e in rt.controlEvents) ids += e.writer
        val out = HashMap<MemberId, Long>()
        for (m in ids) { val p = livePrefix(rt, m); if (p > 0) out[m] = p }
        return out.entries.sortedByDescending { it.value }.take(Limits.MAX_SEEN).associate { it.key to it.value }
    }

    private suspend fun livePrefix(rt: GroupRuntime, m: MemberId): Long {
        val st = StreamId(rt.id.hex, m)
        // `SeqSkip`-declared holes, and rows rejected only because this phone cannot read them (group-decisions): a member admitted after a
        // control rotation holds the older control events that way, and without them its past stopped before the first one, so nothing it
        // wrote as an organizer (promoted later) was ever valid on any phone
        var skips = rt.skips[st] ?: RangeSet.EMPTY
        rt.unreadableHere[m]?.let { u -> for (x in u.ranges) skips = skips.add(x.first, x.last) }
        var next = 1L
        while (true) {
            while (skips.contains(next)) next++
            val page = store.envelopes(st, next, Long.MAX_VALUE, 500)
            if (page.isEmpty()) return next - 1
            for (env in page) {
                while (skips.contains(next) && next < env.seq) next++
                if (env.seq != next) return next - 1
                next++
            }
        }
    }

    /** Before an authority event: my hybrid clock above every authority event I hold, so my event sorts after its past (16.2). */
    internal suspend fun liftForAuthority(rt: GroupRuntime) {
        val top = maxOf(rt.controlEvents.filter { it is GroupEvent.RoleChanged || it is GroupEvent.Revoked || it is GroupEvent.Dissolved }.maxOfOrNull { it.hlcMs } ?: 0L,
            rt.keyUpdateEvents.maxOfOrNull { it.hlcMs } ?: 0L)
        if (top > 0) raiseHlc(top + 1)
    }

    private fun readSeenMap(b: ByteArray): Map<MemberId, Long>? = try {
        val r = ByteReader(b); val out = LinkedHashMap<MemberId, Long>()
        repeat(r.varintInt(Limits.MAX_SEEN)) { out[MemberId.of(r.raw(16))] = r.varint() }; out
    } catch (_: WireException) { null }

    internal fun encodeSeenMap(m: Map<MemberId, Long>): ByteArray {
        val w = ByteWriter().varint(m.size); for ((id, s) in m) w.raw(id.bytes()).varint(s); return w.toByteArray()
    }

    /** Lifts the hybrid clock to at least [v] (an inviter re-admitting a member who left endorses it above the leave, see RosterFold). */
    internal suspend fun raiseHlc(v: Long) { if (v > hlc) { hlc = v; if (hlc >= hlcPersisted) { hlcPersisted = hlc + config.hlcReserveMs; store.saveHlc(hlcPersisted) } } }

    private fun recomputeRosterQuiet(rt: GroupRuntime) { rt.roster = foldRoster(rt); rt.parkEpoch++ }

    private suspend fun recomputeRoster(rt: GroupRuntime) {
        var refold = false
        val before = rt.roster
        val st = foldRoster(rt)
        rt.roster = st; rt.parkEpoch++
        for (m in st.members.values) {
            val old = before.members[m.id]
            if (old == null || old.state != m.state || old.name != m.name || old.colourArgb != m.colourArgb || old.role != m.role) store.upsertMember(rt.id, m.copy(lastHeardMs = rt.lastHeard[m.id]))
        }
        if (st.organizer != rt.group.organizer || st.dissolved != rt.group.dissolved) {
            rt.group = rt.group.copy(organizer = st.organizer, dissolved = st.dissolved); store.saveGroup(rt.group)
        }
        for (m in st.members.values) {
            if (!before.members.containsKey(m.id) && st.viaRevoked(m.id) && rt.lateAdmits.add(m.id)) saveLate(rt)
            val was = before.members[m.id]?.state
            // a second removal by another organizer can only lower a cutoff (16.3): purge again down to it
            if (m.state == MemberState.REVOKED && (was != MemberState.REVOKED || before.cutoffs[m.id] != st.cutoffs[m.id])) { if (onRevoked(rt, m.id)) refold = true }
            if (m.id == me && m.state != MemberState.ACTIVE && was == MemberState.ACTIVE) onRemovedMe(rt)
        }
        // Round 2: my endorsement no longer counts (two members admitted somebody at the same time when the group was nearly full, and
        // the fold keeps the earlier one; or my inviter's endorsement came after its own removal): I am not a member, whatever my Welcome said.
        if (before.members[me]?.state == MemberState.ACTIVE && st.members[me] == null) onRemovedMe(rt)
        if (st.dissolved && !before.dissolved) onDissolved(rt)
        // key updates that were waiting for their past
        if (rt.pendingKeyUpdates.isNotEmpty()) {
            val ready = rt.pendingKeyUpdates.filter { Authority.idOf(it) !in st.pendingAuthority }
            rt.pendingKeyUpdates.removeAll(ready.toSet())
            for (k in ready) onKeyUpdate(rt, k)
        }
        if (st.organizers != before.organizers) rt.rekeySince = null
        links?.onRosterChanged(rt)
        if (refold) recomputeRoster(rt)
    }

    /**
     * A key generation that can never be valid (group-decisions, found by random seed 1954): its tag ([nextGen]) is the tag of exactly one
     * member, that member is removed with a cutoff the removal lists for [scope], this phone holds its log of [scope] without a gap up to
     * that cutoff, and no key update of [gen] by it is in that prefix. Its key update, if it exists, lies beyond the cutoff (written while a concurrent removal of an
     * organizer was under way, 16.3): every phone drops it. Every phone decides this alike from what it holds, including one that never
     * received that key update (rejected rows are not relayed).
     */
    internal fun deadGen(rt: GroupRuntime, scope: String, gen: Int): Boolean {
        if ((gen ushr 16) == 0 || rt.roster.cutoffs.isEmpty()) return false
        val tag = gen and 0xFFFF
        val ids = (rt.roster.members.keys + rt.roster.cutoffs.keys).filter { val b = it.bytes(); (((b[0].toInt() and 0xFF) shl 8) or (b[1].toInt() and 0xFF)) == tag }
        val m = ids.distinct().singleOrNull() ?: return false
        // only a scope the removal lists: an unlisted one reads as cutoff 0, which would kill a generation the member created validly in
        // an outing the remover never held (its key updates there are dropped too, but honest members wrote under them)
        val cut = rt.roster.cutoffs[m]?.get(scope) ?: return false
        if (rt.keyUpdateEvents.any { it.writer == m && it.scope == scope && it.newGen == gen }) return false
        if (cut <= 0) return true
        val first = rt.vv.ranges(StreamId(scope, m)).ranges.firstOrNull() ?: return false
        return first.first <= 1 && first.last >= cut
    }

    /**
     * A phone that adopted such a generation before the removal arrived (it was linked to the organizer that rotated) drops it and turns
     * what it holds under it into rejected rows, its own events included: nobody else can ever read them (and the removed member holds
     * the key). Accepted loss (2.7); a member's own survey stays in its local session.
     */
    private suspend fun sweepDeadGens(rt: GroupRuntime) {
        if (rt.roster.cutoffs.isEmpty() || rt.left) return
        var refold = false
        for (scope in rt.scopes()) {
            val dead = rt.keys[scope]?.keys?.filter { deadGen(rt, scope, it) }.orEmpty()
            if (dead.isEmpty()) continue
            for (g in dead) rt.keys[scope]?.remove(g)
            val purged = HashSet<Pair<MemberId, Long>>()
            for (stream in store.streams(rt.id).filter { it.scope == scope }) {
                var from = 1L
                while (true) {
                    val page = store.envelopes(stream, from, Long.MAX_VALUE, 500)
                    if (page.isEmpty()) break
                    for (env in page) if (env.kind == EnvelopeCodec.KIND_EVENT && env.gen in dead) { store.putRejected(env); purged += env.writer to env.seq }
                    from = page.last().seq + 1
                }
            }
            if (purged.isEmpty()) continue
            linkLog.add("${now()} dropped key generation(s) $dead of ${scope.take(8)}: ${purged.size} events"); if (linkLog.size > 50) linkLog.removeAt(0)
            if (scope == rt.id.hex) { if (rt.controlEvents.removeAll { (it.writer to it.seq) in purged }) refold = true }
            else rebuildOutingProjections(rt, OutingId(scope))
        }
        if (refold) recomputeRoster(rt)
    }

    /** Returns true when authority-relevant events of [member] were cut away (the roster must be folded again without them). */
    private suspend fun onRevoked(rt: GroupRuntime, member: MemberId): Boolean {
        var refold = false
        for (scope in rt.scopes()) {
            val cutoff = rt.roster.cutoff(member, scope) ?: continue
            val purged = store.purgeAbove(StreamId(scope, member), cutoff)
            if (purged > 0 && scope != rt.id.hex) rebuildOutingProjections(rt, OutingId(scope))
            // group-orgs: what the removed member wrote beyond its cutoff goes from the in-memory indexes too, as it does from the store
            // (a phone that applied its promotions before the removal arrived kept them in memory and folded other organizers than the rest)
            if (scope == rt.id.hex && rt.controlEvents.removeAll { it.writer == member && it.seq > cutoff }) refold = true
            if (rt.keyUpdateEvents.removeAll { it.writer == member && it.scope == scope && it.seq > cutoff }) refold = true
        }
        return refold
    }

    private suspend fun onRemovedMe(rt: GroupRuntime) {
        if (rt.leaving) return // my own leave: the keys go once a peer has the event (finishLeave)
        // I was revoked: nothing new can be read; keep the data, drop the keys.
        for (scope in rt.scopes()) { store.deleteKeys(rt.id, scope); rt.keys.remove(scope) }
        rt.left = true
        endOpenOutingsOfPastGroup(rt)
    }

    private suspend fun onDissolved(rt: GroupRuntime) {
        val mine = rt.controlEvents.filterIsInstance<GroupEvent.Dissolved>().filter { it.writer == me }.maxOfOrNull { it.seq }
        if (mine != null && !rt.left) {
            // My own dissolve: like a leave, the control key and a minimal link stay until a peer holds the event (or the linger time is
            // over, see tickL/finishLeave); dropping them at once could leave the `Dissolved` event on this phone only.
            for ((_, o) in rt.outings.toList()) if (o.state == OutingState.ACTIVE) endOuting(rt, o)
            // G-7: nobody else is in the group, so nobody can hand the event on: no linger ("deleted once a friend has heard" never came)
            if (rt.roster.activeMembers().none { it.id != me }) { finishLeave(rt); return }
            rt.leaving = true; rt.leaveSeq = mine; rt.leaveSince = mono()
            return
        }
        for (scope in rt.scopes()) { store.deleteKeys(rt.id, scope); rt.keys.remove(scope) }
        rt.left = true
        for ((id, o) in rt.outings.toList()) if (o.state == OutingState.ACTIVE) endOuting(rt, o)
    }

    /** Wipes and recomputes every projection of an outing from the stored events (after a purge). */
    internal suspend fun rebuildOutingProjections(rt: GroupRuntime, outing: OutingId) {
        // A crash anywhere below leaves the projections half-built: the outing is rebuilt again at the next start (round 2; a rebuild
        // after a revocation purge or "Free space" of an outing nobody marked dirty used to stay half-built).
        markProjectionDirty(rt, outing)
        // Positions whose payload was compacted away cannot be re-derived: their points are never deleted (round 2, data review). They
        // used to be read into memory, the whole track wiped and the points written back at the end, so a kill in between lost the
        // compacted part of every member's track for good. Synthetic summary points (negative seqs) are re-derived like the rest.
        val trackMembers = (store.streams(rt.id).filter { it.scope == outing.hex }.map { it.member } + rt.roster.members.keys).toSet()
        for (m in trackMembers) {
            val below = store.compactedBelow(StreamId(outing.hex, m))
            // a removed member's points beyond its cutoff go, compacted or not (their rows were purged)
            val keepTo = minOf(below, rt.roster.cutoff(m, outing.hex) ?: below)
            if (keepTo > 0) { store.deleteTrackPointRange(outing, m, keepTo + 1, Long.MAX_VALUE); store.deleteTrackPointRange(outing, m, Long.MIN_VALUE, 0) }
            else store.deleteTrackPoints(outing, m)
        }
        store.deleteFinds(outing); store.deleteCoverage(outing); store.saveSweep(outing, null)
        rt.findHist.keys.removeAll { it.first == outing }; rt.sweepEvents.remove(outing); rt.alarms.remove(outing)
        rt.summaries.keys.removeAll { it.scope == outing.hex }; rt.outingLeft.remove(outing)
        pendingTrack.remove(outing); trackCache.remove(outing)
        rt.syntheticTracks.keys.removeAll { it.first == outing }
        for (stream in store.streams(rt.id).filter { it.scope == outing.hex }) {
            var from = 1L
            while (true) {
                val page = store.envelopes(stream, from, Long.MAX_VALUE, 500)
                if (page.isEmpty()) break
                for (env in page) {
                    val ev = decodeStored(rt, env) ?: continue
                    indexEvent(rt, ev, outing)
                    when (ev) {
                        is GroupEvent.Fix -> queueTrack(rt, outing, ev)
                        is GroupEvent.CoverageAdded -> store.addCoverage(outing, ev.gridId, ev.cells, ev.writer, ev.hlcMs)
                        else -> {}
                    }
                }
                from = page.last().seq + 1
            }
        }
        for ((k, _) in rt.findHist.toList()) if (k.first == outing) recomputeFind(rt, outing, k.second)
        recomputeSweep(rt, outing, persist = true)
        flushProjections()
        // summaries last: they only stand in where this phone holds no real points
        for ((stream, sums) in rt.summaries.entries.toList()) if (stream.scope == outing.hex) for (s in sums.toList()) projectSummary(rt, outing, s)
        flushProjections()
        if (rt.dirtyOutings.remove(outing.hex)) saveDirty(rt)
    }

    // =====================================================================================================
    // Writing own events (store-before-send, seq blocks, hybrid clock)
    // =====================================================================================================

    private val allocs = HashMap<StreamId, SeqAlloc>()
    private val MAX_SEQ = 1L shl 40
    /** Plaintext bytes of one history bundle (a `HistoryGrant` stays well below the 32 kB envelope cap). */
    private val HISTORY_BUNDLE_BYTES = 20_000
    /** Largest jump above this phone's own reservation that a peer's report of my stream may cause (R7). */
    private val MAX_SEQ_BUMP = 1_000_000L
    private val SYNTH_SPAN = 4096L

    private suspend fun allocSeq(rt: GroupRuntime, scope: String): Long {
        val stream = StreamId(scope, me)
        var a = allocs[stream]
        if (a == null) {
            val reserved0 = store.seqReserved(stream)
            val lastStored = rt.vv.maxSeq(stream)
            val base = maxOf(reserved0, lastStored, rt.peerFloor[stream] ?: 0L)
            val end = store.reserveSeqBlock(stream, config.seqBlock, atLeast = base + config.seqBlock)
            a = SeqAlloc(base + 1, end); allocs[stream] = a
            if (base > lastStored) {
                // a hole: seqs a previous run reserved but this store never saw (crash, or never used); declare it, never reuse it
                val skipSeq = a.next++
                emit(rt, scope, skipSeq) { s, h -> GroupEvent.SeqSkipped(me, s, h, lastStored + 1, base) }
            }
        }
        if (a.next > a.end) a.end = store.reserveSeqBlock(stream, config.seqBlock)
        return a.next++
    }

    /** A peer reported seqs of my own stream I no longer know: jump above them (self-recovery from peers). */
    internal suspend fun bumpSeqFloor(rt: GroupRuntime, stream: StreamId, reportedMax: Long) {
        // The report is an unsigned claim of an authenticated peer: bound it so a hostile member cannot push our counter to
        // 2^63 (overflow, unparsable envelopes). Real streams are nowhere near 2^40 events.
        if (reportedMax !in 1..MAX_SEQ || reportedMax <= (rt.peerFloor[stream] ?: 0L)) return
        // R7: a peer can only legitimately hold seqs this phone reserved (reservations are durable); one forged summary must not move the
        // counter further than a small margin above them (it used to push it straight to 2^40). Each forged report moves it at most once.
        val reserved = maxOf(store.seqReserved(stream), rt.vv.maxSeq(stream))
        // Round 2: the margin is measured from the reservation this run started with, not from the one the previous report just raised;
        // otherwise each repeated forged report walks the counter up by another margin, towards MAX_SEQ where peers reject everything
        // this phone writes (an organizer that can no longer write a `Revoke`).
        val base = rt.seqBumpBase.getOrPut(stream) { reserved }
        if (reportedMax > reserved && reportedMax > base + MAX_SEQ_BUMP) return
        rt.peerFloor[stream] = reportedMax
        val a = allocs[stream] ?: return
        if (reportedMax >= a.next) { a.end = store.reserveSeqBlock(stream, config.seqBlock, atLeast = reportedMax + config.seqBlock); a.next = reportedMax + 1 }
    }

    private suspend fun emit(rt: GroupRuntime, scope: String, seq: Long, gen: Int? = null, build: (Long, Long) -> GroupEvent): Envelope? {
        val hlcNow = nextHlc()
        val ev = build(seq, hlcNow)
        // An event with no field newer than envelope v2 is written as v2, so builds that read only v2 still apply and relay it: the
        // participation marker must reach phones linked only through such a build, or neither would ever look for the other (3.6).
        val version = if (ev is GroupEvent.OutingJoined) EnvelopeCodec.MIN_VERSION else config.writeVersion
        val (type, payload) = EventCodec.encode(ev, version)
        val keyMaterial = EventType.isPlain(type, version)
        val g = gen ?: rt.currentGen(scope) ?: if (keyMaterial) 0 else return null
        val key = if (keyMaterial) null else (rt.key(scope, g) ?: return null)
        val env = EnvelopeCodec.build(crypto, kdf, rt.id, scope, g, seq, type, hlcNow, payload, key, version)
        val stream = env.stream
        if (scope != rt.id.hex && rt.outings[OutingId(scope)]?.state != OutingState.ACTIVE) markProjectionDirty(rt, OutingId(scope))
        check(store.putEnvelope(env) == PutResult.Inserted) { "seq $seq of $stream was already used" }
        rt.vv.add(stream, seq)
        val outing = if (scope == rt.id.hex) null else OutingId(scope)
        // an older envelope version drops fields: apply what the others will read, not what was asked for
        val applied = if (version == EnvelopeCodec.VERSION) ev else EventCodec.decode(type, payload, me, seq, hlcNow, version) ?: ev
        apply(rt, env, applied, outing, own = true)
        links?.pushLive(rt, env)
        return env
    }

    /** [keyMaterial] events (KeyUpdate, KeyGrant) are not group-key encrypted, so they need no key of [scope]. */
    internal suspend fun write(rt: GroupRuntime, scope: String, gen: Int? = null, keyMaterial: Boolean = false, build: (Long, Long) -> GroupEvent): Envelope? {
        if (rt.left) return null
        if (!keyMaterial && rt.currentGen(scope) == null) return null
        return emit(rt, scope, allocSeq(rt, scope), gen, build)
    }

    /** The hybrid clock's current value (sent by a joiner in its request, see [JoinRequestInfo.joinerHlc]). */
    internal fun hlcHighWater(): Long = maxOf(hlc, now())

    /** Test hook: the inviter ignores Welcome acknowledgements (a lost ack). */
    @Volatile internal var dropJoinAcksForTest = false

    /** Test hook: this phone writes the history window it is asked for even when it is no organizer (a misbehaving build, group-decisions). */
    @Volatile internal var memberSharesHistoryForTest = false

    /**
     * Builds and signs an own event of [scope] at a fresh seq without storing or sending it (the endorsement of a Welcome, published
     * only once the joiner acknowledges it: [commitPrepared]). The seq is consumed either way and never used for another event.
     */
    internal suspend fun prepareOwn(rt: GroupRuntime, scope: String, build: (Long, Long) -> GroupEvent): Envelope? {
        if (rt.left) return null
        val gen = rt.currentGen(scope) ?: return null
        val key = rt.key(scope, gen) ?: return null
        val seq = allocSeq(rt, scope)
        val hlcNow = nextHlc()
        val (type, payload) = EventCodec.encode(build(seq, hlcNow), config.writeVersion)
        return EnvelopeCodec.build(crypto, kdf, rt.id, scope, gen, seq, type, hlcNow, payload, key, config.writeVersion)
    }

    /** Stores, applies and sends an envelope built by [prepareOwn] (it may already be here: the joiner presented it to a peer). */
    internal suspend fun commitPrepared(rt: GroupRuntime, env: Envelope) {
        val r = ingest(env.bytes)
        if (r.kind == Ing.APPLIED) links?.relayApplied(rt, listOf(env), null)
    }

    /**
     * The envelope of [prepareOwn] is not published (no acknowledgement): its seq is declared empty with a `SeqSkip`, so contiguity
     * checks of my stream are not stuck on it. If the joiner did get the Welcome, its endorsement still arrives through the joiner's
     * link hello and is stored at that very seq (no other event ever uses it).
     */
    internal suspend fun abandonPrepared(rt: GroupRuntime, env: Envelope) {
        if (rt.vv.has(env.stream, env.seq)) return
        write(rt, env.scope) { s, h -> GroupEvent.SeqSkipped(me, s, h, env.seq, env.seq) }
    }

    // =====================================================================================================
    // Key distribution: grants, rekey on removal
    // =====================================================================================================

    /** Appeared on the roster after the revocation of someone in their endorsement chain, and not vouched for by the organizer. */
    internal fun isSuspect(rt: GroupRuntime, id: MemberId): Boolean = id in rt.lateAdmits && rt.roster.viaRevoked(id)

    private fun wrapsFor(rt: GroupRuntime, key: ByteArray, scope: String, gen: Int, members: List<Member>): List<KeyWrap> =
        members.filter { it.id != me && !isSuspect(rt, it.id) }.map { kdf.wrap(key, scope, gen, it) }

    /**
     * The next key generation this phone writes (group-orgs, 16.3): `epoch << 16 | tag`, the tag from my member id, so two organizers
     * rotating at the same time apart write two different generations of the next epoch (both are kept, the higher is written under).
     */
    private fun nextGen(cur: Int): Int {
        val epoch = (cur ushr 16) + 1
        check(epoch < 0x7FFF) { "key generations exhausted" }
        val b = me.bytes()
        return (epoch shl 16) or (((b[0].toInt() and 0xFF) shl 8) or (b[1].toInt() and 0xFF))
    }

    /** Any organizer: new control key and new keys of every active outing, wrapped to every active member (sections 2.4, 16.4). */
    internal suspend fun rekeyL(rt: GroupRuntime) {
        if (!rt.roster.isOrganizer(me) || rt.left) return
        val active = rt.roster.activeMembers()
        liftForAuthority(rt)
        val seen = authoritySeen(rt)
        for (scope in rt.scopes()) {
            val oScope = rt.outings.entries.firstOrNull { it.key.hex == scope }?.value
            if (oScope != null && oScope.state != OutingState.ACTIVE) continue
            val gen = nextGen(rt.currentGen(scope) ?: continue)
            val key = crypto.random(32)
            val env = write(rt, scope, gen, keyMaterial = true) { s, h -> GroupEvent.KeyUpdated(me, s, h, scope, gen, kdf.keyCheck(key), wrapsFor(rt, key, scope, gen, active), seen) } ?: continue
            adoptKey(rt, scope, gen, key)
        }
        rt.rekeySince = null
        val before = rt.rekeyedDepartures.size
        for (ev in rt.controlEvents) if (isDeparture(ev)) rt.rekeyedDepartures += ev.writer to ev.seq
        if (rt.rekeyedDepartures.size != before) saveRekeyed(rt)
        refreshState()
    }

    /** Any valid member holding the key fills the join/rekey race for members without a wrap (section 2.4, rule 3). */
    internal suspend fun maybeGrantKeys(rt: GroupRuntime) {
        if (rt.left || rt.roster.dissolved || rt.roster.members[me]?.state != MemberState.ACTIVE) return
        for (scope in rt.scopes()) {
            val oScope = rt.outings.entries.firstOrNull { it.key.hex == scope }?.value
            // an ended outing's first key still goes to a member who was in the group while it ran (below)
            if (oScope != null && oScope.state != OutingState.ACTIVE && rt.currentGen(scope) != 0) continue
            val cur = rt.currentGen(scope) ?: continue
            // group-orgs (16.3): every generation of the current epoch (two organizers rotating apart write two), not only the newest
            val gens = if ((cur ushr 16) == 0) listOf(cur) else rt.keys[scope]?.keys?.filter { (it ushr 16) == (cur ushr 16) }.orEmpty()
            for (gen in gens) {
            // The control key of generation 0 comes with the Welcome. Generation 0 of an outing is wrapped by its start to the members
            // active then, and comes with the Welcome to a joiner whose inviter holds it; round 2: a member who joined while the group ran
            // two outings apart got only its inviter's, and never the other one's key, so those are granted too.
            if (gen == 0 && scope == rt.id.hex) continue
            val key = rt.key(scope, gen) ?: continue
            for (m in rt.roster.activeMembers()) {
                if (m.id == me || isSuspect(rt, m.id)) continue
                val eligible = rt.roster.isOrganizer(me) || rt.roster.endorsedBy[m.id] == me
                if (!eligible) continue
                val wrapped = if (gen == 0) rt.outingStartWraps[scope]?.contains(m.id) == true else keyUpdateHasWrapFor(rt, scope, gen, m.id)
                // group-decisions (seeds 660, 681): the generation's own update left this member out knowing all I know of it
                if (!wrapped && gen != 0 && updateExcluded(rt, scope, gen, m.id)) continue
                // An ended outing: only within the member's history window (16.5; the admission time when none was chosen). It used to be
                // "admitted before it ended" for everybody, so no grant could ever respect a narrower window chosen by the approver.
                if (oScope != null && oScope.state != OutingState.ACTIVE && historyFromOf(rt, m.id) > (oScope.endMs ?: Long.MAX_VALUE)) continue
                if (!wrapped && "$scope:$gen:${m.id}" !in rt.grantedKeys) {
                    rt.grantedKeys += "$scope:$gen:${m.id}"
                    val wrap = kdf.wrap(key, scope, gen, m)
                    // a grant of an outing's first key goes into the control log: a member without that key does not sync the outing yet
                    val logScope = if (gen == 0) rt.id.hex else scope
                    write(rt, logScope, if (gen == 0) null else gen, keyMaterial = true) { s, h -> GroupEvent.KeyGranted(me, s, h, scope, gen, m.id, wrap) }
                }
            }
            }
        }
    }

    /** Hybrid time of the latest endorsement of [m] by another member (its admission, or its re-admission after a leave). */
    private fun admittedAt(rt: GroupRuntime, m: MemberId): Long =
        rt.controlEvents.filter { it is GroupEvent.Endorsed && it.subject == m && it.writer != m }.maxOfOrNull { it.hlcMs } ?: Long.MAX_VALUE

    /** [m]'s latest endorsement by another member: its admission, or its re-admission after a leave. */
    private fun admission(rt: GroupRuntime, m: MemberId): GroupEvent.Endorsed? =
        rt.controlEvents.filterIsInstance<GroupEvent.Endorsed>().filter { it.subject == m && it.writer != m }.maxByOrNull { it.hlcMs }

    /**
     * The start of [m]'s history window (16.5): from its latest admitting endorsement; its admission time when it names none.
     * group-decisions: only an organizer may share history from before the admission. A window reaching back counts only when the
     * endorsement's writer was an organizer in the endorsement's own past ([RosterState.historyAuthority], the same on every phone);
     * otherwise (or while that past is not all here) it is "from now on": no earlier than the endorsement's hybrid time less the most
     * the approver may have lifted its clock ([NON_ORGANIZER_HISTORY_SLACK_MS]), so an honest "from now on" is never narrowed (an outing
     * running at the admission stays shared, decision 3).
     */
    internal fun historyFromOf(rt: GroupRuntime, m: MemberId): Long {
        val e = admission(rt, m) ?: return Long.MAX_VALUE
        val claimed = e.historyFrom ?: return e.hlcMs
        if (rt.roster.historyAuthority[RosterFold.endorseId(e)] == true) return claimed
        return maxOf(claimed, e.hlcMs - NON_ORGANIZER_HISTORY_SLACK_MS)
    }

    /**
     * group-decisions (16.5): a grant of an outing I hold nothing of that started before my history window, from a member that is not and
     * never was an organizer. A member may share nothing from before my admission (organizers check my window themselves before they
     * grant, [historyFromOf]), so it stays unused. The start is the `OutingStart`'s signed header time (its name and exact start are
     * sealed). Outings started after my window opened are taken from my endorser as before (2.4 rule 3, a member who started one before
     * it heard of me). An outing that ran apart from a member inviter when I joined comes from an organizer's grant.
     */
    private fun beforeMyWindow(rt: GroupRuntime, g: GroupEvent.KeyGranted): Boolean {
        if (g.scope == rt.id.hex || !rt.keys[g.scope].isNullOrEmpty() || g.writer in rt.roster.organizerChain) return false
        val start = rt.pendingStarts.entries.firstOrNull { it.key.hex == g.scope }?.value ?: return false
        return start.hlcMs < historyFromOf(rt, me)
    }

    /** My own window is settled: my admission names none, or its writer's role in its past has been judged here. */
    private fun myWindowSettled(rt: GroupRuntime): Boolean {
        val e = admission(rt, me) ?: return true
        return e.historyFrom == null || rt.roster.historyAuthority.containsKey(RosterFold.endorseId(e))
    }


    private fun keyUpdateHasWrapFor(rt: GroupRuntime, scope: String, gen: Int, m: MemberId): Boolean = rt.updateWraps["$scope:$gen"]?.contains(m) == true

    /**
     * Safety net against rotation storms (group-decisions, random seeds 660 and 681): the key update that created ([scope], [gen]) holds
     * [m]'s latest leave in its causal past (`seen`) and every endorsement that could have brought [m] back, yet wraps nothing for [m].
     * Its writer knew everything this phone knows of [m] and left it out, so a grant from here would only hand a member that organizer
     * counts as gone the key it rotated to keep from it; that organizer would see the member holding it and rotate again, and again, for
     * as long as the two phones fold [m] differently. Deterministic (a function of the update and the events), the same on every phone;
     * it never hands the key to a member the rotation excluded, and a re-admission the writer had not seen still gets its grant.
     */
    private fun updateExcluded(rt: GroupRuntime, scope: String, gen: Int, m: MemberId): Boolean {
        val ku = rt.keyUpdateEvents.firstOrNull { it.scope == scope && it.newGen == gen } ?: return false
        val seen = ku.seen ?: return false
        val leave = rt.controlEvents.filterIsInstance<GroupEvent.MemberLeft>().filter { it.writer == m }.maxByOrNull { it.seq } ?: return false
        // `seen` only (its writer's own stored prefix included): an endorsement is prepared at the approval and stored only when the joiner
        // acknowledges it, so a lower seq of the writer's own log than the update's is not proof the writer had folded it (seeds 1814, 1945)
        fun inPast(w: MemberId, seq: Long) = (seen[w] ?: 0L) >= seq
        if (!inPast(m, leave.seq)) return false
        return rt.controlEvents.filterIsInstance<GroupEvent.Endorsed>()
            .filter { it.subject == m && it.writer != m && (it.hlcMs > leave.hlcMs || (it.seen?.get(m) ?: 0L) >= leave.seq) }
            .all { inPast(it.writer, it.seq) }
    }

    // =====================================================================================================
    // After every top-level change: unpark, grant keys, rekey after departures, write projections, refresh flows
    // =====================================================================================================

    internal suspend fun afterChange(rt: GroupRuntime? = null) {
        for (r in (rt?.let { listOf(it) } ?: rts.values.toList())) {
            // authority events waiting for their past (16.2): any arrival may have completed it
            if (r.roster.pendingAuthority.isNotEmpty() && !r.left) recomputeRoster(r)
            // history bundles waiting for my history window to be judged (group-decisions)
            if (!r.left && r.pendingHistory.isNotEmpty()) retryHistory(r)
            // key generations a removed organizer created beyond its cutoff (group-decisions)
            sweepDeadGens(r)
            drainParked(r)
            maybeGrantKeys(r)
            if (rekeyNeeded(r)) { if (myRekeyTurn(r)) rekeyL(r) } else r.rekeySince = null
            drainParked(r)
        }
        flushProjections()
        refreshState()
    }

    private fun isDeparture(ev: GroupEvent) = ev is GroupEvent.MemberLeft || ev is GroupEvent.Revoked

    /** A departure the control key was not rotated for. Compared by hlc against the last KeyUpdate and remembered by event identity: a leaver whose clock runs ahead has an hlc no later KeyUpdate can exceed. */
    private fun departurePending(rt: GroupRuntime): Boolean =
        rt.controlEvents.any { isDeparture(it) && it.hlcMs > rt.lastKeyUpdateHlc && (it.writer to it.seq) !in rt.rekeyedDepartures && !rotatedAfter(rt, it) }

    /**
     * group-orgs: some organizer already rotated the control key knowing of [departure] (it is in that key update's past). The hlc
     * comparison alone let every co-organizer rotate again for a leaver whose clock ran ahead (each remembers only its own rotations).
     */
    private fun rotatedAfter(rt: GroupRuntime, departure: GroupEvent): Boolean = rt.keyUpdateEvents.any { k ->
        k.scope == rt.id.hex && (k.seen?.get(departure.writer) ?: -1L) >= departure.seq && Authority.idOf(k) in rt.roster.authorized
    }

    private fun rekeyNeeded(rt: GroupRuntime): Boolean =
        rt.roster.isOrganizer(me) && !rt.left && !rt.roster.dissolved && (departurePending(rt) || departedHoldsOutingKey(rt) || departedHoldsControlKey(rt))

    /**
     * Deduplicated rotation (16.3): the organizer with the smallest id rotates at once, the n-th waits n x [GroupConfig.rekeyStaggerMs]
     * (engine time) and rotates only if it is still needed then (another organizer's rotation usually got here first).
     */
    private fun myRekeyTurn(rt: GroupRuntime): Boolean {
        val rank = rt.roster.organizers.sortedBy { it.hex }.indexOf(me)
        if (rank <= 0) return true
        val since = rt.rekeySince ?: mono().also { rt.rekeySince = it }
        return mono() - since >= rank * config.rekeyStaggerMs
    }

    /**
     * Round-2 security: the current control key is held by someone who is no longer active. [departurePending] compares the departure's
     * hlc with the last `KeyUpdate`, and the hlc is the leaver's own claim: a leave with a low hlc (a clock behind, or chosen) after a
     * rekey never rotated the key. This looks at who actually holds the generation: everybody at generation 0 (the Welcome hands it
     * out), the members of its `KeyUpdate` wraps and grants, and anyone who wrote an event that opened under it.
     */
    private fun departedHoldsControlKey(rt: GroupRuntime): Boolean = genTainted(rt, rt.currentGen(rt.id.hex) ?: return false)

    /** Somebody who is no longer an active member may hold control generation [gen] (so may compute hints and member hints under it). */
    internal fun genTainted(rt: GroupRuntime, gen: Int): Boolean {
        val ctrl = rt.id.hex
        val wrapped = rt.updateWraps["$ctrl:$gen"].orEmpty()
        return rt.roster.members.values.any { m ->
            m.id != me && m.state != MemberState.ACTIVE &&
                (gen == 0 || m.id in wrapped || "$ctrl:$gen:${m.id}" in rt.grantedKeys || (rt.memberGen[m.id] ?: -1) >= gen)
        }
    }

    /**
     * A running outing whose current key was wrapped to somebody who is no longer active: a member who had not yet heard of a
     * revocation (or a leave) started the outing and wrapped its key to the removed member. Their departure was already rekeyed
     * before the outing existed, so without this the removed member would read the whole outing.
     */
    private fun departedHoldsOutingKey(rt: GroupRuntime): Boolean = rt.outings.values.any { o ->
        if (o.state != OutingState.ACTIVE) return@any false
        val gen = rt.currentGen(o.id.hex) ?: return@any false
        val wrapped = (if (gen == 0) rt.outingStartWraps[o.id.hex] else rt.updateWraps["${o.id.hex}:$gen"]) ?: return@any false
        // suspects (admitted through a revoked member, not yet confirmed) get no keys either: an unaware starter may have wrapped to them
        wrapped.any { id -> rt.roster.members[id]?.let { it.state != MemberState.ACTIVE } == true || isSuspect(rt, id) }
    }

    // =====================================================================================================
    // Presence (ephemeral channel)
    // =====================================================================================================

    private val presenceLatest = HashMap<MemberId, Presence>()
    private var presenceCounter = 0L

    internal suspend fun onPresenceFrame(rt: GroupRuntime, bytes: ByteArray, ttl: Int, from: Any?) {
        val p = PresenceCodec.parse(bytes) ?: return
        if (p.group != rt.id || p.member == me) return
        val w = rt.roster.members[p.member] ?: return
        if (w.state != MemberState.ACTIVE) return
        val held = presenceLatest[p.member]
        if (held != null && held.pSeq >= p.pSeq) return
        if ((rt.presenceHw[p.member] ?: 0L) >= p.pSeq) return // replayed after a restart
        if (!crypto.verify(w.signPub, kdf.presenceSigned(p.signed), p.sig)) return
        val key = rt.key(rt.id.hex, p.gen) ?: return
        val plain = PresenceCodec.open(crypto, kdf, p, key) ?: return
        val pr = PresenceCodec.fromPayload(p.member, p.pSeq, plain, now()) ?: return
        mergeHlc(p.pSeq)
        rt.presenceHw[p.member] = p.pSeq; rt.presenceHwDirty = true
        presenceLatest[p.member] = pr
        rt.lastHeard[p.member] = now(); rt.lastHeardMono[p.member] = mono()
        if (ttl > 1) links?.floodPresence(rt, bytes, ttl - 1, from)
        _presence.value = HashMap(presenceLatest)
    }

    // =====================================================================================================
    // State for the UI
    // =====================================================================================================

    private val trigger = MutableStateFlow(0L)

    private fun offsetOf(rt: GroupRuntime, id: MemberId): Long = rt.clockSamples[id]?.let { Series.upperMedian(it.toLongArray()) } ?: 0L

    internal suspend fun refreshState() {
        val summaries = rts.values.map { rt ->
            val members = rt.roster.members.values.map { it.copy(lastHeardMs = rt.lastHeard[it.id], clockOffsetMs = offsetOf(rt, it.id)) }.sortedWith(compareBy({ it.role != Role.ORGANIZER }, { it.name }))
            // the same order on every phone, also for two outings started in the same millisecond (round 2)
            val outs = rt.outings.values.sortedWith(compareBy({ it.startMs }, { it.id.hex }))
            val running = outs.filter { it.state == OutingState.ACTIVE }
            GroupSummary(rt.group, members, running.lastOrNull { it.participating } ?: running.lastOrNull(), outs.filter { it.state == OutingState.ENDED }, leaving = rt.leaving, left = rt.left,
                active = !rt.left && !rt.leaving && !rt.roster.dissolved && rt.roster.members[me]?.state == MemberState.ACTIVE,
                runningOutings = running)
        }
        _groups.value = summaries
        _members.value = rts.mapValues { (_, rt) -> rt.roster.members.values.map { it.copy(lastHeardMs = rt.lastHeard[it.id], clockOffsetMs = offsetOf(rt, it.id)) } }
        _equiv.value = rts.mapValues { it.value.equivocators.toSet() }
        _rekey.value = rts.filter { rekeyNeeded(it.value) }.keys
        _suspects.value = rts.mapValues { (_, rt) -> rt.roster.activeMembers().filter { isSuspect(rt, it.id) }.map { it.id }.toSet() }
        val part = rts.values.filter { !it.left }.flatMap { it.outings.values }.filter { it.state == OutingState.ACTIVE && it.participating }.maxByOrNull { it.startMs }
        _active.value = part
        _sync.value = links?.syncStatus() ?: SyncStatus()
        _power.value = power.snapshot(now())
        trigger.value = trigger.value + 1
    }

    override fun outing(id: OutingId): Flow<OutingSnapshot> {
        val rt = rts.values.firstOrNull { it.outings.containsKey(id) }
        val finds = rt?.let { store.observeFinds(id) } ?: flowOf(emptyList())
        return combine(trigger, finds, _presence, _sync) { _, f, pr, sy ->
            val r = rts.values.firstOrNull { it.outings.containsKey(id) }
            val o = r?.outings?.get(id)
            if (r == null || o == null) null else {
                val members = r.roster.members.values.map { it.copy(lastHeardMs = r.lastHeard[it.id]) }
                val tracks = lock.withLock { tracksOf(r, id) }
                OutingSnapshot(o, members, pr.filterKeys { it in r.roster.members }, tracks, f, sy,
                    r.alarms[id]?.sortedByDescending { a -> a.tMs }?.take(50) ?: emptyList(), r.equivocators.toSet(),
                    participants = r.roster.members.keys.filter { r.participates(o, it) }.toSet(),
                    everParticipants = r.roster.members.keys.filter { m -> (id to m) in r.outingWriters || o.startedBy == m || r.outingJoinSeq.containsKey(id to m) }.toSet())
            }
        }.filterNotNull()
    }

    override fun members(group: GroupId): Flow<List<Member>> = _members.map { it[group] ?: emptyList() }
    override fun equivocators(group: GroupId): Flow<Set<MemberId>> = _equiv.map { it[group] ?: emptySet() }
    override fun suspectMembers(group: GroupId): Flow<Set<MemberId>> = _suspects.map { it[group] ?: emptySet() }

    override suspend fun confirmMember(group: GroupId, member: MemberId) {
        ensureLoaded()
        lock.withLock {
            val rt = rts[group] ?: return
            check(rt.roster.isOrganizer(me)) { "only an organizer can confirm members" }
            val m = rt.roster.members[member] ?: return
            if (!isSuspect(rt, member)) return
            write(rt, group.hex) { s, h -> GroupEvent.Endorsed(me, s, h, member, m.signPub, m.agreePub, m.name, m.colourArgb, Role.MEMBER) }
            afterChange(rt)
        }
    }

    override fun rekeyNeeded(group: GroupId): Flow<Boolean> = _rekey.map { group in it }

    override suspend fun endorsedBy(group: GroupId, member: MemberId): List<Member> {
        ensureLoaded()
        val rt = rts[group] ?: return emptyList()
        return rt.roster.endorsedBy.filterValues { it == member }.keys.mapNotNull { rt.roster.members[it] }
    }

    // =====================================================================================================
    // GroupRepository
    // =====================================================================================================

    override suspend fun setProfile(name: String, colourArgb: Int) {
        ensureLoaded()
        lock.withLock {
            val n = NameSanitizer.clean(name, 24)
            if (_profile.value.name == n && _profile.value.colourArgb == colourArgb) return
            _profile.value = Profile(n, colourArgb)
            if (n.isEmpty()) return
            for (rt in rts.values) {
                if (rt.left || rt.roster.members[me]?.state != MemberState.ACTIVE) continue
                val m = rt.roster.members[me]!!
                if (m.name == n && m.colourArgb == colourArgb) continue
                write(rt, rt.id.hex) { s, h -> GroupEvent.ProfileChanged(me, s, h, n, colourArgb, config.appVersion, myCaps) }
            }
            afterChange()
        }
    }

    override suspend fun setAllowsPublicSharing(allow: Boolean) {
        ensureLoaded()
        lock.withLock {
            val caps = if (allow) myCaps or Capabilities.ALLOWS_PUBLIC_SHARING else myCaps and Capabilities.ALLOWS_PUBLIC_SHARING.inv()
            if (caps == myCaps) return
            myCaps = caps
            val p = _profile.value
            for (rt in rts.values) {
                if (rt.left || rt.roster.members[me]?.state != MemberState.ACTIVE) continue
                write(rt, rt.id.hex) { s, h -> GroupEvent.ProfileChanged(me, s, h, p.name.ifBlank { "Me" }, p.colourArgb, config.appVersion, caps) }
            }
            afterChange()
        }
    }

    override suspend fun createGroup(name: String): Group {
        ensureLoaded()
        return lock.withLock {
            val ident = crypto.identity()
            val gid = GroupId.of(crypto.random(16))
            val p = _profile.value
            val self = Member(ident.memberId, ident.signPub, ident.agreePub, p.name.ifBlank { "Me" }, p.colourArgb, Role.ORGANIZER, MemberState.ACTIVE)
            val group = Group(gid, NameSanitizer.clean(name, 24, "Group"), ident.memberId, ident.memberId, 0, now())
            store.saveGroup(group); store.saveSeed(gid, listOf(self)); store.upsertMember(gid, self)
            val ck = crypto.random(32)
            store.saveKey(gid, gid.hex, 0, ck)
            val rt = GroupRuntime(group)
            rt.seed = listOf(self); rt.keys[gid.hex] = java.util.TreeMap<Int, ByteArray>().also { it[0] = ck }
            rt.roster = foldRoster(rt)
            rts[gid] = rt
            write(rt, gid.hex) { s, h -> GroupEvent.Endorsed(me, s, h, me, ident.signPub, ident.agreePub, self.name, self.colourArgb, Role.ORGANIZER) }
            write(rt, gid.hex) { s, h -> GroupEvent.ProfileChanged(me, s, h, self.name, self.colourArgb, config.appVersion, myCaps) }
            links?.onGroupsChanged()
            afterChange(rt)
            group
        }
    }

    /** Joiner side of the handshake succeeded: persist the group, keys and the welcome roster (the fold's roots). */
    internal suspend fun acceptWelcome(w: Welcome): Boolean {
        val ident = crypto.identity()
        // G-2 (group-final-fix): my leave is still "being handed on" (no peer was seen to hold it yet: the link went first), but the
        // inviter's causal past ([Welcome.seen]) reaches my MemberLeft, so a peer holds it and the leave is handed on. Finish it now
        // (as tickL would on the next summary), or the rejoin is refused here only after the organizer approved it.
        rts[w.groupId]?.let { old ->
            if (old.leaving && !old.left && old.leaveSeq > 0 && (w.seen[ident.memberId] ?: 0L) >= old.leaveSeq) finishLeave(old)
        }
        if (rts[w.groupId]?.let { !it.left } == true) return false
        // Departed members come too (as LEFT or REVOKED): their events under the current key generation must verify on this phone even
        // when it can never read their endorsement (written under an older key) and no rekey followed their departure.
        // group-orgs: every organizer of the inviter's roster is a seed organizer (16.2), not only the one the Welcome names first
        val seed = w.roster.filter { it.id != ident.memberId }.map {
            if (it.state == MemberState.ACTIVE) it.copy(role = if (it.id == w.organizer || it.role == Role.ORGANIZER) Role.ORGANIZER else Role.MEMBER) else it.copy(role = Role.MEMBER)
        }
        if (seed.none { it.id == w.organizer && it.state == MemberState.ACTIVE }) return false
        val group = Group(w.groupId, w.groupName, ident.memberId, w.organizer, w.controlGen, now())
        store.saveGroup(group); store.saveSeed(w.groupId, seed)
        store.saveKv(w.groupId, "seedseen", encodeSeenMap(w.seen))
        store.saveKv(w.groupId, "welcome", w.endorsement)
        store.saveKey(w.groupId, w.groupId.hex, w.controlGen, w.controlKey)
        rts.remove(w.groupId)
        val rt = loadGroup(group)
        rt.leaving = false // a member who left and is welcomed back is not mid-leave, whatever its old MemberLeft says before the new endorsement
        rt.myEndorsement = w.endorsement
        for (wo in w.outings) {
            val scope = wo.outingId.hex
            store.saveKey(w.groupId, scope, wo.gen, wo.key)
            rt.keys.getOrPut(scope) { java.util.TreeMap() }[wo.gen] = wo.key
            val o = Outing(wo.outingId, w.groupId, wo.name, wo.startMs, null, wo.startedBy ?: w.inviter, wo.gen, OutingState.ACTIVE, null, false)
            rt.outings[o.id] = o; rt.lastEventMs[o.id] = mono(); store.saveOuting(o)
        }
        rts[w.groupId] = rt
        for (m in rt.roster.members.values) store.upsertMember(w.groupId, m)
        ingest(w.endorsement)
        val p = _profile.value
        write(rt, w.groupId.hex) { s, h -> GroupEvent.ProfileChanged(me, s, h, p.name.ifBlank { "Me" }, p.colourArgb, config.appVersion, myCaps) }
        links?.onGroupsChanged()
        afterChange(rt)
        return true
    }

    override suspend fun startOuting(group: GroupId, name: String): Outing {
        ensureLoaded()
        return lock.withLock {
            val rt = rts[group] ?: throw IllegalArgumentException("unknown group")
            check(!rt.left && rt.roster.members[me]?.state == MemberState.ACTIVE) { "not an active member" }
            val ok = crypto.random(32)
            val startMs = now()
            // v5 (group-decisions): the name and start are sealed under the outing's own key, so the id cannot include the start
            val sealed = config.writeVersion >= 5
            val id = if (sealed) kdf.sealedOutingId(group, me, kdf.keyCheck(ok)) else kdf.outingId(group, me, kdf.keyCheck(ok), startMs); val scope = id.hex
            store.saveKey(group, scope, 0, ok)
            rt.keys[scope] = java.util.TreeMap<Int, ByteArray>().also { it[0] = ok }
            val o = Outing(id, group, NameSanitizer.cleanOuting(name), startMs, null, me, 0, OutingState.ACTIVE, null, true)
            rt.outings[id] = o; rt.lastEventMs[id] = mono(); store.saveOuting(o)
            val wraps = wrapsFor(rt, ok, scope, 0, rt.roster.activeMembers())
            val meta = if (sealed) sealOutingMeta(group, id, ok, o.name, o.startMs) else null
            write(rt, group.hex) { s, h -> GroupEvent.OutingStarted(me, s, h, id, o.name, o.startMs, kdf.keyCheck(ok), wraps, meta) }
            leaveOtherOutingsL(id) // starting an outing here ends my part in one elsewhere (one phone, one place)
            links?.onKeysChanged(rt)
            afterChange(rt)
            o
        }
    }

    override suspend fun joinOuting(id: OutingId, mySessionUuid: String?) {
        ensureLoaded()
        lock.withLock {
            val rt = rts.values.firstOrNull { it.outings.containsKey(id) } ?: return
            val o = rt.outings.getValue(id)
            if (o.state != OutingState.ACTIVE) return
            // One phone is at one place: joining an outing leaves the one it took part in (a member walking from one part of a split
            // group to the other), so its positions and finds go to the outing it is on now (round 2, concurrent outings).
            leaveOtherOutingsL(id)
            val n = rt.outings.getValue(id).copy(participating = true, mySessionUuid = mySessionUuid ?: o.mySessionUuid)
            rt.outings[id] = n; store.saveOuting(n)
            // announced once per joining (again after a leave): the others count me for their discovery duty before I write anything
            if (!rt.left && o.startedBy != me && !rt.participates(n, me)) write(rt, id.hex) { s, h -> GroupEvent.OutingJoined(me, s, h) }
            links?.onGroupsChanged()
            afterChange(rt)
        }
    }

    override suspend fun leaveOuting(id: OutingId) {
        ensureLoaded()
        lock.withLock {
            val rt = rts.values.firstOrNull { it.outings.containsKey(id) } ?: return
            val o = rt.outings.getValue(id)
            if (o.state == OutingState.ACTIVE && o.participating && !rt.left) writeTrackSummaryAndLeave(rt, o, EventCodec.REASON_DONE)
            val n = rt.outings.getValue(id).copy(participating = false)
            rt.outings[id] = n; store.saveOuting(n)
            links?.onGroupsChanged()
            afterChange(rt)
        }
    }

    private suspend fun leaveOtherOutingsL(keep: OutingId) {
        for (r in rts.values) for (x in r.outings.values.toList()) {
            if (x.id == keep || x.state != OutingState.ACTIVE || !x.participating) continue
            if (!r.left) writeTrackSummaryAndLeave(r, x, EventCodec.REASON_DONE)
            val n = r.outings.getValue(x.id).copy(participating = false); r.outings[x.id] = n; store.saveOuting(n)
            afterChange(r)
        }
    }

    private suspend fun writeTrackSummaryAndLeave(rt: GroupRuntime, o: Outing, reason: Int) {
        flushProjections()
        val pts = store.trackPoints(o.id, me)
        if (pts.isNotEmpty()) {
            val first = pts.first().seq; val last = pts.last().seq
            write(rt, o.id.hex) { s, h -> GroupEvent.TrackSummary(me, s, h, first, last, Simplify.track(pts)) }
        }
        write(rt, o.id.hex) { s, h -> GroupEvent.OutingLeft(me, s, h, reason) }
    }

    override suspend fun setSharing(sharing: SharingState) {
        _sharing.value = sharing
        ensureLoaded()
        lock.withLock { refreshState() }
    }

    override suspend fun removeMember(group: GroupId, member: MemberId) {
        ensureLoaded()
        lock.withLock {
            val rt = rts[group] ?: return
            check(rt.roster.isOrganizer(me)) { "only an organizer can remove members" }
            check(member != me) { "an organizer cannot remove themselves" }
            liftForAuthority(rt)
            // an organizer is demoted first: a revocation of somebody who is an organizer in its own past is invalid (16.1)
            if (rt.roster.isOrganizer(member)) {
                check(rt.roster.organizers.size > 1) { "the last organizer cannot be removed" }
                writeRole(rt, member, organizer = false)
            }
            val cutoffs = rt.scopes().associateWith { rt.vv.maxSeq(StreamId(it, member)) }.filterValues { it > 0 }
            val seen = authoritySeen(rt)
            write(rt, group.hex) { s, h -> GroupEvent.Revoked(me, s, h, member, 0, cutoffs, seen) }
            rekeyL(rt)
            afterChange(rt)
        }
    }

    /** Any organizer: ends a running outing for everyone (GROUP_MODE.md 16.1); the participants' phones stop sharing in it. */
    override suspend fun endOutingForEveryone(id: OutingId) {
        ensureLoaded()
        lock.withLock {
            val rt = rts.values.firstOrNull { it.outings.containsKey(id) } ?: return
            check(!rt.left && rt.roster.isOrganizer(me)) { "only an organizer can end an outing for everyone" }
            val o = rt.outings.getValue(id)
            if (o.state != OutingState.ACTIVE) return
            if (o.participating) writeTrackSummaryAndLeave(rt, o, EventCodec.REASON_DONE)
            write(rt, id.hex) { s, h -> GroupEvent.OutingLeft(me, s, h, EventCodec.REASON_ENDED) }
            links?.onGroupsChanged()
            afterChange(rt)
        }
    }

    override suspend fun rekey(group: GroupId) {
        ensureLoaded()
        lock.withLock { rts[group]?.let { rekeyL(it); afterChange(it) } }
    }

    /** One `Role` event with its causal past (16.2); the caller checked the rules. */
    private suspend fun writeRole(rt: GroupRuntime, subject: MemberId, organizer: Boolean) {
        liftForAuthority(rt)
        val seen = authoritySeen(rt)
        write(rt, rt.id.hex) { s, h -> GroupEvent.RoleChanged(me, s, h, subject, organizer, seen) }
    }

    override suspend fun promote(group: GroupId, member: MemberId) {
        ensureLoaded()
        lock.withLock {
            val rt = rts[group] ?: return
            check(!rt.left && rt.roster.isOrganizer(me)) { "only an organizer can promote" }
            check(rt.roster.isActive(member)) { "only an active member can become organizer" }
            if (rt.roster.isOrganizer(member)) return
            writeRole(rt, member, organizer = true)
            afterChange(rt)
        }
    }

    override suspend fun demote(group: GroupId, member: MemberId) {
        ensureLoaded()
        lock.withLock {
            val rt = rts[group] ?: return
            check(!rt.left && rt.roster.isOrganizer(me)) { "only an organizer can demote" }
            if (!rt.roster.isOrganizer(member)) return
            if (rt.roster.organizers.size <= 1) throw LastOrganizerException()
            writeRole(rt, member, organizer = false)
            afterChange(rt)
        }
    }

    override suspend fun handOver(group: GroupId, member: MemberId) {
        ensureLoaded()
        lock.withLock {
            val rt = rts[group] ?: return
            check(!rt.left && rt.roster.isOrganizer(me)) { "only an organizer can hand over" }
            check(member != me && rt.roster.isActive(member)) { "hand over to another active member" }
            // promote, then step down: the step-down's own past holds the promotion, so the group is never without an organizer (16.1)
            if (!rt.roster.isOrganizer(member)) writeRole(rt, member, organizer = true)
            afterChange(rt)
            if (rt.roster.isOrganizer(member) && rt.roster.isOrganizer(me)) writeRole(rt, me, organizer = false)
            afterChange(rt)
        }
    }

    override suspend fun leaveGroup(group: GroupId) {
        ensureLoaded()
        lock.withLock {
            val rt = rts[group] ?: return
            // the last organizer can only dissolve or hand over first (16.1); with another organizer it may leave, and that one rotates
            if (!rt.left && !rt.leaving && rt.roster.isOrganizer(me) && rt.roster.organizers.size <= 1 && rt.roster.activeMembers().size > 1) throw LastOrganizerException()
            if (!rt.left && !rt.leaving) {
                for (o in rt.outings.values.toList()) if (o.state == OutingState.ACTIVE && o.participating) writeTrackSummaryAndLeave(rt, o, EventCodec.REASON_DONE)
                rt.leaving = true
                // Round 2: the leave must come after every endorsement of me in hlc order, or one of them counts as re-admitting me on
                // every phone (RosterFold): an inviter whose clock runs ahead wrote my endorsement with an hlc above a leave minutes later.
                rt.controlEvents.filter { it is GroupEvent.Endorsed && it.subject == me }.maxOfOrNull { it.hlcMs }?.let { raiseHlc(it) }
                val env = write(rt, group.hex) { s, h -> GroupEvent.MemberLeft(me, s, h) }
                rt.leaveSeq = env?.seq ?: 0L; rt.leaveSince = mono()
                for ((id, o) in rt.outings.toList()) { val n = o.copy(participating = false); rt.outings[id] = n; store.saveOuting(n) }
                // keys and links stay until a peer holds the event (a leave nobody hears of leaves a ghost member and no rekey); with
                // nobody else in the group there is no one to hand it to (G-7)
                if (env == null || rt.roster.activeMembers().none { it.id != me }) finishLeave(rt)
            }
            links?.onGroupsChanged()
            refreshState()
        }
    }

    /** The leave has been handed on (or the linger time is over): now the keys go. */
    private suspend fun finishLeave(rt: GroupRuntime) {
        rt.leaving = false
        for (scope in rt.scopes()) { store.deleteKeys(rt.id, scope); rt.keys.remove(scope) }
        rt.left = true
        endOpenOutingsOfPastGroup(rt)
        links?.onGroupsChanged()
    }

    /**
     * G-11: a group this phone is out of never hears how its outings end, so one still open would say "Running now" in Past groups
     * for good. It is ended here, locally, at the last thing heard of it (nothing is written: the keys are gone).
     */
    private suspend fun endOpenOutingsOfPastGroup(rt: GroupRuntime) {
        if (!rt.left) return
        for ((_, o) in rt.outings.toList()) if (o.state == OutingState.ACTIVE) endOuting(rt, o, lastHeardWall(rt, o))
    }

    /** About when this phone last heard of [o] (wall clock), never before its start. */
    private fun lastHeardWall(rt: GroupRuntime, o: Outing): Long {
        val last = rt.lastEventMs[o.id]
        val wall = if (last != null) now() - (mono() - last).coerceAtLeast(0L) else now()
        return wall.coerceAtLeast(o.startMs)
    }

    override suspend fun dissolve(group: GroupId) {
        ensureLoaded()
        lock.withLock {
            val rt = rts[group] ?: return
            check(rt.roster.isOrganizer(me)) { "only an organizer can dissolve the group" }
            liftForAuthority(rt)
            val seen = authoritySeen(rt)
            write(rt, group.hex) { s, h -> GroupEvent.Dissolved(me, s, h, seen) }
            links?.onGroupsChanged()
            afterChange(rt)
        }
    }

    /** Deletes the group's local data (the user's "delete group"); sessions stay. */
    suspend fun deleteGroupData(group: GroupId) {
        ensureLoaded()
        lock.withLock {
            val scopes = rts[group]?.scopes()?.toSet() ?: emptySet()
            rts.remove(group)
            store.deleteGroup(group)
            allocs.keys.removeAll { it.scope in scopes }; trackCache.keys.removeAll { it.hex in scopes }
            links?.onGroupsChanged()
            refreshState()
        }
    }

    /** Restore purge: forget everything (the identity is wiped by the caller) and start clean. */
    suspend fun wipeAll() {
        lock.withLock {
            rts.clear(); allocs.clear(); presenceLatest.clear(); pendingTrack.clear(); trackCache.clear()
            store.wipeAll(); crypto.wipeIdentity()
            loaded = true; hlc = 0; hlcPersisted = 0
            links?.onGroupsChanged()
            _presence.value = emptyMap(); refreshState()
        }
    }

    /** Set by the app: creates the user's own find from a friend's (origin = the outing, label = the friend's name). */
    fun interface FindKeeper { suspend fun keep(find: GroupFind, memberName: String, outingName: String): Long }
    var findKeeper: FindKeeper? = null

    override suspend fun keepFind(id: GroupFindId): Long {
        ensureLoaded()
        return lock.withLock {
            val keeper = findKeeper ?: error("no find keeper installed")
            for (rt in rts.values) for (o in rt.outings.values) {
                val f = store.finds(o.id).firstOrNull { it.findUuid == id.findUuid && !it.deleted } ?: continue
                (f.savedFindId ?: rt.kept[f.findUuid])?.let { return@withLock it }
                val name = rt.roster.members[f.member]?.name ?: "?"
                val local = keeper.keep(f, name, o.name)
                // kept apart from the projection table, which a rebuild wipes and recomputes (X5)
                rt.kept[f.findUuid] = local; saveKept(rt)
                store.setSavedFind(f.findUuid, local)
                return@withLock local
            }
            error("find not found")
        }
    }

    // ---- history sharing (16.5) ----
    /** [history] on this phone's clock: an outing is shared when it ran at or after the returned time. */
    internal fun historyFrom(rt: GroupRuntime, history: HistoryShare): Long {
        val t = now()
        return when (history) {
            HistoryShare.None -> t
            is HistoryShare.Days -> t - history.days.coerceIn(0, 36_500) * 86_400_000L
            HistoryShare.All -> 0L
            is HistoryShare.Outings -> {
                val ended = rt.outings.values.filter { it.state == OutingState.ENDED }.sortedWith(compareByDescending<Outing> { it.endMs ?: it.startMs }.thenBy { it.id.hex })
                if (history.count <= 0) t else ended.getOrNull(history.count - 1)?.let { it.endMs ?: it.startMs } ?: 0L
            }
        }
    }

    /**
     * After the joiner acknowledged its Welcome: the keys (every generation) and metadata of the ended outings within its window, sealed
     * to it in as few `HistoryGrant` events as fit (16.5). Running outings came with the Welcome.
     */
    internal suspend fun writeHistoryGrants(rt: GroupRuntime, subject: Member, from: Long) {
        val outs = rt.outings.values.filter { it.state == OutingState.ENDED && (it.endMs ?: Long.MAX_VALUE) >= from && rt.key(it.id.hex, 0) != null }
            .sortedWith(compareBy({ it.startMs }, { it.id.hex }))
        var w = ByteWriter(); var n = 0
        suspend fun flush() {
            if (n == 0) return
            val plain = ByteWriter().varint(n).raw(w.toByteArray()).toByteArray()
            val eph = crypto.ephemeral()
            val k = kdf.historyKey(eph.agree(subject.agreePub), eph.pub, subject.agreePub, rt.id, subject.id)
            val nonce = crypto.random(12)
            val sealed = crypto.seal(k, nonce, rt.id.bytes() + subject.id.bytes(), plain)
            write(rt, rt.id.hex, keyMaterial = true) { s, h -> GroupEvent.HistoryGranted(me, s, h, subject.id, eph.pub, nonce, sealed) }
            w = ByteWriter(); n = 0
        }
        for (o in outs) {
            val gens = rt.keys[o.id.hex] ?: continue
            val e = ByteWriter().raw(o.id.bytes()).str(o.name).svarint(o.startMs).svarint(o.endMs ?: -1L).raw(o.startedBy.bytes()).varint(gens.size)
            for ((g, key) in gens) e.u32(g).raw(key)
            val bytes = e.toByteArray()
            if (n > 0 && w.toByteArray().size + bytes.size > HISTORY_BUNDLE_BYTES) flush()
            w.raw(bytes); n++
        }
        flush()
    }

    /** History bundles for me that wait until my own window is settled (group-decisions), then [retryHistory]. */
    private suspend fun retryHistory(rt: GroupRuntime) {
        if (rt.pendingHistory.isEmpty() || rt.left || !myWindowSettled(rt)) return
        val todo = rt.pendingHistory.toList(); rt.pendingHistory.clear()
        for (g in todo) onHistoryGrant(rt, g)
    }

    /**
     * A history bundle for me from my endorser (or an organizer): register the outings it hands me, as ended, with all their keys.
     * group-decisions (16.5): only when the member who admitted me was an organizer where it wrote my endorsement (judged by every phone
     * alike, [RosterState.historyAuthority]; mine by my Welcome, R1), and then only the outings inside my window ([historyFromOf]). A
     * member's bundle opens nothing, whatever end times it states.
     */
    private suspend fun onHistoryGrant(rt: GroupRuntime, ev: GroupEvent.HistoryGranted) {
        if (ev.subject != me || rt.left) return
        if (rt.roster.endorsedBy[me] != ev.writer && !rt.roster.isOrganizer(ev.writer)) return
        if (!myWindowSettled(rt)) { if (rt.pendingHistory.none { it.writer == ev.writer && it.seq == ev.seq }) rt.pendingHistory += ev; return }
        val admitted = admission(rt, me) ?: return
        if (rt.roster.historyAuthority[RosterFold.endorseId(admitted)] != true) return
        val window = historyFromOf(rt, me)
        val mine = crypto.identity()
        val plain = try {
            val k = kdf.historyKey(crypto.agree(ev.ephPub), ev.ephPub, mine.agreePub, rt.id, me)
            crypto.open(k, ev.nonce, rt.id.bytes() + me.bytes(), ev.sealed)
        } catch (_: Exception) { null } ?: return
        try {
            val r = ByteReader(plain)
            repeat(r.varintInt(10_000)) {
                val id = OutingId.of(r.raw(16)); val name = NameSanitizer.cleanOuting(r.str(Limits.MAX_NAME)); val start = r.svarint()
                val end = r.svarint().takeIf { it >= 0 }; val starter = MemberId.of(r.raw(16))
                val gens = java.util.TreeMap<Int, ByteArray>(); repeat(r.varintInt(4_096)) { gens[r.u32().toInt()] = r.raw(32) }
                val k0 = gens[0]
                // outside my window: refused (an older end than my window's start, as its writer states it)
                if (end != null && end < window) return@repeat
                // the outing id is bound to its starter and its first key (4.3): a bundle cannot hand me a key for somebody else's outing
                // (v5 ids leave the start out, 4.3: either binding will do, both need the starter's key check)
                if (k0 == null || rt.outings.containsKey(id)) return@repeat
                if (kdf.outingId(rt.id, starter, kdf.keyCheck(k0), start) != id && kdf.sealedOutingId(rt.id, starter, kdf.keyCheck(k0)) != id) return@repeat
                for ((g, key) in gens) { store.saveKey(rt.id, id.hex, g, key) }
                rt.keys[id.hex] = gens
                rt.keyChecks.putIfAbsent("${id.hex}:0", kdf.keyCheck(k0))
                val o = Outing(id, rt.id, name, start, end ?: now(), starter, gens.lastKey(), OutingState.ENDED, null, false)
                rt.outings[id] = o; rt.pendingStarts.remove(id); store.saveOuting(o)
            }
        } catch (_: WireException) {}
        keysChanged(rt)
    }

    // ---- photo blobs ----
    override suspend fun addPhoto(outing: OutingId, thumbnail: ByteArray, full: ByteArray?): PhotoBlob {
        ensureLoaded()
        return lock.withLock {
            val rt = rts.values.firstOrNull { it.outings.containsKey(outing) } ?: throw IllegalArgumentException("unknown outing")
            blobs.addPhoto(rt, outing, thumbnail, full)
        }
    }
    override fun blobState(blobId: String): Flow<BlobState> = blobs.observe(blobId)
    override suspend fun readBlob(blobId: String): ByteArray? { ensureLoaded(); return lock.withLock { blobs.read(blobId) } }
    override suspend fun requestBlob(blobId: String, allowMetered: Boolean) { ensureLoaded(); lock.withLock { blobs.request(blobId, allowMetered) } }
    override suspend fun cancelBlob(blobId: String) { ensureLoaded(); lock.withLock { blobs.cancel(blobId) } }

    private val _power = MutableStateFlow(GroupPowerStats())
    override val powerStats: StateFlow<GroupPowerStats> get() = _power.asStateFlow()
    override fun resetPowerStats() { power.reset(now()); _power.value = power.snapshot(now()) }

    /** "Free space" for one outing now (also used by the app to load the engine early: an unknown id only loads). */
    override suspend fun compact(outing: OutingId) {
        ensureLoaded()
        lock.withLock {
            val rt = rts.values.firstOrNull { it.outings.containsKey(outing) } ?: return
            compactOutingL(rt, outing)
        }
    }

    /**
     * Retention (4.6): every outing that ended at least [GroupConfig.compactAfterMs] ago (by its wall-clock end) is compacted. Run from
     * the tick every [GroupConfig.compactEveryMs] of engine time; does nothing for a stream whose summary is already applied.
     */
    internal suspend fun compactEnded() {
        val t = now()
        for (rt in rts.values) for (o in rt.outings.values.toList()) {
            if (o.state != OutingState.ENDED) continue
            val end = o.endMs ?: continue
            if (t - end < config.compactAfterMs) continue
            compactOutingL(rt, o.id)
            if (t - end >= config.compactAfterMs + config.dropCompactedAfterMs) dropCompactedL(rt, o.id)
        }
    }

    /** Per member of an outing: the highest compacted seq whose rows were deleted, and every seq held up to it (kv "drop:<outing>"). */
    private suspend fun loadDropped(g: GroupId, outing: OutingId): Map<MemberId, Pair<Long, RangeSet>> {
        val b = store.loadKv(g, "drop:${outing.hex}") ?: return emptyMap()
        return try {
            val r = ByteReader(b); val out = HashMap<MemberId, Pair<Long, RangeSet>>()
            repeat(r.varintInt(10_000)) {
                val m = MemberId.of(r.raw(16)); val upTo = r.varint(); var set = RangeSet.EMPTY
                repeat(r.varintInt(1_000_000)) { val f = r.varint(); set = set.add(f, f + r.varint()) }
                out[m] = upTo to set
            }
            out
        } catch (_: WireException) { emptyMap() }
    }

    /**
     * Retention (4.6, round 2): deletes the compacted `Fix` rows of an outing that ended long ago ([GroupConfig.dropCompactedAfterMs]).
     * A compacted row keeps no payload and is never sent (peers get a marker and the writer's summary), but it still cost about 330 B
     * for good, a few MB per outing. Before the rows go, every seq this phone holds up to the compacted bound is written to a durable
     * note that the next load adds to the vector, so peers are not asked for them again and nothing is re-requested. The track
     * projection, summaries, finds and every other event stay.
     */
    private suspend fun dropCompactedL(rt: GroupRuntime, outing: OutingId) {
        val done = HashMap(loadDropped(rt.id, outing))
        val todo = ArrayList<Pair<StreamId, Long>>()
        for (stream in rt.vv.streams.filter { it.scope == outing.hex }) {
            val upTo = store.compactedBelow(stream)
            if (upTo <= (done[stream.member]?.first ?: 0L)) continue
            var held = done[stream.member]?.second ?: RangeSet.EMPTY
            for (r in rt.vv.ranges(stream).ranges) if (r.first <= upTo) held = held.add(r.first, minOf(r.last, upTo))
            done[stream.member] = upTo to held; todo += stream to upTo
        }
        if (todo.isEmpty()) return
        // the note first: a crash between it and the deletes leaves rows that are deleted again on the next run
        val w = ByteWriter().varint(done.size)
        for ((m, d) in done) { w.raw(m.bytes()).varint(d.first).varint(d.second.ranges.size); for (r in d.second.ranges) w.varint(r.first).varint(r.last - r.first) }
        store.saveKv(rt.id, "drop:${outing.hex}", w.toByteArray())
        for ((stream, upTo) in todo) store.dropCompacted(stream, upTo)
    }

    /**
     * Drops the payloads of the `Fix` events that their own writer's `TrackSummary` covers (only the writer can summarise its stream,
     * so no member can compact another's data on a forged summary). Rows, hashes and seqs stay, so the vector is unchanged; the track
     * projection stays (a rebuild keeps points at or below `compactedBelow`); peers that ask get a compaction marker and the summary.
     * Finds, alarms, coverage and everything else are never compacted.
     */
    private suspend fun compactOutingL(rt: GroupRuntime, outing: OutingId) {
        flushProjections() // the track points of fixes applied a moment ago are what compaction keeps
        for ((stream, sums) in rt.summaries.entries.toList()) {
            if (stream.scope != outing.hex) continue
            val covered = sums.filter { it.writer == stream.member && it.toSeq < MAX_SEQ }.maxOfOrNull { it.toSeq } ?: continue
            if (covered <= 0) continue
            val done = rt.compactedAt[stream] ?: store.compactedBelow(stream).also { rt.compactedAt[stream] = it }
            if (covered <= done && stream !in rt.compactDirty) continue
            store.markCompacted(stream, covered + 1)
            rt.compactedAt[stream] = maxOf(done, covered); rt.compactDirty -= stream
        }
    }

    // ---- coverage contract ----
    override fun publish(gridId: String, cells: LongArray) = onCoverage(gridId, cells)
    override fun remoteCells(): Flow<RemoteCells> = _remoteCells.asSharedFlow()
    override suspend fun union(gridId: String): Map<Long, MemberId> {
        val o = _active.value ?: return emptyMap()
        return store.coverage(o.id, gridId)
    }

    override suspend fun publishSweepPlan(plan: SweepPlan) {
        ensureLoaded()
        // every phone, the proposer included, works with the polygon as it travels (wire grid)
        val bytes = try { SweepPlanWire.encode(plan) } catch (e: IllegalArgumentException) { throw SweepPlanTooDetailedException(plan.params.length, SweepPlanWire.MAX_TOTAL_BYTES) }
        if (bytes.size > SweepPlanWire.MAX_TOTAL_BYTES) throw SweepPlanTooDetailedException(bytes.size, SweepPlanWire.MAX_TOTAL_BYTES)
        val canonical = SweepPlanWire.decode(bytes) ?: throw SweepPlanTooDetailedException(bytes.size, SweepPlanWire.MAX_TOTAL_BYTES)
        lock.withLock {
            val o = _active.value ?: return
            val rt = rts[o.group] ?: return
            if (bytes.size <= SweepPlanWire.PART_BYTES) write(rt, o.id.hex) { s, h -> GroupEvent.SweepPlanned(me, s, h, canonical) }
            else {
                val parts = SweepPlanWire.split(bytes)
                for ((i, c) in parts.withIndex()) write(rt, o.id.hex) { s, h -> GroupEvent.SweepPlanPart(me, s, h, canonical.planId, i, parts.size, c) }
            }
            afterChange(rt)
        }
    }

    override suspend fun acceptSweepPlan(planId: String, accept: Boolean) {
        ensureLoaded()
        lock.withLock {
            val o = _active.value ?: return
            val rt = rts[o.group] ?: return
            write(rt, o.id.hex) { s, h -> GroupEvent.SweepAccepted(me, s, h, planId.take(64), accept) }
            afterChange(rt)
        }
    }

    override suspend fun claimSweepLine(planId: String, line: Int, claim: Boolean) {
        ensureLoaded()
        lock.withLock {
            val o = _active.value ?: return
            val rt = rts[o.group] ?: return
            write(rt, o.id.hex) { s, h -> GroupEvent.SweepClaimed(me, s, h, planId, line, claim) }
            afterChange(rt)
        }
    }

    override fun beginInvite(group: GroupId): InviteSession = links?.beginInvite(group) ?: error("group mode is not running")
    override suspend fun joinFromQr(payload: String): JoinSession = (links ?: error("group mode is not running")).joinFromQr(payload)
    override suspend fun joinFromCode(code: String): JoinSession = (links ?: error("group mode is not running")).joinFromCode(code)

    // =====================================================================================================
    // GroupFeed (survey -> group). Called from service threads: work is queued onto the engine scope.
    // =====================================================================================================

    // rate limits run on engine time ([mono]): a clock set back must not stop fixes, presence or coverage until it catches up
    private var lastFixMs = Long.MIN_VALUE
    private var lastFixLat = 0.0
    private var lastFixLon = 0.0
    private var lastPresenceMs = -1_000_000_000L
    private var battery: Int? = null
    private var detectorLinked = false
    private val coverageBuf = HashMap<String, ArrayList<Long>>()
    private var lastCoverageFlushMs = -1_000_000_000L
    private var lastAlarmSeq: Long? = null

    private fun sharingOutingL(): Pair<GroupRuntime, Outing>? {
        if (_sharing.value != SharingState.ON || !settings.value.shareLocation) return null
        for (rt in rts.values) {
            if (rt.left) continue
            val o = rt.outings.values.firstOrNull { it.state == OutingState.ACTIVE && it.participating } ?: continue
            return rt to o
        }
        return null
    }

    private fun participatingL(): Pair<GroupRuntime, Outing>? {
        for (rt in rts.values) {
            if (rt.left) continue
            val o = rt.outings.values.firstOrNull { it.state == OutingState.ACTIVE && it.participating } ?: continue
            return rt to o
        }
        return null
    }

    private fun launchLocked(block: suspend () -> Unit) {
        val sc = scope ?: return
        sc.launch { lock.withLock { block() } }
    }

    private fun blur(v: Double): Double = if (settings.value.blurTo100m) Math.round(v * 1000.0) / 1000.0 else v

    override fun onDeviceState(batteryPct: Int?, detectorLinked: Boolean) { battery = batteryPct; this.detectorLinked = detectorLinked }

    override fun onFix(fix: GeoFix, doseMicroSvH: Double?, cps: Double?) {
        launchLocked {
            val (rt, o) = sharingOutingL() ?: return@launchLocked
            val t = now(); val m = mono()
            val lat = blur(fix.lat); val lon = blur(fix.lon)
            val never = lastFixMs == Long.MIN_VALUE
            val moved = if (never) Double.MAX_VALUE else distanceM(lastFixLat, lastFixLon, lat, lon)
            val moving = (fix.speedMps ?: 0f) > 0.5f || moved >= config.fixMovingM
            val due = never || (m - lastFixMs >= config.fixMovingMs && moved >= config.fixMovingM) || m - lastFixMs >= config.fixStationaryMs
            val pr = Presence(me, nextHlc(), fix.wallMs, lat, lon, fix.accuracyM, fix.speedMps, fix.bearingDeg, doseMicroSvH, battery, t, detectorLinked, SharingState.ON)
            if (due) {
                lastFixMs = m; lastFixLat = lat; lastFixLon = lon
                write(rt, o.id.hex) { s, h ->
                    GroupEvent.Fix(me, s, h, fix.wallMs, Math.round(lat * 1e7).toInt(), Math.round(lon * 1e7).toInt(), Math.round(fix.accuracyM * 10f).coerceIn(0, 65_535),
                        doseMicroSvH?.let { Math.round(it * 1000.0) }, cps?.let { Math.round(it) },
                        fix.speedMps?.let { Math.round(it * 100f) }, fix.bearingDeg?.let { Math.round(it) % 360 }, fix.altitudeM?.let { Math.round(it * 10.0).toInt() })
                }
            }
            presenceLatest[me] = pr
            if (m - lastPresenceMs >= (if (moving) config.presenceMovingMs else config.presenceStationaryMs)) {
                lastPresenceMs = m
                val key = rt.currentKey(rt.id.hex); val gen = rt.currentGen(rt.id.hex)
                if (key != null && gen != null) links?.floodPresence(rt, PresenceCodec.build(crypto, kdf, rt.id, gen, key, pr.pSeq, pr), config.presenceTtl, null)
            }
            _presence.value = HashMap(presenceLatest)
            flushProjections()
        }
    }

    private fun distanceM(la1: Double, lo1: Double, la2: Double, lo2: Double): Double {
        val dy = (la2 - la1) * app.fieldtick.geo.Geo.METERS_PER_DEG_LAT
        val dx = (lo2 - lo1) * app.fieldtick.geo.Geo.metersPerDegLon((la1 + la2) / 2)
        return Math.hypot(dx, dy)
    }

    private fun toFindEvent(f: FindSnapshot, s: Long, h: Long): GroupEvent.FindMade {
        val blur = settings.value.blurTo100m
        val la = f.lat?.let { if (blur) Math.round(it * 1000.0) / 1000.0 else it }; val lo = f.lon?.let { if (blur) Math.round(it * 1000.0) / 1000.0 else it }
        return GroupEvent.FindMade(me, s, h, f.uuid.take(64), f.tMs, la?.let { Math.round(it * 1e7).toInt() }, lo?.let { Math.round(it * 1e7).toInt() },
            Math.round(f.accM * 10f).coerceIn(0, 65_535), f.name.take(120), f.note.take(2000), f.peakDoseNSvH, f.peakCps,
            f.ratio?.let { Math.round(it * 1000.0).toInt() }, f.bandCode.coerceIn(0, 255), f.photoBlobs.take(Limits.MAX_PHOTOS), publishable = f.publishable)
    }

    private fun sharedFindsOf(rt: GroupRuntime, o: Outing): Set<String> =
        rt.findHist.filter { it.key.first == o.id }.filter { (_, h) -> h.sharedBy(me) }.keys.map { it.second }.toSet()

    override fun onFind(find: FindSnapshot) {
        launchLocked {
            val (rt, o) = participatingL() ?: return@launchLocked
            if (!settings.value.autoShareFinds || find.isPrivate) return@launchLocked
            if (find.uuid.take(64) in sharedFindsOf(rt, o)) return@launchLocked
            write(rt, o.id.hex) { s, h -> toFindEvent(find, s, h) }
            afterChange(rt)
        }
    }

    /**
     * Every outing (active or ended, of any group this phone is still an active member of) in which this phone shared [uuid] and
     * has not withdrawn it, and whose key it still holds. Logs are per member and append-only, so an edit or a delete written
     * into an ended outing's stream reaches the members the next time they sync that outing (section 15.2).
     */
    private fun outingsSharing(uuid: String, everShared: Boolean = false): List<Pair<GroupRuntime, OutingId>> {
        val out = ArrayList<Pair<GroupRuntime, OutingId>>()
        for (rt in rts.values) {
            if (rt.left || rt.roster.members[me]?.state != MemberState.ACTIVE) continue
            for ((k, h) in rt.findHist) {
                if (k.second != uuid || rt.currentGen(k.first.hex) == null) continue
                if (if (everShared) h.made.any { it.writer == me } else h.sharedBy(me)) out += rt to k.first
            }
        }
        return out
    }

    override fun onFindEdited(find: FindSnapshot) {
        launchLocked {
            val uuid = find.uuid.take(64)
            // An explicit Private choice withdraws the find from every outing it was ever shared with, even where this phone's own log
            // says it is withdrawn already: a share this phone lost (crash) but the friends hold must not survive the user's choice.
            val targets = outingsSharing(uuid, everShared = find.isPrivate && find.shareExplicitly)
            val touched = LinkedHashSet<GroupRuntime>()
            // 1. every outing that already holds the find gets the edit (or, for Private, the withdrawal), ended ones included
            for ((rt, oid) in targets) {
                if (find.isPrivate) write(rt, oid.hex) { s, h -> GroupEvent.FindDeleted(me, s, h, uuid) }
                else write(rt, oid.hex) { s, h ->
                    GroupEvent.FindEdited(me, s, h, uuid, find.name.take(120), find.note.take(2000), find.photoBlobs.take(Limits.MAX_PHOTOS), find.publishable)
                }
                touched += rt
            }
            // 2. not shared with the outing this phone takes part in yet: the user's explicit Group/Public choice always shares it
            // (section 15); otherwise only automatic sharing does, and only for a find of this outing (renaming an old find during
            // an outing must not send it).
            participatingL()?.let { (rt, o) ->
                if (find.isPrivate || targets.any { it.first === rt && it.second == o.id }) return@let
                val auto = settings.value.autoShareFinds && FindSharing.madeDuringOuting(find.tMs, o.startMs, if (o.startedBy == me) 0L else offsetOf(rt, o.startedBy))
                if (find.shareExplicitly || auto) { write(rt, o.id.hex) { s, h -> toFindEvent(find, s, h) }; touched += rt }
            }
            for (rt in touched) afterChange(rt)
        }
    }

    override fun onFindDeleted(uuid: String) {
        launchLocked {
            val u = uuid.take(64)
            val targets = outingsSharing(u, everShared = true)
            for ((rt, oid) in targets) write(rt, oid.hex) { s, h -> GroupEvent.FindDeleted(me, s, h, u) }
            for (rt in targets.map { it.first }.distinct()) afterChange(rt)
        }
    }

    override fun onAlarm(level: AlarmLevel, text: String, doseMicroSvH: Double?, at: GeoFix?) {
        launchLocked {
            val (rt, o) = participatingL() ?: return@launchLocked
            if (!settings.value.shareAlarms || _sharing.value != SharingState.ON) return@launchLocked
            val lvl = when (level) { AlarmLevel.NOTICE -> 1; AlarmLevel.WARNING -> 2; AlarmLevel.DANGER -> 3; else -> 0 }
            if (lvl == 0) {
                val ref = lastAlarmSeq
                if (level == AlarmLevel.NONE && ref != null) { lastAlarmSeq = null; write(rt, o.id.hex) { s, h -> GroupEvent.AlarmCleared(me, s, h, ref) } }
                return@launchLocked
            }
            val e = write(rt, o.id.hex) { s, h ->
                GroupEvent.AlarmRaised(me, s, h, lvl, now(), at?.let { Math.round(blur(it.lat) * 1e7).toInt() }, at?.let { Math.round(blur(it.lon) * 1e7).toInt() },
                    Math.round((doseMicroSvH ?: 0.0) * 1000.0), AlarmKind.DOSE)
            }
            lastAlarmSeq = e?.seq
        }
    }

    override fun onCoverage(gridId: String, cells: LongArray) {
        launchLocked {
            val (_, _) = participatingL() ?: return@launchLocked
            coverageBuf.getOrPut(gridId) { ArrayList() }.addAll(cells.asList())
            if (mono() - lastCoverageFlushMs >= config.coverageMinIntervalMs) flushCoverageL()
        }
    }

    private suspend fun flushCoverageL() {
        val (rt, o) = participatingL() ?: return
        lastCoverageFlushMs = mono()
        for ((grid, list) in coverageBuf.toList()) {
            if (list.isEmpty()) continue
            val all = list.distinct().toLongArray(); list.clear()
            for (chunk in all.toList().chunked(Limits.MAX_CELLS)) {
                val arr = chunk.toLongArray()
                val z = CellCodec.z(arr.first())
                write(rt, o.id.hex) { s, h -> GroupEvent.CoverageAdded(me, s, h, grid, z, arr) }
            }
        }
        afterChange(rt)
    }

    // =====================================================================================================
    // GroupHost
    // =====================================================================================================

    override val needsLocation: Boolean get() = _active.value != null && _sharing.value == SharingState.ON && settings.value.shareLocation

    override fun attach(scope: CoroutineScope, transports: List<GroupTransport>, clock: Clock) {
        this.scope = scope; this.clock = clock
        val lm = LinkManager(this, transports); links = lm
        for (tr in transports) jobs += scope.launch { tr.status.collect { st -> _transports.value = _transports.value + (tr.id to st) } }
        jobs += scope.launch {
            ensureLoaded()
            lock.withLock { lm.start(); afterChange() }
            while (isActive) {
                delay(config.tickMs)
                lock.withLock { tickL(lm) }
            }
        }
    }

    override suspend fun detach() {
        jobs.forEach { it.cancel() }; jobs.clear()
        lock.withLock { links?.stop(); links = null; flushProjections() }
        scope = null
    }

    private var lastCompactMs = -1_000_000_000_000L

    private suspend fun tickL(lm: LinkManager) {
        val t = now()
        val m = mono()
        lm.tick(t)
        for (rt in rts.values) {
            for ((id, o) in rt.outings.toList()) {
                if (o.state == OutingState.ACTIVE && m - (rt.lastEventMs[id] ?: m) > config.outingAutoCloseMs) endOuting(rt, o)
            }
        }
        if (coverageBuf.values.any { it.isNotEmpty() } && m - lastCoverageFlushMs >= config.coverageMinIntervalMs) flushCoverageL()
        for (rt in rts.values) for (o in rt.sweepWatch.toList()) recomputeSweep(rt, o, persist = true)
        if (m - lastCompactMs >= config.compactEveryMs) { lastCompactMs = m; compactEnded() }
        for (rt in rts.values.toList()) {
            if (rt.leaving && (m - rt.leaveSince > config.leaveLingerMs || (rt.leaveSeq > 0 && lm.peerHas(rt, StreamId(rt.id.hex, me), rt.leaveSeq)))) finishLeave(rt)
            if (rt.presenceHwDirty) { rt.presenceHwDirty = false; savePresenceHw(rt) }
        }
        // presence goes grey by receive time; keep the map fresh for observers
        afterChange()
    }
}

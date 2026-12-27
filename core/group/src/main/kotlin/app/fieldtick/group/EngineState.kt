package app.fieldtick.group

/** Tunables of the engine; tests shrink them, the app uses the defaults. */
data class GroupConfig(
    val seqBlock: Int = 64,
    val tickMs: Long = 2_000,
    val heartbeatMs: Long = 20_000,
    val missedHeartbeats: Int = 3,
    val summaryIntervalMs: Long = 60_000,
    val summaryAfterForeign: Int = 20,
    val handshakeTimeoutMs: Long = 10_000,
    val window: Int = 4,
    val batchBytes: Int = 24_000,
    val batchTimeoutMs: Long = 20_000,
    val maxLinks: Int = 4,
    val outingAutoCloseMs: Long = 12L * 60 * 60 * 1000,
    val hlcReserveMs: Long = 60_000,
    val hlcMaxSkewMs: Long = 5L * 60 * 1000,
    val inviteTtlMs: Long = 10L * 60 * 1000,
    val joinHandshakeTimeoutMs: Long = 60_000,
    /** How long (engine time) an inviter waits for the joiner's acknowledgement of the Welcome before the endorsement is dropped. */
    val welcomeAckTimeoutMs: Long = 30_000,
    /** Organizers after the first (by member id) wait this long per rank before rotating keys (deduplication, 16.3). */
    val rekeyStaggerMs: Long = 20_000,
    /** Link HELLO version (16.6). Production 4 (group-decisions: envelope v5); tests play an older build that the link refuses. */
    val helloVersion: Int = 4,
    val fixMovingMs: Long = 10_000,
    val fixMovingM: Double = 15.0,
    val fixStationaryMs: Long = 60_000,
    val presenceMovingMs: Long = 5_000,
    val presenceStationaryMs: Long = 30_000,
    val coverageMinIntervalMs: Long = 20_000,
    val dialDelayMs: Long = 8_000,
    /** Link rotation at the cap (LinkManager.rotateOut): at most one per this long, the rotated peer is not relinked for [rotateHoldMs]. */
    val rotateMinMs: Long = 120_000,
    val rotateHoldMs: Long = 60_000,
    /** A member nothing was received from (directly or relayed) for this long counts as unreachable when every link slot is taken. */
    val unheardMs: Long = 180_000,
    val redialMinMs: Long = 2_000,
    val redialMaxMs: Long = 60_000,
    val staleMemberMs: Long = 10L * 60 * 1000,
    val presenceTtl: Int = 3,
    val appVersion: String = "",
    /** Backlog (non-find, non-control) envelopes queued per peer per rebuild; control, finds and coverage are never counted against it. */
    val queueBudget: Int = 20_000,
    /** Recompute the projections of active outings from the events at start-up (self-heals a store that lost its tail). */
    val rebuildOnLoad: Boolean = true,
    /** A plan whose hlc is further ahead of this phone's clock than this is not eligible until the clock catches up. */
    val sweepMaxFutureMs: Long = 30L * 60 * 1000,
    /** Received photos kept per group before the least recently used are dropped (own photos are never dropped). */
    val blobQuotaBytes: Long = 200L * 1024 * 1024,
    /** Production: an exception while handling one transport event is logged and the event dropped; tests set this to fail fast. */
    val failFast: Boolean = false,
    /** How long a leaver keeps trying to hand its `MemberLeft` to a peer before it deletes the keys anyway. */
    val leaveLingerMs: Long = 10L * 60 * 1000,
    /** Envelope version this engine writes. Production writes [EnvelopeCodec.VERSION]; tests play an older build. */
    val writeVersion: Int = EnvelopeCodec.VERSION,
    /** Newest envelope version this engine reads; newer ones are dropped as a build that predates them would (mixed-version tests). */
    val readMaxVersion: Int = EnvelopeCodec.VERSION,
    /**
     * A peer that receives envelopes in an acknowledged batch but neither applies nor rejects them (it parked them, or its build
     * cannot read their version) is not offered them again on that link for this long, doubling up to [refusedMaxBackoffMs].
     */
    val refusedBackoffMs: Long = 5L * 60 * 1000,
    val refusedMaxBackoffMs: Long = 60L * 60 * 1000,
    /** Compaction (4.6) drops the fix payloads a member's own `TrackSummary` covers once its outing ended this long ago (wall clock). */
    val compactAfterMs: Long = 24L * 60 * 60 * 1000,
    /** How often (engine time) the engine looks for ended outings to compact. */
    val compactEveryMs: Long = 60L * 60 * 1000,
    /**
     * Retention of compacted rows (round 2): once an outing ended at least [compactAfterMs] + this long ago (wall clock), the payload-less
     * rows of its compacted `Fix` events are deleted; their seqs stay in the vector through a durable range note, so nothing is asked
     * for again. A compacted row could never be sent to anyone (peers get a marker and the summary either way), so this loses only the
     * per-event hash, i.e. the detection of an equivocation about a position fix older than that.
     */
    val dropCompactedAfterMs: Long = 30L * 24 * 60 * 60 * 1000,
)

/** User choices that gate what the feed publishes (the app maps its `group.*` settings onto this). */
data class GroupSettings(
    val autoShareFinds: Boolean = true,
    val shareAlarms: Boolean = true,
    val shareLocation: Boolean = true,
    /** Round published positions to about 100 m. */
    val blurTo100m: Boolean = false,
    /** Fetch the thumbnails of friends' finds automatically (full photos are always on request). */
    val fetchThumbnails: Boolean = true,
)

internal class Parked(val bytes: ByteArray, val key: String)

internal class FindHist {
    val made = ArrayList<GroupEvent.FindMade>()
    val edits = ArrayList<GroupEvent.FindEdited>()
    val deletes = ArrayList<GroupEvent.FindDeleted>()

    /**
     * [member] shares the find right now: its latest `Find` comes after its latest `FindDelete` in its own log. A find made Private
     * (withdrawn) and later shared again has a second `Find` above the delete (section 4.1: the owner's seq order decides).
     */
    fun sharedBy(member: MemberId): Boolean {
        val m = made.filter { it.writer == member }.maxOfOrNull { it.seq } ?: return false
        val d = deletes.filter { it.writer == member }.maxOfOrNull { it.seq } ?: return true
        return m > d
    }
}

internal class SeqAlloc(var next: Long, var end: Long)

internal object Types {
    val ROSTER = setOf(EventType.ENDORSE, EventType.REVOKE, EventType.MEMBERSHIP, EventType.PROFILE, EventType.ROLE)
    val CONTROL_LOAD = setOf(EventType.ENDORSE, EventType.REVOKE, EventType.MEMBERSHIP, EventType.PROFILE, EventType.KEY_UPDATE, EventType.KEY_GRANT, EventType.OUTING_START, EventType.SEQ_SKIP, EventType.TRACK_SUMMARY,
        EventType.ROLE, EventType.HISTORY_GRANT)
    val OUTING_LOAD = setOf(EventType.FIND, EventType.FIND_EDIT, EventType.FIND_DELETE, EventType.SWEEP_PLAN, EventType.SWEEP_PART, EventType.SWEEP_ACCEPT, EventType.SWEEP_CLAIM, EventType.ALARM, EventType.ALARM_CLEAR, EventType.OUTING_LEAVE, EventType.OUTING_JOIN, EventType.KEY_UPDATE, EventType.KEY_GRANT, EventType.SEQ_SKIP, EventType.TRACK_SUMMARY)
}

/** Everything the engine keeps in memory per group (rebuilt from the store on load). */
internal class GroupRuntime(var group: Group) {
    var seed: List<Member> = emptyList()
    /** group-orgs: the Welcome's past (the inviter's `seen` when it welcomed me): what [seed] already reflects (16.2). */
    var seedSeen: Map<MemberId, Long> = emptyMap()
    /** Every key update of every scope (authority events, judged by the roster fold, 16.2). */
    val keyUpdateEvents = ArrayList<GroupEvent.KeyUpdated>()
    /** Key updates whose causal past is not all here yet: adopted once it is and they are valid. */
    val pendingKeyUpdates = ArrayList<GroupEvent.KeyUpdated>()
    /**
     * Control envelopes here, signed by a known member, that cannot be read yet (no key of their generation): they count as held for an
     * authority event's past (16.2), whose judgement needs only the authority events, which are written in the clear from v4.
     */
    val presentUnread = HashMap<StreamId, RangeSet>()
    /** Engine time this phone first saw that a key rotation is needed (organizers after the first wait their turn, 16.3). */
    var rekeySince: Long? = null
    var roster: RosterState = RosterState(emptyMap(), group.organizer, setOf(group.organizer), false, emptyMap(), emptyMap())
    val keys = HashMap<String, java.util.TreeMap<Int, ByteArray>>()
    val keyChecks = HashMap<String, ByteArray>()
    val outings = LinkedHashMap<OutingId, Outing>()
    var vv = VersionVector()
    val controlEvents = ArrayList<GroupEvent>()
    val skips = HashMap<StreamId, RangeSet>()
    val summaries = HashMap<StreamId, MutableList<GroupEvent.TrackSummary>>()
    val parked = ArrayList<Parked>()
    val parkedKeys = HashSet<String>()
    var parkedBytes = 0
    /** Bumped on every roster or key change: parked envelopes are only worth another try after one (each try verifies a signature). */
    var parkEpoch = 0L
    var drainedEpoch = -1L
    val equivocators = HashSet<MemberId>()
    var myEndorsement: ByteArray? = null
    val findHist = HashMap<Pair<OutingId, String>, FindHist>()
    val sweepEvents = HashMap<OutingId, ArrayList<GroupEvent>>()
    val alarms = HashMap<OutingId, ArrayList<GroupAlarm>>()
    val counters = HashMap<Triple<String, MemberId, Int>, Int>()
    val outingLeft = HashMap<OutingId, HashSet<MemberId>>()
    /** Highest seq of each member's own `OutingJoin` / `OutingLeave` per outing: who takes part right now (discovery duty, 3.6). */
    val outingJoinSeq = HashMap<Pair<OutingId, MemberId>, Long>()
    val outingLeaveSeq = HashMap<Pair<OutingId, MemberId>, Long>()
    /**
     * Members who wrote something of their own into an outing (round 2): key material and seq skips do not count, so an organizer at home
     * who rekeys the outing after a removal is not taken for a participant (who would never leave it and keep the others looking for it).
     */
    val outingWriters = HashSet<Pair<OutingId, MemberId>>()

    /** [m] takes part in [o]: it started it, announced joining it or wrote into it, and has not left it since. */
    fun participates(o: Outing, m: MemberId): Boolean {
        val joined = outingJoinSeq[o.id to m]
        val left = outingLeaveSeq[o.id to m] ?: return o.startedBy == m || joined != null || (o.id to m) in outingWriters
        return joined != null && joined > left
    }
    val lastEventMs = HashMap<OutingId, Long>()
    val peerFloor = HashMap<StreamId, Long>()
    /** Own-stream reservation when the first peer report of each stream was checked this run (bounds [GroupEngine.bumpSeqFloor]). */
    val seqBumpBase = HashMap<StreamId, Long>()
    val pendingGrants = ArrayList<GroupEvent.KeyGranted>()
    /**
     * Per member, control seqs this phone recorded as unreadable for good *here* (written under a key generation older than any it holds;
     * group-decisions). They count as held in the causal past it declares ([GroupEngine.authoritySeen]); persisted in kv "unread".
     */
    val unreadableHere = HashMap<MemberId, RangeSet>()
    var unreadableDirty = false
    /** History bundles for me waiting until my own history window is settled (group-decisions, 16.5). */
    val pendingHistory = ArrayList<GroupEvent.HistoryGranted>()
    val grantedKeys = HashSet<String>()
    val updateWraps = HashMap<String, Set<MemberId>>()
    /** Outing scope -> members its `OutingStarted` wrapped generation 0 to (first writer wins, as for the key check). */
    val outingStartWraps = HashMap<String, Set<MemberId>>()
    /** Outings this phone knows of but holds no key for yet (no wrap in their start, e.g. it joined the group while they ran apart from its inviter): registered when a grant of generation 0 arrives. */
    val pendingStarts = HashMap<OutingId, GroupEvent.OutingStarted>()
    /** Latest `OutingLeave` hybrid time per outing: an outing every participant left ends at the same time on every phone. */
    val outingLeaveHlc = HashMap<OutingId, Long>()
    var lastKeyUpdateHlc = 0L
    /** Outings with a plan that is ahead of this phone's clock: re-evaluated every tick. */
    val sweepWatch = HashSet<OutingId>()
    /** Photo refs of the finds of this group by blob id. */
    internal val blobRefs = HashMap<String, BlobRef>()
    /** Departure events (writer, seq) the organizer already rekeyed for: a leaver's own clock can be ahead of any KeyUpdate hlc. */
    val rekeyedDepartures = HashSet<Pair<MemberId, Long>>()
    /** Members who joined the roster through a revoked member's endorsement after the revocation (no keys until the organizer confirms). */
    val lateAdmits = HashSet<MemberId>()
    /** I wrote my own `MemberLeft` and keep the control key and a minimal link until a peer has acknowledged it ([GroupConfig.leaveLingerMs]). */
    var leaving = false
    var leaveSeq = 0L
    var leaveSince = 0L
    /** Highest presence sequence seen per member, persisted: replayed presence frames after a restart are ignored. */
    val presenceHw = HashMap<MemberId, Long>()
    var presenceHwDirty = false
    /**
     * Summaries whose synthetic points may be in the track table: (outing, writer, summary seq) -> covered real seq range. Seqs are per
     * stream, so the same writer's summaries of two outings can share a seq; filled for every stored summary at load, so a real fix
     * that arrives after a restart still replaces the simplified trace.
     */
    val syntheticTracks = HashMap<Triple<OutingId, MemberId, Long>, LongRange>()
    /** Ended outings (hex) whose projections may lag their stored events (persisted in kv "dirty"; rebuilt at the next start). */
    val dirtyOutings = LinkedHashSet<String>()
    /** Friends' finds this user kept ("Keep"): find uuid -> local find id (kv "kept"); survives projection rebuilds (X5). */
    val kept = HashMap<String, Long>()
    /**
     * Ranges peers announced as compacted (known-empty), bounded per stream. Never part of the vector: a forged marker must not stop this
     * phone from accepting the real envelopes (security C1). Only the sync status uses it, and only where a `TrackSummary` of the stream's
     * own writer covers it (a marker may arrive before its summary).
     */
    val knownEmpty = HashMap<StreamId, RangeSet>()
    /** Per stream, the highest seq compaction covered so far (lazily read from the store) and streams with fixes stored below it since. */
    val compactedAt = HashMap<StreamId, Long>()
    val compactDirty = HashSet<StreamId>()
    var left = false
    val lastHeard = HashMap<MemberId, Long>()
    /** Engine time ([GroupEngine.mono]) anything of a member last arrived, directly or relayed. */
    val lastHeardMono = HashMap<MemberId, Long>()
    /** Highest control-key generation each member is known to hold (it wrote under it, or its summary listed it). */
    val memberGen = HashMap<MemberId, Int>()
    val clockSamples = HashMap<MemberId, ArrayDeque<Long>>()
    val id: GroupId get() = group.id

    fun currentGen(scope: String): Int? = keys[scope]?.lastKey()
    fun key(scope: String, gen: Int): ByteArray? = keys[scope]?.get(gen)
    fun currentKey(scope: String): ByteArray? = keys[scope]?.lastEntry()?.value
    fun scopes(): List<String> = listOf(group.id.hex) + outings.keys.map { it.hex }
}

package app.fieldtick.data.coverage

import app.fieldtick.group.MemberId

/**
 * What a shared sweep plan says besides its polygon, in `GroupSweepPlan.params` (a string of `key=value` lines, at most
 * [MAX_BYTES] characters, of which the polylines take almost all; unknown keys are kept for others to read). The planner's own key `p=` (the generated
 * polylines) lives next to ours in the same string; [with] keeps keys it does not know.
 *
 * Keys: `n` area name (at most [MAX_NAME] characters), `eta` estimated minutes, `m` the sweep mode name, `c` = 1 when the
 * surveys recorded before the start count towards the lines.
 */
data class PlanParams(
    val name: String = "",
    val etaMinutes: Int = 0,
    val mode: String = "",
    val countEarlier: Boolean = false,
    /** Keys this class does not interpret (the planner's `p=`), carried along unchanged. */
    val extra: Map<String, String> = emptyMap(),
) {
    fun encode(): String = buildList {
        if (name.isNotBlank()) add("n=" + clean(name).take(MAX_NAME))
        if (etaMinutes > 0) add("eta=$etaMinutes")
        if (mode.isNotBlank()) add("m=" + clean(mode))
        if (countEarlier) add("c=1")
        for ((k, v) in extra) if (k !in OWN_KEYS && k.isNotBlank()) add("${clean(k)}=${v.replace("\n", "")}")
    }.joinToString("\n")

    companion object {
        const val MAX_NAME = 40
        /**
         * Budget of the whole params string. The group core takes up to `SweepPlanWire.MAX_PARAMS_CHARS` (250 000) and splits
         * plans over several events; this stays far below that (about 45 KB of lines, 2 events) so a plan syncs quickly over a
         * weak link. A dump that still does not fit gets "too detailed to share" and wider spacing.
         */
        const val MAX_BYTES = 60_000
        private val OWN_KEYS = setOf("n", "eta", "m", "c")

        private fun clean(s: String) = s.replace('\n', ' ').replace('\r', ' ').trim()

        fun decode(params: String): PlanParams {
            if (params.isBlank()) return PlanParams()
            val kv = LinkedHashMap<String, String>()
            for (line in params.split('\n')) {
                val i = line.indexOf('=')
                if (i > 0) kv[line.substring(0, i)] = line.substring(i + 1)
            }
            return PlanParams(
                name = kv["n"].orEmpty(),
                etaMinutes = kv["eta"]?.toIntOrNull()?.coerceIn(0, 100_000) ?: 0,
                mode = kv["m"].orEmpty(),
                countEarlier = kv["c"] == "1",
                extra = kv.filterKeys { it !in OWN_KEYS },
            )
        }
    }
}

/** A proposal waiting for this member's decision. */
data class SweepProposal(val plan: GroupSweepPlan, val proposerName: String)

/** What the controller has to do after the tracker looked at the outing's plan. */
sealed interface ProposalEffect {
    data object Nothing : ProposalEffect

    /** Run the plan here now (my own proposal, or one the user accepted). */
    data class Adopt(val plan: GroupSweepPlan) : ProposalEffect

    /** Show the calm prompt. */
    data class Prompt(val plan: GroupSweepPlan) : ProposalEffect
}

/** The result of pressing Accept. */
sealed interface AcceptResult {
    data object NoProposal : AcceptResult

    /** Another sweep is running here: ask before replacing it. */
    data class NeedsConfirmation(val plan: GroupSweepPlan, val runningName: String) : AcceptResult
    data class Adopt(val plan: GroupSweepPlan) : AcceptResult
}

/** A declined proposal with the moment of the answer, as [ProposalMemory] keeps it for the "Declined proposals" list. */
data class DeclinedRecord(val plan: GroupSweepPlan, val declinedAtMs: Long)

/**
 * Where a phone keeps which shared plans were declined or stopped here, across restarts (nothing leaves the phone). The ids
 * make sure a restart never asks again; the details of the latest declined plans let the user still accept one after a
 * restart ("Declined proposals").
 */
interface ProposalMemory {
    /** Declined and stopped plan ids, oldest first. */
    fun load(): Pair<List<String>, List<String>>
    fun save(declined: List<String>, stopped: List<String>)

    /** Details of declined plans, oldest first. Default: not kept (the list then starts empty after a restart). */
    fun loadDeclinedDetails(): List<DeclinedRecord> = emptyList()
    fun saveDeclinedDetails(details: List<DeclinedRecord>) {}

    /** Emits when the stored details were wiped (a group was deleted or left): a running tracker forgets its copy too. */
    val wiped: kotlinx.coroutines.flow.Flow<Unit> get() = kotlinx.coroutines.flow.emptyFlow()

    data object None : ProposalMemory {
        override fun load(): Pair<List<String>, List<String>> = emptyList<String>() to emptyList()
        override fun save(declined: List<String>, stopped: List<String>) = Unit
    }
}

/** The sweep that runs on this phone, as far as proposals care. */
data class RunningSweep(val areaName: String, val groupPlanId: String?)

/**
 * Consent for shared sweep plans (pure state, driven by the controller).
 *
 * - My own proposal starts at once on my phone; the others are asked ("Accept" / "Not now").
 * - A plan that already runs here, one the user declined and one the user stopped is never offered again.
 * - Accepting while another sweep runs needs a confirmation; declining keeps the running one.
 * - A newer plan from the outing replaces an unanswered proposal (the latest plan is the one that counts).
 */
class SweepProposalTracker(
    private val memory: ProposalMemory = ProposalMemory.None,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    var pending: GroupSweepPlan? = null
        private set
    private val declined = LinkedHashSet<String>()
    private val stopped = LinkedHashSet<String>()
    /**
     * Declined plans with details, oldest first (persisted through [ProposalMemory.saveDeclinedDetails], at most [MAX_DETAILS],
     * each for [DETAILS_TTL_MS]); the plan ids in [declined] outlive the details, so an expired one is still never asked again.
     */
    private val declinedPlans = LinkedHashMap<String, Pair<GroupSweepPlan, Long>>()
    /** The outing's latest plan: only it can still be accepted. */
    private var latest: GroupSweepPlan? = null

    init {
        // A restart must not bring back a question the user answered (or a plan they stopped): the plan ids are kept.
        val (d, s) = memory.load()
        declined += d.takeLast(MAX_REMEMBERED)
        stopped += s.takeLast(MAX_REMEMBERED)
        // ...and what was declined stays in the list (and can still be accepted while it is the outing's plan).
        val stored = runCatching { memory.loadDeclinedDetails() }.getOrDefault(emptyList())
        for (r in stored) if (r.plan.planId in declined && fresh(r.declinedAtMs)) declinedPlans[r.plan.planId] = r.plan to r.declinedAtMs
        trimDetails()
        if (declinedPlans.size != stored.size) saveDetails()
    }

    /** A clock set back makes an answer look younger, never older: it is kept until the clock passes it again. */
    private fun fresh(atMs: Long): Boolean = nowMs() - atMs <= DETAILS_TTL_MS

    /** Drops expired details and the oldest beyond [MAX_DETAILS]; true when anything went. */
    private fun trimDetails(): Boolean {
        val before = declinedPlans.size
        declinedPlans.entries.removeAll { !fresh(it.value.second) || it.key !in declined }
        while (declinedPlans.size > MAX_DETAILS) declinedPlans.remove(declinedPlans.keys.first())
        return declinedPlans.size != before
    }

    private fun saveDetails() {
        runCatching { memory.saveDeclinedDetails(declinedPlans.values.map { (plan, at) -> DeclinedRecord(plan, at) }) }
    }

    /** [plan] is the outing's latest plan (null = none), [meHex] my member id, [running] the sweep running here. */
    fun onPlan(plan: GroupSweepPlan?, meHex: String?, running: RunningSweep?): ProposalEffect {
        latest = plan
        if (plan == null) { pending = null; return ProposalEffect.Nothing }
        // A declined plan seen again (details expired or never stored) is listed again and can be accepted from the list.
        if (plan.planId in declined && plan.planId !in declinedPlans) { declinedPlans[plan.planId] = plan to nowMs(); trimDetails(); saveDetails() }
        if (running?.groupPlanId == plan.planId) { pending = null; return ProposalEffect.Nothing }
        if (plan.planId in stopped || plan.planId in declined) { if (pending?.planId == plan.planId) pending = null; return ProposalEffect.Nothing }
        // A proposer we cannot tell (older group core) is treated as the user's own, which keeps the old behaviour.
        if (plan.proposerHex == null || plan.proposerHex == meHex) { pending = null; return ProposalEffect.Adopt(plan) }
        pending = plan
        return ProposalEffect.Prompt(plan)
    }

    fun accept(running: RunningSweep?): AcceptResult {
        val p = pending ?: return AcceptResult.NoProposal
        return if (running != null && running.groupPlanId != p.planId) AcceptResult.NeedsConfirmation(p, running.areaName) else accepted(p)
    }

    /** The user confirmed replacing the running sweep. */
    fun confirmAccept(): AcceptResult {
        val p = pending ?: return AcceptResult.NoProposal
        return accepted(p)
    }

    private fun accepted(p: GroupSweepPlan): AcceptResult { pending = null; return AcceptResult.Adopt(p) }

    /** "Not now": keeps the running sweep, does not ask again about this plan. */
    fun decline() {
        val p = pending ?: return
        declined += p.planId
        declinedPlans.remove(p.planId)
        declinedPlans[p.planId] = p to nowMs()
        while (declined.size > MAX_REMEMBERED) declined.remove(declined.first())
        trimDetails()
        lastDeclined = p.planId
        pending = null
        memory.save(declined.toList(), stopped.toList())
        saveDetails()
    }

    /** The plan declined last (for "Undo" right after "Not now"), null when there is none to undo. */
    var lastDeclined: String? = null
        private set

    /** Declined proposals with details, newest first; [DeclinedProposal.replaced] when the outing moved on to another plan. */
    fun declinedList(): List<DeclinedProposal> {
        if (trimDetails()) saveDetails()
        return declinedPlans.values.map { (plan, at) -> DeclinedProposal(plan, at, replaced = plan.planId != latest?.planId) }.asReversed()
    }

    /**
     * Takes [planId] back out of the declined plans and asks about it again ("Undo"). False when it is not declined, or
     * a newer plan replaced it (a replaced plan cannot be accepted).
     */
    fun reopen(planId: String): Boolean {
        val plan = latest?.takeIf { it.planId == planId && planId in declined } ?: return false
        declined -= planId
        declinedPlans.remove(planId)
        if (lastDeclined == planId) lastDeclined = null
        pending = plan
        memory.save(declined.toList(), stopped.toList())
        saveDetails()
        return true
    }

    /** Accept from the declined list: reopens the plan and follows the normal accept flow (confirmation when a sweep runs). */
    fun acceptDeclined(planId: String, running: RunningSweep?): AcceptResult =
        if (reopen(planId)) accept(running) else AcceptResult.NoProposal

    /**
     * Forgets the details of every declined plan (group data: a group was deleted or left). The plan ids stay, so nothing is
     * asked again; the list is empty.
     */
    fun forgetDeclinedDetails() {
        if (declinedPlans.isEmpty()) return
        declinedPlans.clear()
        saveDetails()
    }

    /** The user stopped the running shared plan: it is not adopted again; a newer plan is. */
    fun stopped(planId: String?) {
        if (planId == null) return
        stopped += planId
        while (stopped.size > MAX_REMEMBERED) stopped.remove(stopped.first())
        memory.save(declined.toList(), stopped.toList())
    }

    /** The outing ended or changed: nothing is pending. Answers are kept (plan ids are unique, so they never clash with a later plan). */
    fun reset() { pending = null; latest = null; lastDeclined = null }

    companion object {
        private const val MAX_REMEMBERED = 50
        /** Declined plans whose details are kept (a plan can carry ~60 KB of lines). */
        const val MAX_DETAILS = 10
        /** How long a declined plan stays in the list (an outing is a day at most; replaced ones are only shown, never accepted). */
        const val DETAILS_TTL_MS = 24L * 3_600_000
    }
}

/**
 * Binary form of the declined plans for [ProposalMemory] implementations (plain JVM, no JSON library): a version byte, then
 * per plan the id, the answer time, polygon (outer ring and holes), spacing, bearing, line count, params and proposer. Anything
 * that does not parse gives an empty list.
 */
object DeclinedProposalCodec {
    private const val VERSION = 1

    fun encode(list: List<DeclinedRecord>): ByteArray {
        val bos = java.io.ByteArrayOutputStream()
        java.io.DataOutputStream(bos).use { o ->
            o.writeByte(VERSION); o.writeInt(list.size)
            for (r in list) {
                val p = r.plan
                str(o, p.planId); o.writeLong(r.declinedAtMs)
                ring(o, p.polygon.outer); o.writeInt(p.polygon.holes.size); for (h in p.polygon.holes) ring(o, h)
                o.writeInt(p.spacingM); o.writeInt(p.bearingDeg); o.writeInt(p.lineCount)
                str(o, p.params); o.writeBoolean(p.proposerHex != null); p.proposerHex?.let { str(o, it) }
            }
        }
        return bos.toByteArray()
    }

    fun decode(bytes: ByteArray): List<DeclinedRecord> = runCatching {
        java.io.DataInputStream(java.io.ByteArrayInputStream(bytes)).use { i ->
            require(i.readUnsignedByte() == VERSION)
            val n = i.readInt(); require(n in 0..1_000)
            List(n) {
                val id = str(i); val at = i.readLong()
                val outer = ring(i); val holes = List(count(i, 1_000)) { ring(i) }
                val plan = GroupSweepPlan(id, app.fieldtick.model.coverage.GeoPolygon(outer, holes), i.readInt(), i.readInt(), i.readInt(), str(i), if (i.readBoolean()) str(i) else null)
                DeclinedRecord(plan, at)
            }.also { require(i.read() == -1) }
        }
    }.getOrDefault(emptyList())

    private fun str(o: java.io.DataOutputStream, s: String) { val b = s.toByteArray(Charsets.UTF_8); o.writeInt(b.size); o.write(b) }
    private fun str(i: java.io.DataInputStream): String { val b = ByteArray(count(i, 4_000_000)); i.readFully(b); return String(b, Charsets.UTF_8) }
    private fun ring(o: java.io.DataOutputStream, r: List<app.fieldtick.model.coverage.GeoPoint>) { o.writeInt(r.size); for (p in r) { o.writeDouble(p.lat); o.writeDouble(p.lon) } }
    private fun ring(i: java.io.DataInputStream) = List(count(i, 1_000_000)) { app.fieldtick.model.coverage.GeoPoint(i.readDouble(), i.readDouble()) }
    private fun count(i: java.io.DataInputStream, max: Int): Int = i.readInt().also { require(it in 0..max) }
}

/** A proposal the user declined, for the "Declined proposals" list. [replaced] = a newer plan took its place, so it cannot be accepted any more. */
data class DeclinedProposal(val plan: GroupSweepPlan, val declinedAtMs: Long, val replaced: Boolean)

/** What a tap on a sweep line offers. */
enum class LineAction { CLAIM, RELEASE, NONE }

object LineClaims {
    /**
     * @param assignment member to lines, from `SweepSplit` (claims already applied)
     * @param claims manual claims (line to member)
     */
    fun actionFor(line: Int, done: Boolean, assignment: Map<MemberId, List<Int>>, claims: Map<Int, MemberId>, me: MemberId): LineAction {
        if (done) return LineAction.NONE
        val claimer = claims[line]
        if (claimer == me) return LineAction.RELEASE
        // Somebody else already took it on purpose; asking them is the polite way.
        if (claimer != null) return LineAction.NONE
        val owner = assignment.entries.firstOrNull { line in it.value }?.key
        return if (owner == me) LineAction.NONE else LineAction.CLAIM
    }

    /** Who walks [line] now (claims win, else the split), null when nobody does. */
    fun ownerOf(line: Int, assignment: Map<MemberId, List<Int>>): MemberId? = assignment.entries.firstOrNull { line in it.value }?.key
}

package app.fieldtick.group

import app.fieldtick.spake2.Spake2
import java.security.MessageDigest
import java.util.Base64

/** Contents of the `ft-grp1:` QR payload (section 2.3). */
class InvitePayload(
    val groupId: GroupId, val inviter: MemberId, val inviterAgreePub: ByteArray, val secret: ByteArray,
    val expiresAtMs: Long, val transportHints: Int, val groupName: String, val lanPort: Int,
) {
    fun encode(): String {
        val b = ByteWriter().u8(VERSION).raw(groupId.bytes()).raw(inviter.bytes()).raw(inviterAgreePub).raw(secret).u64(expiresAtMs)
            .u8(transportHints).str(groupName).u32(lanPort).toByteArray()
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    }

    companion object {
        const val PREFIX = "ft-grp1:"
        /** group-orgs: 2 (an older build's QR, version 1, reads as "not an invitation": both phones must run this build, 16.6). */
        const val VERSION = 2
        const val HINT_NEARBY = 1
        const val HINT_LAN = 2

        fun parse(text: String): InvitePayload? {
            val t = text.trim()
            if (!t.startsWith(PREFIX)) return null
            return try {
                val raw = Base64.getUrlDecoder().decode(t.removePrefix(PREFIX))
                val r = ByteReader(raw)
                if (r.u8() != VERSION) return null
                val g = GroupId.of(r.raw(16)); val inv = MemberId.of(r.raw(16)); val pub = r.raw(65); val secret = r.raw(16)
                val exp = r.u64(); val hints = r.u8(); val name = NameSanitizer.clean(r.str(Limits.MAX_NAME), 24, "Group"); val port = r.u32().toInt()
                if (!r.atEnd) null else InvitePayload(g, inv, pub, secret, exp, hints, name, port)
            } catch (e: Exception) { null }
        }
    }
}

/** Typed join code: 8 Crockford base32 characters (40 bits), derived from the invite secret. */
object InviteCode {
    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

    fun fromSecret(kdf: Kdf, crypto: GroupCrypto, secret: ByteArray): String {
        val b = crypto.hkdf(secret, ByteArray(0), "ft.grp.code.v1".toByteArray(), 5)
        var bits = 0L; for (x in b) bits = (bits shl 8) or (x.toLong() and 0xFF)
        return buildString { for (i in 7 downTo 0) append(ALPHABET[((bits ushr (i * 5)) and 31).toInt()]) }
    }

    /** Upper-case, `I`/`L` -> 1, `O` -> 0, separators removed; null unless 8 valid characters. */
    fun normalize(input: String): String? {
        val s = input.uppercase().filter { it != '-' && it != ' ' }.map { when (it) { 'I', 'L' -> '1'; 'O' -> '0'; else -> it } }.joinToString("")
        return if (s.length == 8 && s.all { it in ALPHABET }) s else null
    }

    fun display(code: String) = code.take(4) + "-" + code.drop(4)
    fun password(code: String): ByteArray = code.toByteArray(Charsets.UTF_8)
}

/** [startedBy]: the member who started the outing (its `OutingStarted` carries the key check grants are verified against). */
class WelcomeOuting(val outingId: OutingId, val name: String, val startMs: Long, val gen: Int, val key: ByteArray, val startedBy: MemberId? = null)

/** What the inviter hands the joiner (all inside the AEAD of the join handshake). */
class Welcome(
    val groupId: GroupId, val groupName: String, val organizer: MemberId, val inviter: MemberId,
    val controlGen: Int, val controlKey: ByteArray, val endorsement: ByteArray,
    val roster: List<Member>,
    /** The keys of every running outing (newest first, at most [Limits.MAX_WELCOME_OUTINGS]): a late joiner can read all of them. */
    val outings: List<WelcomeOuting>,
    /** group-orgs: the inviter's causal past at the Welcome (16.2): what the roster above already reflects. */
    val seen: Map<MemberId, Long> = emptyMap(),
) {
    constructor(
        groupId: GroupId, groupName: String, organizer: MemberId, inviter: MemberId, controlGen: Int, controlKey: ByteArray,
        endorsement: ByteArray, roster: List<Member>, outing: WelcomeOuting?,
    ) : this(groupId, groupName, organizer, inviter, controlGen, controlKey, endorsement, roster, listOfNotNull(outing))

    /** The first (newest) outing, as before round 2. */
    val outing: WelcomeOuting? get() = outings.firstOrNull()

    fun encode(): ByteArray {
        val w = ByteWriter().raw(groupId.bytes()).str(groupName).raw(organizer.bytes()).raw(inviter.bytes()).u32(controlGen).raw(controlKey)
            .bytes(endorsement).varint(roster.size)
        for (m in roster) w.raw(m.signPub).raw(m.agreePub).str(m.name).i32(m.colourArgb).u8(m.role.ordinal).u8(m.state.ordinal)
        require(outings.size <= Limits.MAX_WELCOME_OUTINGS)
        w.varint(outings.size)
        for (o in outings) w.raw(o.outingId.bytes()).str(o.name).svarint(o.startMs).u32(o.gen).raw(o.key)
        // round-1 fix: who started each outing (the joiner used to record the inviter); trailing, so the layout above is unchanged
        for (o in outings) w.raw((o.startedBy ?: inviter).bytes())
        // group-orgs: version, then the inviter's past (an older inviter's Welcome has neither and is refused, 16.6)
        w.u8(WELCOME_VERSION).varint(seen.size); for ((id, q) in seen) w.raw(id.bytes()).varint(q)
        return w.toByteArray()
    }

    companion object {
        const val WELCOME_VERSION = 2

        fun decode(b: ByteArray): Welcome? = try {
            val r = ByteReader(b)
            val g = GroupId.of(r.raw(16)); val name = NameSanitizer.clean(r.str(Limits.MAX_NAME), 24, "Group"); val org = MemberId.of(r.raw(16)); val inv = MemberId.of(r.raw(16))
            val gen = r.u32().toInt(); val ck = r.raw(32); val end = r.bytes(Limits.MAX_ENVELOPE_BYTES); val n = r.varintInt(Limits.MAX_ROSTER)
            val roster = List(n) {
                val sp = r.raw(65); val ap = r.raw(65)
                Member(RosterFold.memberIdOf(sp, ap), sp, ap, NameSanitizer.clean(r.str(Limits.MAX_NAME), 24, "?"), r.i32(), Role.entries[r.u8()], MemberState.entries[r.u8()])
            }
            val no = r.varintInt(Limits.MAX_WELCOME_OUTINGS)
            val os0 = List(no) { WelcomeOuting(OutingId.of(r.raw(16)), NameSanitizer.clean(r.str(Limits.MAX_NAME), 24, "Outing"), r.svarint(), r.u32().toInt(), r.raw(32)) }
            val os = os0.map { o -> WelcomeOuting(o.outingId, o.name, o.startMs, o.gen, o.key, MemberId.of(r.raw(16))) }
            if (r.u8() != WELCOME_VERSION) return null
            val seen = LinkedHashMap<MemberId, Long>(); repeat(r.varintInt(Limits.MAX_SEEN)) { seen[MemberId.of(r.raw(16))] = r.varint() }
            if (!r.atEnd) null else Welcome(g, name, org, inv, gen, ck, end, roster, os, seen)
        } catch (e: Exception) { null }
    }
}

class JoinOut(val type: Int, val body: ByteArray)

/** Shared handshake math (section 2.3). */
internal class JoinKeys(private val crypto: GroupCrypto) {
    private fun s(x: String) = x.toByteArray(Charsets.UTF_8)
    fun sha(vararg parts: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").also { d -> parts.forEach(d::update) }.digest()
    fun helloMac(secret: ByteArray, ej: ByteArray, nonceJ: ByteArray) = Hkdf.hmac(secret, s("hello"), ej, nonceJ)
    fun session(z: ByteArray, secret: ByteArray, nonceJ: ByteArray, nonceI: ByteArray) = crypto.hkdf(z, secret, s("ft.grp.join.v1") + nonceJ + nonceI, 32)
    fun confirmDigits(kj: ByteArray): String {
        val b = crypto.hkdf(kj, ByteArray(0), s("ft.grp.confirm"), 4)
        val v = ((b[0].toLong() and 0xFF) shl 24 or ((b[1].toLong() and 0xFF) shl 16) or ((b[2].toLong() and 0xFF) shl 8) or (b[3].toLong() and 0xFF)) % 10_000
        return v.toString().padStart(4, '0')
    }
    fun challengeSigned(t1: ByteArray) = s("ft.grp.join.c") + t1
    fun requestSigned(t2: ByteArray) = s("ft.grp.join.r") + t2
    /**
     * The SPAKE2 output is split into two independent keys (RFC 9382 section 4: Ke for the session, Ka only for the key-confirmation
     * MACs), so the confirmation tags sent in the clear are never computed under a key that also salts the session key.
     */
    fun pakeConfirmKey(k: ByteArray) = crypto.hkdf(k, ByteArray(0), s("ft.grp.pake.ka"), 32)
    fun pakeSessionSecret(k: ByteArray) = crypto.hkdf(k, ByteArray(0), s("ft.grp.pake.ke"), 32)
    fun pakeTag(k: ByteArray, who: String, pA: ByteArray, pB: ByteArray) = Hkdf.hmac(pakeConfirmKey(k), s("ft.grp.pake.$who"), pA, pB)
    fun seal(kj: ByteArray, type: Int, transcript: ByteArray, plain: ByteArray): ByteArray {
        val nonce = crypto.random(12)
        return nonce + crypto.seal(kj, nonce, byteArrayOf(type.toByte()) + transcript, plain)
    }
    fun open(kj: ByteArray, type: Int, transcript: ByteArray, body: ByteArray): ByteArray? {
        if (body.size < 12 + 16) return null
        return crypto.open(kj, body.copyOf(12), byteArrayOf(type.toByte()) + transcript, body.copyOfRange(12, body.size))
    }
    fun pakeNames(code: String) = s("ft-join-joiner:$code") to s("ft-join-inviter:$code")
}

/**
 * [joinerHlc]: the joiner's hybrid-clock high-water (group-orgs, pairing): an inviter re-admitting a member who left lifts its own clock
 * above it (bounded), so the endorsement comes after the leave in hlc order on every phone even when the leaver's clock ran ahead.
 */
class JoinRequestInfo(val name: String, val colourArgb: Int, val signPub: ByteArray, val agreePub: ByteArray, val confirmationCode: String, val joinerHlc: Long = 0L) {
    val memberId: MemberId get() = RosterFold.memberIdOf(signPub, agreePub)
}

class InviterStep(
    val out: List<JoinOut> = emptyList(),
    val request: JoinRequestInfo? = null,
    /** The handshake is over (failed, declined or done): the connection can be closed. */
    val finished: Boolean = false,
    /** A failed typed-code attempt was counted. */
    val pakeFailure: Boolean = false,
    /** The joiner acknowledged the Welcome (group-orgs): only now is its endorsement stored and published. */
    val acked: Boolean = false,
)

/**
 * The inviting side of the join handshake as a pure message machine (no transport, no clock beyond [nowMs]).
 * One handshake at a time; a bad MAC is ignored without cost; the typed code is voided after [MAX_PAKE_FAILURES]
 * failed confirmations (each online guess is counted).
 */
class JoinInviter(
    private val crypto: GroupCrypto,
    private val group: GroupId,
    private val secret: ByteArray,
    val code: String,
    private val nowMs: () -> Long,
    val expiresAtMs: Long,
    private val spakeRandom: ((Int) -> ByteArray)? = null,
) {
    private val keys = JoinKeys(crypto)
    private val ident = crypto.identity()
    /** This side's join-protocol version; only tests play another build. */
    internal var protocolVersion = PROTOCOL_VERSION

    private enum class S { IDLE, PAKE_WAIT_CONFIRM, WAIT_REQUEST, REQUESTED, WELCOME_SENT, DONE }
    private var s = S.IDLE
    var pakeFailures = 0; private set
    var consumed = false; private set
    val voided: Boolean get() = pakeFailures >= MAX_PAKE_FAILURES
    val busy: Boolean get() = s != S.IDLE && s != S.DONE

    /** A verified request waits for the human; [approve] is only valid now (and only for the request last reported). */
    val awaitingApproval: Boolean get() = s == S.REQUESTED && !consumed && !expired

    /** The Welcome went out and its acknowledgement has not arrived yet. */
    val awaitingAck: Boolean get() = s == S.WELCOME_SENT

    private var helloBody = ByteArray(0)
    private var spake: Spake2? = null
    private var pA = ByteArray(0); private var pB = ByteArray(0)
    private var pakeKey: ByteArray? = null
    private var ej = ByteArray(0); private var nonceJ = ByteArray(0)
    private var kj = ByteArray(0); private var t1 = ByteArray(0); private var t2 = ByteArray(0)
    private var request: JoinRequestInfo? = null

    val expired: Boolean get() = nowMs() >= expiresAtMs

    /** Abort the running handshake (timeout, link lost) so the next joiner can try; counts as a typed-code failure when mid-PAKE. */
    fun reset(): Boolean {
        val failedPake = s == S.PAKE_WAIT_CONFIRM
        if (failedPake) pakeFailures++
        spake?.destroy(); spake = null; s = S.IDLE; request = null
        return failedPake
    }

    fun onFrame(type: Int, body: ByteArray): InviterStep {
        // the acknowledgement of a Welcome sent just before the expiry still counts (the joiner holds the keys by then)
        if (consumed || (expired && !(type == FrameType.JOIN_ACK && s == S.WELCOME_SENT))) return InviterStep(listOf(JoinOut(FrameType.JOIN_ERROR, byteArrayOf(ERR_EXPIRED))), finished = true)
        return try { handle(type, body) } catch (e: Exception) { reset(); InviterStep(finished = true) }
    }

    private fun handle(type: Int, body: ByteArray): InviterStep {
        when (type) {
            FrameType.JOIN_HELLO -> {
                if (s != S.IDLE) return InviterStep() // one handshake at a time
                val r = ByteReader(body)
                val mode = r.u8(); ej = r.raw(65); nonceJ = r.raw(16)
                if (P256.decode(ej) == null) return InviterStep()
                helloBody = body
                if (mode == 0) {
                    val mac = r.raw(32)
                    if (!MessageDigest.isEqual(mac, keys.helloMac(secret, ej, nonceJ))) return InviterStep() // ignored, not counted
                    return challenge(secret)
                }
                if (mode == 1) {
                    if (voided) return InviterStep(listOf(JoinOut(FrameType.JOIN_ERROR, byteArrayOf(ERR_VOID))), finished = true)
                    pA = r.raw(32)
                    val (jn, inn) = keys.pakeNames(code)
                    val sp = if (spakeRandom != null) Spake2(false, inn, jn, spakeRandom) else Spake2(false, inn, jn)
                    spake = sp
                    pB = sp.generateMessage(InviteCode.password(code))
                    val k = sp.processMessage(pA)
                    if (k == null) { reset(); return InviterStep(finished = true) }
                    pakeKey = k; s = S.PAKE_WAIT_CONFIRM
                    return InviterStep(listOf(JoinOut(FrameType.JOIN_PAKE2, pB)))
                }
                return InviterStep()
            }
            FrameType.JOIN_PAKE3 -> {
                if (s != S.PAKE_WAIT_CONFIRM) return InviterStep()
                val k = pakeKey!!
                if (!MessageDigest.isEqual(body, keys.pakeTag(k, "j", pA, pB))) {
                    pakeFailures++; spake?.destroy(); spake = null; s = S.IDLE
                    return InviterStep(listOf(JoinOut(FrameType.JOIN_ERROR, byteArrayOf(ERR_CODE))), finished = true, pakeFailure = true)
                }
                val step = challenge(keys.pakeSessionSecret(k))
                return InviterStep(listOf(JoinOut(FrameType.JOIN_PAKE4, keys.pakeTag(k, "i", pA, pB))) + step.out)
            }
            FrameType.JOIN_REQUEST -> {
                if (s != S.WAIT_REQUEST) return InviterStep()
                val plain = keys.open(kj, FrameType.JOIN_REQUEST, t1, body) ?: return InviterStep(finished = true).also { reset() }
                val r = ByteReader(plain)
                val sp = r.raw(65); val ap = r.raw(65); val name = r.str(Limits.MAX_NAME); val colour = r.i32(); val sig = r.raw(64)
                if (P256.decode(sp) == null || P256.decode(ap) == null || name.isBlank()) { reset(); return InviterStep(finished = true) }
                t2 = keys.sha(t1, ByteArray(0))
                if (!crypto.verify(sp, keys.requestSigned(t2), sig)) { reset(); return InviterStep(finished = true) }
                // group-orgs: the request ends with the joiner's clock and its join-protocol version; a build without them (older) is told
                // to update instead of being welcomed into a group whose roster it would fold differently
                if (r.remaining < 9) { reset(); return InviterStep(listOf(JoinOut(FrameType.JOIN_ERROR, byteArrayOf(ERR_VERSION))), finished = true) }
                val joinerHlc = r.u64(); val version = r.u8()
                // group-decisions: a newer joiner is refused too (it used to be welcomed by any build at or above its version)
                if (version != protocolVersion) { reset(); return InviterStep(listOf(JoinOut(FrameType.JOIN_ERROR, byteArrayOf(ERR_VERSION))), finished = true) }
                val info = JoinRequestInfo(NameSanitizer.clean(name, 24, "?"), colour, sp, ap, keys.confirmDigits(kj), joinerHlc)
                request = info; s = S.REQUESTED
                return InviterStep(request = info)
            }
            FrameType.JOIN_ACK -> {
                if (s != S.WELCOME_SENT) return InviterStep()
                keys.open(kj, FrameType.JOIN_ACK, t1, body) ?: return InviterStep()
                consumed = true; s = S.DONE
                return InviterStep(acked = true, finished = true)
            }
        }
        return InviterStep()
    }

    private fun challenge(kdfSecret: ByteArray): InviterStep {
        val ei = crypto.ephemeral()
        val nonceI = crypto.random(16)
        kj = keys.session(ei.agree(ej), kdfSecret, nonceJ, nonceI)
        t1 = keys.sha(helloBody, ei.pub, nonceI)
        val sig = crypto.sign(keys.challengeSigned(t1))
        // group-orgs (e2e E2E-4): how long this invitation still runs, so a joiner whose link goes half-open while it waits for the tap
        // still stops waiting when the invitation ends (it used to show "Waiting for approval" for minutes, then "not found")
        val remaining = (expiresAtMs - nowMs()).coerceIn(0L, 0xFFFF_FFFFL)
        // group-decisions: then this build's join-protocol version, so a joiner of another build stops before the "Add …?" prompt
        // (an older joiner reads only the remaining time and is refused at its request)
        val sealed = keys.seal(kj, FrameType.JOIN_CHALLENGE, t1, ident.signPub + ident.agreePub + sig + ByteWriter(5).u32(remaining).u8(protocolVersion).toByteArray())
        s = S.WAIT_REQUEST
        return InviterStep(listOf(JoinOut(FrameType.JOIN_CHALLENGE, ei.pub + nonceI + sealed)))
    }

    /**
     * The human approved: seals the welcome. group-orgs: the invite is consumed only when the joiner acknowledges it (JOIN_ACK); a
     * Welcome lost on a half-open link used to leave an endorsed member who never got its keys (a ghost on everybody's roster).
     */
    fun approve(welcome: Welcome): JoinOut {
        check(s == S.REQUESTED) { "no request to approve" }
        s = S.WELCOME_SENT
        return JoinOut(FrameType.JOIN_WELCOME, keys.seal(kj, FrameType.JOIN_WELCOME, t1, welcome.encode()))
    }

    /** No acknowledgement came (timeout, link lost): the invitation is open again for the next attempt. */
    fun abortWelcome() { if (s == S.WELCOME_SENT) { s = S.IDLE; request = null } }

    fun decline(): JoinOut { s = S.IDLE; request = null; return JoinOut(FrameType.JOIN_DECLINE, byteArrayOf(0)) }

    companion object {
        const val MAX_PAKE_FAILURES = 3
        const val ERR_EXPIRED: Byte = 1
        const val ERR_CODE: Byte = 2
        const val ERR_VOID: Byte = 3
        const val ERR_FULL: Byte = 4
        /** The joining identity was removed from the group: removal is final for that install (section 2.4). */
        const val ERR_REMOVED: Byte = 5
        /** The other phone runs an older (or newer) group protocol: both must run this build (group-orgs, section 14.1). */
        const val ERR_VERSION: Byte = 6
        /**
         * Join protocol of this build, sent at the end of the JoinRequest (group-orgs) and of the challenge (group-decisions). 3: envelope
         * v5 (sealed outing names, endorsements with a past). Both sides require the same version ([JoinFailure.VERSION] otherwise).
         */
        const val PROTOCOL_VERSION = 3
    }
}

sealed interface JoinerStep {
    class Send(val out: List<JoinOut>) : JoinerStep
    /** [inviterRemainingMs]: how long the inviter's invitation still ran when it sent its challenge (null from an older inviter). */
    class Waiting(val confirmationCode: String, val out: List<JoinOut>, val inviterRemainingMs: Long? = null) : JoinerStep
    class Welcomed(val welcome: Welcome, val inviterSignPub: ByteArray, val inviterAgreePub: ByteArray) : JoinerStep
    data object Declined : JoinerStep
    class Failed(val reason: JoinFailure) : JoinerStep
    data object Ignore : JoinerStep
}

/** The joining side, from a scanned [InvitePayload] (QR) or a typed code. */
class JoinJoiner private constructor(
    private val crypto: GroupCrypto,
    private val payload: InvitePayload?,
    private val code: String?,
    private val name: String,
    private val colourArgb: Int,
    private val spakeRandom: ((Int) -> ByteArray)?,
) {
    constructor(crypto: GroupCrypto, payload: InvitePayload, name: String, colourArgb: Int) : this(crypto, payload, null, name, colourArgb, null)
    constructor(crypto: GroupCrypto, code: String, name: String, colourArgb: Int, spakeRandom: ((Int) -> ByteArray)? = null) : this(crypto, null, code, name, colourArgb, spakeRandom)

    private val keys = JoinKeys(crypto)
    private val ident = crypto.identity()
    private val eph = crypto.ephemeral()
    /** This side's join-protocol version; only tests play another build. */
    internal var protocolVersion = JoinInviter.PROTOCOL_VERSION
    /** This phone's hybrid clock, sent in the request (see [JoinRequestInfo.joinerHlc]). */
    var hlcSource: () -> Long = { 0L }
    private val nonceJ = crypto.random(16)
    private var helloBody = ByteArray(0)
    private var spake: Spake2? = null
    private var pA = ByteArray(0)
    private var pakeKey: ByteArray? = null
    private var kj: ByteArray? = null
    private var t1 = ByteArray(0)
    private var done = false

    fun start(): List<JoinOut> {
        val w = ByteWriter()
        if (payload != null) {
            w.u8(0).raw(eph.pub).raw(nonceJ).raw(keys.helloMac(payload.secret, eph.pub, nonceJ))
        } else {
            val (jn, inn) = keys.pakeNames(code!!)
            val sp = if (spakeRandom != null) Spake2(true, jn, inn, spakeRandom) else Spake2(true, jn, inn)
            spake = sp; pA = sp.generateMessage(InviteCode.password(code))
            w.u8(1).raw(eph.pub).raw(nonceJ).raw(pA)
        }
        helloBody = w.toByteArray()
        return listOf(JoinOut(FrameType.JOIN_HELLO, helloBody))
    }

    fun onFrame(type: Int, body: ByteArray): JoinerStep {
        if (done) return JoinerStep.Ignore
        return try { handle(type, body) } catch (e: Exception) { done = true; JoinerStep.Failed(JoinFailure.PROTOCOL) }
    }

    private fun handle(type: Int, body: ByteArray): JoinerStep {
        when (type) {
            FrameType.JOIN_PAKE2 -> {
                val sp = spake ?: return JoinerStep.Ignore
                val pB = body
                val k = sp.processMessage(pB) ?: return fail(JoinFailure.PROTOCOL)
                pakeKey = k; pakeB = pB
                return JoinerStep.Send(listOf(JoinOut(FrameType.JOIN_PAKE3, keys.pakeTag(k, "j", pA, pB))))
            }
            FrameType.JOIN_PAKE4 -> {
                val k = pakeKey ?: return JoinerStep.Ignore
                if (!MessageDigest.isEqual(body, keys.pakeTag(k, "i", pA, pakeB))) return fail(JoinFailure.INVALID_CODE)
                pakeOk = true
                return JoinerStep.Ignore
            }
            FrameType.JOIN_CHALLENGE -> {
                val r = ByteReader(body)
                val eiPub = r.raw(65); val nonceI = r.raw(16); val sealed = r.rest()
                if (P256.decode(eiPub) == null) return fail(JoinFailure.PROTOCOL)
                // the key-confirmation frame may arrive after this one: the AEAD below already proves both sides know the code
                val secret = if (payload != null) payload.secret else keys.pakeSessionSecret(pakeKey ?: return fail(JoinFailure.PROTOCOL))
                val key = keys.session(eph.agree(eiPub), secret, nonceJ, nonceI)
                val tr1 = keys.sha(helloBody, eiPub, nonceI)
                val plain = keys.open(key, FrameType.JOIN_CHALLENGE, tr1, sealed) ?: return fail(if (payload == null) JoinFailure.INVALID_CODE else JoinFailure.PROTOCOL)
                val pr = ByteReader(plain)
                val sp = pr.raw(65); val ap = pr.raw(65); val sig = pr.raw(64)
                // an inviter of an older build sends no remaining time: stop here, before it shows "Add …?" and endorses a member
                // whose Welcome this build would refuse (both phones must run this build, 16.6)
                val remaining = if (pr.remaining >= 4) pr.u32() else return fail(JoinFailure.VERSION)
                // group-decisions: the inviter's join-protocol version (absent before 3): another build stops here, with "update both"
                val inviterVersion = if (pr.remaining >= 1) pr.u8() else 0
                if (inviterVersion != protocolVersion) return fail(JoinFailure.VERSION)
                if (!crypto.verify(sp, keys.challengeSigned(tr1), sig)) return fail(JoinFailure.PROTOCOL)
                val inviterId = RosterFold.memberIdOf(sp, ap)
                if (payload != null && (inviterId != payload.inviter || !ap.contentEquals(payload.inviterAgreePub))) return fail(JoinFailure.PROTOCOL) // pin
                kj = key; t1 = tr1; inviterSign = sp; inviterAgree = ap
                val t2 = keys.sha(tr1, ByteArray(0))
                val rsig = crypto.sign(keys.requestSigned(t2))
                val req = keys.seal(key, FrameType.JOIN_REQUEST, tr1,
                    ByteWriter().raw(ident.signPub).raw(ident.agreePub).str(name).i32(colourArgb).raw(rsig)
                        .u64(hlcSource()).u8(protocolVersion).toByteArray())
                return JoinerStep.Waiting(keys.confirmDigits(key), listOf(JoinOut(FrameType.JOIN_REQUEST, req)), remaining)
            }
            FrameType.JOIN_WELCOME -> {
                val key = kj ?: return JoinerStep.Ignore
                val plain = keys.open(key, FrameType.JOIN_WELCOME, t1, body) ?: return fail(JoinFailure.PROTOCOL)
                val w = Welcome.decode(plain) ?: return fail(JoinFailure.PROTOCOL)
                if (payload != null && w.groupId != payload.groupId) return fail(JoinFailure.PROTOCOL)
                done = true
                return JoinerStep.Welcomed(w, inviterSign, inviterAgree)
            }
            FrameType.JOIN_DECLINE -> { done = true; return JoinerStep.Declined }
            FrameType.JOIN_ERROR -> {
                done = true
                return JoinerStep.Failed(when (body.firstOrNull()) {
                    JoinInviter.ERR_EXPIRED -> JoinFailure.EXPIRED; JoinInviter.ERR_CODE, JoinInviter.ERR_VOID -> JoinFailure.INVALID_CODE
                    JoinInviter.ERR_FULL -> JoinFailure.GROUP_FULL; JoinInviter.ERR_REMOVED -> JoinFailure.REJECTED
                    JoinInviter.ERR_VERSION -> JoinFailure.VERSION; else -> JoinFailure.PROTOCOL
                })
            }
        }
        return JoinerStep.Ignore
    }

    /** The acknowledgement of an accepted Welcome (group-orgs): the inviter stores my endorsement only once it has this. */
    fun ack(): JoinOut? { val k = kj ?: return null; return JoinOut(FrameType.JOIN_ACK, keys.seal(k, FrameType.JOIN_ACK, t1, byteArrayOf(1))) }

    private var pakeB = ByteArray(0); private var pakeOk = false
    private var inviterSign = ByteArray(0); private var inviterAgree = ByteArray(0)
    private fun fail(r: JoinFailure): JoinerStep { done = true; spake?.destroy(); return JoinerStep.Failed(r) }
}

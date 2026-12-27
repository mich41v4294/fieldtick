package app.fieldtick.group

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class JoinProtocolTest {
    private val inviterCrypto = JdkGroupCrypto(1); private val joinerCrypto = JdkGroupCrypto(2); private val mitmCrypto = JdkGroupCrypto(3)
    private val group = GroupId("0123456789abcdef0123456789abcdef")
    private val secret = ByteArray(16) { (it + 1).toByte() }
    private var now = 1_000L
    private val kdf = Kdf(inviterCrypto)
    private val code = InviteCode.fromSecret(kdf, inviterCrypto, secret)
    private val welcome by lazy {
        val me = inviterCrypto.identity()
        Welcome(group, "G", me.memberId, me.memberId, 0, ByteArray(32) { 5 }, ByteArray(10) { 1 }, emptyList(), null).let {
            Welcome(group, "G", me.memberId, me.memberId, 0, ByteArray(32) { 5 }, ByteArray(10) { 1 },
                listOf(Member(me.memberId, me.signPub, me.agreePub, "Alex", 1, Role.ORGANIZER, MemberState.ACTIVE)), null)
        }
    }

    private fun inviter() = JoinInviter(inviterCrypto, group, secret, code, { now }, 10 * 60_000L + now)
    private fun payload(pin: ByteArray = inviterCrypto.identity().agreePub, pinId: MemberId = inviterCrypto.identity().memberId) =
        InvitePayload(group, pinId, pin, secret, now + 600_000, 3, "G", 0)

    /** Runs the exchange to the Request step; returns (inviter, joiner, request, waitingCode). */
    private fun handshake(inv: JoinInviter, j: JoinJoiner): Triple<JoinRequestInfo?, String?, JoinerStep?> {
        var toInviter = j.start().toMutableList(); var request: JoinRequestInfo? = null; var waiting: String? = null; var last: JoinerStep? = null
        var guard = 0
        while (toInviter.isNotEmpty() && guard++ < 10) {
            val out = toInviter.removeAt(0)
            val step = inv.onFrame(out.type, out.body)
            if (step.request != null) request = step.request
            for (r in step.out) {
                when (val js = j.onFrame(r.type, r.body)) {
                    is JoinerStep.Send -> toInviter += js.out
                    is JoinerStep.Waiting -> { waiting = js.confirmationCode; toInviter += js.out; last = js }
                    else -> last = js
                }
            }
        }
        return Triple(request, waiting, last)
    }

    @Test fun payloadRoundTripsAndRejectsGarbage() {
        val p = payload()
        val back = InvitePayload.parse(p.encode())!!
        assertThat(back.groupId).isEqualTo(group); assertThat(back.secret).isEqualTo(secret); assertThat(back.groupName).isEqualTo("G")
        assertThat(p.encode().length).isLessThan(330)
        assertThat(InvitePayload.parse("hello")).isNull()
        assertThat(InvitePayload.parse(p.encode().dropLast(3))).isNull()
        assertThat(InvitePayload.parse("ft-grp1:!!!")).isNull()
    }

    @Test fun codesAreDerivedAndNormalised() {
        assertThat(code).hasLength(8)
        assertThat(code.all { it in "0123456789ABCDEFGHJKMNPQRSTVWXYZ" }).isTrue()
        assertThat(InviteCode.normalize(code.lowercase())).isEqualTo(code)
        assertThat(InviteCode.normalize(InviteCode.display(code))).isEqualTo(code)
        assertThat(InviteCode.normalize("abc")).isNull()
        assertThat(InviteCode.normalize("ILOU0000")).isNull() // U is not in the alphabet
        assertThat(InviteCode.normalize("IL0O1111")).isEqualTo("11001111")
    }

    @Test fun honestQrJoinGivesBothSidesTheSameConfirmationCodeAndTheWelcome() {
        val inv = inviter(); val j = JoinJoiner(joinerCrypto, payload(), "Jana", 7)
        val (req, waiting, _) = handshake(inv, j)
        assertThat(req!!.name).isEqualTo("Jana"); assertThat(req.confirmationCode).hasLength(4)
        assertThat(waiting).isEqualTo(req.confirmationCode)
        assertThat(req.memberId).isEqualTo(joinerCrypto.identity().memberId)
        val w = inv.approve(welcome)
        val got = j.onFrame(w.type, w.body) as JoinerStep.Welcomed
        assertThat(got.welcome.groupName).isEqualTo("G"); assertThat(got.welcome.controlKey).isEqualTo(ByteArray(32) { 5 })
        // group-orgs: the invitation is consumed only by the joiner's acknowledgement of the Welcome
        assertThat(inv.consumed).isFalse()
        val ack = j.ack()!!
        assertThat(inv.onFrame(ack.type, ack.body).acked).isTrue()
        assertThat(inv.consumed).isTrue()
        // consumed: a second joiner is refused
        val j2 = JoinJoiner(mitmCrypto, payload(), "Eve", 1)
        val step = inv.onFrame(FrameType.JOIN_HELLO, j2.start()[0].body)
        assertThat(step.out.single().type).isEqualTo(FrameType.JOIN_ERROR)
    }

    @Test fun badMacIsIgnoredWithoutCostAndTheRealJoinerStillWorks() {
        val inv = inviter()
        repeat(20) {
            val wrong = JoinJoiner(mitmCrypto, InvitePayload(group, inviterCrypto.identity().memberId, inviterCrypto.identity().agreePub, ByteArray(16) { 9 }, now + 1000, 3, "G", 0), "Eve", 1)
            val step = inv.onFrame(FrameType.JOIN_HELLO, wrong.start()[0].body)
            assertThat(step.out).isEmpty()
            assertThat(step.finished).isFalse()
        }
        assertThat(inv.pakeFailures).isEqualTo(0)
        val (req, _, _) = handshake(inv, JoinJoiner(joinerCrypto, payload(), "Jana", 7))
        assertThat(req).isNotNull()
    }

    @Test fun joinerRefusesAnInviterWhoseKeysDoNotMatchTheQrPin() {
        val inv = inviter()
        val j = JoinJoiner(joinerCrypto, payload(pin = mitmCrypto.identity().agreePub, pinId = mitmCrypto.identity().memberId), "Jana", 7)
        val (req, _, last) = handshake(inv, j)
        assertThat(req).isNull()
        assertThat((last as JoinerStep.Failed).reason).isEqualTo(JoinFailure.PROTOCOL)
    }

    /**
     * group-decisions: a typed-code (and QR) join between two app versions used to end in "unknown error". Both sides now say the
     * versions differ ([JoinFailure.VERSION]), and the joiner stops at the challenge, before the inviter is asked to approve.
     */
    @Test fun aJoinBetweenTwoVersionsSaysSoInsteadOfUnknownError() {
        // typed code, inviter on an older join protocol: stopped at the challenge, no request reaches the inviter
        val oldInv = inviter().apply { protocolVersion = JoinInviter.PROTOCOL_VERSION - 1 }
        val (req, _, last) = handshake(oldInv, JoinJoiner(joinerCrypto, code, "Jana", 7))
        assertThat(req).isNull()
        assertThat((last as JoinerStep.Failed).reason).isEqualTo(JoinFailure.VERSION)
        // QR, joiner on a newer join protocol: the same
        val (req2, _, last2) = handshake(inviter(), JoinJoiner(joinerCrypto, payload(), "Jana", 7).apply { protocolVersion = JoinInviter.PROTOCOL_VERSION + 1 })
        assertThat(req2).isNull()
        assertThat((last2 as JoinerStep.Failed).reason).isEqualTo(JoinFailure.VERSION)
        // an inviter that refuses the request's version (an older joiner that reads no version in the challenge) answers ERR_VERSION,
        // which this build shows as a version mismatch too
        val j = JoinJoiner(joinerCrypto, payload(), "Jana", 7)
        j.start()
        assertThat((j.onFrame(FrameType.JOIN_ERROR, byteArrayOf(JoinInviter.ERR_VERSION)) as JoinerStep.Failed).reason).isEqualTo(JoinFailure.VERSION)
        // an inviter refuses a request of another join-protocol version (it used to accept any version at or above its own): played
        // here by an inviter whose version differs from the request's, after a challenge the joiner accepted
        val inv2 = inviter()
        val nj2 = JoinJoiner(joinerCrypto, payload(), "Jana", 7)
        val ch = inv2.onFrame(FrameType.JOIN_HELLO, nj2.start().single().body).out.single()
        val w = nj2.onFrame(ch.type, ch.body) as JoinerStep.Waiting
        inv2.protocolVersion = JoinInviter.PROTOCOL_VERSION + 1
        val refused = inv2.onFrame(w.out.single().type, w.out.single().body)
        assertThat(refused.request).isNull()
        assertThat(refused.out.single().body.single()).isEqualTo(JoinInviter.ERR_VERSION)
    }

    @Test fun expiredInviteIsRefused() {
        val inv = inviter()
        now += 11 * 60_000L
        val step = inv.onFrame(FrameType.JOIN_HELLO, JoinJoiner(joinerCrypto, payload(), "J", 1).start()[0].body)
        assertThat(step.out.single().body[0]).isEqualTo(JoinInviter.ERR_EXPIRED)
    }

    @Test fun replayedRequestAfterTheHandshakeChangesNothing() {
        val inv = inviter(); val j = JoinJoiner(joinerCrypto, payload(), "Jana", 7)
        var hello = j.start()[0]
        val c = inv.onFrame(hello.type, hello.body).out[0]
        val w = j.onFrame(c.type, c.body) as JoinerStep.Waiting
        val req = w.out[0]
        val first = inv.onFrame(req.type, req.body)
        assertThat(first.request).isNotNull()
        val second = inv.onFrame(req.type, req.body)
        assertThat(second.request).isNull()
        // a replayed hello while a request waits is not a second handshake
        assertThat(inv.onFrame(hello.type, hello.body).out).isEmpty()
    }

    @Test fun declineIsReportedAndDoesNotConsumeTheInvite() {
        val inv = inviter(); val j = JoinJoiner(joinerCrypto, payload(), "Jana", 7)
        handshake(inv, j)
        val d = inv.decline()
        assertThat(j.onFrame(d.type, d.body)).isEqualTo(JoinerStep.Declined)
        assertThat(inv.consumed).isFalse()
        val (req, _, _) = handshake(inv, JoinJoiner(mitmCrypto, payload(), "Other", 2))
        assertThat(req).isNotNull()
    }

    @Test fun typedCodeJoinWorksEndToEnd() {
        val inv = inviter(); val j = JoinJoiner(joinerCrypto, code, "Jana", 7)
        val (req, waiting, _) = handshake(inv, j)
        assertThat(req).isNotNull(); assertThat(waiting).isEqualTo(req!!.confirmationCode)
        val w = inv.approve(welcome)
        assertThat(j.onFrame(w.type, w.body)).isInstanceOf(JoinerStep.Welcomed::class.java)
    }

    @Test fun threeWrongTypedCodesVoidItAndEvenTheRightOneIsThenRefused() {
        val inv = inviter()
        val wrongs = listOf("AAAAAAAA", "BBBBBBBB", "CCCCCCCC")
        for ((i, w) in wrongs.withIndex()) {
            val j = JoinJoiner(joinerCrypto, w, "Eve", 1)
            val (req, _, last) = handshake(inv, j)
            assertThat(req).isNull()
            assertThat(inv.pakeFailures).isEqualTo(i + 1)
        }
        assertThat(inv.voided).isTrue()
        val (req, _, last) = handshake(inv, JoinJoiner(joinerCrypto, code, "Jana", 7))
        assertThat(req).isNull()
        assertThat((last as JoinerStep.Failed).reason).isEqualTo(JoinFailure.INVALID_CODE)
    }

    @Test fun abandonedPakeAttemptsCountAsGuessesToo() {
        val inv = inviter()
        repeat(3) { i ->
            val j = JoinJoiner(joinerCrypto, "ZZZZZZZ$i", "Eve", 1)
            inv.onFrame(FrameType.JOIN_HELLO, j.start()[0].body)   // attacker never sends a confirmation
            inv.reset()
        }
        assertThat(inv.voided).isTrue()
    }

    @Test fun welcomeRoundTrips() {
        val me = inviterCrypto.identity()
        val w = Welcome(group, "Hřebeny", me.memberId, me.memberId, 3, ByteArray(32) { 1 }, ByteArray(300) { 2 },
            listOf(Member(me.memberId, me.signPub, me.agreePub, "Alex", -5, Role.ORGANIZER, MemberState.ACTIVE)),
            WelcomeOuting(OutingId("00000000000000000000000000000009"), "Walk", 5, 2, ByteArray(32) { 3 }))
        val b = Welcome.decode(w.encode())!!
        assertThat(b.groupName).isEqualTo("Hřebeny"); assertThat(b.controlGen).isEqualTo(3)
        assertThat(b.roster).isEqualTo(w.roster); assertThat(b.outing!!.gen).isEqualTo(2)
        assertThat(Welcome.decode(w.encode().copyOf(50))).isNull()
    }
}

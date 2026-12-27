package app.fieldtick.fuzz

import app.fieldtick.group.Bodies
import app.fieldtick.group.EnvelopeCodec
import app.fieldtick.group.EventCodec
import app.fieldtick.group.FrameCodec
import app.fieldtick.group.Hex
import app.fieldtick.group.GroupId
import app.fieldtick.group.InviteCode
import app.fieldtick.group.InvitePayload
import app.fieldtick.group.JcaGroupCrypto
import app.fieldtick.group.JoinInviter
import app.fieldtick.group.JoinJoiner
import app.fieldtick.group.JoinerStep
import app.fieldtick.group.Kdf
import app.fieldtick.group.MemberId
import app.fieldtick.group.NameSanitizer
import app.fieldtick.group.P256
import app.fieldtick.group.PresenceCodec
import app.fieldtick.group.RangeSet
import app.fieldtick.group.SoftwareIdentityKeys
import app.fieldtick.group.SweepPlanWire
import app.fieldtick.group.Welcome
import app.fieldtick.spake2.Spake2
import com.code_intelligence.jazzer.junit.FuzzTest
import java.nio.ByteBuffer

/** Everything a group peer (or a malicious scanner of the invite QR) can make us decode. All codecs report malformed input as null. */
class GroupFuzzTest {
    private val member = MemberId("0123456789abcdef0123456789abcdef")

    @FuzzTest(maxDuration = "60s")
    fun envelope(data: ByteArray) {
        Fz.run { EnvelopeCodec.parse(data) }
    }

    @FuzzTest(maxDuration = "60s")
    fun frames(data: ByteArray) {
        Fz.run {
            val f = FrameCodec.decode(data)
            // The frame header is not required to reach a body reader: every body reader takes arbitrary bytes.
            val body = f?.body ?: data
            Bodies.readSummary(body); Bodies.readBatch(body); Bodies.readAck(body); Bodies.readCompacted(body)
            Bodies.readBlobRequest(body); Bodies.readBlobChunk(body); Bodies.readAuth(body)
        }
    }

    @FuzzTest(maxDuration = "60s")
    fun events(data: ByteArray) {
        if (data.isEmpty()) return
        val type = data[0].toInt() and 0x3F
        // bit 6 picks the older envelope version (2: finds without the publishable flag), so both payload formats are fuzzed
        val version = if (data[0].toInt() and 0x40 != 0) EnvelopeCodec.MIN_VERSION else EnvelopeCodec.VERSION
        val payload = data.copyOfRange(1, data.size)
        Fz.run { EventCodec.decode(type, payload, member, 1L, 1L, version) }
    }

    @FuzzTest(maxDuration = "60s")
    fun join(data: ByteArray) {
        Fz.run {
            InvitePayload.parse(String(data, Charsets.UTF_8))
            InvitePayload.parse(InvitePayload.PREFIX + String(data, Charsets.ISO_8859_1))
            Welcome.decode(data)
        }
    }

    @FuzzTest(maxDuration = "60s")
    fun sweepPlan(data: ByteArray) {
        Fz.run { SweepPlanWire.decode(data); SweepPlanWire.unpack(data); SweepPlanWire.inflate(data) }
    }

    @FuzzTest(maxDuration = "60s")
    fun presence(data: ByteArray) {
        Fz.run {
            PresenceCodec.parse(data)
            PresenceCodec.fromPayload(member, 1L, data, 0L)
        }
    }

    @FuzzTest(maxDuration = "30s")
    fun small(data: ByteArray) {
        Fz.run {
            P256.decode(data)
            val s = String(data, Charsets.UTF_8)
            NameSanitizer.clean(s); NameSanitizer.cleanText(s)
            runCatching { Hex.decode(s) }.exceptionOrNull()?.let { if (it !is IllegalArgumentException) throw it }
            val b = ByteBuffer.wrap(data)
            val longs = LongArray(data.size / 8) { b.long }
            RangeSet.fromFlat(longs)
        }
    }

    /**
     * A stranger in radio range drives both join state machines with arbitrary frames (`[type][u16 len][body]...`): nothing escapes as
     * an exception, the inviter never reaches the approval prompt without a valid MAC / PAKE, the joiner is never "welcomed".
     */
    @FuzzTest(maxDuration = "60s")
    fun joinHandshake(data: ByteArray) {
        val inv = JoinInviter(inviterCrypto, GROUP, SECRET, CODE, { 0L }, Long.MAX_VALUE)
        val joiner = JoinJoiner(joinerCrypto, CODE, "Me", 1).also { it.start() }
        val b = ByteBuffer.wrap(data)
        while (b.remaining() >= 3) {
            val type = 20 + ((b.get().toInt() and 0xFF) % 10)
            val len = minOf(b.short.toInt() and 0xFFFF, b.remaining())
            val body = ByteArray(len).also { b.get(it) }
            val step = Fz.run { inv.onFrame(type, body) }!!
            if (step.request != null) throw AssertionError("approval prompt reached from fuzz input")
            if (Fz.run { joiner.onFrame(type, body) } is JoinerStep.Welcomed) throw AssertionError("welcomed from fuzz input")
        }
    }

    /** SPAKE2 peer messages are 32 attacker-chosen bytes: never an exception, whatever they decode to. */
    @FuzzTest(maxDuration = "30s")
    fun spake2Message(data: ByteArray) {
        val s = Spake2(true, "a".toByteArray(), "b".toByteArray()) { n -> ByteArray(n) { it.toByte() } }
        s.generateMessage("pw".toByteArray())
        Fz.run { s.processMessage(data) }
        Fz.run { s.processMessage(data.copyOf(32)) }
    }

    private companion object {
        val GROUP = GroupId("0123456789abcdef0123456789abcdef")
        val SECRET = ByteArray(16) { (it * 7).toByte() }
        val inviterCrypto by lazy { JcaGroupCrypto(SoftwareIdentityKeys()) }
        val joinerCrypto by lazy { JcaGroupCrypto(SoftwareIdentityKeys()) }
        val CODE by lazy { InviteCode.fromSecret(Kdf(inviterCrypto), inviterCrypto, SECRET) }
    }
}

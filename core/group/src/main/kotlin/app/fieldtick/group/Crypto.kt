package app.fieldtick.group

import app.fieldtick.codec.Hex
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** P-256 encodings: 65-byte uncompressed points and raw `r||s` signatures (the JCA speaks X.509 and DER). */
object P256 {
    val spec: ECParameterSpec = AlgorithmParameters.getInstance("EC").run {
        init(ECGenParameterSpec("secp256r1")); getParameterSpec(ECParameterSpec::class.java)
    }
    private val p = BigInteger("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff", 16)
    private val b = BigInteger("5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b", 16)

    fun encode(pub: ECPublicKey): ByteArray {
        val out = ByteArray(65); out[0] = 4
        fixed(pub.w.affineX, out, 1); fixed(pub.w.affineY, out, 33)
        return out
    }

    private fun fixed(v: BigInteger, out: ByteArray, off: Int) {
        val raw = v.toByteArray()
        val start = if (raw.size > 32) raw.size - 32 else 0
        System.arraycopy(raw, start, out, off + 32 - (raw.size - start), raw.size - start)
    }

    /** null when the bytes are not a valid point of the curve. */
    fun decode(bytes: ByteArray): ECPublicKey? {
        if (bytes.size != 65 || bytes[0].toInt() != 4) return null
        val x = BigInteger(1, bytes.copyOfRange(1, 33)); val y = BigInteger(1, bytes.copyOfRange(33, 65))
        if (x >= p || y >= p) return null
        val lhs = y.multiply(y).mod(p)
        val rhs = x.multiply(x).mod(p).multiply(x).subtract(x.multiply(BigInteger.valueOf(3))).add(b).mod(p)
        if (lhs != rhs) return null
        return try { KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(x, y), spec)) as ECPublicKey } catch (e: Exception) { null }
    }

    /** Order of the curve. */
    val order = BigInteger("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551", 16)
    private val halfOrder = order.shiftRight(1)

    /** True when `s` of the raw `r||s` signature is in the lower half of the group order (the canonical form). */
    fun isLowS(raw: ByteArray): Boolean = raw.size == 64 && BigInteger(1, raw.copyOfRange(32, 64)) <= halfOrder

    /**
     * Canonical (low-S) form of a raw signature. ECDSA signatures are malleable ((r, s) and (r, n - s) both verify), which
     * would let a relay turn one envelope into a "different" one with the same (stream, seq) and frame its writer as an equivocator.
     */
    fun lowS(raw: ByteArray): ByteArray {
        val s = BigInteger(1, raw.copyOfRange(32, 64))
        if (s <= halfOrder) return raw
        return raw.copyOf().also { java.util.Arrays.fill(it, 32, 64, 0); fixed(order.subtract(s), it, 32) }
    }

    fun derToRaw(der: ByteArray): ByteArray {
        var i = 2; if (der[1].toInt() and 0x80 != 0) i += der[1].toInt() and 0x7F
        require(der[i].toInt() == 2); val rl = der[i + 1].toInt() and 0xFF
        val r = BigInteger(1, der.copyOfRange(i + 2, i + 2 + rl)); i += 2 + rl
        require(der[i].toInt() == 2); val sl = der[i + 1].toInt() and 0xFF
        val s = BigInteger(1, der.copyOfRange(i + 2, i + 2 + sl))
        val out = ByteArray(64); fixed(r, out, 0); fixed(s, out, 32); return out
    }

    fun rawToDer(raw: ByteArray): ByteArray {
        require(raw.size == 64)
        fun enc(v: BigInteger): ByteArray { val x = v.toByteArray(); return byteArrayOf(2, x.size.toByte()) + x }
        val r = enc(BigInteger(1, raw.copyOfRange(0, 32))); val s = enc(BigInteger(1, raw.copyOfRange(32, 64)))
        return byteArrayOf(0x30, (r.size + s.size).toByte()) + r + s
    }
}

/** The two identity key pairs. Android: Keystore-backed implementation in `:core:data`; JVM: [SoftwareIdentityKeys]. */
interface IdentityKeys {
    val signPub: ByteArray
    val agreePub: ByteArray

    /** Raw 64-byte `r||s`. */
    fun sign(data: ByteArray): ByteArray

    /** ECDH with the agreement private key; the 32-byte shared x coordinate. */
    fun agree(peerAgreePub: ByteArray): ByteArray
    fun wipe()
}

class SoftwareIdentityKeys(random: SecureRandom = SecureRandom()) : IdentityKeys {
    private val signPair: KeyPair = gen(random)
    private val agreePair: KeyPair = gen(random)
    override val signPub: ByteArray = P256.encode(signPair.public as ECPublicKey)
    override val agreePub: ByteArray = P256.encode(agreePair.public as ECPublicKey)

    override fun sign(data: ByteArray): ByteArray {
        val s = Signature.getInstance("SHA256withECDSA"); s.initSign(signPair.private); s.update(data)
        return P256.derToRaw(s.sign())
    }

    override fun agree(peerAgreePub: ByteArray): ByteArray = Jca.ecdh(agreePair.private, peerAgreePub)
    override fun wipe() {}

    private fun gen(random: SecureRandom): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1"), random) }.generateKeyPair()
}

internal object Jca {
    fun ecdh(priv: java.security.PrivateKey, peerPub: ByteArray): ByteArray {
        val pub = P256.decode(peerPub) ?: throw IllegalArgumentException("invalid public key")
        val ka = KeyAgreement.getInstance("ECDH"); ka.init(priv); ka.doPhase(pub, true)
        return ka.generateSecret()
    }
}

/**
 * [GroupCrypto] over the JCA: identity operations are delegated to [keys], everything else is standard
 * AES-256-GCM / HKDF-SHA256 / SHA256withECDSA. Runs unchanged on the JVM and on Android.
 */
open class JcaGroupCrypto(
    private val keys: () -> IdentityKeys,
    private val random: SecureRandom = SecureRandom(),
    private val onWipe: () -> Unit = {},
) : GroupCrypto {
    constructor(keys: IdentityKeys, random: SecureRandom = SecureRandom()) : this({ keys }, random)

    override fun identity(): Identity = keys().let { Identity(it.signPub, it.agreePub) }
    override fun sign(data: ByteArray): ByteArray = P256.lowS(keys().sign(data))

    override fun verify(pub: ByteArray, data: ByteArray, sig: ByteArray): Boolean {
        if (sig.size != 64 || !P256.isLowS(sig)) return false
        val key = P256.decode(pub) ?: return false
        return try {
            val s = Signature.getInstance("SHA256withECDSA"); s.initVerify(key); s.update(data); s.verify(P256.rawToDer(sig))
        } catch (e: Exception) { false }
    }

    override fun agree(peerAgreePub: ByteArray): ByteArray = keys().agree(peerAgreePub)

    override fun ephemeral(): EphemeralKey {
        val kp = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1"), random) }.generateKeyPair()
        val pub = P256.encode(kp.public as ECPublicKey)
        return object : EphemeralKey {
            override val pub: ByteArray = pub
            override fun agree(peerPub: ByteArray): ByteArray = Jca.ecdh(kp.private, peerPub)
        }
    }

    override fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, len: Int): ByteArray = Hkdf.derive(ikm, salt, info, len)

    override fun seal(key: ByteArray, nonce: ByteArray, aad: ByteArray, plain: ByteArray): ByteArray {
        require(key.size == 32 && nonce.size == 12)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        c.updateAAD(aad)
        return c.doFinal(plain)
    }

    override fun open(key: ByteArray, nonce: ByteArray, aad: ByteArray, cipher: ByteArray): ByteArray? {
        if (key.size != 32 || nonce.size != 12 || cipher.size < 16) return null
        return try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            c.updateAAD(aad)
            c.doFinal(cipher)
        } catch (e: Exception) { null }
    }

    override fun random(n: Int): ByteArray = ByteArray(n).also(random::nextBytes)
    override fun wipeIdentity() { keys().wipe(); onWipe() }
}

object Hkdf {
    fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray {
        val m = Mac.getInstance("HmacSHA256")
        m.init(SecretKeySpec(if (key.isEmpty()) ByteArray(32) else key, "HmacSHA256"))
        for (p in parts) m.update(p)
        return m.doFinal()
    }

    /** RFC 5869. */
    fun derive(ikm: ByteArray, salt: ByteArray, info: ByteArray, len: Int): ByteArray {
        require(len in 1..255 * 32)
        val prk = hmac(if (salt.isEmpty()) ByteArray(32) else salt, ikm)
        val out = ByteArray(len); var t = ByteArray(0); var pos = 0; var i = 1
        while (pos < len) {
            t = hmac(prk, t, info, byteArrayOf(i.toByte())); i++
            val n = minOf(32, len - pos); System.arraycopy(t, 0, out, pos, n); pos += n
        }
        return out
    }
}

/** The key schedule of section 2.2 / 3.4 and the domain-separated signatures. */
class Kdf(private val crypto: GroupCrypto, private val joinHintIterations: Int = JOIN_HINT_ITERATIONS) {
    private fun s(x: String) = x.toByteArray(Charsets.UTF_8)
    private val joinHints = java.util.concurrent.ConcurrentHashMap<String, GroupHint>()

    /** Per-writer subkey for event bodies of a scope key. */
    fun eventKey(scopeKey: ByteArray, writer: MemberId): ByteArray = crypto.hkdf(scopeKey, ByteArray(0), s("ft.grp.ev.v1") + writer.bytes(), 32)
    fun presenceKey(controlKey: ByteArray, writer: MemberId): ByteArray = crypto.hkdf(controlKey, ByteArray(0), s("ft.grp.pres.v1") + writer.bytes(), 32)
    fun blobKey(outingKey: ByteArray): ByteArray = crypto.hkdf(outingKey, ByteArray(0), s("ft.grp.blob.v1"), 32)

    /** Fingerprint a granted/updated key is checked against (published by the organizer), never the key itself. */
    fun keyCheck(key: ByteArray): ByteArray = crypto.hkdf(key, ByteArray(0), s("ft.grp.kc.v1"), 8)

    /** 12-byte GCM nonce of an event: `u32 0 || u64 seq`. */
    fun eventNonce(seq: Long): ByteArray = ByteWriter(12).u32(0).u64(seq).toByteArray()

    fun blobNonce(blobId: String, offset: Long): ByteArray =
        crypto.hkdf(s(blobId), ByteWriter().u64(offset).toByteArray(), s("ft.grp.blobnonce.v1"), 12)

    fun bucket(nowMs: Long): Long = Math.floorDiv(nowMs, BUCKET_MS)

    fun hint(controlKey: ByteArray, bucket: Long): GroupHint =
        GroupHint(Hkdf.hmac(controlKey, s("hint"), ByteWriter().u64(bucket).toByteArray()).copyOf(GroupHint.SIZE))

    fun memberHint(controlKey: ByteArray, member: MemberId, bucket: Long): ByteArray =
        Hkdf.hmac(controlKey, s("mh"), member.bytes(), ByteWriter().u64(bucket).toByteArray()).copyOf(4)

    /**
     * The tag an open invite advertises. It is a function of the 40-bit typed code, and the tag is visible to anybody in
     * radio range, so it must not be a cheap check of the code: with a plain HMAC an eavesdropper could recover the code
     * offline in minutes and then use it as a typed-code joiner (defeating the 3-try limit). PBKDF2 with
     * [JOIN_HINT_ITERATIONS] rounds makes the offline search cost ~2^40 x 100k hashes per time bucket. Results are cached.
     */
    fun joinHint(secret: ByteArray, bucket: Long): GroupHint {
        val k = Hex.encode(secret) + ":" + bucket
        joinHints[k]?.let { return it }
        val salt = s("ft.join.hint.v2") + ByteWriter().u64(bucket).toByteArray()
        val spec = javax.crypto.spec.PBEKeySpec(String(secret, Charsets.UTF_8).toCharArray(), salt, joinHintIterations, 64)
        val out = try { javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded } finally { spec.clearPassword() }
        if (joinHints.size > 64) joinHints.clear()
        return GroupHint(out.copyOf(GroupHint.SIZE)).also { joinHints[k] = it }
    }

    /**
     * The id of an outing, bound to its starter, the key check of its generation-0 key and its start time (round 2): no member can claim
     * another member's outing id with a key of its own (a copy would need a SHA-256 preimage under its own member id).
     */
    fun outingId(group: GroupId, starter: MemberId, keyCheck: ByteArray, startMs: Long): OutingId =
        OutingId.of(java.security.MessageDigest.getInstance("SHA-256").digest(
            s("ft.grp.outing.v1") + group.bytes() + starter.bytes() + keyCheck + ByteWriter().u64(startMs).toByteArray()).copyOf(16))

    /**
     * The id of an outing whose name and start are sealed under its own key (envelope v5, group-decisions): bound to its starter and the
     * key check only, so every member can check the binding before it holds the outing's key (the start time is not readable then).
     */
    fun sealedOutingId(group: GroupId, starter: MemberId, keyCheck: ByteArray): OutingId =
        OutingId.of(java.security.MessageDigest.getInstance("SHA-256").digest(
            s("ft.grp.outing.v2") + group.bytes() + starter.bytes() + keyCheck).copyOf(16))

    /** Subkey that seals an outing's metadata (name, start) under its generation-0 key; its own nonce space (random nonces), see 2.2. */
    fun outingMetaKey(outingKey: ByteArray): ByteArray = crypto.hkdf(outingKey, ByteArray(0), s("ft.grp.outmeta.v1"), 32)

    /** Additional data of the sealed metadata: the group, the outing and its starter. */
    fun outingMetaAad(group: GroupId, outing: OutingId, starter: MemberId): ByteArray =
        s("ft.grp.outmeta.v1") + group.bytes() + outing.bytes() + starter.bytes()

    fun wrapKey(shared: ByteArray, ephPub: ByteArray, recipientAgreePub: ByteArray, scope: String, gen: Int): ByteArray =
        crypto.hkdf(shared, ephPub + recipientAgreePub, s("ft.grp.wrap.v1") + Hex.decode(scope) + ByteWriter().u32(gen).toByteArray(), 32)

    /** Link v2: the hello is sealed under a key of the control generation the advertised tag belongs to. */
    fun helloKey(controlKey: ByteArray, tag: GroupHint): ByteArray = crypto.hkdf(controlKey, ByteArray(0), s("ft.grp.hello.v2") + tag.bytes, 32)

    /** Link v2 per-direction key: initiator-to-responder and responder-to-initiator never share a (key, nonce) space. */
    fun linkDirKey(linkKey: ByteArray, initiatorToResponder: Boolean): ByteArray =
        crypto.hkdf(linkKey, ByteArray(0), s(if (initiatorToResponder) "ft.grp.link.i2r" else "ft.grp.link.r2i"), 32)

    fun linkKey(shared: ByteArray, nonceA: ByteArray, nonceB: ByteArray, group: GroupId): ByteArray =
        crypto.hkdf(shared, nonceA + nonceB, s("ft.grp.link.v1") + group.bytes(), 32)

    fun envelopeSigned(headerAndCt: ByteArray): ByteArray = s("ft.grp.env.v1") + headerAndCt
    fun presenceSigned(body: ByteArray): ByteArray = s("ft.grp.pres.v1") + body
    fun linkAuthSigned(group: GroupId, nonceA: ByteArray, nonceB: ByteArray, a: MemberId, b: MemberId): ByteArray =
        s("ft.link.v1") + group.bytes() + nonceA + nonceB + a.bytes() + b.bytes()

    /** Key of a history bundle sealed to one member (16.5): ECDH with a fresh ephemeral key, bound to the group and the recipient. */
    fun historyKey(shared: ByteArray, ephPub: ByteArray, recipientAgreePub: ByteArray, group: GroupId, recipient: MemberId): ByteArray =
        crypto.hkdf(shared, ephPub + recipientAgreePub, s("ft.grp.hist.v1") + group.bytes() + recipient.bytes(), 32)

    /** Wraps [key] for [recipient] (section 2.4). */
    fun wrap(key: ByteArray, scope: String, gen: Int, recipient: Member): KeyWrap {
        val eph = crypto.ephemeral()
        val wk = wrapKey(eph.agree(recipient.agreePub), eph.pub, recipient.agreePub, scope, gen)
        val nonce = crypto.random(12)
        val aad = Hex.decode(scope) + ByteWriter().u32(gen).toByteArray() + recipient.id.bytes()
        return KeyWrap(recipient.id, eph.pub, nonce, crypto.seal(wk, nonce, aad, key))
    }

    /** Opens a wrap addressed to me; null on any failure. */
    fun unwrap(w: KeyWrap, scope: String, gen: Int): ByteArray? {
        val me = crypto.identity()
        if (w.member != me.memberId) return null
        return try {
            val wk = wrapKey(crypto.agree(w.ephPub), w.ephPub, me.agreePub, scope, gen)
            crypto.open(wk, w.nonce, Hex.decode(scope) + ByteWriter().u32(gen).toByteArray() + me.memberId.bytes(), w.sealed)
        } catch (e: Exception) { null }
    }

    companion object {
        const val BUCKET_MS = 6L * 60 * 60 * 1000
        const val JOIN_HINT_ITERATIONS = 100_000
    }
}

/** Sliding anti-replay window of the link counter (DTLS style): reordering inside [SIZE] is fine, duplicates and older frames are refused. */
class ReplayWindow {
    private var max = 0L
    private val seen = java.util.BitSet(SIZE)

    fun fresh(ctr: Long): Boolean {
        if (ctr < 1) return false
        if (ctr > max) return true
        val back = max - ctr
        return back < SIZE && !seen.get((ctr % SIZE).toInt())
    }

    fun accept(ctr: Long) {
        if (ctr > max) {
            val gap = ctr - max
            if (gap >= SIZE) seen.clear() else for (i in 1..gap) seen.clear(((max + i) % SIZE).toInt())
            max = ctr
        }
        seen.set((ctr % SIZE).toInt())
    }

    companion object { const val SIZE = 256 }
}

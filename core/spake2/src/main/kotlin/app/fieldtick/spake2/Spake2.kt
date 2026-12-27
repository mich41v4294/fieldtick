package app.fieldtick.spake2

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom

/** One half of a SPAKE2 exchange, behind a seam so protocols built on it are testable on their own. */
interface Spake2Session {
    fun generateMessage(password: ByteArray): ByteArray

    /** The shared key material, or null when the peer's message is invalid. */
    fun processMessage(message: ByteArray): ByteArray?

    fun destroy()
}

/**
 * SPAKE2 over edwards25519 exactly as BoringSSL implements it (`crypto/curve25519/spake25519.cc`),
 * which is what Android's `adb pair` / adbd (`pairing_auth.cpp`) speak. It is **not** RFC 9382:
 *
 * - Alice masks her message with the fixed point M, Bob with N (BoringSSL's own points, below).
 * - Each side's ephemeral scalar is `8 * (random 512 bit mod l)`; the cofactor is cleared when the
 *   peer's point is multiplied by it.
 * - The password scalar is `SHA-512(password) mod l`, then 1x, 2x and 4x `l` are added as needed so
 *   it becomes a multiple of eight (BoringSSL's "password scalar hack"). It matters: M and N are the
 *   first valid point decodings of SHA-256 chains of BoringSSL's seed strings and are NOT in the
 *   prime-order subgroup (`l * M` is a small-order point, see Spake2Test), so the scalar must be a
 *   multiple of 8 for `password_scalar * M|N` to lose the small-order part. RFC 9382 by contrast
 *   requires M and N in the prime-order subgroup and multiplies K by the cofactor; this is not RFC 9382
 *   and its test vectors (P256-SHA256-HKDF-HMAC, Appendix B) do not apply.
 * - Message = encode(`ephemeral * B + password_scalar * M|N`), 32 bytes (y little endian, sign of x in the top bit).
 * - Shared secret = SHA-512 over length-prefixed (u64 little endian) items: client name, server
 *   name, client message, server message, encode(`ephemeral * (peer message - password_scalar * N|M)`),
 *   SHA-512(password). All 64 bytes are returned.
 *
 * Group arithmetic is plain [BigInteger] affine twisted-Edwards math (complete addition law, so no
 * special cases). It is **not constant time**; acceptable here because the password is a one-shot
 * code (adb: 6 digits bound to a single TLS session; group join: an 8-character code valid for 10 minutes,
 * at most 3 runs), and the peer is a device the user is holding. There is no key confirmation in this
 * class: callers must confirm the key (group join: HMAC tags, the joiner first) before using it.
 * Written from the BoringSSL / RFC 8032 specifications; no third-party code.
 */
class Spake2(
    private val isAlice: Boolean,
    private val myName: ByteArray,
    private val theirName: ByteArray,
    private val random: (Int) -> ByteArray = defaultRandom,
) : Spake2Session {
    private enum class State { INIT, MESSAGE_GENERATED, KEY_GENERATED }

    private var state = State.INIT
    private var privateKey = BigInteger.ZERO
    private var passwordScalar = BigInteger.ZERO
    private var passwordHash = ByteArray(0)
    private var myMessage = ByteArray(0)

    override fun generateMessage(password: ByteArray): ByteArray {
        check(state == State.INIT) { "SPAKE2 message already generated" }
        privateKey = leToInt(random(64)).mod(L).shiftLeft(3)
        val p = Ed25519.multiplyBase(privateKey)

        passwordHash = MessageDigest.getInstance("SHA-512").digest(password)
        var scalar = leToInt(passwordHash).mod(L)
        var order = L
        for (bit in 0..2) {
            if (scalar.testBit(bit)) scalar += order
            order = order.shiftLeft(1)
        }
        check(scalar.mod(BigInteger.valueOf(8)).signum() == 0)
        passwordScalar = scalar

        val mask = Ed25519.multiply(if (isAlice) M else N, passwordScalar)
        myMessage = Ed25519.encode(Ed25519.add(p, mask))
        state = State.MESSAGE_GENERATED
        return myMessage.copyOf()
    }

    /** The 64-byte shared key, or null if the peer's message is not a valid point (or the call is out of order). */
    override fun processMessage(message: ByteArray): ByteArray? {
        if (state != State.MESSAGE_GENERATED || message.size != 32) return null
        val qStar = Ed25519.decode(message) ?: return null
        val peersMask = Ed25519.multiply(if (isAlice) N else M, passwordScalar)
        val q = Ed25519.add(qStar, Ed25519.negate(peersMask))
        val dhShared = Ed25519.encode(Ed25519.multiply(q, privateKey))

        val sha = MessageDigest.getInstance("SHA-512")
        if (isAlice) {
            sha.updateLengthPrefixed(myName)
            sha.updateLengthPrefixed(theirName)
            sha.updateLengthPrefixed(myMessage)
            sha.updateLengthPrefixed(message)
        } else {
            sha.updateLengthPrefixed(theirName)
            sha.updateLengthPrefixed(myName)
            sha.updateLengthPrefixed(message)
            sha.updateLengthPrefixed(myMessage)
        }
        sha.updateLengthPrefixed(dhShared)
        sha.updateLengthPrefixed(passwordHash)
        state = State.KEY_GENERATED
        return sha.digest()
    }

    override fun destroy() {
        privateKey = BigInteger.ZERO
        passwordScalar = BigInteger.ZERO
        passwordHash.fill(0)
    }

    private fun MessageDigest.updateLengthPrefixed(data: ByteArray) {
        var n = data.size.toLong()
        val len = ByteArray(8) { val b = (n and 0xff).toByte(); n = n ushr 8; b }
        update(len)
        update(data)
    }

    /** Twisted Edwards curve -x^2 + y^2 = 1 + d x^2 y^2 over GF(2^255 - 19) (RFC 8032), affine points. */
    internal object Ed25519 {
        class Point(val x: BigInteger, val y: BigInteger)

        val P: BigInteger = BigInteger.ONE.shiftLeft(255) - BigInteger.valueOf(19)
        val D: BigInteger = BigInteger.valueOf(-121665).multiply(BigInteger.valueOf(121666).modInverse(P)).mod(P)
        private val SQRT_M1: BigInteger = BigInteger.TWO.modPow((P - BigInteger.ONE).shiftRight(2), P)
        private val IDENTITY = Point(BigInteger.ZERO, BigInteger.ONE)
        val BASE = Point(
            BigInteger("15112221349535400772501151409588531511454012693041857206046113283949847762202"),
            BigInteger("46316835694926478169428394003475163141307993866256225615783033603165251855960"),
        )

        fun isOnCurve(pt: Point): Boolean {
            val x2 = pt.x.multiply(pt.x).mod(P)
            val y2 = pt.y.multiply(pt.y).mod(P)
            return (y2 - x2).mod(P) == (BigInteger.ONE + D * x2 * y2).mod(P)
        }

        fun add(a: Point, b: Point): Point {
            val xy = a.x * b.x % P * a.y % P * b.y % P * D % P
            val x3 = (a.x * b.y + b.x * a.y) % P * (BigInteger.ONE + xy).modInverse(P) % P
            val y3 = (a.y * b.y + a.x * b.x) % P * (BigInteger.ONE - xy).mod(P).modInverse(P) % P
            return Point(x3, y3)
        }

        fun negate(a: Point) = Point((P - a.x).mod(P), a.y)

        fun multiply(pt: Point, scalar: BigInteger): Point {
            var result = IDENTITY
            for (i in scalar.bitLength() - 1 downTo 0) {
                result = add(result, result)
                if (scalar.testBit(i)) result = add(result, pt)
            }
            return result
        }

        fun multiplyBase(scalar: BigInteger) = multiply(BASE, scalar)

        fun encode(pt: Point): ByteArray {
            val out = intToLe32(pt.y)
            if (pt.x.testBit(0)) out[31] = (out[31].toInt() or 0x80).toByte()
            return out
        }

        /** Like BoringSSL's `x25519_ge_frombytes_vartime`: y mod p, recover x, null if not on the curve. */
        fun decode(bytes: ByteArray): Point? {
            val copy = bytes.copyOf()
            val sign = (copy[31].toInt() ushr 7) and 1
            copy[31] = (copy[31].toInt() and 0x7f).toByte()
            val y = leToInt(copy).mod(P)
            val y2 = y * y % P
            val u = (y2 - BigInteger.ONE).mod(P)
            val v = (D * y2 + BigInteger.ONE).mod(P)
            val x2 = u * v.modInverse(P) % P
            var x = x2.modPow((P + BigInteger.valueOf(3)).shiftRight(3), P)
            if (x * x % P != x2) x = x * SQRT_M1 % P
            if (x * x % P != x2) return null
            if ((if (x.testBit(0)) 1 else 0) != sign) x = (P - x).mod(P)
            return Point(x, y)
        }
    }

    companion object {
        /** The prime order of the Ed25519 base-point subgroup. */
        val L: BigInteger = BigInteger.ONE.shiftLeft(252) + BigInteger("27742317777372353535851937790883648493")

        /** BoringSSL's M and N (from the comment above `kSpakeMSmallPrecomp` / `kSpakeNSmallPrecomp`). */
        internal val N = Ed25519.Point(
            BigInteger("49918732221787544735331783592030787422991506689877079631459872391322455579424"),
            BigInteger("54629554431565467720832445949441049581317094546788069926228343916274969994000"),
        )
        internal val M = Ed25519.Point(
            BigInteger("31406539342727633121250288103050113562375374900226415211311216773867585644232"),
            BigInteger("21177308356423958466833845032658859666296341766942662650232962324899758529114"),
        )

        private val secureRandom = SecureRandom()
        private val defaultRandom: (Int) -> ByteArray = { n -> ByteArray(n).also(secureRandom::nextBytes) }

        internal fun leToInt(le: ByteArray): BigInteger = BigInteger(1, le.reversedArray())

        internal fun intToLe32(v: BigInteger): ByteArray {
            val be = v.toByteArray() // may have a leading sign byte
            val out = ByteArray(32)
            for (i in 0 until minOf(32, be.size)) out[i] = be[be.size - 1 - i]
            return out
        }
    }
}

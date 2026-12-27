package app.fieldtick.group

import com.google.common.truth.Truth.assertThat
import java.math.BigInteger
import org.junit.Test

/** Regression tests for the findings of the crypto review (reports/crypto-review.md). */
class CryptoReviewTest {
    private val a = JdkGroupCrypto(5)

    private fun highS(raw: ByteArray): ByteArray {
        val s = BigInteger(1, raw.copyOfRange(32, 64))
        val out = raw.copyOf(); java.util.Arrays.fill(out, 32, 64, 0)
        val v = P256.order.subtract(s).toByteArray()
        val start = if (v.size > 32) v.size - 32 else 0
        System.arraycopy(v, start, out, 64 - (v.size - start), v.size - start)
        return out
    }

    @Test fun signaturesAreAlwaysLowSAndTheMalleatedTwinIsRejected() {
        repeat(40) { i ->
            val data = ByteArray(16) { (it + i).toByte() }
            val sig = a.sign(data)
            assertThat(P256.isLowS(sig)).isTrue()
            assertThat(a.verify(a.identity().signPub, data, sig)).isTrue()
            val twin = highS(sig)
            assertThat(twin).isNotEqualTo(sig)
            assertThat(P256.isLowS(twin)).isFalse()
            assertThat(a.verify(a.identity().signPub, data, twin)).isFalse() // would otherwise verify: (r, n - s)
        }
    }

    @Test fun lowSKeepsLeadingZeroBytesOfTheFlippedValue() {
        // s just above n/2 flips to a value just below n/2; also a tiny s stays untouched
        val raw = ByteArray(64).also { it[31] = 1; it[63] = 5 }
        assertThat(P256.lowS(raw)).isEqualTo(raw)
        val big = ByteArray(64).also { it[31] = 1; P256.order.subtract(BigInteger.valueOf(3)).toByteArray().let { v -> System.arraycopy(v, v.size - 32, it, 32, 32) } }
        val low = P256.lowS(big)
        assertThat(BigInteger(1, low.copyOfRange(32, 64))).isEqualTo(BigInteger.valueOf(3))
    }

    @Test fun joinHintIsNotACheapFunctionOfTheCode() {
        val code = InviteCode.password("ABCD2345")
        val fast = Hkdf.hmac(code, "ft.join.hint".toByteArray(), ByteWriter().u64(7).toByteArray()).copyOf(GroupHint.SIZE)
        val kdf = Kdf(a)
        val h = kdf.joinHint(code, 7)
        assertThat(h.bytes).isNotEqualTo(fast)
        assertThat(kdf.joinHint(code, 7)).isEqualTo(h)
        assertThat(kdf.joinHint(code, 8)).isNotEqualTo(h)
        assertThat(kdf.joinHint(InviteCode.password("ABCD2346"), 7)).isNotEqualTo(h)
        assertThat(Kdf.JOIN_HINT_ITERATIONS).isAtLeast(100_000)
        assertThat(Kdf(a, 10).joinHint(code, 7)).isNotEqualTo(h) // the iteration count is part of the result
    }
}

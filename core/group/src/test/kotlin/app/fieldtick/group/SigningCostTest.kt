package app.fieldtick.group

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Microbenchmark of the per-event signature (design D5 / risk R6). Prints the measured JVM numbers and derives the CPU
 * share for a realistic group; the test only asserts the budget on the JVM so a regression in the envelope path shows up.
 *
 * Android: a Keystore (TEE / StrongBox) ECDSA sign takes about 3 - 25 ms per call (hardware dependent, measured on mid-range
 * phones in public benchmarks), JCA verify in software about 0.3 - 1.5 ms on a mid-range core. See docs/design/GROUP_MODE.md "Round 2".
 */
class SigningCostTest {
    private val crypto = JdkGroupCrypto(7)
    private val data = ByteArray(200) { it.toByte() }

    private fun timeMs(n: Int, block: () -> Unit): Double {
        repeat(200) { block() } // warm up
        val t0 = System.nanoTime(); repeat(n) { block() }
        return (System.nanoTime() - t0) / 1e6 / n
    }

    @Test fun perEventSignatureStaysWithinTheCpuBudget() {
        val pub = crypto.identity().signPub
        val sig = crypto.sign(data)
        val signMs = timeMs(1000) { crypto.sign(data) }
        val verifyMs = timeMs(1000) { check(crypto.verify(pub, data, sig)) }
        // 8 members; each writes a Fix every 10 s moving (config.fixMovingMs) and a presence frame every 5 s (own sign only).
        // Per phone: own signs/s = 1/10 + 1/5 (presence) + link AUTH; verifies/s = 7 * (1/10) events (+ 7/5 presence frames, flooded).
        val ownSignsPerS = 0.1 + 0.2
        val verifiesPerS = 7 * 0.1 + 7 * 0.2
        for ((label, androidSignMs, androidVerifyMs) in listOf(Triple("JVM", signMs, verifyMs), Triple("Android mid (TEE sign 10 ms, verify 1.5 ms)", 10.0, 1.5))) {
            val cpuPct = (ownSignsPerS * androidSignMs + verifiesPerS * androidVerifyMs) / 10.0
            println("SigningCost $label: sign ${"%.3f".format(androidSignMs)} ms, verify ${"%.3f".format(androidVerifyMs)} ms -> ${"%.2f".format(cpuPct)} % of one core")
        }
        println("SigningCost JVM measured: sign=${"%.3f".format(signMs)} ms verify=${"%.3f".format(verifyMs)} ms")
        val jvmPct = (ownSignsPerS * signMs + verifiesPerS * verifyMs) / 10.0
        assertThat(jvmPct).isLessThan(2.0)
        // pessimistic Android estimate (25 ms TEE sign, 2 ms verify) must also stay below 2 % at the default rates
        assertThat((ownSignsPerS * 25.0 + verifiesPerS * 2.0) / 10.0).isLessThan(2.0)
    }
}

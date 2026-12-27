package app.fieldtick.qr

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.random.Random

/**
 * Seeded random-input tests for the QR / deep-link parsers: whatever a scanned code or a stranger's intent carries,
 * parsing ends in a typed result (null or a link) and never throws. Deterministic, so a failure reproduces.
 */
class FindLinkRobustnessTest {
    private val uuid = "0b6c2f1e-0c3a-4b8e-9f5d-2a7e1c4d8f10"
    private val valid = FindLink.forUuid(uuid)!!.toUri()

    private fun mutate(rnd: Random, s: String): String {
        val sb = StringBuilder(s)
        repeat(rnd.nextInt(1, 6)) {
            when (rnd.nextInt(6)) {
                0 -> if (sb.isNotEmpty()) sb.setCharAt(rnd.nextInt(sb.length), rnd.nextInt(0x20, 0x7F).toChar())
                1 -> if (sb.isNotEmpty()) sb.deleteCharAt(rnd.nextInt(sb.length))
                2 -> sb.insert(rnd.nextInt(sb.length + 1), listOf("\u0000", "%00", "\uD800", "\u202E", "?l=", "//", "..", "\n")[rnd.nextInt(8)])
                3 -> sb.setLength(rnd.nextInt(sb.length + 1))
                4 -> sb.append(sb.toString().take(rnd.nextInt(1, 64)))
                else -> sb.insert(0, listOf(" ", "\uFEFF", "fieldtick://", "FIELDTICK://FIND/")[rnd.nextInt(4)])
            }
        }
        return sb.toString()
    }

    @Test fun randomAndMutatedInputNeverThrows() {
        val rnd = Random(0xF1E1D)
        repeat(20_000) {
            val text = if (it % 4 == 0) {
                String(CharArray(rnd.nextInt(0, 300)) { rnd.nextInt(0, 0x2FFF).toChar() })
            } else {
                mutate(rnd, valid)
            }
            FindLink.parse(text)
            FindLink.forUuid(text)
            FindLink.isValidUuid(text)
            LabelId.normalize(text)
            LabelId.toBits(text)
            LabelId.matches(text, uuid)
            LabelId.findByLabel(text, listOf(uuid, text))
        }
    }

    @Test fun hugeInputsAreRejectedQuickly() {
        val start = System.nanoTime()
        assertThat(FindLink.parse("fieldtick://find/" + "a".repeat(5_000_000))).isNull()
        assertThat(FindLink.parse("x".repeat(10_000_000))).isNull()
        LabelId.normalize("a-".repeat(1_000_000))
        assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(5_000)
    }

    @Test fun nullAndEmpty() {
        assertThat(FindLink.parse(null)).isNull()
        assertThat(FindLink.parse("")).isNull()
        assertThat(LabelId.normalize("")).isNull()
    }
}

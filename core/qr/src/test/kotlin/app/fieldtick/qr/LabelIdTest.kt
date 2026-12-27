package app.fieldtick.qr

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Random
import java.util.UUID

class LabelIdTest {
    private val shape = Regex("FT-[2-9A-HJ-NP-Z]{4}-[2-9A-HJ-NP-Z]{4}")

    private fun uuid(rnd: Random) = UUID(rnd.nextLong(), rnd.nextLong()).toString()

    @Test
    fun formatIsHumanReadableAndStable() {
        val u = "0b6c2f1e-0c3a-4b8e-9f5d-2a7e1c4d8f10"
        val id = LabelId.fromUuid(u)
        assertThat(id).matches(shape.toPattern())
        assertThat(LabelId.fromUuid(u)).isEqualTo(id)
        // Case and surrounding blanks of the UUID text do not change the ID.
        assertThat(LabelId.fromUuid(" ${u.uppercase()} ")).isEqualTo(id)
    }

    @Test
    fun alphabetHasNoAmbiguousSymbols() {
        assertThat(LabelId.ALPHABET).hasLength(32)
        assertThat(LabelId.ALPHABET.toSet()).hasSize(32)
        for (c in "01IO") assertThat(LabelId.ALPHABET).doesNotContain(c.toString())
    }

    @Test
    fun bitsRoundTrip() {
        val rnd = Random(7)
        repeat(2_000) {
            val bits = rnd.nextLong() and ((1L shl 40) - 1)
            val text = LabelId.fromBits(bits)
            assertThat(text).matches(shape.toPattern())
            assertThat(LabelId.toBits(text)).isEqualTo(bits)
        }
        assertThat(LabelId.fromBits(0)).isEqualTo("FT-2222-2222")
        assertThat(LabelId.toBits("FT-2222-2222")).isEqualTo(0L)
        assertThat(LabelId.toBits(LabelId.fromBits((1L shl 40) - 1))).isEqualTo((1L shl 40) - 1)
    }

    @Test
    fun uuidToTextToBitsIsConsistent() {
        val rnd = Random(11)
        repeat(500) {
            val id = LabelId.fromUuid(uuid(rnd))
            assertThat(LabelId.fromBits(LabelId.toBits(id)!!)).isEqualTo(id)
        }
    }

    @Test
    fun normalizeAcceptsTypedVariants() {
        val canonical = "FT-7K3P-Q9XM"
        for (s in listOf("FT-7K3P-Q9XM", "ft-7k3p-q9xm", "7k3pq9xm", "FT 7K3P Q9XM", " ft7k3pq9xm ", "FT_7K3P_Q9XM", "7K3P-Q9XM")) {
            assertThat(LabelId.normalize(s)).isEqualTo(canonical)
        }
    }

    @Test
    fun normalizeRejectsMalformed() {
        for (s in listOf("", "FT-", "FT-7K3P-Q9X", "FT-7K3P-Q9XMM", "FT-0K3P-Q9XM", "FT-1K3P-Q9XM", "FT-IK3P-Q9XM", "FT-OK3P-Q9XM", "XX-7K3P-Q9XM", "FT-7K3P-Q9X!", "FT-7K3P-Q9XÄ")) {
            assertThat(LabelId.normalize(s)).isNull()
            assertThat(LabelId.toBits(s)).isNull()
        }
    }

    @Test
    fun noCollisionsAmongManyRandomUuids() {
        // 40 bits: the birthday bound for 100 000 ids is ~0.5 % for a single collision; the seed is fixed, so this is deterministic.
        val rnd = Random(2026)
        val seen = HashMap<String, String>()
        var collisions = 0
        repeat(100_000) {
            val u = uuid(rnd)
            if (seen.put(LabelId.fromUuid(u), u) != null) collisions++
        }
        assertThat(collisions).isEqualTo(0)
    }

    @Test
    fun everySymbolAppearsEverywhere() {
        // Rough uniformity: each of the 8 positions uses every symbol over 20 000 ids.
        val rnd = Random(5)
        val used = List(8) { HashSet<Char>() }
        repeat(20_000) {
            val body = LabelId.fromUuid(uuid(rnd)).removePrefix("FT-").replace("-", "")
            body.forEachIndexed { i, c -> used[i] += c }
        }
        used.forEach { assertThat(it).hasSize(32) }
    }

    @Test
    fun findByLabelReturnsListAndHandlesCollisions() {
        val a = "0b6c2f1e-0c3a-4b8e-9f5d-2a7e1c4d8f10"
        val b = "7d9e1a55-3c42-4d0f-8a6b-1e2f3a4b5c6d"
        val id = LabelId.fromUuid(a)
        assertThat(LabelId.findByLabel(id, listOf(b, a))).containsExactly(a)
        assertThat(LabelId.findByLabel(id.lowercase(), listOf(a, a))).containsExactly(a, a)
        assertThat(LabelId.findByLabel("nonsense", listOf(a))).isEmpty()
        assertThat(LabelId.matches(id, a)).isTrue()
        assertThat(LabelId.matches(id, b)).isFalse()
    }
}

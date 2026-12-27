package app.fieldtick.qr

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test

class FindLinkTest {
    private val uuid = "0b6c2f1e-0c3a-4b8e-9f5d-2a7e1c4d8f10"
    private val label = LabelId.fromUuid(uuid)

    @Test
    fun roundTrip() {
        val link = FindLink.forUuid(uuid)!!
        assertThat(link.toUri()).isEqualTo("fieldtick://find/$uuid?l=$label")
        assertThat(FindLink.parse(link.toUri())).isEqualTo(link)
    }

    @Test
    fun containsNothingButTheUuidAndLabel() {
        val text = FindLink.forUuid(uuid)!!.toUri()
        assertThat(text.length).isLessThan(80)
        assertThat(text).doesNotContain("lat")
        assertThat(text).doesNotContain("lon")
    }

    @Test
    fun acceptsBareLinkAndOtherSpellings() {
        assertThat(FindLink.parse("fieldtick://find/$uuid")?.uuid).isEqualTo(uuid)
        assertThat(FindLink.parse("FIELDTICK://FIND/${uuid.uppercase()}")?.uuid).isEqualTo(uuid)
        assertThat(FindLink.parse("fieldtick://find/$uuid?l=${label.lowercase()}")?.uuid).isEqualTo(uuid)
        assertThat(FindLink.parse("fieldtick://find/$uuid?l=${label.replace("FT-", "").replace("-", "")}")?.uuid).isEqualTo(uuid)
    }

    @Test
    fun rejectsHostileAndMalformed() {
        val bad = listOf(
            null, "", " ", "fieldtick://", "fieldtick://find", "fieldtick://find/", "fieldtick://find/nope",
            "fieldtick://find/${uuid}x", "fieldtick://find/${uuid.dropLast(1)}",
            "fieldtick://find/$uuid/", "fieldtick://find/$uuid/extra", "fieldtick://find/../$uuid", "fieldtick://find/%30b6c2f1e-0c3a-4b8e-9f5d-2a7e1c4d8f10",
            "fieldtick://x@find/$uuid", "fieldtick://find:80/$uuid", "fieldtick://evil.com/find/$uuid", "fieldtick://group/$uuid", "fieldtick:/find/$uuid", "fieldtick:find/$uuid",
            "https://find/$uuid", "http://fieldtick/find/$uuid", "javascript:alert(1)", "file:///etc/passwd", "content://find/$uuid",
            "fieldtick://find/$uuid#frag", "fieldtick://find/$uuid?l=$label&x=1", "fieldtick://find/$uuid?x=1", "fieldtick://find/$uuid?l=", "fieldtick://find/$uuid?L=$label",
            "fieldtick://find/$uuid?l=FT-2222-2222", // label does not belong to the uuid
            "fieldtick://find/$uuid?l=${label}A", "fieldtick://find/$uuid?l=%46T",
            "fieldtick://find/$uuid\n", "\nfieldtick://find/$uuid", "fieldtick://find/$uuid\u0000", "fieldtick://find/$uuid ", " fieldtick://find/$uuid",
            "fieldtick://find/${uuid.replace('0', '\u0660')}", // Arabic-indic digit look-alikes
            "fieldtick://find/${uuid.replace('b', '\u0432')}", // Cyrillic look-alike
            "fieldtick://find/" + "a".repeat(5000), "fieldtick://find/$uuid?l=" + "A".repeat(5000),
        )
        for (s in bad) assertThat(FindLink.parse(s)).isNull()
    }

    @Test
    fun forUuidRequiresCanonicalUuid() {
        assertThat(FindLink.forUuid("not-a-uuid")).isNull()
        assertThat(FindLink.forUuid("")).isNull()
        assertThat(FindLink.forUuid(uuid.uppercase())?.uuid).isEqualTo(uuid)
        assertThat(FindLink.isValidUuid(uuid)).isTrue()
        assertThat(FindLink.isValidUuid("$uuid-")).isFalse()
    }

    @Test
    fun scanResolution() = runBlocking {
        val known = mapOf(uuid to 42L)
        val lookup: suspend (String) -> Long? = { known[it] }
        assertThat(FindScan.resolve(FindLink.forUuid(uuid)!!.toUri(), lookup)).isEqualTo(FindScanOutcome.Open(42))
        val other = "7d9e1a55-3c42-4d0f-8a6b-1e2f3a4b5c6d"
        val friends = FindScan.resolve(FindLink.forUuid(other)!!.toUri(), lookup)
        assertThat(friends).isEqualTo(FindScanOutcome.NotOnThisPhone(LabelId.fromUuid(other)))
        assertThat(FindScan.resolve("https://example.com", lookup)).isEqualTo(FindScanOutcome.NotAFieldTickLabel)
        assertThat(FindScan.resolve(null, lookup)).isEqualTo(FindScanOutcome.NotAFieldTickLabel)
    }

    @Test
    fun scannerVerdicts() {
        val ok = FindLink.forUuid(uuid)!!.toUri()
        assertThat(FindScan.verdict(ok, "no")).isEqualTo(ScanVerdict.Accept)
        assertThat(FindScan.verdict("fieldtick://find/$uuid", "no")).isEqualTo(ScanVerdict.Accept)
        for (foreign in listOf("https://example.com", "fieldtick://group/abc", "ft-grp1:AAAA", "WIFI:S:x;P:y;;", "", "fieldtick://find/$uuid?l=FT-2222-2222")) {
            assertThat(FindScan.verdict(foreign, "no")).isEqualTo(ScanVerdict.Reject("no"))
        }
    }

    @Test
    fun typedResolution() {
        val finds = mapOf(1L to uuid, 2L to "7d9e1a55-3c42-4d0f-8a6b-1e2f3a4b5c6d")
        assertThat(FindScan.resolveTyped(label.lowercase(), finds)).isEqualTo(FindScanOutcome.Open(1))
        assertThat(FindScan.resolveTyped("FT-2222-2222", finds)).isEqualTo(FindScanOutcome.NotOnThisPhone("FT-2222-2222"))
        assertThat(FindScan.resolveTyped("garbage", finds)).isNull()
        val dup = mapOf(1L to uuid, 2L to uuid)
        assertThat(FindScan.resolveTyped(label, dup)).isEqualTo(FindScanOutcome.Ambiguous(label, listOf(uuid, uuid)))
    }
}

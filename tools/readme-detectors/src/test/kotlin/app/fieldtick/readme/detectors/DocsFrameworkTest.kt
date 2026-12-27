package app.fieldtick.readme.detectors

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DocsFrameworkTest {
    @get:Rule val tmp = TemporaryFolder()

    private class Fixed(override val id: String, override val files: List<String>, private val body: String, override val inline: Boolean = false) : Section {
        override fun render(ctx: DocsContext) = body
    }

    @Test
    fun blockAndInlineMarkersAreReplacedAndIdempotent() {
        val text = "a\n${Markers.begin("x")}\nold\n${Markers.end("x")}\nv${Markers.begin("n")}1${Markers.end("n")}!\n"
        val once = Markers.replace(Markers.replace(text, "x", "new\nlines\n"), "n", "22", inline = true)
        assertThat(once).isEqualTo("a\n${Markers.begin("x")}\nnew\nlines\n${Markers.end("x")}\nv${Markers.begin("n")}22${Markers.end("n")}!\n")
        assertThat(Markers.replace(once, "x", "new\nlines")).isEqualTo(once)
    }

    @Test
    fun checkModeReportsStaleFilesAndGenerateFixesThem() {
        val root = tmp.newFolder()
        File(root, "A.md").writeText("x\n${Markers.begin("s")}\nold\n${Markers.end("s")}\n")
        val ctx = DocsContext(root, full = false)
        val sections = listOf(Fixed("s", listOf("A.md"), "fresh"))
        val stale = assertThrows(StaleDocsException::class.java) { runDocs(ctx, sections, check = true) }
        assertThat(stale.stale).containsExactly("A.md")
        assertThat(runDocs(ctx, sections, check = false).changedFiles).containsExactly("A.md")
        assertThat(runDocs(ctx, sections, check = true).changedFiles).isEmpty()
        assertThat(runDocs(ctx, sections, check = false).changedFiles).isEmpty()
    }

    @Test
    fun markerWithoutGeneratorIsRejected() {
        val root = tmp.newFolder()
        File(root, "A.md").writeText("${Markers.begin("typo")}\n${Markers.end("typo")}\n")
        assertThrows(IllegalArgumentException::class.java) { runDocs(DocsContext(root, false), emptyList(), check = true) }
    }

    @Test
    fun constantsAreEvaluatedStrictly() {
        val src = "const val A: Long = 2L * 1024 * 1024\nconst val B: Int = 1_000\nconst val C = A\nconst val D = foo()\n"
        assertThat(KotlinConsts.read(src, "A")).isEqualTo(2L * 1024 * 1024)
        assertThat(KotlinConsts.read(src, "B")).isEqualTo(1000)
        assertThat(KotlinConsts.read(src, "C")).isEqualTo(2L * 1024 * 1024)
        assertThrows(IllegalStateException::class.java) { KotlinConsts.read(src, "D") }
        assertThrows(IllegalStateException::class.java) { KotlinConsts.read(src, "MISSING") }
        assertThat(KotlinConsts.bytes(209_715_200)).isEqualTo("200 MiB")
        assertThat(KotlinConsts.bytes(2L shl 30)).isEqualTo("2 GiB")
    }

    @Test
    fun theRealRepositoryIsCurrent() {
        // Walk up from the test working directory (tools/readme-detectors) to the repository root.
        var dir: File? = File(System.getProperty("user.dir")).canonicalFile
        while (dir != null && !File(dir, "settings.gradle.kts").isFile) dir = dir.parentFile
        val root = requireNotNull(dir) { "repository root not found" }
        runDocs(DocsContext(root, full = false), ALL_SECTIONS, check = true)
    }
}

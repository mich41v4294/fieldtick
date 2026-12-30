package app.fieldtick.geo

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File

/**
 * Guard: the Earth constants live only in `:core:geo` ([Geo]). A second "metres per degree" or Earth radius in main code
 * means two screens can disagree about the same distance, so this fails on the old literals anywhere in `src/main`.
 *
 * Allow-list (documented exceptions, each a file path suffix):
 *  - none today. Web-Mercator maths uses the WGS84 equatorial radius 6 378 137, which is a different constant and not matched.
 */
class NoDuplicateEarthConstantsTest {
    private val allowed = emptyList<String>()

    private val banned = Regex(
        """\b(111[_.]?320|110[_.]?540|111[_.]?195|6[_]?371[_]?000)\b(?!\d)|\b111\.32\b|\b110\.54\b|\b111\.195\b""",
    )

    private fun repoRoot(): File {
        var d: File? = File(System.getProperty("user.dir")).absoluteFile
        while (d != null && !File(d, "settings.gradle.kts").exists()) d = d.parentFile
        return requireNotNull(d) { "settings.gradle.kts not found above ${System.getProperty("user.dir")}" }
    }

    @Test fun `no duplicate metres-per-degree or radius literals outside core geo`() {
        val root = repoRoot()
        val offenders = root.walkTopDown()
            .onEnter { it.name != "build" && it.name != ".git" && it.name != ".gradle" && it.name != "local-test-data" }
            .filter { it.isFile && it.extension == "kt" }
            .filter { it.invariantSeparatorsPath.contains("/src/main/") }
            .map { it to it.relativeTo(root).invariantSeparatorsPath }
            .filter { (_, rel) -> !rel.startsWith("core/geo/") && allowed.none { rel.endsWith(it) } }
            .flatMap { (f, rel) ->
                f.readLines().mapIndexedNotNull { i, line ->
                    val code = line.substringBefore("//")
                    if (banned.containsMatchIn(code)) "$rel:${i + 1}: ${line.trim()}" else null
                }
            }
            .toList()
        assertThat(offenders).isEmpty()
    }

    @Test fun `the pattern catches the old literals`() {
        for (s in listOf("111_320.0", "110_540.0", "111_195.08", "6_371_000.0", "111320", "111.195")) {
            assertThat(banned.containsMatchIn("val x = $s")).isTrue()
        }
        assertThat(banned.containsMatchIn("val r = 6_371_008.8")).isFalse()
        assertThat(banned.containsMatchIn("val r = 6_378_137.0")).isFalse()
    }
}

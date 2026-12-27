package app.fieldtick.settings.ui

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import org.junit.Test

class PrivacyPolicyTest {
    @Test fun `language picks the matching policy file`() {
        assertThat(privacyAssetName("cs")).isEqualTo("PRIVACY.cs.md")
        assertThat(privacyAssetName("sk")).isEqualTo("PRIVACY.sk.md")
        assertThat(privacyAssetName("en")).isEqualTo("PRIVACY.md")
        assertThat(privacyAssetName("de")).isEqualTo("PRIVACY.md")
    }

    @Test fun `markdown is flattened to plain blocks`() {
        val b = parsePrivacyMarkdown("# T\n\n*Effective* [x](http://a)\n## H\n- **bold** item\n| When | Dest |\n|---|---|\n| a | b |\n")
        assertThat(b.map { it.kind }).containsExactly(
            PrivacyBlockKind.TITLE, PrivacyBlockKind.BODY, PrivacyBlockKind.HEADING, PrivacyBlockKind.BODY, PrivacyBlockKind.BODY,
        ).inOrder()
        assertThat(b[1].text).isEqualTo("Effective x")
        assertThat(b[3].text).isEqualTo("• bold item")
        assertThat(b[4].text).isEqualTo("a\nb")
    }

    @Test fun `all three policies exist, are dated and have the same sections`() {
        val files = listOf("PRIVACY.md", "PRIVACY.cs.md", "PRIVACY.sk.md").map { repoFile(it) }
        val headings = files.map { f -> Files.readAllLines(f).count { it.startsWith("## ") } }
        assertWithMessage("section count per language").that(headings.toSet()).hasSize(1)
        files.forEach { f ->
            val text = Files.readString(f)
            assertWithMessage("$f effective date").that(text).containsMatch("2026-12-26|26\\. 12\\. 2026")
        }
    }

    private fun repoFile(name: String): Path {
        var dir: Path? = Paths.get("").toAbsolutePath()
        repeat(6) {
            val c = dir?.resolve(name)
            if (c != null && Files.exists(c)) return c
            dir = dir?.parent
        }
        throw AssertionError("$name not found")
    }
}

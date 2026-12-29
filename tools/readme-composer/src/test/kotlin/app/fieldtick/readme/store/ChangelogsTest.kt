package app.fieldtick.readme.store

import com.google.common.truth.Truth.assertThat
import java.io.File
import java.nio.file.Files
import org.junit.Test

class ChangelogsTest {
    private fun tree(vararg notes: Pair<String, String>): Pair<File, File> {
        val templates = Files.createTempDirectory("templates").toFile()
        val out = Files.createTempDirectory("fastlane").toFile()
        for (locale in Listing.locales) for ((name, text) in notes) File(templates, "$locale/changelogs/$name").apply { parentFile.mkdirs() }.writeText(text)
        return templates to out
    }

    @Test fun versionCodesFollowTheBuildScript() {
        assertThat(Changelogs.versionCode("0.1.0", 0)).isEqualTo(10000)
        assertThat(Changelogs.versionCode("0.2.0", 0)).isEqualTo(20000)
        assertThat(Changelogs.versionCode("0.2.0", 1)).isEqualTo(20001)
        assertThat(Changelogs.versionCode("1.2.3", 0)).isEqualTo(10_020_030)
    }

    @Test fun generatesPhoneAndWatchFilesAndPassesTheCheck() {
        val (templates, out) = tree("0.2.0.txt" to "New in 0.2.0\n- one\n")
        Changelogs.generate(templates, out)
        for (locale in Listing.locales) {
            assertThat(File(out, "$locale/changelogs/20000.txt").readText()).isEqualTo("New in 0.2.0\n- one\n")
            assertThat(File(out, "$locale/changelogs/20001.txt").isFile).isTrue()
        }
        assertThat(Changelogs.check(templates, out, "0.2.0")).isEmpty()
        assertThat(Changelogs.check(templates, out, "0.1.0")).isEmpty() // notes written ahead of the bump are fine
    }

    @Test fun failsWithoutNotesForTheCurrentVersion() {
        val (templates, out) = tree("0.2.0.txt" to "x\n")
        Changelogs.generate(templates, out)
        assertThat(Changelogs.check(templates, out, "0.3.0").joinToString()).contains("no release notes for 0.3.0")
    }

    @Test fun failsOverFiveHundredCharactersAndWhenStale() {
        val (templates, out) = tree("0.2.0.txt" to "a".repeat(501))
        Changelogs.generate(templates, out)
        assertThat(Changelogs.check(templates, out, "0.2.0").joinToString()).contains("501 characters")
        File(out, "sk/changelogs/20000.txt").writeText("other")
        assertThat(Changelogs.check(templates, out, "0.2.0").joinToString()).contains("is stale")
    }
}

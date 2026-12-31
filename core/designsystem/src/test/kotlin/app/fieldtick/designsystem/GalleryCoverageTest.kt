package app.fieldtick.designsystem

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guard: every public design-system composable component and token object appears in the component gallery
 * (FtGallery*.kt), so a new component cannot ship without a visible entry. This is a source scan (not reflection):
 * Compose compiles composables to static methods whose names and signatures are rewritten (extra Composer and
 * changed parameters, inline-class mangling), which makes reflection brittle; the source is the single truth and the
 * scan needs no Robolectric. Gradle runs unit tests with the module directory as working directory.
 *
 * Components = public `@Composable fun` whose name starts with an upper-case letter (lower-case composables such as
 * `ftToneColors` are helpers, not components; generic type-parameter lists such as `fun <T> FtSegmented` are skipped
 * over) plus every public `object` token holder. A name is "in the gallery" when a gallery file calls or mentions it.
 * Genuinely non-visual or wrapper composables go in [ALLOWED] with a reason.
 */
class GalleryCoverageTest {
    private val mainDir = File("src/main/kotlin/app/fieldtick/designsystem")

    /** Public composables that draw nothing of their own or are the gallery's own frame; each needs a reason. */
    private val ALLOWED = mapOf(
        "FtGallery" to "the gallery itself",
        "FieldTickTheme" to "wrapper every gallery page already runs inside",
        "ProvideGloveMode" to "composition-local provider, no visual output (glove mode is shown by the glove screenshots)",
        "ProvideTickingNow" to "composition-local provider, no visual output",
        "SyncWindowBackground" to "non-visual side effect: paints the activity window background to match the theme",
        "FtTrackedText" to "internal plumbing of the row components (line counting), shown through every row",
    )

    private val composable = Regex("""@Composable\s+(?:@[A-Za-z]+(?:\([^)]*\))?\s+)*(public\s+|internal\s+|private\s+)?fun\s+(?:<[^>]*>\s*)?(?:[A-Za-z0-9_.]+\.)?([A-Za-z0-9_]+)""")
    private val tokenObject = Regex("""^(?:public\s+)?object\s+([A-Za-z][A-Za-z0-9_]*)""", RegexOption.MULTILINE)

    private fun mainSources() = mainDir.listFiles { f -> f.extension == "kt" && !f.name.startsWith("FtGallery") }.orEmpty().sortedBy { it.name }

    private fun gallerySource() = mainDir.listFiles { f -> f.name.startsWith("FtGallery") && f.extension == "kt" }.orEmpty().joinToString("\n") { it.readText() }

    @Test fun everyPublicComponentAndTokenIsInTheGallery() {
        val sources = mainSources()
        assertTrue("source dir not found from ${File(".").absolutePath}", sources.isNotEmpty())
        val gallery = gallerySource()
        val names = sortedSetOf<String>()
        sources.forEach { file ->
            val text = file.readText()
            composable.findAll(text).forEach { m ->
                val visibility = m.groupValues[1].trim()
                val name = m.groupValues[2]
                if (visibility != "private" && visibility != "internal" && name.first().isUpperCase()) names += name
            }
            // `Ft...Tags` objects only hold test-tag constants (no visual output): not tokens.
            tokenObject.findAll(text).forEach { if (!it.groupValues[1].endsWith("Tags")) names += it.groupValues[1] }
        }
        assertTrue("scan found suspiciously few components: $names", names.size > 25)
        val missing = names.filter { it !in ALLOWED && !Regex("""\b$it\b""").containsMatchIn(gallery) }
        assertTrue(
            "Not shown in the component gallery (add an entry to FtGallery*.kt, or allow-list a non-visual helper with a reason): $missing",
            missing.isEmpty(),
        )
    }

    @Test fun allowListHasNoStaleEntries() {
        val all = mainSources().joinToString("\n") { it.readText() } + gallerySource()
        val stale = ALLOWED.keys.filter { !Regex("""fun\s+$it\b""").containsMatchIn(all) }
        assertTrue("allow-list entries that no longer exist: $stale", stale.isEmpty())
    }
}

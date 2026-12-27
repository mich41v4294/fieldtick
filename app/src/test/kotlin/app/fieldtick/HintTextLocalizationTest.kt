package app.fieldtick

import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Test

/**
 * Isotope / chain hint text shown to people must come from string resources (en, cs, sk), never from Kotlin literals.
 * The only allowed English hint text is the machine-facing export note in IsotopeAnalyzer.summary() (CSV notes).
 */
class HintTextLocalizationTest {
    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }

    private val forbidden = listOf(
        "Uranium series", "Thorium series", "Uranium + thorium", "Potassium-rich", "Caesium-137", "No clear source",
        "Low confidence", "Medium confidence", "High confidence", "Not enough data", "likely (", "series likely",
    )

    private fun productionSources(): Sequence<File> = root.walkTopDown()
        .onEnter { it.name !in setOf("build", ".git", "test", "androidTest", "testFixtures", "screenshots") }
        .filter { it.isFile && it.extension == "kt" && "/src/main/" in it.path }

    @Test fun noHintTextIsHardCoded() {
        val offenders = productionSources().flatMap { f ->
            f.readLines().mapIndexedNotNull { i, line ->
                val code = line.substringBefore("//").trim()
                if (code.startsWith("*") || code.startsWith("/*")) return@mapIndexedNotNull null
                if (forbidden.any { "\"" in code && code.contains(it) }) "${f.relativeTo(root)}:${i + 1}: $line" else null
            }
        }.toList()
        assertThat(offenders).isEmpty()
    }

    @Test fun hintStringsExistInEveryLanguage() {
        fun keys(dir: String): Set<String> = File(root, "app/src/main/res/$dir").listFiles { f -> f.name.startsWith("strings") }!!
            .flatMap { Regex("""<string name="((?:rec_hint_|rec_conf_)[a-z_0-9]+)"""").findAll(it.readText()).map { m -> m.groupValues[1] }.toList() }.toSet()
        val en = keys("values")
        assertThat(en).containsAtLeast("rec_hint_uranium", "rec_hint_thorium", "rec_hint_potassium", "rec_conf_high")
        assertThat(keys("values-cs")).containsAtLeastElementsIn(en)
        assertThat(keys("values-sk")).containsAtLeastElementsIn(en)
    }
}

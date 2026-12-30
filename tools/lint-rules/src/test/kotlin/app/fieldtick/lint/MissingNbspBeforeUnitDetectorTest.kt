package app.fieldtick.lint

import com.android.tools.lint.checks.infrastructure.TestFiles.kotlin
import com.android.tools.lint.checks.infrastructure.TestFiles.xml
import com.android.tools.lint.checks.infrastructure.TestLintTask.lint
import org.junit.Test

class MissingNbspBeforeUnitDetectorTest {
    private fun strings(path: String, body: String) = lint()
        .files(xml(path, "<resources>\n$body\n</resources>").indented())
        .issues(MissingNbspBeforeUnitDetector.ISSUE).allowMissingSdk().run()

    private fun code(body: String) = lint()
        .files(kotlin("package test\n$body").indented())
        .issues(MissingNbspBeforeUnitDetector.ISSUE).allowMissingSdk().run()

    // ---- string resources ----------------------------------------------------------------------------------------

    @Test
    fun resourcePlaceholderThenSpaceThenUnit() {
        strings("res/values/strings.xml", """<string name="dose">%1${'$'}s µSv/h</string>""")
            .expectErrorCount(1).expectContains("no-break space")
    }

    @Test
    fun resourceDigitAndPercentInTranslations() {
        strings(
            "res/values-cs/strings.xml",
            """
            <string name="a">Limit 5 km</string>
            <string name="b">Baterie 50 %</string>
            <plurals name="c"><item quantity="other">%d min</item></plurals>
            """.trimIndent(),
        ).expectErrorCount(3)
    }

    @Test
    fun resourceQuickFixUsesEscape() {
        strings("res/values/strings.xml", """<string name="dose">Up to %1${'$'}d cps today</string>""")
            .checkFix(
                null,
                com.android.tools.lint.checks.infrastructure.TestFiles.xml(
                    "res/values/strings.xml",
                    "<resources>\n<string name=\"dose\">Up to %1${'$'}d\\u00A0cps today</string>\n</resources>",
                ),
            )
    }

    @Test
    fun resourceWithNoBreakSpaceOrProseIsFine() {
        strings(
            "res/values/strings.xml",
            """
            <string name="a">%1${'$'}s\u00A0µSv/h</string>
            <string name="b">Reading 5\u00A0km</string>
            <string name="c">RC-110 s vymyšlenými hodnotami</string>
            <string name="d">Wait 5 minutes, then 3 more sessions</string>
            <string name="e">Version 2 and %s are 100 apart</string>
            """.trimIndent(),
        ).expectClean()
    }

    // ---- Kotlin ---------------------------------------------------------------------------------------------------

    @Test
    fun kotlinTemplateWithPlainSpace() {
        code(
            """
            fun label(d: Double) = "${'$'}{d} µSv/h"
            fun distance(m: Int) = "${'$'}m km"
            fun format(d: Double) = "Peak %.1f cpm"
            fun time(n: Int) = "${'$'}{n} min left"
            fun seconds(n: Int) = "${'$'}n s"
            """,
        ).expectErrorCount(5)
    }

    @Test
    fun kotlinConcatenationWithPlainSpace() {
        code(
            """
            fun a(d: Double) = d.toString() + " µSv/h"
            """,
        ).expectErrorCount(1)
    }

    @Test
    fun kotlinWithNoBreakSpaceIsFine() {
        code(
            """
            fun label(d: Double) = "${'$'}{d}\u00A0µSv/h"
            fun distance(m: Int) = "${'$'}m\u00A0km"
            fun a() = "5\u00A0km"
            """,
        ).expectClean()
    }

    @Test
    fun kotlinProseIsFine() {
        code(
            """
            fun a(n: Int) = "${'$'}n minutes ago"
            fun b(name: String) = "${'$'}name has 5 sessions"
            fun c() = "Over 3 seconds"
            fun d(x: Int) = "${'$'}x sessions"
            """,
        ).expectClean()
    }

    @Test
    fun kotlinQuickFixInsertsEscape() {
        code("""fun a(m: Int) = "${'$'}{m} km"""")
            .checkFix(
                null,
                kotlin("package test\nfun a(m: Int) = \"${'$'}{m}\\u00A0km\"").indented(),
            )
    }
}

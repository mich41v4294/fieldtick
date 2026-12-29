package app.fieldtick.lint

import com.android.tools.lint.checks.infrastructure.TestFiles.kotlin
import com.android.tools.lint.checks.infrastructure.TestLintTask.lint
import org.junit.Test

class RunCatchingSuspendDetectorTest {
    private fun check(body: String) = lint().files(
        kotlin(
            """
            package test

            suspend fun load(): Int = 1
            fun parse(s: String): Int = s.length
            fun launch(block: suspend () -> Unit) {}
            interface Source { suspend fun collect(action: (Int) -> Unit) }

            $body
            """,
        ).indented(),
    ).issues(RunCatchingSuspendDetector.ISSUE).allowMissingSdk().run()

    @Test
    fun suspendCallInsideRunCatching() {
        check(
            """
            suspend fun a(): Result<Int> = runCatching { load() }
            """,
        ).expectErrorCount(1).expectContains("CancellationException")
    }

    @Test
    fun suspendMethodAndReceiverForm() {
        check(
            """
            suspend fun a(source: Source) { runCatching { source.collect { } } }
            suspend fun b(x: Int) = x.runCatching { load() + this }
            """,
        ).expectErrorCount(2)
    }

    @Test
    fun suspendCallNestedInNonDetachedLambda() {
        check(
            """
            suspend fun a(): Result<List<Int>> = runCatching { listOf(1).map { load() } }
            """,
        ).expectErrorCount(1)
    }

    @Test
    fun synchronousRunCatchingIsFine() {
        check(
            """
            fun a(): Result<Int> = runCatching { parse("x") }
            """,
        ).expectClean()
    }

    @Test
    fun suspendCallInDetachedLambdaIsFine() {
        check(
            """
            fun a() = runCatching { launch { load() } }
            """,
        ).expectClean()
    }

    @Test
    fun runCatchingOutsideTheBlockIsFine() {
        check(
            """
            suspend fun a(): Int { val r = runCatching { parse("x") }; return load() + r.getOrDefault(0) }
            """,
        ).expectClean()
    }
}

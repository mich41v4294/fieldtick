package app.fieldtick.lint

import com.android.tools.lint.checks.infrastructure.TestFiles.kotlin
import com.android.tools.lint.checks.infrastructure.TestLintTask.lint
import org.junit.Test

class GraphFromComposableDetectorTest {
    private fun check(source: String) = lint()
        .files(Stubs.composable, Stubs.app, kotlin(source).indented())
        .issues(GraphFromComposableDetector.ISSUE).allowMissingSdk().run()

    @Test
    fun graphInComposable() {
        check(
            """
            package test
            import androidx.compose.runtime.Composable
            import app.fieldtick.Context
            import app.fieldtick.app

            @Composable
            fun Screen(context: Context) {
                val state = context.app.graph.state
                val app = context.app
                val again = app.graph
            }
            """,
        ).expectWarningCount(2).expectContains("ViewModel")
    }

    @Test
    fun graphInCallbackInsideComposable() {
        check(
            """
            package test
            import androidx.compose.runtime.Composable
            import app.fieldtick.Context
            import app.fieldtick.app

            fun Button(onClick: () -> Unit) {}

            @Composable
            fun Screen(context: Context) {
                Button(onClick = { context.app.graph.state })
            }
            """,
        ).expectWarningCount(1)
    }

    @Test
    fun graphOutsideComposableIsFine() {
        check(
            """
            package test
            import app.fieldtick.Context
            import app.fieldtick.app

            class Controller(private val context: Context) {
                fun state() = context.app.graph.state
            }
            """,
        ).expectClean()
    }

    @Test
    fun unrelatedGraphPropertyIsFine() {
        check(
            """
            package test
            import androidx.compose.runtime.Composable

            class Chart { val graph: Int = 0 }

            @Composable
            fun Screen(chart: Chart) { chart.graph }
            """,
        ).expectClean()
    }
}

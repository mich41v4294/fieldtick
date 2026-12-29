package app.fieldtick.lint

import com.android.tools.lint.checks.infrastructure.TestFiles.kotlin
import com.android.tools.lint.checks.infrastructure.TestLintTask.lint
import org.junit.Test

class ToastInComposeDetectorTest {
    private fun check(source: String) =
        lint().files(Stubs.composable, Stubs.toast, kotlin(source).indented()).issues(ToastInComposeDetector.ISSUE).allowMissingSdk().run()

    @Test
    fun toastInComposableFunction() {
        check(
            """
            package test
            import android.widget.Toast
            import androidx.compose.runtime.Composable

            @Composable
            fun Screen(context: Any) {
                Toast.makeText(context, "saved", Toast.LENGTH_SHORT).show()
            }
            """,
        ).expectErrorCount(1).expectContains("design-system snackbar")
    }

    @Test
    fun toastInCallbackInsideComposable() {
        check(
            """
            package test
            import android.widget.Toast
            import androidx.compose.runtime.Composable

            fun Button(onClick: () -> Unit) {}

            @Composable
            fun Screen(context: Any) {
                Button(onClick = { Toast.makeText(context, "saved", Toast.LENGTH_SHORT).show() })
            }
            """,
        ).expectErrorCount(1)
    }

    @Test
    fun toastInComposableLambdaOutsideComposableFunction() {
        check(
            """
            package test
            import android.widget.Toast
            import androidx.compose.runtime.Composable

            fun setContent(content: @Composable () -> Unit) {}

            fun onCreate(context: Any) {
                setContent { Toast.makeText(context, "saved", Toast.LENGTH_SHORT).show() }
            }
            """,
        ).expectErrorCount(1)
    }

    @Test
    fun toastInPlainFunctionIsFine() {
        check(
            """
            package test
            import android.widget.Toast

            fun notify(context: Any) {
                Toast.makeText(context, "saved", Toast.LENGTH_SHORT).show()
            }
            """,
        ).expectClean()
    }

    @Test
    fun toastInObjectDeclaredInsideComposableIsFine() {
        check(
            """
            package test
            import android.widget.Toast
            import androidx.compose.runtime.Composable

            @Composable
            fun Screen(context: Any) {
                val receiver = object : Runnable {
                    override fun run() { Toast.makeText(context, "x", Toast.LENGTH_SHORT).show() }
                }
            }
            """,
        ).expectClean()
    }

    @Test
    fun otherMakeTextIsFine() {
        check(
            """
            package test
            import androidx.compose.runtime.Composable

            object Snack { fun makeText(text: String) {} }

            @Composable
            fun Screen() { Snack.makeText("x") }
            """,
        ).expectClean()
    }
}

package app.fieldtick.lint

import com.android.tools.lint.checks.infrastructure.TestFiles.kotlin
import com.android.tools.lint.checks.infrastructure.TestLintTask.lint
import org.junit.Test

class RawMaterialDialogDetectorTest {
    private fun check(source: String) = lint()
        .files(Stubs.composable, Stubs.material3, kotlin(source).indented())
        .issues(RawMaterialDialogDetector.ISSUE).allowMissingSdk().run()

    @Test
    fun rawDialogAndSheetAreFlagged() {
        check(
            """
            package test
            import androidx.compose.material3.AlertDialog
            import androidx.compose.material3.ModalBottomSheet
            import androidx.compose.runtime.Composable

            @Composable
            fun Screen() {
                AlertDialog(onDismissRequest = {}, confirmButton = {})
                ModalBottomSheet(onDismissRequest = {}) {}
            }
            """,
        ).expectWarningCount(2).expectContains("FtAlertDialog")
    }

    @Test
    fun ownWrapperWithTheSameNameIsFine() {
        check(
            """
            package test
            import androidx.compose.runtime.Composable

            @Composable
            fun AlertDialog(title: String) {}

            @Composable
            fun Screen() { AlertDialog("x") }
            """,
        ).expectClean()
    }

    @Test
    fun otherMaterialComponentsAreFine() {
        check(
            """
            package test
            import androidx.compose.runtime.Composable

            @Composable
            fun Button(onClick: () -> Unit) {}

            @Composable
            fun Screen() { Button {} }
            """,
        ).expectClean()
    }
}

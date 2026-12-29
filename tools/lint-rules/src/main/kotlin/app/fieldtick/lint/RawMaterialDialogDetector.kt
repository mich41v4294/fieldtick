package app.fieldtick.lint

import com.android.tools.lint.detector.api.Category
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Implementation
import com.android.tools.lint.detector.api.Issue
import com.android.tools.lint.detector.api.JavaContext
import com.android.tools.lint.detector.api.Scope
import com.android.tools.lint.detector.api.Severity
import com.intellij.psi.PsiMethod
import org.jetbrains.uast.UCallExpression

/** Material 3 `AlertDialog` / `ModalBottomSheet` called directly outside `:core:designsystem`. */
class RawMaterialDialogDetector : Detector(), Detector.UastScanner {
    // The calls match by source name; the resolved JVM name is mangled for inline-class parameters (`AlertDialog-Oix01E0`).
    override fun getApplicableMethodNames(): List<String> = listOf("AlertDialog", "ModalBottomSheet")

    override fun visitMethodCall(context: JavaContext, node: UCallExpression, method: PsiMethod) {
        val owner = method.containingClass?.qualifiedName ?: return
        // Top-level Kotlin functions live in file facade classes such as androidx.compose.material3.AndroidAlertDialog_androidKt.
        if (!owner.startsWith("androidx.compose.material3.")) return
        // The design system itself wraps these components.
        if (context.project.dir.path.replace('\\', '/').endsWith("core/designsystem")) return
        context.report(
            ISSUE, node, context.getLocation(node),
            "Raw Material `${method.name.substringBefore('-')}`: use the `core/designsystem` wrapper (`FtAlertDialog` / `FtModalSheet`) once it exists",
        )
    }

    companion object {
        val ISSUE: Issue = Issue.create(
            id = "RawMaterialDialog",
            briefDescription = "Raw Material dialog or bottom sheet",
            explanation = """
                Dialogs and bottom sheets are built once in `core/designsystem` so that shapes, buttons, insets and \
                accessibility behave the same on every screen (docs/design/UI_STYLE_GUIDE.md). Calling Material 3 \
                `AlertDialog` or `ModalBottomSheet` directly from feature or app code duplicates that.

                Planned: `FtAlertDialog` and `FtModalSheet` in `core/designsystem` (not there yet). Until then the existing \
                call sites are in the lint baselines and this check only reports new ones, as a warning. Once the wrappers \
                exist, migrate screens opportunistically and shrink the baselines (docs/LINT_RULES.md).
            """,
            category = Category.CORRECTNESS,
            priority = 4,
            severity = Severity.WARNING,
            implementation = Implementation(RawMaterialDialogDetector::class.java, Scope.JAVA_FILE_SCOPE),
        )
    }
}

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

/** `Toast.makeText` in Compose UI: transient feedback goes through the design-system snackbar host. */
class ToastInComposeDetector : Detector(), Detector.UastScanner {
    override fun getApplicableMethodNames(): List<String> = listOf("makeText")

    override fun visitMethodCall(context: JavaContext, node: UCallExpression, method: PsiMethod) {
        if (!context.evaluator.isMemberInClass(method, "android.widget.Toast")) return
        if (!node.isInsideComposable(context)) return
        context.report(ISSUE, node, context.getLocation(node), "`Toast.makeText` in Compose UI: show the message with the design-system snackbar host instead")
    }

    companion object {
        val ISSUE: Issue = Issue.create(
            id = "ToastInCompose",
            briefDescription = "Toast in Compose UI",
            explanation = """
                Transient confirmations in Compose screens are snackbars (`FtScreenScaffold` / `FtSnackbarHost`, \
                docs/design/UI_STYLE_GUIDE.md), not toasts: a toast ignores the screen's insets and theme, cannot carry an \
                action and is not announced consistently. Send the message from the ViewModel and show it with the snackbar \
                host. Services, widgets and plain Activities (no Compose) may keep `Toast`.
            """,
            category = Category.CORRECTNESS,
            priority = 6,
            severity = Severity.ERROR,
            implementation = Implementation(ToastInComposeDetector::class.java, Scope.JAVA_FILE_SCOPE),
        )
    }
}

package app.fieldtick.lint

import com.android.tools.lint.detector.api.Category
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Implementation
import com.android.tools.lint.detector.api.Issue
import com.android.tools.lint.detector.api.JavaContext
import com.android.tools.lint.detector.api.Scope
import com.android.tools.lint.detector.api.Severity
import com.intellij.psi.PsiMethod
import org.jetbrains.uast.UElement
import org.jetbrains.uast.USimpleNameReferenceExpression
import java.util.EnumSet

/** `context.app.graph` (the service locator of the app module) read from a composable. */
class GraphFromComposableDetector : Detector(), Detector.UastScanner {
    override fun getApplicableUastTypes(): List<Class<out UElement>> = listOf(USimpleNameReferenceExpression::class.java)

    override fun createUastHandler(context: JavaContext) = object : com.android.tools.lint.client.api.UElementHandler() {
        override fun visitSimpleNameReferenceExpression(node: USimpleNameReferenceExpression) {
            if (node.identifier != "graph") return
            val target = node.resolve() as? PsiMethod ?: return
            if (target.name != "getGraph" || target.containingClass?.qualifiedName != APP_CLASS) return
            if (!node.isInsideComposable(context)) return
            context.report(
                ISSUE, node, context.getLocation(node),
                "Composable reads `app.graph`: take what the screen needs from its ViewModel or a port interface instead",
            )
        }
    }

    companion object {
        private const val APP_CLASS = "app.fieldtick.FieldTickApp"

        val ISSUE: Issue = Issue.create(
            id = "GraphFromComposable",
            briefDescription = "UI reaches into the app graph",
            explanation = """
                `context.app.graph` is the app module's service locator. A composable that reads it is wired to the whole \
                application, cannot be previewed or screenshot-tested with fakes, and hides its dependencies. Give the \
                screen a ViewModel (or a small port interface from the feature module) and build it in the route.
            """,
            category = Category.CORRECTNESS,
            priority = 4,
            severity = Severity.WARNING,
            implementation = Implementation(GraphFromComposableDetector::class.java, EnumSet.of(Scope.JAVA_FILE)),
        )
    }
}

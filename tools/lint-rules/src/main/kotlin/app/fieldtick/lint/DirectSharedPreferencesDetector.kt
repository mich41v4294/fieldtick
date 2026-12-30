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

/** `Context.getSharedPreferences` outside `:core:prefs`: preference files are opened through `KeyValueStore` and `PrefsFiles`. */
class DirectSharedPreferencesDetector : Detector(), Detector.UastScanner {
    override fun getApplicableMethodNames(): List<String> = listOf("getSharedPreferences")

    override fun visitMethodCall(context: JavaContext, node: UCallExpression, method: PsiMethod) {
        val owner = method.containingClass ?: return
        if (!context.evaluator.extendsClass(owner, "android.content.Context", false)) return
        if (context.file.invariantSeparatorsPath.contains("/core/prefs/")) return
        context.report(
            ISSUE, node, context.getLocation(node),
            "`getSharedPreferences` outside `:core:prefs`: open the file with `SharedPreferencesKeyValueStore.open(context, PrefsFiles.X)` (register the name in `PrefsFiles`)",
        )
    }

    companion object {
        val ISSUE: Issue = Issue.create(
            id = "DirectSharedPreferences",
            briefDescription = "SharedPreferences opened directly",
            explanation = """
                Preference files are opened through `KeyValueStore` (`SharedPreferencesKeyValueStore.open(context, PrefsFiles.X)`, \
                module `:core:prefs`): the file names live in one registry, the call sites are typed and unit tests use the \
                in-memory fake instead of Robolectric and real files. Only `:core:prefs` itself may call \
                `Context.getSharedPreferences`.
            """,
            category = Category.CORRECTNESS,
            priority = 5,
            severity = Severity.ERROR,
            implementation = Implementation(DirectSharedPreferencesDetector::class.java, Scope.JAVA_FILE_SCOPE),
        )
    }
}

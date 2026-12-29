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
import org.jetbrains.uast.ULambdaExpression
import org.jetbrains.uast.visitor.AbstractUastVisitor

/**
 * `runCatching { ... }` whose block calls a suspend function (`delay`, `withContext`, `Flow.collect`, `first()`, ...).
 * `runCatching` also catches `CancellationException`, so a cancelled coroutine would carry on with its fallback.
 */
class RunCatchingSuspendDetector : Detector(), Detector.UastScanner {
    override fun getApplicableMethodNames(): List<String> = listOf("runCatching")

    override fun visitMethodCall(context: JavaContext, node: UCallExpression, method: PsiMethod) {
        if (method.containingClass?.qualifiedName != "kotlin.ResultKt") return
        val block = node.valueArguments.lastOrNull() as? ULambdaExpression ?: return
        var suspendCall: String? = null
        block.body.accept(object : AbstractUastVisitor() {
            override fun visitCallExpression(node: UCallExpression): Boolean {
                if (suspendCall == null && node.resolve()?.isSuspend() == true) suspendCall = node.methodName ?: "?"
                return false
            }

            override fun visitLambdaExpression(node: ULambdaExpression): Boolean {
                // Work launched or built inside the block runs in its own coroutine: its cancellation is not ours.
                val owner = (node.uastParent as? UCallExpression)?.methodName
                return owner in DETACHED_BUILDERS
            }
        })
        val name = suspendCall ?: return
        context.report(
            ISSUE, node, context.getLocation(node),
            "`runCatching` around suspend call `$name` also swallows `CancellationException`: rethrow it (`catch (e: CancellationException) { throw e }`) " +
                "or use `runCatchingCancellable` once it exists",
        )
    }

    private fun PsiMethod.isSuspend(): Boolean =
        parameterList.parameters.lastOrNull()?.type?.canonicalText?.startsWith("kotlin.coroutines.Continuation") == true

    companion object {
        private val DETACHED_BUILDERS = setOf("launch", "async", "runBlocking", "flow", "channelFlow", "callbackFlow", "produce", "thread")

        val ISSUE: Issue = Issue.create(
            id = "RunCatchingSuspend",
            briefDescription = "runCatching around suspending code swallows cancellation",
            explanation = """
                `runCatching` catches every `Throwable`, including `CancellationException`. Around a suspend call (or a Flow \
                `collect`) a cancelled coroutine therefore runs its failure branch and keeps going, which breaks structured \
                concurrency (a collector that should end silently continues, a screen's scope stays busy).

                Rethrow the cancellation: `runCatching { ... }.onFailure { if (it is CancellationException) throw it }`, or \
                wrap with a `try`/`catch (e: CancellationException) { throw e }` first. A shared `runCatchingCancellable` \
                helper is planned in `core/model`; this message will point to it once it exists. Synchronous `runCatching { parse() }` is fine.
            """,
            category = Category.CORRECTNESS,
            priority = 7,
            severity = Severity.ERROR,
            implementation = Implementation(RunCatchingSuspendDetector::class.java, Scope.JAVA_FILE_SCOPE),
        )
    }
}

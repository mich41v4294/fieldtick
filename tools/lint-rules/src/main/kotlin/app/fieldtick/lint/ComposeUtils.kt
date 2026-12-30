package app.fieldtick.lint

import com.android.tools.lint.detector.api.JavaContext
import org.jetbrains.uast.UCallExpression
import org.jetbrains.uast.UClass
import org.jetbrains.uast.UElement
import org.jetbrains.uast.ULambdaExpression
import org.jetbrains.uast.UMethod
import org.jetbrains.uast.UNamedExpression
import org.jetbrains.uast.getParentOfType

internal const val COMPOSABLE_FQN = "androidx.compose.runtime.Composable"

/**
 * True when [this] sits lexically inside a `@Composable` function or a composable lambda (a lambda handed to a
 * `@Composable` parameter, a parameter called `content`, or `setContent { }`). Callbacks written inside a composable
 * (`onClick = { ... }`) count: they are UI code too. A nested class or object ends the search.
 *
 * The Kotlin type annotation `content: @Composable () -> Unit` is not visible in the light classes of compiled
 * libraries, hence the name based fallback.
 */
internal fun UElement.isInsideComposable(context: JavaContext): Boolean {
    var current: UElement? = uastParent
    while (current != null) {
        when (current) {
            is UMethod -> return current.hasAnnotation(COMPOSABLE_FQN)
            is UClass -> return false
            is ULambdaExpression -> if (current.isComposableLambda(context)) return true
        }
        current = current.uastParent
    }
    return false
}

private fun ULambdaExpression.isComposableLambda(context: JavaContext): Boolean {
    val argument: UElement = if (uastParent is UNamedExpression) uastParent!! else this
    val call = argument.getParentOfType<UCallExpression>(strict = true)
        ?.takeIf { call -> call.valueArguments.any { it === this || it === argument || (argument is UNamedExpression && it === argument.expression) } }
        ?: return false
    val method = call.resolve() ?: return false
    if (method.name == "setContent") return true
    val parameter = context.evaluator.computeArgumentMapping(call, method)[this] ?: return false
    return parameter.name == "content" ||
        parameter.hasAnnotation(COMPOSABLE_FQN) ||
        parameter.type.annotations.any { it.qualifiedName == COMPOSABLE_FQN }
}

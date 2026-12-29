package app.fieldtick.lint

import com.android.SdkConstants.TAG_ITEM
import com.android.SdkConstants.TAG_STRING
import com.android.resources.ResourceFolderType
import com.android.tools.lint.client.api.UElementHandler
import com.android.tools.lint.detector.api.Category
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Implementation
import com.android.tools.lint.detector.api.Issue
import com.android.tools.lint.detector.api.JavaContext
import com.android.tools.lint.detector.api.LintFix
import com.android.tools.lint.detector.api.Scope
import com.android.tools.lint.detector.api.Severity
import com.android.tools.lint.detector.api.XmlContext
import com.android.tools.lint.detector.api.XmlScanner
import org.jetbrains.uast.UBinaryExpression
import org.jetbrains.uast.UElement
import org.jetbrains.uast.UExpression
import org.jetbrains.uast.ULiteralExpression
import org.jetbrains.uast.UPolyadicExpression
import org.jetbrains.uast.expressions.UInjectionHost
import org.w3c.dom.Element
import java.util.EnumSet

/**
 * A number (or a placeholder that stands for one) followed by an ordinary space and a unit. AGENTS.md: between a
 * number and its unit use a no-break space (`\u00A0`), so the unit never wraps onto the next line alone.
 *
 * Covers string resources (`values*`) and Kotlin/Java string literals and templates in app code.
 */
class MissingNbspBeforeUnitDetector : Detector(), XmlScanner, Detector.UastScanner {
    // ---- string resources --------------------------------------------------------------------------------------
    override fun appliesTo(folderType: ResourceFolderType): Boolean = folderType == ResourceFolderType.VALUES

    override fun getApplicableElements(): Collection<String> = listOf(TAG_STRING, TAG_ITEM)

    override fun visitElement(context: XmlContext, element: Element) {
        val text = buildString {
            var child = element.firstChild
            while (child != null) {
                if (child.nodeType == org.w3c.dom.Node.TEXT_NODE || child.nodeType == org.w3c.dom.Node.CDATA_SECTION_NODE) append(child.nodeValue)
                child = child.nextSibling
            }
        }
        val hit = UnitSpacing.find(text) ?: return
        context.report(ISSUE, element, context.getLocation(element), message(hit), nbspFix())
    }

    // ---- Kotlin / Java -----------------------------------------------------------------------------------------
    override fun getApplicableUastTypes(): List<Class<out UElement>> =
        listOf(ULiteralExpression::class.java, UPolyadicExpression::class.java, UBinaryExpression::class.java)

    override fun createUastHandler(context: JavaContext): UElementHandler = object : UElementHandler() {
        override fun visitLiteralExpression(node: ULiteralExpression) {
            val parent = node.uastParent
            if (parent is UPolyadicExpression || parent is UBinaryExpression) return // reported through the parent
            val text = node.value as? String ?: return
            check(context, node, text)
        }

        override fun visitPolyadicExpression(node: UPolyadicExpression) = checkOperands(node)

        override fun visitBinaryExpression(node: UBinaryExpression) = checkOperands(node)

        private fun checkOperands(node: UPolyadicExpression) {
            val own = textOf(node)
            if (node.operands.size == 1 || node is UInjectionHost) {
                check(context, node, own)
                return
            }
            // A concatenation (`a + " km"`): report only a unit that is split from its number across operands;
            // a literal or template that is wrong on its own is reported from its own node.
            if (node.operands.any { it is ULiteralExpression || it is UInjectionHost }) {
                if (node.operands.any { (it is ULiteralExpression || it is UInjectionHost) && UnitSpacing.find(textOf(it)) != null }) return
            }
            check(context, node, own)
        }
    }

    /** The text an operand contributes: literals as they are, a template as its parts, everything else as a placeholder. */
    private fun textOf(e: UExpression): String = when {
        e is ULiteralExpression -> e.value as? String ?: UnitSpacing.PLACEHOLDER.toString()
        e is UInjectionHost && e is UPolyadicExpression -> e.operands.joinToString("") { textOf(it) }
        e is UPolyadicExpression && e !is UInjectionHost -> e.operands.joinToString("") { textOf(it) }
        else -> UnitSpacing.PLACEHOLDER.toString()
    }

    private fun check(context: JavaContext, node: UElement, text: String) {
        val hit = UnitSpacing.find(text) ?: return
        context.report(ISSUE, node, context.getLocation(node), message(hit), nbspFix())
    }

    private fun message(hit: String) =
        "Use a no-break space (`\\u00A0`) between the number and its unit: \"${hit.replace(UnitSpacing.PLACEHOLDER, '…')}\""

    private fun nbspFix(): LintFix =
        LintFix.create().name("Use a no-break space").replace().pattern(UnitSpacing.FIX_PATTERN).with("\\u00A0").autoFix().build()

    companion object {
        val ISSUE: Issue = Issue.create(
            id = "MissingNbspBeforeUnit",
            briefDescription = "Ordinary space between a number and its unit",
            explanation = """
                Display text puts a no-break space (U+00A0, written `\u00A0`) between a number and its unit ("0.12\u00A0µSv/h", \
                "5\u00A0km", "50\u00A0%"), so a line break never leaves the unit alone on the next line (AGENTS.md, "Strings and formatting"). \
                An ordinary space is reported in string resources of every language and in Kotlin string literals and \
                templates. Prefer the shared formatters (`DoseFormat` and friends) over writing units by hand.

                `I18nResourcesTest` checks the string resources in CI as well; this check adds the editor warning, the quick fix \
                and the Kotlin side. Single-letter units (s, m, h) are only recognised after a numeric placeholder, because in \
                Czech and Slovak "s" is also a preposition.
            """,
            category = Category.TYPOGRAPHY,
            priority = 5,
            severity = Severity.ERROR,
            implementation = Implementation(
                MissingNbspBeforeUnitDetector::class.java,
                EnumSet.of(Scope.RESOURCE_FILE, Scope.JAVA_FILE),
                EnumSet.of(Scope.RESOURCE_FILE),
                EnumSet.of(Scope.JAVA_FILE),
            ),
        )
    }
}

internal object UnitSpacing {
    /** Stands for a non-literal operand of a Kotlin string template. */
    const val PLACEHOLDER = '§'

    private const val MULTI_UNITS =
        "µSv/h|µSv|μSv/h|μSv|mSv/h|mSv|nSv/h|nSv|µR/h|μR/h|Sv/h|Sv|cps|cpm|keV|MeV|°C|dBm|dB|ms|min|km|MB|kB|GB|Hz|%%|%"
    private const val FORMAT = "%(?:\\d+\\$)?[-#+0,(]*\\d*(?:\\.\\d+)?"
    private const val NOT_A_WORD = "(?![\\p{L}\\d/])"

    private val MULTI = Regex("(?:\\d|$PLACEHOLDER|${FORMAT}[dfs]) ((?:$MULTI_UNITS)$NOT_A_WORD)")
    private val SINGLE = Regex("(?:${FORMAT}[df]|$PLACEHOLDER) ([smh](?![\\p{L}/]))")

    /** The offending text (number, space, unit), or null. */
    fun find(text: String): String? {
        if (' ' !in text) return null
        return (MULTI.find(text) ?: SINGLE.find(text))?.value
    }

    /** Matches the ordinary space itself in source text (capture group 1 is what a quick fix replaces). */
    const val FIX_PATTERN = "(?<=[\\p{L}\\d}\"])( )(?=(?:$MULTI_UNITS)$NOT_A_WORD|[smh](?![\\p{L}/]))"
}

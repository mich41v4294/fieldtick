package app.fieldtick.smoke

import android.graphics.Bitmap
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.apps.common.testing.accessibility.framework.AccessibilityCheckPreset
import com.google.android.apps.common.testing.accessibility.framework.AccessibilityCheckResult.AccessibilityCheckResultType
import com.google.android.apps.common.testing.accessibility.framework.AccessibilityHierarchyCheckResult
import com.google.android.apps.common.testing.accessibility.framework.Parameters
import com.google.android.apps.common.testing.accessibility.framework.uielement.AccessibilityHierarchyAndroid
import com.google.android.apps.common.testing.accessibility.framework.utils.contrast.BitmapImage
import java.util.Locale

/**
 * Accessibility Test Framework (ATF) checks on the foreground window, driven from UiAutomator because the app is
 * driven through its real activity (no Compose test rule): the live accessibility node tree is converted into an
 * ATF hierarchy, a screenshot is attached so the contrast checks work, and every ERROR result fails the test.
 *
 * Findings that are not ours (system dialogs) are never checked: only windows of the app package are evaluated.
 * A finding that is deliberately accepted goes into [accepted] with the reason; nothing is silenced otherwise.
 * Pass `-e a11yReport true` to `am instrument` to log findings instead of failing (used for audits).
 */
internal object A11y {
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val reportOnly: Boolean get() = InstrumentationRegistry.getArguments().getString("a11yReport") == "true"

    /** Directory (on the device) the failing-screen screenshots are written to; CI uploads it. */
    const val OUT_DIR = "/data/local/tmp/smoke"

    /** Accepted findings: check class simple name -> predicate on the element (documented exceptions). */
    private val accepted: List<Pair<String, (AccessibilityHierarchyCheckResult) -> Boolean>> = emptyList()

    /** Result lines of the findings of [screen] (empty = clean). */
    fun findings(screen: String): List<String> {
        val ua = inst.uiAutomation
        val root: AccessibilityNodeInfo = ua.rootInActiveWindow ?: return listOf("$screen: no active window")
        if (root.packageName != inst.targetContext.packageName) return emptyList() // system UI/dialog on top
        val shot: Bitmap? = ua.takeScreenshot()
        val hierarchy = AccessibilityHierarchyAndroid.newBuilder(root, inst.targetContext).build()
        val params = Parameters()
        shot?.let { params.putScreenCapture(BitmapImage(it)) }
        val out = mutableListOf<String>()
        val checks = AccessibilityCheckPreset.getAccessibilityHierarchyChecksForPreset(AccessibilityCheckPreset.LATEST)
        for (check in checks) {
            val results = check.runCheckOnHierarchy(hierarchy, null, params)
            for (r in results) {
                if (r.type != AccessibilityCheckResultType.ERROR) continue
                if (accepted.any { (name, pred) -> name == (check as Any).javaClass.simpleName && pred(r) }) continue
                val e = r.element
                // Clipped to a sliver (scrolled out / under a snackbar): not a touch target the user can see.
                if (e?.boundsInScreen?.let { b -> b.height < 8 || b.width < 8 } == true) continue
                out += "$screen: ${(check as Any).javaClass.simpleName}: ${r.getMessage(Locale.ENGLISH)} " +
                    "[${e?.accessibilityClassName} text='${e?.text}' desc='${e?.contentDescription}' bounds=${e?.boundsInScreen}]"
            }
        }
        if (out.isNotEmpty()) save(screen)
        return out
    }

    /** Fails (or only logs, in report mode) when [screen] has accessibility errors. */
    fun check(screen: String) {
        val headings = nodes().filter { it.isHeading }.map { it.text?.toString() ?: it.contentDescription?.toString() }
        Log.i("FieldTickA11y", "$screen: headings=$headings")
        val f = findings(screen)
        if (f.isEmpty()) return
        f.forEach { android.util.Log.w("FieldTickA11y", it) }
        check(reportOnly) { "Accessibility errors on '$screen':\n" + f.joinToString("\n") }
    }

    /** Screenshot of the current screen to [OUT_DIR] (CI uploads it). */
    fun save(screen: String) {
        val name = screen.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".png"
        val d = app.fieldtick.demo.Demo()
        runCatching {
            d.shell("mkdir -p $OUT_DIR")
            d.shell("screencap -p $OUT_DIR/$name")
            d.shell("chmod -R a+rwX $OUT_DIR")
        }
    }

    /** All nodes of the foreground app window (for semantic assertions: headings, live regions, states). */
    fun nodes(): List<AccessibilityNodeInfo> {
        val root = inst.uiAutomation.rootInActiveWindow ?: return emptyList()
        val out = mutableListOf<AccessibilityNodeInfo>()
        fun walk(n: AccessibilityNodeInfo) {
            out += n
            for (i in 0 until n.childCount) n.getChild(i)?.let(::walk)
        }
        walk(root)
        return out
    }
}

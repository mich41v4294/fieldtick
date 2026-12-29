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
import com.google.android.apps.common.testing.accessibility.framework.uielement.ViewHierarchyElement
import com.google.android.apps.common.testing.accessibility.framework.utils.contrast.BitmapImage
import java.util.Locale
import kotlin.math.abs

/**
 * Accessibility Test Framework (ATF) checks on the foreground window, driven from UiAutomator because the app is
 * driven through its real activity (no Compose test rule): the live accessibility node tree is converted into an
 * ATF hierarchy, a screenshot is attached so the contrast checks work, and every ERROR result fails the test.
 *
 * Findings that are not ours (system dialogs) are never checked: only windows of the app package are evaluated.
 * A finding that is deliberately accepted goes into [accepted] with the reason. Apart from nodes that scrolling has partly
 * hidden (a sliver at the list edge, or partly under a floating overlay: see [findings]), nothing is silenced otherwise.
 * Pass `-e a11yReport true` to `am instrument` to log findings instead of failing (used for audits).
 */
internal object A11y {
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val reportOnly: Boolean get() = InstrumentationRegistry.getArguments().getString("a11yReport") == "true"

    /** Directory (on the device) the failing-screen screenshots are written to; CI uploads it. */
    const val OUT_DIR = "/data/local/tmp/smoke"

    /** Accepted findings: check class simple name -> predicate on the element (documented exceptions). */
    private val accepted: List<Pair<String, (AccessibilityHierarchyCheckResult) -> Boolean>> = emptyList()

    /**
     * Drops UiAutomation's accessibility node cache, so the next lookup reads the live tree. Compose does not always send
     * the events that invalidate cached nodes when a list scrolls or a row appears, so cached rows can be missing or still
     * marked "not visible to user". Needs API 34; older devices keep the cache.
     */
    fun dropCache() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) inst.uiAutomation.clearCache()
    }

    /** Result lines of the findings of [screen] (empty = clean). */
    fun findings(screen: String): List<String> {
        dropCache()
        val ua = inst.uiAutomation
        // "No active window" is transient while the activity is being recreated (the system reconfigured, e.g. right after
        // the first launch): wait for the app's window to be stable again and look once more. Only this one case is
        // re-tried; a screen with real findings is never re-run.
        val root: AccessibilityNodeInfo = ua.rootInActiveWindow
            ?: run {
                app.fieldtick.demo.Demo().awaitStableAppWindow()
                dropCache()
                ua.rootInActiveWindow
            }
            ?: return listOf("$screen: no active window")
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
                // Scrolled partly under a floating overlay: only the uncovered part is measured, the real target is full size.
                if (e != null && (check as Any).javaClass.simpleName == "TouchTargetSizeCheck" && underFloatingOverlay(e)) continue
                out += "$screen: ${(check as Any).javaClass.simpleName}: ${r.getMessage(Locale.ENGLISH)} " +
                    "[${e?.accessibilityClassName} text='${e?.text}' desc='${e?.contentDescription}' bounds=${e?.boundsInScreen}]"
            }
        }
        if (out.isNotEmpty()) save(screen)
        return out
    }

    /**
     * True when [e] is in a scrolling list and its top or bottom edge is exactly an edge of a node outside that list that
     * overlaps it sideways: the list has scrolled it partly under a floating overlay (the Live toolbar, the docked
     * quick-capture card). Compose reports only the uncovered part of a covered node, so ATF measures a sliver as the touch
     * target; the user scrolls the list to reach the full-size target. Ignored for the touch-target check only.
     */
    private fun underFloatingOverlay(e: ViewHierarchyElement): Boolean {
        var list = e.parentView
        while (list != null && list.isScrollable != true) list = list.parentView
        if (list == null) return false
        fun under(v: ViewHierarchyElement, ancestor: ViewHierarchyElement): Boolean {
            var p: ViewHierarchyElement? = v
            while (p != null) {
                if (p === ancestor) return true
                p = p.parentView
            }
            return false
        }
        val b = e.boundsInScreen
        return e.window.allViews.any { o ->
            if (under(o, list) || under(list, o)) return@any false
            val ob = o.boundsInScreen
            val overlapsSideways = ob.left < b.right && ob.right > b.left
            val coversTop = abs(ob.bottom - b.top) <= 1 && ob.top < b.top
            val coversBottom = abs(ob.top - b.bottom) <= 1 && ob.bottom > b.bottom
            overlapsSideways && (coversTop || coversBottom)
        }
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
        dropCache()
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

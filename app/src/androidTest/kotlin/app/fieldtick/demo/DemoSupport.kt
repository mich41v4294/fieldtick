package app.fieldtick.demo

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.util.regex.Pattern

/**
 * Shared plumbing of the foreground-service demo videos: paced UiAutomator steps, on-screen captions (toasts, so
 * they are recorded by screenrecord) and string lookups by resource name (locale aware, no R class needed).
 */
internal class Demo {
    val inst = InstrumentationRegistry.getInstrumentation()
    val ctx: Context = inst.targetContext
    val device: UiDevice = UiDevice.getInstance(inst)
    private val main = Handler(Looper.getMainLooper())
    private var toast: Toast? = null

    /** String resource of the app under test by name, so labels follow the device language. */
    fun str(name: String): String {
        val id = ctx.resources.getIdentifier(name, "string", ctx.packageName)
        check(id != 0) { "string resource $name not found" }
        return ctx.getString(id)
    }

    fun pause(ms: Long) = SystemClock.sleep(ms)

    /** Shows [text] as a caption for [holdMs] (a reviewer can follow the story without audio). */
    fun caption(text: String, holdMs: Long = 3_000) {
        Log.i(TAG, "caption: $text")
        main.post {
            toast?.cancel()
            toast = Toast.makeText(ctx, text, Toast.LENGTH_LONG).also { it.show() }
        }
        pause(holdMs)
    }

    fun shell(cmd: String): String {
        val pfd = inst.uiAutomation.executeShellCommand(cmd)
        return java.io.FileInputStream(pfd.fileDescriptor).use { it.readBytes().decodeToString() }.also { pfd.close() }
    }

    fun launchApp() {
        val intent = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)!!
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        ctx.startActivity(intent)
        awaitStableAppWindow()
        dismissAnrDialog()
        device.waitForIdle()
    }

    /**
     * Waits until the app's window exists and has been present without a gap for [settleMs] (max [timeoutMs]). The system
     * may reconfigure right after the first launch (keyboard layouts, package updates of the emulator image) and
     * destroy and recreate the activity; during that gap UiAutomation has no active window. Waiting for a continuous
     * presence, not just the first appearance, lets such a relaunch finish before the test interacts with the app.
     * Returns false when no stable window showed up (the caller's own checks then fail with a clear message).
     */
    fun awaitStableAppWindow(timeoutMs: Long = 30_000, settleMs: Long = 1_500): Boolean {
        val sel = By.pkg(ctx.packageName).depth(0)
        val end = SystemClock.uptimeMillis() + timeoutMs
        var presentSince = -1L
        while (SystemClock.uptimeMillis() < end) {
            if (device.hasObject(sel)) {
                val now = SystemClock.uptimeMillis()
                if (presentSince < 0) presentSince = now
                if (now - presentSince >= settleMs) return true
            } else {
                presentSince = -1L
                dismissAnrDialog()
            }
            SystemClock.sleep(250)
        }
        Log.w(TAG, "no stable window of ${ctx.packageName} within $timeoutMs ms")
        return false
    }

    /**
     * Waits for [sel] in slices; between slices a system "isn't responding" dialog (a slow CI emulator makes
     * System UI or Google apps ANR, and the dialog then hides the app from UiAutomator) is answered with "Wait".
     */
    fun find(sel: BySelector, timeoutMs: Long = 8_000): UiObject2? {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (true) {
            val left = end - SystemClock.uptimeMillis()
            if (left <= 0) return null
            device.wait(Until.findObject(sel), minOf(left, 2_000))?.let { return it }
            dismissAnrDialog()
        }
    }

    /** Presses "Wait" on an ANR dialog (resource id android:id/aerr_wait, or the visible "Wait" label). */
    fun dismissAnrDialog(): Boolean {
        val wait = device.findObject(By.res("android", "aerr_wait"))
            ?: device.findObject(By.pkg("android").text(Pattern.compile("(?i)Wait")))
        if (wait == null) return false
        Log.w(TAG, "dismissing an ANR dialog")
        wait.click()
        device.waitForIdle()
        return true
    }

    fun text(label: String): BySelector = By.text(label)

    fun anyOf(vararg labels: String): BySelector =
        By.text(Pattern.compile(labels.joinToString("|") { "(?i)" + Pattern.quote(it) }))

    /** Taps the first object matching [sel]; returns false (and logs) when it never shows up. */
    fun tap(sel: BySelector, timeoutMs: Long = 8_000): Boolean {
        // Compose may recompose the node between find() and click() (StaleObjectException): find it again and retry.
        repeat(STALE_RETRIES) { attempt ->
            val o = find(sel, timeoutMs)
            if (o == null) {
                Log.w(TAG, "not found: $sel")
                return false
            }
            try {
                o.click()
                device.waitForIdle()
                return true
            } catch (e: StaleObjectException) {
                Log.w(TAG, "stale on click (attempt ${attempt + 1}): $sel", e)
                device.waitForIdle()
            }
        }
        return false
    }

    fun tapRes(name: String, timeoutMs: Long = 8_000): Boolean = tap(text(str(name)), timeoutMs)

    fun tapRequired(sel: BySelector, what: String, timeoutMs: Long = 12_000) {
        check(tap(sel, timeoutMs)) { "demo step failed: $what" }
    }

    fun has(sel: BySelector, timeoutMs: Long = 3_000): Boolean = find(sel, timeoutMs) != null

    /** First-run flow: Get started, I understand, Start using FieldTick (the permissions step), then the final step. */
    fun passOnboardingTo(finalButton: String, intermediateCaption: String? = null) {
        if (!has(text(str("welcome_start")), 15_000)) return // already onboarded
        intermediateCaption?.let { caption(it, 2_500) }
        tapRes("welcome_start")
        pause(1_500)
        tapRes("safety_accept")
        pause(1_500)
        // Permissions step: its "continue" button has the same label as the final step's primary button.
        tap(text(str("jit_explainer_continue")))
        pause(1_000)
        check(has(text(finalButton), 8_000)) { "onboarding last step not reached" }
    }

    fun openShade(holdMs: Long = 4_000) {
        device.openNotification()
        device.wait(Until.hasObject(By.pkg("com.android.systemui")), 5_000)
        pause(holdMs)
    }

    fun closeShade() {
        shell("cmd statusbar collapse")
        device.waitForIdle()
    }

    /** Taps the "allow" button of a system runtime permission dialog (foreground / only this time / allow). */
    fun allowPermissionDialog(): Boolean {
        val sel = By.res(Pattern.compile("com\\.android\\.permissioncontroller:id/permission_allow(_foreground_only)?_button"))
        return tap(sel, 8_000)
    }

    /** Allows every runtime-permission dialog that shows up within [waitMs] (the survey start asks for a few). */
    fun allowPermissionDialogs(maxDialogs: Int = 4, waitMs: Long = 3_500) {
        repeat(maxDialogs) {
            val sel = By.res(Pattern.compile("com\\.android\\.permissioncontroller:id/permission_allow(_foreground_only)?_button"))
            val o = find(sel, waitMs) ?: return
            o.click()
            device.waitForIdle()
            pause(1_000)
        }
    }

    companion object {
        const val TAG = "FieldTickDemo"
        private const val STALE_RETRIES = 3
    }
}

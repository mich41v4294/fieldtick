package app.fieldtick.smoke

import android.location.Criteria
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiObject2
import app.fieldtick.demo.Demo
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.util.regex.Pattern

/**
 * Smoke journey over the simulated detector (no hardware, no network service). The tests share one app process and
 * one data set, so they run in name order and each builds on the previous one (onboarding -> connected survey ->
 * ... -> stopped survey -> its record -> picture-in-picture with a second simulator survey, stopped again at the end).
 * Start from fresh data (`pm clear`) for the onboarding test to see the first-run flow; on an already onboarded install
 * that step is skipped.
 *
 * Every screen the journey visits is also run through the Accessibility Test Framework ([A11y.check]).
 */
@Smoke
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
@RunWith(AndroidJUnit4::class)
class SmokeTest {
    private val d get() = demo

    /** A failing test leaves a screenshot of what was on screen in [A11y.OUT_DIR] (pulled by CI). */
    @get:org.junit.Rule
    val onFailure = object : org.junit.rules.TestWatcher() {
        override fun failed(e: Throwable?, description: org.junit.runner.Description) {
            Log.e("FieldTickSmoke", "${description.methodName} failed; foreground pkg=${d.device.currentPackageName}", e)
            A11y.save("FAILED-${description.methodName}")
        }
    }

    /** The runner finishes every activity after each test, so each test starts the app again (state persists). */
    @get:org.junit.Rule
    val testName = org.junit.rules.TestName()

    /**
     * Every test establishes its own precondition: when the first-run flow is shown (t01 aborted, or the app was
     * relaunched with fresh data), it is completed here, so a failure of t01 does not cascade into t02..t15. t01 walks
     * the flow itself, with the accessibility checks.
     */
    @org.junit.Before
    fun launch() {
        d.closeShade()
        d.launchApp()
        if (!testName.methodName.startsWith("t01")) completeOnboardingIfShown(withA11y = false)
    }

    /** Waits for either the welcome step or the main tab bar; true when the first-run flow was shown. */
    private fun onboardingShown(): Boolean {
        val welcome = By.text(d.str("welcome_start"))
        val tabs = By.res("tab_live")
        val end = SystemClock.uptimeMillis() + 20_000
        while (SystemClock.uptimeMillis() < end) {
            if (d.device.hasObject(welcome)) return true
            if (d.device.hasObject(tabs)) return false
            d.dismissAnrDialog()
            SystemClock.sleep(300)
        }
        return false
    }

    /**
     * Walks the first-run flow from whichever step is on screen (the app resumes at the step it was on when the activity
     * is recreated, so the flow cannot be assumed to start at "welcome") until the Live screen shows. Each step is
     * answered once per sighting; the loop ends when the main tab bar is shown or the deadline passes.
     */
    private fun completeOnboardingIfShown(withA11y: Boolean) {
        if (!onboardingShown()) return
        val steps = listOf(
            Triple("onboarding-welcome", d.str("welcome_start"), "Get started"),
            Triple("onboarding-safety", d.str("safety_accept"), "I understand"),
            Triple("onboarding-permissions", d.str("jit_explainer_continue"), "Continue (permissions explainer step)"),
            Triple("onboarding-ready", d.str("ft_setup_ready_simulator"), "Try with simulator"),
        )
        val checked = mutableSetOf<String>()
        val deadline = SystemClock.uptimeMillis() + 90_000
        while (SystemClock.uptimeMillis() < deadline && !d.device.hasObject(By.res("tab_live"))) {
            val (screen, label, what) = steps.firstOrNull { d.device.hasObject(By.text(it.second)) }
                ?: run {
                    // Just-in-time explainer sheet ("Why FieldTick is asking"), then the system permission dialogs.
                    if (!d.tap(d.text(d.str("jit_continue")), 1_000)) d.allowPermissionDialogs(maxDialogs = 1, waitMs = 1_000)
                    if (d.device.hasObject(By.desc(d.str("live_stop_survey")))) return
                    SystemClock.sleep(300)
                    null
                } ?: continue
            if (withA11y && checked.add(screen)) A11y.check(screen)
            d.tapRequired(d.text(label), what)
            d.pause(1_000)
        }
    }

    @Test
    fun t01_firstLaunchOnboardingToConnectedSimulator() {
        completeOnboardingIfShown(withA11y = true)
        // Survey with the simulator and mock location is running: the Live screen offers to stop it. On a slow emulator a
        // system permission dialog (e.g. notifications) can appear after allowPermissionDialogs() stopped waiting: keep
        // answering such late dialogs while waiting for the Live screen.
        val stop = By.desc(d.str("live_stop_survey"))
        val deadline = android.os.SystemClock.uptimeMillis() + 30_000
        while (!d.has(stop, 1_000) && android.os.SystemClock.uptimeMillis() < deadline) d.allowPermissionDialogs(maxDialogs = 1, waitMs = 1_000)
        assertNotNull("Live screen with a running survey", d.find(stop, 5_000))
        d.pause(2_000)
        Log.i("FieldTickSmoke", "t01 end: foreground pkg=${d.device.currentPackageName}")
        A11y.check("live")
        Log.i("FieldTickSmoke", "t01 after a11y: foreground pkg=${d.device.currentPackageName}")
    }

    @Test
    fun t02_liveValuesUpdate() {
        ensureTab("ft_tab_live")
        val seen = mutableSetOf<String>()
        val deadline = SystemClock.elapsedRealtime() + 30_000
        while (SystemClock.elapsedRealtime() < deadline && seen.size < 3) {
            seen += liveSnapshot()
            d.pause(1_000)
        }
        assertTrue("Live hero reading did not update (saw $seen)", seen.size >= 3)
    }

    @Test
    fun t03_surveyRecordsGpsTrackOnTheMap() {
        ensureTab("ft_tab_map")
        d.pause(3_000)
        A11y.check("map")
        ensureTab("ft_tab_live")
    }

    @Test
    fun t04_markFind() {
        ensureTab("ft_tab_live")
        d.tapRequired(By.desc(d.str("live_mark_find")), "Mark find")
        // Mark find opens the quick-capture panel, titled "Find saved".
        assertNotNull("quick-capture panel", d.find(By.text(d.str("ft_qc_title")), 8_000))
        A11y.check("live-find-saved")
    }

    @Test
    fun t05_diagnosticsSimulateLinkLossShowsBannerThenRecovers() {
        // The link-loss trigger is a debug-only developer tool: a release build does not contain it.
        assumeTrue(
            "debug-only developer tool (skipped on release builds)",
            d.ctx.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0,
        )
        openSettingsPage("diag_title")
        A11y.check("settings-diagnostics")
        val developer = By.text(d.str("diag_developer"))
        scrollTo(developer)
        // The link-loss trigger is a developer-mode tool. Decide by the switch state, not by whether the row was found: a
        // missed lookup of the tool row would turn developer mode off when it is already on.
        val on = checkNotNull(switchState(developer)) { "developer mode switch state" }
        if (!on) {
            tapRow(developer, "Developer mode switch")
            d.pause(500)
            assertTrue("developer mode switched on", switchState(developer) == true)
        }
        scrollTo(By.text(d.str("diag_sim_link_loss")))
        tapRow(By.text(d.str("diag_sim_link_loss")), "Simulate link loss")
        d.device.pressBack()
        d.device.waitForIdle()
        ensureTab("ft_tab_live")
        val banner = By.text(Pattern.compile(Pattern.quote(d.str("ft_alarm_no_data")) + "|" + Pattern.quote(d.str("ft_alarm_connection_lost"))))
        assertNotNull("no-data banner after the simulated link loss", d.find(banner, 60_000))
        A11y.check("live-link-loss-banner")
        // The live-region semantics of the banner: announced without focus (TalkBack).
        val titles = listOf(d.str("ft_alarm_no_data"), d.str("ft_alarm_connection_lost"))
        val banners = A11y.nodes().filter { n -> titles.any { t -> n.text?.toString()?.contains(t) == true } }
        assertTrue("banner node", banners.isNotEmpty())
        // Compose exposes the merged banner node (live region) with the text as its child: look at the ancestors too.
        fun isLive(n: android.view.accessibility.AccessibilityNodeInfo?): Boolean {
            var cur = n
            while (cur != null) {
                if (cur.liveRegion != android.view.View.ACCESSIBILITY_LIVE_REGION_NONE) return true
                cur = cur.parent
            }
            return false
        }
        assertTrue("alarm banner must be a live region (announced without focus)", banners.any(::isLive))
        // Recovery: the simulator resumes after 20 s, the banner goes away.
        val gone = d.device.wait(androidx.test.uiautomator.Until.gone(banner), 90_000)
        assertTrue("banner still shown 90 s after the simulated link loss", gone == true)
        // The first reading after the link is back can take a moment (reconnect, then the next 1 s frame).
        val back = android.os.SystemClock.uptimeMillis() + 15_000
        while (heroDescription() == null && android.os.SystemClock.uptimeMillis() < back) d.pause(500)
        assertNotNull("readings are back", heroDescription())
    }

    @Test
    fun t06_stopSurvey() {
        ensureTab("ft_tab_live")
        d.tapRequired(By.desc(d.str("live_stop_survey")), "Disconnect and stop survey")
        A11y.check("live-stop-confirm")
        d.tapRequired(By.text(d.str("live_stop_survey_confirm")), "Stop survey (confirm)")
        assertNotNull("Live screen back to 'connect'", d.find(By.text(d.str("live_connect")), 15_000))
        A11y.check("live-disconnected")
    }

    @Test
    fun t07_recordsDetailAndExportSheet() {
        ensureTab("ft_tab_records")
        d.pause(1_000)
        A11y.check("records")
        // First session card (title "Walk ..." by default).
        val card = d.find(By.text(Pattern.compile(Pattern.quote(d.str("st_session_fallback").substringBefore("%1")) + ".*")), 10_000)
        assertNotNull("recorded session in the list", card)
        card!!.click()
        d.device.waitForIdle()
        assertNotNull("session detail", d.find(By.desc(d.str("st_export")), 25_000))
        d.pause(1_000)
        A11y.check("records-detail")
        assertFalse("mock GPS walk must give a track length", d.has(By.text("0 m"), 1_000))
        d.tapRequired(By.desc(d.str("st_export")), "Export")
        assertNotNull("export sheet", d.find(By.text(d.str("st_export_title")), 8_000))
        d.pause(500)
        A11y.check("records-export-sheet")
        d.device.pressBack() // cancel
        d.device.waitForIdle()
        assertNotNull("back in the detail", d.find(By.desc(d.str("st_export")), 5_000))
        d.device.pressBack()
        assertNotNull("back in the list", d.find(By.text(d.str("ft_tab_records")), 5_000))
    }

    @Test
    fun t08_everySettingsPageOpens() {
        for (page in listOf(
            "alarms_title", "sound_title", "watch_title", "display_title", "map_title", "sharing_title", "backup_title",
            "device_title", "integrations_title", "setup_title", "diag_title", "about_title",
        )) {
            openSettingsPage(page)
            A11y.check("settings-$page")
            d.device.pressBack()
            d.device.waitForIdle()
            assertTrue("settings list after $page", waitForRoot())
        }
    }

    @Test
    fun t09_aboutPrivacyPolicyAndLicenceTextsOpen() {
        openSettingsPage("about_title")
        scrollTo(By.text(d.str("about_privacy_title")))
        tapRow(By.text(d.str("about_privacy_title")), "Privacy policy")
        d.pause(1_000)
        A11y.check("about-privacy")
        assertFalse("bundled privacy text", d.has(By.text(d.str("about_privacy_missing")), 500))
        d.device.pressBack()
        d.device.waitForIdle()
        scrollTo(By.text(d.str("about_texts_title")))
        tapRow(By.text(d.str("about_texts_title")), "Full licence texts")
        d.pause(1_000)
        A11y.check("about-licences")
        assertFalse("bundled licence texts", d.has(By.text(d.str("about_texts_missing")), 500))
        d.device.pressBack()
        d.device.waitForIdle()
    }

    @Test
    fun t10_mainScreensAtFontScale2() {
        d.shell("settings put system font_scale 2.0")
        try {
            d.launchApp()
            d.pause(1_500)
            for ((tab, name) in listOf("ft_tab_live" to "live", "ft_tab_map" to "map", "ft_tab_records" to "records", "ft_tab_settings" to "settings")) {
                ensureTab(tab)
                d.pause(1_000)
                A11y.check("font2-$name")
            }
            // Connect screen (survey is stopped by now, so Live offers the connect flow).
            ensureTab("ft_tab_live")
            if (d.has(By.text(d.str("live_connect")), 2_000)) {
                d.tapRequired(By.text(d.str("live_connect")), "Connect detector")
                d.pause(1_500)
                A11y.check("font2-connect")
                d.device.pressBack()
            }
        } finally {
            d.shell("settings put system font_scale 1.0")
        }
    }

    // ---- picture-in-picture (YouTube style: Home shrinks the app into a small window while a survey runs) ------

    @Test
    fun t11_pipHomeWithoutSurveyKeepsHomeNormal() {
        assumeTrue("device without picture-in-picture", PipProbe.deviceSupports())
        // The survey was stopped in t06: Live offers to connect.
        ensureTab("ft_tab_live")
        assertNotNull("survey stopped (Live offers to connect)", d.find(By.text(d.str("live_connect")), 15_000))
        d.device.pressHome()
        assertTrue("launcher in front after Home", PipProbe.waitFor(15_000, "launcher") { d.device.currentPackageName != d.ctx.packageName })
        assertTrue(
            "no picture-in-picture window without a survey",
            PipProbe.holdsFor(4_000) { !PipProbe.mainInPip() && !PipProbe.systemHasPinnedTask(d::shell) },
        )
    }

    @Test
    fun t12_pipSurveyHomeShrinksAndReopeningRestoresTheSameScreen() {
        assumeTrue("device without picture-in-picture", PipProbe.deviceSupports())
        startSimulatorSurvey()
        // A page deeper than a tab root, so "the same screen" means something.
        openSettingsPage("display_title")
        val before = checkNotNull(PipProbe.activity(PipProbe.MAIN)) { "MainActivity" }.first
        d.device.pressHome()
        assertTrue("MainActivity in picture-in-picture after Home", PipProbe.waitFor(20_000, "picture-in-picture") { PipProbe.mainInPip() })
        assertTrue("the system lists a pinned task", PipProbe.waitFor(10_000, "pinned task") { PipProbe.systemHasPinnedTask(d::shell) })
        // The window shows the compact live view (test tag live_pip), not the settings page.
        assertNotNull("live view in the small window", d.find(By.res("live_pip"), 10_000))
        A11y.save("pip-window")

        // Reopen from the launcher icon (no CLEAR_TASK): the same activity comes back full size on the same page.
        val reopen = d.ctx.packageManager.getLaunchIntentForPackage(d.ctx.packageName)!!
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        d.ctx.startActivity(reopen)
        assertTrue("full size again", PipProbe.waitFor(20_000, "leave picture-in-picture") {
            !PipProbe.mainInPip() && PipProbe.activity(PipProbe.MAIN)?.second == androidx.test.runner.lifecycle.Stage.RESUMED
        })
        assertTrue("no pinned task once expanded", PipProbe.waitFor(10_000, "no pinned task") { !PipProbe.systemHasPinnedTask(d::shell) })
        val after = checkNotNull(PipProbe.activity(PipProbe.MAIN)) { "MainActivity" }.first
        assertTrue("the same activity instance came back (not a fresh start)", after === before)
        assertNotNull("still on Settings › Display", d.find(By.desc(d.str("action_back")), 10_000))
        assertNotNull("Display page title", d.find(By.text(d.str("display_title")), 5_000))
        assertFalse("no live_pip layout at full size", d.has(By.res("live_pip"), 1_000))
        assertNotNull("bottom bar back", d.find(By.res("tab_live"), 5_000))
        d.device.pressBack()
        d.device.waitForIdle()
    }

    @Test
    fun t13_pipOpeningCarModeDuringASurveyDoesNotShrinkTheApp() {
        assumeTrue("device without picture-in-picture", PipProbe.deviceSupports())
        ensureTab("ft_tab_live")
        assertNotNull("survey still running from t12", d.find(By.desc(d.str("live_stop_survey")), 15_000))
        // The recording card's menu holds "Car mode"; the card sits below the chart.
        val options = By.desc(d.str("live_record_options"))
        scrollTo(options)
        var b = findInContent(options)?.visibleBounds
        // Clear of the floating toolbar at the bottom.
        if (b != null && b.centerY() > d.device.displayHeight * 0.6) {
            dragExactly(-(d.device.displayHeight * 0.3).toInt())
            b = findInContent(options)?.visibleBounds
        }
        checkNotNull(b) { "step failed: Recording options" }
        d.device.click(b.centerX(), b.centerY())
        d.device.waitForIdle()
        d.tapRequired(By.text(d.str("live_open_car_mode")), "Car mode")
        assertTrue("car mode in front", PipProbe.waitFor(20_000, "car mode resumed") {
            PipProbe.activity(PipProbe.CAR)?.second == androidx.test.runner.lifecycle.Stage.RESUMED
        })
        // Car mode runs in the app's own task: no task switch, so no picture-in-picture window may appear.
        assertTrue(
            "MainActivity must not shrink into picture-in-picture when the app opens car mode",
            PipProbe.holdsFor(5_000) { !PipProbe.mainInPip() && !PipProbe.systemHasPinnedTask(d::shell) },
        )
        A11y.save("pip-car-mode")
        val car = checkNotNull(PipProbe.activity(PipProbe.CAR)) { "car mode" }.first
        d.inst.runOnMainSync { car.finish() }
        assertTrue("back from car mode", PipProbe.waitFor(15_000, "MainActivity resumed") {
            PipProbe.activity(PipProbe.MAIN)?.second == androidx.test.runner.lifecycle.Stage.RESUMED
        })
        assertFalse("still full size after car mode", PipProbe.mainInPip())
    }

    @Test
    fun t14_pipOpeningAnotherAppDuringASurveyDoesNotShrinkTheApp() {
        assumeTrue("device without picture-in-picture", PipProbe.deviceSupports())
        ensureTab("ft_tab_live")
        assertNotNull("survey running", d.find(By.desc(d.str("live_stop_survey")), 15_000))
        val main = checkNotNull(PipProbe.activity(PipProbe.MAIN)) { "MainActivity" }.first
        // What "Fix" (alarm notifications, location, Bluetooth settings) does: the app opens the system settings in a task of
        // their own. Started through MainActivity, like the app's own launches. Without the launch guard, Android 13+
        // treats this task switch as the user leaving and shrinks FieldTick into the small window.
        d.inst.runOnMainSync {
            main.startActivity(android.content.Intent(android.provider.Settings.ACTION_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        assertTrue("system settings in front", PipProbe.waitFor(20_000, "settings in front") { d.device.currentPackageName == "com.android.settings" })
        assertTrue(
            "MainActivity must not shrink into picture-in-picture when the app opens another app",
            PipProbe.holdsFor(5_000) { !PipProbe.mainInPip() && !PipProbe.systemHasPinnedTask(d::shell) },
        )
        A11y.save("pip-other-app")
        // Back to the app: the survey is still there, full size.
        d.device.pressBack()
        if (!PipProbe.waitFor(10_000, "MainActivity resumed") { PipProbe.activity(PipProbe.MAIN)?.second == androidx.test.runner.lifecycle.Stage.RESUMED }) {
            d.launchApp()
        }
        assertFalse("still full size", PipProbe.mainInPip())
    }

    @Test
    fun t15_pipClosingTheWindowKeepsTheSurveyRunning() {
        assumeTrue("device without picture-in-picture", PipProbe.deviceSupports())
        ensureTab("ft_tab_live")
        assertNotNull("survey running", d.find(By.desc(d.str("live_stop_survey")), 15_000))
        d.device.pressHome()
        assertTrue("MainActivity in picture-in-picture after Home", PipProbe.waitFor(20_000, "picture-in-picture") { PipProbe.mainInPip() })
        closePipWindow()
        assertTrue("no pinned task after closing", PipProbe.waitFor(15_000, "no pinned task") { !PipProbe.systemHasPinnedTask(d::shell) })
        // The window's activity is gone from the screen: finished, or stopped in the background (the platform decides which).
        assertTrue(
            "MainActivity off screen after closing the window (stage ${PipProbe.activity(PipProbe.MAIN)?.second})",
            PipProbe.waitFor(20_000, "MainActivity off screen") { PipProbe.mainClosed() },
        )
        // The survey lives in the foreground service, not in the window: it keeps running.
        assertTrue("survey service still in the foreground", PipProbe.holdsFor(5_000) { PipProbe.surveyServiceInForeground(d::shell) })
        // And the app opens on the running survey.
        d.launchApp()
        ensureTab("ft_tab_live")
        assertNotNull("Live shows the running survey", d.find(By.desc(d.str("live_stop_survey")), 15_000))
        // Leave the survey stopped, as the suite found it.
        d.tapRequired(By.desc(d.str("live_stop_survey")), "Disconnect and stop survey")
        d.tapRequired(By.text(d.str("live_stop_survey_confirm")), "Stop survey (confirm)")
        assertNotNull("Live screen back to 'connect'", d.find(By.text(d.str("live_connect")), 15_000))
    }

    /** Live › Connect detector › Simulator tab › Simulator: the built-in simulated detector, then waits for the survey. */
    private fun startSimulatorSurvey() {
        ensureTab("ft_tab_live")
        val stop = By.desc(d.str("live_stop_survey"))
        if (d.has(stop, 2_000)) return
        d.tapRequired(By.text(d.str("live_connect")), "Connect detector")
        // The transport tabs scroll sideways; Simulator is the last one, off screen on a phone. The sheet is a window of
        // its own without test tags as resource ids: go by the labels.
        val tab = By.text(d.str("ft_connect_tab_simulator"))
        for (i in 0 until 4) {
            // The tab row scrolls without the events that refresh UiAutomation's node cache: read the live tree.
            A11y.dropCache()
            if (d.has(tab, 1_500)) break
            val labels = d.anyOf(d.str("ft_connect_tab_bluetooth"), d.str("ft_connect_tab_usb"), d.str("ft_connect_tab_network"), d.str("ft_connect_tab_audio"))
            val row = checkNotNull(d.find(labels, 8_000)) { "connect sheet tabs" }.visibleBounds
            d.device.swipe((d.device.displayWidth * 0.85).toInt(), row.centerY(), (d.device.displayWidth * 0.15).toInt(), row.centerY(), 20)
            d.device.waitForIdle()
        }
        A11y.dropCache()
        d.tapRequired(tab, "Simulator tab")
        A11y.dropCache()
        d.tapRequired(By.text(d.str("ft_setup_connect_simulator_summary")), "Simulator row")
        val deadline = SystemClock.uptimeMillis() + 30_000
        while (!d.has(stop, 1_000) && SystemClock.uptimeMillis() < deadline) d.allowPermissionDialogs(maxDialogs = 1, waitMs = 1_000)
        assertNotNull("simulator survey running", d.find(stop, 5_000))
    }

    /**
     * Closes the picture-in-picture window like a user does: drags it onto the close target that appears at the bottom of
     * the screen while the window is dragged. Retried while the window is still there.
     */
    private fun closePipWindow() {
        repeat(3) { attempt ->
            val window = d.find(By.res("live_pip"), 10_000) ?: return
            val b = window.visibleBounds
            Log.i("FieldTickSmoke", "closing the picture-in-picture window at $b (attempt ${attempt + 1})")
            // About 1.5 s of slow drag, so the system shows the target and magnetises the window to it.
            d.device.swipe(b.centerX(), b.centerY(), d.device.displayWidth / 2, (d.device.displayHeight * 0.92).toInt(), 300)
            if (PipProbe.waitFor(10_000, "window closed") { PipProbe.mainClosed() }) return
        }
    }

    // ---- helpers -------------------------------------------------------------------------------------------

    /** Hero reading plus the plain number tiles (count rate, dose): changes whenever the readings update. */
    private fun liveSnapshot(): String {
        val numbers = d.device.findObjects(By.pkg(d.ctx.packageName).text(Pattern.compile("^[0-9]+([.,][0-9]+)?$"))).mapNotNull { runCatching { it.text }.getOrNull() }
        return heroDescription().orEmpty() + "|" + numbers.joinToString(",")
    }

    private fun heroDescription(): String? =
        d.device.findObject(By.pkg(d.ctx.packageName).clickable(true).desc(Pattern.compile("^\\d.*")))?.contentDescription

    private fun ensureTab(nameRes: String) {
        // The bottom bar items carry stable test tags (exposed as resource ids): tab_live, tab_map, tab_records, tab_settings.
        d.tapRequired(By.res("tab_" + nameRes.removePrefix("ft_tab_")), "tab $nameRes")
        d.device.waitForIdle()
    }

    /** Settings tab -> top-level page whose row title is the string [titleRes] (scrolls the list). */
    private fun openSettingsPage(titleRes: String) {
        ensureTab("ft_tab_settings")
        val title = d.str(titleRes)
        // Back to the root list when a deeper page is still open.
        if (d.has(By.desc(d.str("action_back")), 1_000)) {
            d.device.pressBack()
            d.device.waitForIdle()
        }
        assertTrue("settings root list", waitForRoot())
        scrollTo(By.text(title))
        tapRow(By.text(title), "settings row $title")
        // The sub-page has a back arrow (the root list in the tab has none): wait for the transition to finish.
        assertNotNull("settings page '$title' opened", d.find(By.desc(d.str("action_back")), 8_000))
        d.device.waitForIdle()
        d.pause(500)
    }

    /** The Settings root list is up when no sub-page back arrow is shown (the tab root has none). */
    private fun waitForRoot(): Boolean =
        d.device.wait(androidx.test.uiautomator.Until.gone(By.desc(d.str("action_back"))), 5_000) == true

    /**
     * Taps a list row at the left end of its label: the Diagnostics page has floating buttons at the bottom right, and
     * a tap in the middle of a long label can land on one of them. Waits for the list to settle first.
     */
    private fun tapRow(sel: BySelector, what: String) {
        val h = d.device.displayHeight
        repeat(4) {
            // A tap on a list that is still flinging only stops it: wait until the row stands still.
            var last: android.graphics.Rect? = null
            for (i in 0 until 20) {
                val now = findInContent(sel)?.let { runCatching { it.visibleBounds }.getOrNull() }
                if (now != null && now == last) break
                last = now
                d.pause(250)
            }
            val b = findInContent(sel)?.let { runCatching { it.visibleBounds }.getOrNull() }
            Log.i("FieldTickSmoke", "tapRow $what: bounds=$b")
            checkNotNull(b) { "step failed: $what" }
            when {
                // Clipped under the title (top) or crowded by the bottom bar: a small slow drag brings it to the middle.
                b.centerY() < h * 0.18 -> dragExactly((h * 0.25).toInt())
                b.centerY() > h * 0.82 -> dragExactly(-(h * 0.25).toInt())
                else -> {
                    d.device.click(b.left + 16, b.centerY())
                    d.device.waitForIdle()
                    return
                }
            }
        }
        error("step failed: $what (row never settled in view)")
    }

    /** Checked state of the switch row titled by [sel] (the text node or the toggleable row around it), null when not found. */
    private fun switchState(sel: BySelector): Boolean? {
        var n = findInContent(sel)
        while (n != null) {
            if (runCatching { n!!.isCheckable }.getOrDefault(false)) return n.isChecked
            n = runCatching { n!!.parent }.getOrNull()
        }
        return null
    }

    /**
     * First match above the bottom bar: a row title like "Map" is also the label of a bottom bar tab. Reads a fresh node
     * tree: the in-process accessibility cache can keep list rows from before a scroll or a state change (stale "not
     * visible to user" or missing), so a row plainly on screen was not found for dozens of scroll steps.
     */
    private fun findInContent(sel: BySelector): UiObject2? {
        A11y.dropCache()
        val limit = d.device.displayHeight * 0.88
        return d.device.findObjects(sel).firstOrNull { runCatching { it.visibleBounds.centerY() < limit }.getOrDefault(false) }
    }

    /**
     * Drags the list by [dy] pixels (negative = content moves up, towards the end) and lets go without any velocity, so
     * the list stops where the finger stops: a normal swipe flings the list far past the row, and a lazy list only
     * composes what is on screen, so a row skipped by a fling is never seen. Injected as raw touch events: down, a
     * few moves, a short hold, up.
     */
    private fun dragExactly(dy: Int) {
        val ua = d.inst.uiAutomation
        val x = d.device.displayWidth / 2f
        val y0 = d.device.displayHeight * 0.5f
        val t0 = SystemClock.uptimeMillis()
        fun ev(action: Int, t: Long, y: Float): android.view.MotionEvent =
            android.view.MotionEvent.obtain(t0, t, action, x, y, 0).apply { source = android.view.InputDevice.SOURCE_TOUCHSCREEN }
        ua.injectInputEvent(ev(android.view.MotionEvent.ACTION_DOWN, t0, y0), true)
        val moves = 12
        for (i in 1..moves) {
            SystemClock.sleep(25)
            ua.injectInputEvent(ev(android.view.MotionEvent.ACTION_MOVE, SystemClock.uptimeMillis(), y0 + dy * i / moves), true)
        }
        // Hold still long enough for the velocity tracker to see a stationary finger.
        repeat(4) {
            SystemClock.sleep(60)
            ua.injectInputEvent(ev(android.view.MotionEvent.ACTION_MOVE, SystemClock.uptimeMillis(), y0 + dy), true)
        }
        ua.injectInputEvent(ev(android.view.MotionEvent.ACTION_UP, SystemClock.uptimeMillis(), y0 + dy), true)
        d.device.waitForIdle()
        SystemClock.sleep(150)
    }

    /** Scrolls the page's list to its top, then towards the end in exact steps of 40 % of the screen until [sel] shows. */
    private fun scrollTo(sel: BySelector) {
        val h = d.device.displayHeight
        // To the top: fast flings (overshooting the top is harmless), enough for the longest page (licences); then let it rest.
        repeat(10) {
            d.device.swipe(d.device.displayWidth / 2, (h * 0.3).toInt(), d.device.displayWidth / 2, (h * 0.8).toInt(), 12)
            d.device.waitForIdle()
        }
        SystemClock.sleep(600)
        var guard = 0
        while (guard++ < 80) {
            if (findInContent(sel) != null) return
            Log.i("FieldTickSmoke", "scrollTo step $guard raw=" + d.device.findObjects(sel).map { runCatching { it.visibleBounds }.getOrNull() })
            dragExactly(-(h * 0.40).toInt())
        }
    }

    companion object {
        private lateinit var demo: Demo
        private val feeder = Feeder()

        @BeforeClass
        @JvmStatic
        fun setUp() {
            demo = Demo()
            // The emulator has no GPS fix: a mock provider walks north from a fixed point (needs the mock-location app op).
            demo.shell("appops set ${demo.ctx.packageName} android:mock_location allow")
            feeder.start(demo)
        }

        @AfterClass
        @JvmStatic
        fun tearDown() {
            feeder.stop()
        }
    }

    /** Feeds one mock GPS fix per second (1.4 m/s north) until stopped. */
    private class Feeder {
        @Volatile private var running = false
        private var lm: LocationManager? = null

        fun start(d: Demo) {
            val manager = d.ctx.getSystemService(LocationManager::class.java)
            lm = manager
            val provider = LocationManager.GPS_PROVIDER
            runCatching { manager.removeTestProvider(provider) }
            manager.addTestProvider(provider, false, false, false, false, true, true, true, Criteria.POWER_LOW, Criteria.ACCURACY_FINE)
            manager.setTestProviderEnabled(provider, true)
            running = true
            Thread {
                var lat = 50.3700
                while (running) {
                    runCatching {
                        manager.setTestProviderLocation(
                            provider,
                            Location(provider).apply {
                                latitude = lat
                                longitude = 12.8500
                                accuracy = 4f
                                altitude = 640.0
                                speed = 1.4f
                                time = System.currentTimeMillis()
                                elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
                            },
                        )
                    }.onFailure { Log.w("FieldTickSmoke", "mock fix failed", it) }
                    lat += 1.4 / 111_000.0
                    SystemClock.sleep(1_000)
                }
            }.apply { isDaemon = true }.start()
        }

        fun stop() {
            running = false
            runCatching { lm?.removeTestProvider(LocationManager.GPS_PROVIDER) }
        }
    }
}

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
import org.junit.BeforeClass
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.util.regex.Pattern

/**
 * Smoke journey over the simulated detector (no hardware, no network service). The tests share one app process and
 * one data set, so they run in name order and each builds on the previous one (onboarding -> connected survey ->
 * ... -> stopped survey -> its record). Start from fresh data (`pm clear`) for the onboarding test to see the
 * first-run flow; on an already onboarded install that step is skipped.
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
    @org.junit.Before
    fun launch() {
        d.closeShade()
        d.launchApp()
    }

    @Test
    fun t01_firstLaunchOnboardingToConnectedSimulator() {
        if (d.has(d.text(d.str("welcome_start")), 15_000)) {
            A11y.check("onboarding-welcome")
            d.tapRequired(d.text(d.str("welcome_start")), "Get started")
            d.pause(1_000)
            A11y.check("onboarding-safety")
            d.tapRequired(d.text(d.str("safety_accept")), "I understand")
            d.pause(1_000)
            A11y.check("onboarding-permissions")
            d.tapRequired(d.text(d.str("setup_finish")), "Start using FieldTick (permissions step)")
            d.pause(1_000)
            A11y.check("onboarding-ready")
            d.tapRequired(d.text(d.str("ft_setup_ready_simulator")), "Try with simulator")
            d.allowPermissionDialogs()
        }
        // Survey with the simulator and mock location is running: the Live screen offers to stop it.
        assertNotNull("Live screen with a running survey", d.find(By.desc(d.str("live_stop_survey")), 20_000))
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
        val (pre, post) = d.str("ft_live_find_saved").split("%1\$d")
        val saved = Pattern.compile(Pattern.quote(pre) + "\\d+" + Pattern.quote(post))
        assertNotNull("'find saved' confirmation", d.find(By.text(saved), 8_000))
        A11y.check("live-find-saved")
    }

    @Test
    fun t05_diagnosticsSimulateLinkLossShowsBannerThenRecovers() {
        openSettingsPage("diag_title")
        A11y.check("settings-diagnostics")
        scrollTo(By.text(d.str("diag_developer")))
        if (d.find(By.text(d.str("diag_sim_link_loss")), 1_000) == null) {
            // The link-loss trigger is a developer-mode tool.
            d.tapRequired(By.text(d.str("diag_developer")), "Developer mode switch")
            d.pause(500)
        }
        scrollTo(By.text(d.str("diag_sim_link_loss")))
        d.tapRequired(By.text(d.str("diag_sim_link_loss")), "Simulate link loss")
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
        assertNotNull("session detail", d.find(By.desc(d.str("st_export")), 10_000))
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
        d.tapRequired(By.text(d.str("about_privacy_title")), "Privacy policy")
        d.pause(1_000)
        A11y.check("about-privacy")
        assertFalse("bundled privacy text", d.has(By.text(d.str("about_privacy_missing")), 500))
        d.device.pressBack()
        d.device.waitForIdle()
        scrollTo(By.text(d.str("about_texts_title")))
        d.tapRequired(By.text(d.str("about_texts_title")), "Full licence texts")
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

    // ---- helpers -------------------------------------------------------------------------------------------

    /** Hero reading plus the plain number tiles (count rate, dose): changes whenever the readings update. */
    private fun liveSnapshot(): String {
        val numbers = d.device.findObjects(By.pkg(d.ctx.packageName).text(Pattern.compile("^[0-9]+([.,][0-9]+)?$"))).mapNotNull { runCatching { it.text }.getOrNull() }
        return heroDescription().orEmpty() + "|" + numbers.joinToString(",")
    }

    private fun heroDescription(): String? =
        d.device.findObject(By.pkg(d.ctx.packageName).clickable(true).desc(Pattern.compile("^\\d.*")))?.contentDescription

    private fun ensureTab(nameRes: String) {
        d.tapRequired(By.pkg(d.ctx.packageName).text(d.str(nameRes)), "tab $nameRes")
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
        d.tapRequired(By.text(title), "settings row $title")
        // The sub-page has a back arrow (the root list in the tab has none): wait for the transition to finish.
        assertNotNull("settings page '$title' opened", d.find(By.desc(d.str("action_back")), 8_000))
        d.device.waitForIdle()
        d.pause(500)
    }

    /** The Settings root list is up when no sub-page back arrow is shown (the tab root has none). */
    private fun waitForRoot(): Boolean =
        d.device.wait(androidx.test.uiautomator.Until.gone(By.desc(d.str("action_back"))), 5_000) == true

    /** Scrolls the page's list to the top, then down until [sel] is visible (swipes stay away from the status-bar edge). */
    private fun scrollTo(sel: BySelector) {
        val w = d.device.displayWidth
        val h = d.device.displayHeight
        fun swipe(towardsTop: Boolean) {
            val (from, to) = if (towardsTop) (h * 0.35).toInt() to (h * 0.75).toInt() else (h * 0.75).toInt() to (h * 0.35).toInt()
            d.device.swipe(w / 2, from, w / 2, to, 30)
            d.device.waitForIdle()
        }
        repeat(6) { swipe(towardsTop = true) }
        repeat(14) {
            if (d.device.findObject(sel) != null) return
            swipe(towardsTop = false)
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

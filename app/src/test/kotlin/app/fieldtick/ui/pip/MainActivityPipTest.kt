package app.fieldtick.ui.pip

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Looper
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.FieldTickApp
import app.fieldtick.MainActivity
import app.fieldtick.engine.SurveyState
import app.fieldtick.model.AppSettings
import app.fieldtick.model.DisplayConfig
import app.fieldtick.ui.car.CarModeActivity
import app.fieldtick.ui.live.LiveFixtures
import app.fieldtick.ui.shell.TestGraph
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/**
 * MainActivity with the picture-in-picture wiring live (fake survey, real shell): auto-enter is armed while a survey
 * runs, and while it is, the activities the app starts itself carry [Intent.FLAG_ACTIVITY_NO_USER_ACTION] (Android 13+)
 * so they do not shrink the app into the small window (only Home and Recents do). See [PipSupport.launchFlags].
 */
@RunWith(RobolectricTestRunner::class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class MainActivityPipTest {
    private val app: FieldTickApp = ApplicationProvider.getApplicationContext()
    private lateinit var graph: TestGraph
    private var controller: ActivityController<MainActivity>? = null

    @Before fun setUp() {
        // No auto-resume of a remembered detector, no app-start counting: this test is about picture-in-picture.
        app.resumeAttempted = true
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE, true)
    }

    @After fun tearDown() {
        runCatching { controller?.pause()?.stop()?.destroy() }
        app.graphOverride = null
    }

    private fun launch(state: SurveyState, settings: AppSettings = AppSettings()): MainActivity {
        graph = TestGraph(app, state, initialSettings = settings).also { app.graphOverride = it }
        controller = Robolectric.buildActivity(MainActivity::class.java, Intent(app, MainActivity::class.java)).setup()
        return controller!!.get()
    }

    /** Runs the main looper until [condition] holds (the shell reads its prefs on an IO thread). */
    private fun idleUntil(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(10)
        }
        error("timed out waiting for $what")
    }

    /** Lets the wiring settle for a while (for "stays off" checks). */
    private fun settle() {
        repeat(30) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    private fun running() = LiveFixtures.simulatorSurvey(now = System.currentTimeMillis())

    private fun startedFlags(activity: MainActivity, launch: MainActivity.() -> Unit): Int {
        activity.launch()
        shadowOf(Looper.getMainLooper()).idle()
        val started = checkNotNull(shadowOf(activity).nextStartedActivity) { "nothing was started" }
        return started.flags
    }

    @Test fun `auto-enter is armed during a survey and car mode is not a user leaving`() {
        val activity = launch(running())
        idleUntil("auto-enter armed") { activity.pip?.armed == true }
        val flags = startedFlags(activity) { startActivity(CarModeActivity.intent(this)) }
        assertThat(flags and Intent.FLAG_ACTIVITY_NO_USER_ACTION).isNotEqualTo(0)
    }

    @Test fun `without a survey nothing is armed and launches are untouched`() {
        val activity = launch(SurveyState())
        settle()
        assertThat(activity.pip).isNotNull()
        assertThat(activity.pip!!.armed).isFalse()
        val flags = startedFlags(activity) { startActivity(CarModeActivity.intent(this)) }
        assertThat(flags and Intent.FLAG_ACTIVITY_NO_USER_ACTION).isEqualTo(0)
    }

    @Test fun `the survey stopping disarms it`() {
        val activity = launch(running())
        idleUntil("auto-enter armed") { activity.pip?.armed == true }
        graph.surveyState.value = SurveyState()
        idleUntil("auto-enter disarmed") { activity.pip?.armed == false }
        val flags = startedFlags(activity) { startActivity(CarModeActivity.intent(this)) }
        assertThat(flags and Intent.FLAG_ACTIVITY_NO_USER_ACTION).isEqualTo(0)
    }

    @Test fun `the setting off means no auto-enter even during a survey`() {
        val activity = launch(running(), AppSettings(display = DisplayConfig(pictureInPicture = false)))
        settle()
        assertThat(activity.pip!!.armed).isFalse()
        graph.settingsState.value = AppSettings(display = DisplayConfig(pictureInPicture = true))
        idleUntil("armed after the setting is turned on") { activity.pip?.armed == true }
    }

    @Test fun `a launch keeps its own flags, extras and data and the caller's intent is not changed`() {
        val activity = launch(running())
        idleUntil("auto-enter armed") { activity.pip?.armed == true }
        val original = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:app.fieldtick"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("k", 7)
        activity.startActivity(original)
        shadowOf(Looper.getMainLooper()).idle()
        val started = shadowOf(activity).nextStartedActivity
        assertThat(started.flags and Intent.FLAG_ACTIVITY_NEW_TASK).isNotEqualTo(0)
        assertThat(started.flags and Intent.FLAG_ACTIVITY_NO_USER_ACTION).isNotEqualTo(0)
        assertThat(started.action).isEqualTo(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        assertThat(started.data).isEqualTo(Uri.parse("package:app.fieldtick"))
        assertThat(started.getIntExtra("k", 0)).isEqualTo(7)
        assertThat(original.flags and Intent.FLAG_ACTIVITY_NO_USER_ACTION).isEqualTo(0)
    }

    @Test fun `ActivityResult launchers are marked too`() {
        val activity = launch(running())
        idleUntil("auto-enter armed") { activity.pip?.armed == true }
        val launcher = activity.activityResultRegistry.register("pip-test", ActivityResultContracts.StartActivityForResult()) {}
        launcher.launch(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.org")))
        shadowOf(Looper.getMainLooper()).idle()
        val started = checkNotNull(shadowOf(activity).nextStartedActivityForResult) { "nothing was started for a result" }
        assertThat(started.intent.flags and Intent.FLAG_ACTIVITY_NO_USER_ACTION).isNotEqualTo(0)
        launcher.unregister()
    }

    @Test @Config(sdk = [32])
    fun `on Android 12L launches stay unmarked even while armed`() {
        val activity = launch(running())
        idleUntil("auto-enter armed") { activity.pip?.armed == true }
        val flags = startedFlags(activity) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:app.fieldtick")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        assertThat(flags and Intent.FLAG_ACTIVITY_NO_USER_ACTION).isEqualTo(0)
    }

    @Test fun `the share chooser is marked during a survey`() {
        val activity = launch(running())
        idleUntil("auto-enter armed") { activity.pip?.armed == true }
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "hi")
        val flags = startedFlags(activity) { startActivity(Intent.createChooser(send, null)) }
        assertThat(flags and Intent.FLAG_ACTIVITY_NO_USER_ACTION).isNotEqualTo(0)
    }
}

package app.fieldtick.ui.pip

import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Looper
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.FieldTickApp
import app.fieldtick.MainActivity
import app.fieldtick.engine.SurveyState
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
import org.robolectric.shadow.api.Shadow

/**
 * Regressions of the picture-in-picture launch handling (field test, Android 12): the system's own auto-enter also fired
 * on the app's own launches (navigation, "Fix", share, browser), so below Android 13 the activity enters the window
 * itself on Home but not right after one of its own launches; launches through an IntentSender (the companion-device
 * chooser) are marked as not the user leaving, like the other launches.
 */
@RunWith(RobolectricTestRunner::class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = [32], qualifiers = "w411dp-h891dp-xxhdpi")
class MainActivityPipLaunchTest {
    private val app: FieldTickApp = ApplicationProvider.getApplicationContext()
    private var controller: ActivityController<MainActivity>? = null

    @Before fun setUp() {
        app.resumeAttempted = true
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE, true)
    }

    @After fun tearDown() {
        runCatching { controller?.pause()?.stop()?.destroy() }
        app.graphOverride = null
    }

    private fun launchRunning(): MainActivity {
        app.graphOverride = TestGraph(app, LiveFixtures.simulatorSurvey(now = System.currentTimeMillis()))
        controller = Robolectric.buildActivity(MainActivity::class.java, Intent(app, MainActivity::class.java)).setup()
        val activity = controller!!.get()
        val end = System.currentTimeMillis() + 10_000
        while (activity.pip?.armed != true) {
            check(System.currentTimeMillis() < end) { "timed out waiting for auto-enter to arm" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        return activity
    }

    private fun ownLaunch(activity: MainActivity) {
        activity.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:app.fieldtick")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun homeWhileASurveyRunsEntersTheWindowOnAndroid12() {
        val activity = launchRunning()
        assertThat(activity.isInPictureInPictureMode).isFalse()
        controller!!.userLeaving()
        assertThat(activity.isInPictureInPictureMode).isTrue()
    }

    @Test fun anOwnLaunchIsNotTheUserLeavingButHomeAfterComingBackIs() {
        val activity = launchRunning()
        ownLaunch(activity)
        controller!!.userLeaving()
        assertThat(activity.isInPictureInPictureMode).isFalse()
        // Back in front: the flag is reset, so Home shrinks the app again.
        controller!!.pause().resume()
        controller!!.userLeaving()
        assertThat(activity.isInPictureInPictureMode).isTrue()
    }

    @Test fun aLaunchThroughAnIntentSenderIsNotTheUserLeavingEither() {
        val activity = launchRunning()
        activity.startIntentSenderForResult(Shadow.newInstanceOf(IntentSender::class.java), 7, null, 0, 0, 0, null)
        controller!!.userLeaving()
        assertThat(activity.isInPictureInPictureMode).isFalse()
    }

    @Test fun withoutASurveyHomeDoesNotEnterTheWindow() {
        app.graphOverride = TestGraph(app, SurveyState())
        controller = Robolectric.buildActivity(MainActivity::class.java, Intent(app, MainActivity::class.java)).setup()
        repeat(30) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) }
        controller!!.userLeaving()
        assertThat(controller!!.get().isInPictureInPictureMode).isFalse()
    }

    @Test @Config(sdk = [35])
    fun intentSenderLaunchesCarryTheNoUserActionMarkWhileArmedOnAndroid13Plus() {
        val activity = launchRunning()
        activity.startIntentSenderForResult(Shadow.newInstanceOf(IntentSender::class.java), 7, null, 0, 0, 0, null)
        val request = checkNotNull(shadowOf(activity).lastIntentSenderRequest) { "nothing was started through the IntentSender" }
        assertThat(request.flagsMask and Intent.FLAG_ACTIVITY_NO_USER_ACTION).isNotEqualTo(0)
        assertThat(request.flagsValues and Intent.FLAG_ACTIVITY_NO_USER_ACTION).isNotEqualTo(0)
    }
}

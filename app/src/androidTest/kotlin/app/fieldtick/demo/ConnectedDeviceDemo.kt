package app.fieldtick.demo

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import org.junit.Test
import org.junit.runner.RunWith

/**
 * FGS type connectedDevice: the survey service keeps the link to the radiation detector alive (here the built-in
 * simulated RC-110, so no hardware is needed) while the app is in the background.
 *
 * Journey: first run -> "Try with simulator" -> live readings -> notification shade (persistent notification with
 * the live dose rate and a Stop action) -> Home (app in background, service keeps running) -> back to the app via
 * the notification -> readings still updating -> Stop from the notification.
 */
@DemoVideo
@RunWith(AndroidJUnit4::class)
class ConnectedDeviceDemo {
    private val d = Demo()

    @Test
    fun connectedDeviceDemo() {
        d.launchApp()
        d.caption("FieldTick: first start. No detector at hand? Use the built-in simulator.")
        d.passOnboardingTo(d.str("ft_setup_ready_simulator"))
        d.caption("The simulator stands in for a Bluetooth / USB / LAN detector", 3_000)
        d.tapRequired(d.text(d.str("ft_setup_ready_simulator")), "Try with simulator")
        d.allowPermissionDialogs()
        d.pause(4_000)

        d.caption("Connected: live dose rate and count rate from the detector", 6_000)

        d.caption("The foreground service keeps the detector link alive. Its notification:", 1_500)
        d.openShade(5_000)
        d.caption("Persistent notification with live reading and Stop button", 4_000)
        d.closeShade()

        d.caption("Leaving the app: the link must keep running in the background", 2_500)
        d.device.pressHome()
        d.pause(10_000)

        d.caption("Back to FieldTick through the notification", 2_000)
        d.openShade(2_000)
        val back = d.find(By.pkg("com.android.systemui").textContains(d.str("app_name")), 4_000)
        if (back != null) back.click() else d.launchApp()
        d.device.waitForIdle()
        d.caption("Readings kept coming while the app was away", 5_000)

        d.caption("The user stops the survey from the notification", 2_000)
        d.openShade(2_000)
        d.tap(d.anyOf(d.str("ft_notif_stop")), 5_000)
        d.pause(2_000)
        d.closeShade()
        d.caption("Survey stopped: the service and its notification are gone", 4_000)
    }
}

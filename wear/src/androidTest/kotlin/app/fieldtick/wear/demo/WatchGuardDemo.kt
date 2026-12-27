package app.fieldtick.wear.demo

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import app.fieldtick.wear.debug.DemoFeedReceiver
import org.junit.Test
import org.junit.runner.RunWith

/**
 * FGS type specialUse (watch guard): while a survey runs on the phone, the watch keeps a foreground service that
 * shows the live reading and alerts the wearer when the phone stops relaying detector readings.
 *
 * Phone messages are replayed in-process by the debug-only DemoFeedReceiver (same entry points as the Data Layer
 * listener), so no paired phone is needed. record.sh grants POST_NOTIFICATIONS beforehand.
 */
@DemoVideo
@RunWith(AndroidJUnit4::class)
class WatchGuardDemo {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx: Context = inst.targetContext
    private val device = UiDevice.getInstance(inst)
    private val main = Handler(Looper.getMainLooper())
    private var toast: Toast? = null

    private fun pause(ms: Long) = SystemClock.sleep(ms)

    private fun caption(text: String, holdMs: Long = 3_000) {
        Log.i("FieldTickDemo", "caption: $text")
        main.post {
            toast?.cancel()
            toast = Toast.makeText(ctx, text, Toast.LENGTH_LONG).also { it.show() }
        }
        pause(holdMs)
    }

    private fun feed(cmd: String, configure: Intent.() -> Unit = {}) {
        DemoFeedReceiver().onReceive(ctx, Intent("app.fieldtick.wear.debug.DEMO").putExtra("cmd", cmd).apply(configure))
    }

    private fun shell(cmd: String) {
        inst.uiAutomation.executeShellCommand(cmd).close()
    }

    private fun swipePage() {
        val w = device.displayWidth
        val h = device.displayHeight
        device.swipe(w * 4 / 5, h / 2, w / 5, h / 2, 12)
        device.waitForIdle()
    }

    @Test
    fun watchGuardDemo() {
        val launch = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)!!
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        ctx.startActivity(launch)
        device.wait(Until.hasObject(By.pkg(ctx.packageName).depth(0)), 15_000)
        caption("FieldTick on the watch: waiting for a survey on the phone", 3_000)

        caption("The phone starts a survey and relays readings: the watch arms its guard", 2_000)
        feed("frame") {
            putExtra("dose", 0.25f)
            putExtra("cps", 19f)
            putExtra("ratio", 1.0f)
        }
        pause(6_000)
        caption("Live reading on the watch", 3_000)

        swipePage()
        swipePage()
        // Scroll the Status page (rotary) until the guard row shows.
        val armed = ctx.getString(ctx.resources.getIdentifier("guard_running", "string", ctx.packageName))
        repeat(8) {
            if (device.hasObject(By.text(armed))) return@repeat
            shell("input rotaryencoder scroll --axis SCROLL,-5")
            pause(600)
        }
        caption("Status page: the watch guard is Armed", 4_000)

        caption("The guard runs as a foreground service: its ongoing notification", 1_500)
        device.pressHome() // watch face; notifications are a swipe up from there
        pause(1_500)
        device.swipe(device.displayWidth / 2, device.displayHeight - 4, device.displayWidth / 2, device.displayHeight / 5, 8)
        device.wait(Until.hasObject(By.pkg("com.google.android.apps.wearable.systemui")), 3_000)
        pause(4_000)
        device.pressHome()
        pause(1_000)
        ctx.startActivity(launch) // back to FieldTick (the alarm screen opens over it)
        device.wait(Until.hasObject(By.pkg(ctx.packageName).depth(0)), 10_000)
        device.waitForIdle()

        caption("Phone goes silent (out of range, battery empty)...", 2_000)
        feed("silent")
        pause(17_000)
        caption("The guard alerts the wearer: the phone stopped relaying readings", 4_000)

        caption("Phone is back: the alert clears", 2_500)
        feed("frame") {
            putExtra("dose", 0.25f)
            putExtra("cps", 19f)
            putExtra("ratio", 1.0f)
        }
        pause(4_000)
        feed("stop")
        caption("Survey ended on the phone: the guard stops itself", 4_000)
    }
}

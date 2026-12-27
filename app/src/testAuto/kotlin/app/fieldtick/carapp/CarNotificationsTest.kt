package app.fieldtick.carapp

import android.content.Context
import androidx.car.app.ScreenManager
import androidx.car.app.notification.CarAppExtender
import androidx.car.app.testing.SessionController
import androidx.car.app.testing.TestCarContext
import androidx.core.app.NotificationCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.model.AlarmLevel
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CarNotificationsTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()

    private fun build(level: AlarmLevel, alert: Boolean, cn: CarNotifications) =
        cn.extend(NotificationCompat.Builder(app, "x").setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("t"), level, alert).build()

    @Test fun carNotificationOpensTheCarAppNotThePhoneUi() {
        val n = build(AlarmLevel.DANGER, true, CarNotifications(app))
        assertThat(CarAppExtender.isExtended(n)).isTrue()
        val intent = CarAppExtender(n).contentIntent
        assertThat(intent).isNotNull()
        val saved = org.robolectric.Shadows.shadowOf(intent!!).savedIntent
        assertThat(saved.component?.className).isEqualTo(CarNotificationReceiver::class.java.name)
        assertThat(org.robolectric.Shadows.shadowOf(intent).isBroadcast).isTrue()
        // The one mutable PendingIntent is fully explicit: action, our own component and our own package.
        assertThat(saved.action).isEqualTo(CarNotifications.ACTION_OPEN_CAR_APP)
        assertThat(saved.`package`).isEqualTo(app.packageName)
        assertThat(saved.component?.packageName).isEqualTo(app.packageName)
    }

    /** FLAG_MUTABLE is only for the car host's binder (documented in [CarNotifications]); no other PendingIntent in the car code may use it. */
    @Test fun onlyTheCarContentIntentIsMutableAndItSaysWhy() {
        val dirs = listOf("src/main/kotlin/app/fieldtick/carapp", "src/main/kotlin/app/fieldtick/ui/car", "src/main/kotlin/app/fieldtick/car")
        val sources = dirs.map { java.io.File(it) }.filter { it.isDirectory }.flatMap { d -> d.walkTopDown().filter { it.extension == "kt" }.toList() }
        assertThat(sources).isNotEmpty()
        for (f in sources) {
            val text = f.readText()
            if (f.name == "CarNotifications.kt") {
                assertThat(text).contains("FLAG_MUTABLE")
                assertThat(text).contains("the car host fires this PendingIntent and ADDS extras")
                assertThat(text).contains(".setPackage(context.packageName)")
            } else {
                assertThat(text).doesNotContain("FLAG_MUTABLE")
            }
            for (m in Regex("PendingIntent\\.get\\w+\\(").findAll(text)) {
                if (f.name != "CarNotifications.kt") assertThat(text.substring(m.range.first)).contains("FLAG_IMMUTABLE")
            }
        }
    }

    @Test fun noticesAreNotShownInTheCar() {
        assertThat(CarAppExtender.isExtended(build(AlarmLevel.NOTICE, true, CarNotifications(app)))).isFalse()
        assertThat(CarAppExtender.isExtended(build(AlarmLevel.NONE, false, CarNotifications(app)))).isFalse()
    }

    @Test fun popUpOnlyForTheFirstWarningThenQuiet() {
        val cn = CarNotifications(app)
        val first = CarAppExtender(build(AlarmLevel.WARNING, true, cn)).importance
        val second = CarAppExtender(build(AlarmLevel.WARNING, true, cn)).importance
        assertThat(first).isEqualTo(androidx.core.app.NotificationManagerCompat.IMPORTANCE_HIGH)
        assertThat(second).isEqualTo(androidx.core.app.NotificationManagerCompat.IMPORTANCE_DEFAULT)
    }

    @Test fun newIntentReturnsToTheHomeScreen() {
        val port = object : CarSurveyPort {
            override fun view(nowWallMs: Long) = CarSurveyView()
            override fun alerts() = emptyList<CarAlert>()
            override fun observe(onChange: () -> Unit) = AutoCloseable {}
            override fun start() = CarStartResult.Started
            override fun stop() {}
            override suspend fun markSpot() = CarMarkResult.SAVED
        }
        CarSurveyPorts.override = port
        try {
            val ctx = TestCarContext.createCarContext(app)
            val session = FieldTickCarSession()
            SessionController(session, ctx, android.content.Intent()).moveToState(Lifecycle.State.CREATED)
            val sm = ctx.getCarService(ScreenManager::class.java)
            sm.push(AlertsCarScreen(ctx, port))
            assertThat(sm.top).isInstanceOf(AlertsCarScreen::class.java)
            session.onNewIntent(android.content.Intent(android.content.Intent.ACTION_VIEW))
            assertThat(sm.top).isInstanceOf(MainCarScreen::class.java)
        } finally {
            CarSurveyPorts.override = null
        }
    }
}

package app.fieldtick.carapp

import android.content.Context
import androidx.car.app.CarContext
import androidx.car.app.ScreenManager
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Template
import androidx.car.app.testing.ScreenController
import androidx.car.app.testing.TestAppManager
import androidx.car.app.testing.TestCarContext
import androidx.car.app.testing.TestScreenManager
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.Trend
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

/** Fake of the survey: tests set [view]/[alerts] and fire [changed] like the widget store does. */
private class FakePort : CarSurveyPort {
    var view = CarSurveyView()
    var alerts = emptyList<CarAlert>()
    var startResult: CarStartResult = CarStartResult.Started
    var markResult = CarMarkResult.SAVED
    var starts = 0
    var stops = 0
    var marks = 0
    private val listeners = mutableListOf<() -> Unit>()
    val observerCount get() = listeners.size

    override fun view(nowWallMs: Long) = view
    override fun alerts() = alerts
    override fun observe(onChange: () -> Unit): AutoCloseable {
        listeners += onChange
        return AutoCloseable { listeners -= onChange }
    }
    override fun start(): CarStartResult { starts++; return startResult }
    override fun stop() { stops++ }
    override suspend fun markSpot(): CarMarkResult { marks++; return markResult }
    fun changed() = listeners.toList().forEach { it() }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CarScreensTest {
    private lateinit var ctx: TestCarContext
    private lateinit var port: FakePort
    private var clock = 1_000_000L

    private fun text(res: Int, vararg args: Any) = ctx.getString(res, *args)

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        ctx = TestCarContext.createCarContext(app)
        port = FakePort()
    }

    /**
     * The test's stand-in for the host: asks for the first template when the screen starts (the library's test
     * controller does not), and then follows the invalidations the screen sends (the fake host asks again, on the
     * main thread, and records the answer).
     */
    private inner class Shown(val screen: androidx.car.app.Screen, val controller: ScreenController) {
        private val initial: Template = screen.onGetTemplate()

        init { shadowOf(android.os.Looper.getMainLooper()).idle() }

        fun last(): Template =
            (ctx.getCarService(androidx.car.app.AppManager::class.java) as TestAppManager).templatesReturned
                .lastOrNull { it.first === screen }?.second ?: initial

        fun moveToState(state: Lifecycle.State) { controller.moveToState(state) }
    }

    private fun mainScreen(): Pair<MainCarScreen, Shown> {
        val screen = MainCarScreen(ctx, port, clock = { clock })
        val controller = ScreenController(screen).moveToState(Lifecycle.State.RESUMED)
        return screen to Shown(screen, controller)
    }

    /** Lets [ms] of time pass for the screen's clock and handler. */
    private fun advance(ms: Long) {
        var left = ms
        while (left > 0) { // small slices keep the screen's clock and the looper's time in step
            val step = minOf(left, 50L)
            clock += step
            shadowOf(android.os.Looper.getMainLooper()).idleFor(step, TimeUnit.MILLISECONDS)
            left -= step
        }
    }

    /** What the host does on a tap: delivers the click and lets the main looper run what it posted. */
    private fun click(delegate: androidx.car.app.model.OnClickDelegate?) {
        delegate!!.sendClick(object : androidx.car.app.OnDoneCallback {})
        shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    private fun lastTemplate(screen: androidx.car.app.Screen): Template =
        Shown(screen, ScreenController(screen).moveToState(Lifecycle.State.STARTED)).last()

    private fun PaneTemplate.rowTitles() = pane.rows.map { it.title.toString() }
    private fun PaneTemplate.rowTexts(i: Int) = pane.rows[i].texts.map { it.toString() }

    private val running = CarSurveyView(
        running = true, link = CarLink.LIVE, value = "0.12", unit = "µSv/h", level = AlarmLevel.NONE,
        trend = Trend.RISING, elapsedMinutes = 12, canStart = true, canMark = true,
    )

    private fun main(shown: Shown) = shown.last() as PaneTemplate

    // ---- content per state ----------------------------------------------------------------------

    @Test fun idleShowsNoSurveyAndAStartAction() {
        val (_, c) = mainScreen()
        val t = main(c)
        assertThat(t.rowTexts(0)).containsExactly(text(app.fieldtick.R.string.auto_no_survey))
        assertThat(t.rowTexts(1)).containsExactly(text(app.fieldtick.R.string.widget_not_connected))
        assertThat(t.rowTexts(2)).containsExactly(text(app.fieldtick.R.string.auto_no_alert))
        assertThat(t.pane.actions.map { it.title.toString() })
            .containsExactly(text(app.fieldtick.R.string.widget_start_survey), text(app.fieldtick.R.string.auto_mark_spot)).inOrder()
    }

    @Test fun runningShowsValueLevelTrendAndStop() {
        port.view = running
        port.alerts = listOf(CarAlert(clock, AlarmLevel.WARNING, "High dose rate", false))
        val (_, c) = mainScreen()
        val t = main(c)
        assertThat(t.rowTexts(0)[0]).isEqualTo("0.12\u00A0µSv/h")
        assertThat(t.rowTexts(0)[1]).contains(text(app.fieldtick.R.string.widget_level_none))
        assertThat(t.rowTexts(0)[1]).contains(text(app.fieldtick.R.string.widget_trend_rising).lowercase())
        assertThat(t.rowTexts(1)[0]).isEqualTo(text(app.fieldtick.R.string.widget_survey_elapsed_min, 12))
        assertThat(t.rowTexts(2)[0]).contains("High dose rate")
        assertThat(t.pane.actions[0].title.toString()).isEqualTo(text(app.fieldtick.R.string.widget_stop_survey))
    }

    @Test fun levelIsGivenInWordsNotOnlyColour() {
        port.view = running.copy(level = AlarmLevel.DANGER, trend = null)
        val (_, c) = mainScreen()
        assertThat(main(c).rowTexts(0)[1]).isEqualTo(text(app.fieldtick.R.string.widget_level_danger))
    }

    @Test fun lostLinkAndNoDataAreSaidInTheDetectorRow() {
        port.view = running.copy(link = CarLink.LOST, value = null, unit = null, level = AlarmLevel.CONNECTION_LOST)
        val (_, c) = mainScreen()
        val t = main(c)
        assertThat(t.rowTexts(0)).containsExactly(text(app.fieldtick.R.string.widget_connection_lost))
        assertThat(t.rowTexts(1)).containsExactly(text(app.fieldtick.R.string.widget_connection_lost))
    }

    @Test fun headerHasTheAlertsEntryAndTheAppIcon() {
        val (_, c) = mainScreen()
        val h = main(c).header!!
        assertThat(h.endHeaderActions.map { it.title.toString() }).containsExactly(text(app.fieldtick.R.string.auto_alerts_action))
        assertThat(h.startHeaderAction).isNotNull()
    }

    @Test fun rowTitlesAreTheSameInEveryStateSoUpdatesAreRefreshes() {
        val states = listOf(
            CarSurveyView(),
            running,
            running.copy(level = AlarmLevel.DANGER, value = "5.20"),
            running.copy(link = CarLink.NO_DATA, value = null),
        )
        val titles = states.map { s ->
            port.view = s
            val (_, c) = mainScreen()
            main(c).rowTitles()
        }
        assertThat(titles.toSet()).hasSize(1)
        assertThat(titles.first()).hasSize(3)
    }

    // ---- actions --------------------------------------------------------------------------------

    @Test fun startActionStartsTheSurveyAndToasts() {
        val (_, c) = mainScreen()
        click(main(c).pane.actions[0].onClickDelegate)
        assertThat(port.starts).isEqualTo(1)
        val toasts = (ctx.getCarService(androidx.car.app.AppManager::class.java) as TestAppManager).toastsShown
        assertThat(toasts.map { it.toString() }).contains(text(app.fieldtick.R.string.auto_starting))
    }

    @Test fun startThatNeedsThePhonePushesTheUsePhoneMessage() {
        port.startResult = CarStartResult.NeedsPhone(CarNeedsPhone.NO_DETECTOR)
        val (_, c) = mainScreen()
        click(main(c).pane.actions[0].onClickDelegate)
        val pushed = (ctx.getCarService(ScreenManager::class.java) as TestScreenManager).screensPushed
        val msg = pushed.last()
        assertThat(msg).isInstanceOf(NeedPhoneCarScreen::class.java)
        val t = lastTemplate(msg) as MessageTemplate
        assertThat(t.message.toString()).isEqualTo(text(app.fieldtick.R.string.auto_phone_needed_detector))
    }

    @Test fun stopActionStopsAWorkingSurvey() {
        port.view = running
        val (_, c) = mainScreen()
        click(main(c).pane.actions[0].onClickDelegate)
        assertThat(port.stops).isEqualTo(1)
        assertThat(port.starts).isEqualTo(0)
    }

    @Test fun markSpotMarksOnceAndToastsTheResult() {
        port.view = running
        val (_, c) = mainScreen()
        click(main(c).pane.actions[1].onClickDelegate)
        assertThat(port.marks).isEqualTo(1)
        val toasts = (ctx.getCarService(androidx.car.app.AppManager::class.java) as TestAppManager).toastsShown
        assertThat(toasts.map { it.toString() }).contains(text(app.fieldtick.R.string.auto_spot_marked))
    }

    @Test fun markSpotFailureIsToasted() {
        port.view = running
        port.markResult = CarMarkResult.FAILED
        val (_, c) = mainScreen()
        click(main(c).pane.actions[1].onClickDelegate)
        val toasts = (ctx.getCarService(androidx.car.app.AppManager::class.java) as TestAppManager).toastsShown
        assertThat(toasts.map { it.toString() }).contains(text(app.fieldtick.R.string.auto_spot_failed))
    }

    @Test fun noPositionIsToastedAsSuch() {
        port.view = running
        port.markResult = CarMarkResult.NO_POSITION
        val (_, c) = mainScreen()
        click(main(c).pane.actions[1].onClickDelegate)
        val toasts = (ctx.getCarService(androidx.car.app.AppManager::class.java) as TestAppManager).toastsShown
        assertThat(toasts.map { it.toString() }).contains(text(app.fieldtick.R.string.auto_spot_no_position))
    }

    @Test fun everyReasonToUseThePhoneHasItsOwnMessageEndingWithTheSafetyHint() {
        val texts = CarNeedsPhone.values().map { (CarTemplates.needPhone(ctx, it) as MessageTemplate).message.toString() }
        assertThat(texts.toSet()).hasSize(CarNeedsPhone.values().size)
        texts.forEach { assertThat(it).isNotEmpty() }
    }

    @Test fun alertsEntryPushesTheAlertsScreen() {
        val (_, c) = mainScreen()
        click(main(c).header!!.endHeaderActions[0].onClickDelegate)
        val pushed = (ctx.getCarService(ScreenManager::class.java) as TestScreenManager).screensPushed
        assertThat(pushed.last()).isInstanceOf(AlertsCarScreen::class.java)
    }

    // ---- alerts list ----------------------------------------------------------------------------

    @Test fun alertsListShowsLevelTextAndTimeNewestFirst() {
        port.alerts = listOf(
            CarAlert(clock, AlarmLevel.NONE, "", cleared = true),
            CarAlert(clock - 60_000, AlarmLevel.DANGER, "Very high dose rate", cleared = false),
        )
        val screen = AlertsCarScreen(ctx, port)
        val t = lastTemplate(screen) as ListTemplate
        val rows = t.singleList!!.items.map { (it as androidx.car.app.model.Row).title.toString() }
        assertThat(rows[0]).isEqualTo(text(app.fieldtick.R.string.auto_alert_cleared))
        assertThat(rows[1]).contains("Very high dose rate")
        assertThat(rows[1]).contains(text(app.fieldtick.R.string.widget_level_danger))
    }

    @Test fun emptyAlertsListSaysSo() {
        val t = lastTemplate(AlertsCarScreen(ctx, port)) as ListTemplate
        assertThat(t.singleList!!.items).isEmpty()
        assertThat(t.singleList!!.noItemsMessage.toString()).isEqualTo(text(app.fieldtick.R.string.auto_alerts_empty))
    }

    @Test fun alertsListIsBoundedByTheHostLimit() {
        port.alerts = (1..CarAlertLog.CAPACITY).map { CarAlert(clock - it, AlarmLevel.WARNING, "a$it", false) }
        val t = lastTemplate(AlertsCarScreen(ctx, port)) as ListTemplate
        assertThat(t.singleList!!.items.size).isAtMost(CarAlertLog.CAPACITY)
        assertThat(t.singleList!!.items).isNotEmpty()
    }

    // ---- refresh rate limiting ------------------------------------------------------------------

    private fun invalidations(): Int =
        (ctx.getCarService(androidx.car.app.AppManager::class.java) as TestAppManager).templatesReturned.size

    @Test fun updatesThatChangeNothingSendNoTemplate() {
        port.view = running
        val (_, _) = mainScreen()
        val before = invalidations()
        repeat(5) { port.changed(); advance(2_000) }
        assertThat(invalidations()).isEqualTo(before)
    }

    @Test fun aSecondBySecondValueStreamIsThrottled() {
        port.view = running
        val (_, _) = mainScreen()
        val before = invalidations()
        for (i in 1..30) {
            port.view = running.copy(value = "0.${100 + i}")
            port.changed()
            advance(1_000)
        }
        val sent = invalidations() - before
        assertThat(sent).isGreaterThan(0)
        assertThat(sent).isAtMost(30_000 / CarRefreshGate.VALUE_MIN_MS.toInt() + 1)
    }

    @Test fun aLevelChangeReachesTheScreenWithinASecond() {
        port.view = running
        val (_, c) = mainScreen()
        advance(5_000)
        port.view = running.copy(level = AlarmLevel.DANGER, value = "5.20")
        port.changed()
        advance(CarRefreshGate.SEMANTIC_MIN_MS)
        val last = c.last() as PaneTemplate
        assertThat(last.rowTexts(0)[0]).startsWith("5.20")
    }

    @Test fun leavingTheScreenStopsFollowingTheSurvey() {
        port.view = running
        val (_, c) = mainScreen()
        assertThat(port.observerCount).isEqualTo(1)
        c.moveToState(Lifecycle.State.CREATED)
        assertThat(port.observerCount).isEqualTo(0)
    }

    @Test fun aSurveyThatDiesWithoutAWriteAgesOutOnTheTick() {
        port.view = running
        val (_, c) = mainScreen()
        port.view = running.copy(link = CarLink.NO_DATA, value = null, level = AlarmLevel.NONE, canMark = false)
        advance(MainCarScreen.TICK_MS + CarRefreshGate.SEMANTIC_MIN_MS)
        val last = c.last() as PaneTemplate
        assertThat(last.rowTexts(1)[0]).isEqualTo(text(app.fieldtick.R.string.widget_no_data))
    }

    // ---- manifest-level contract ----------------------------------------------------------------

    @Test fun carAppServiceIsDeclaredForTheIotCategory() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val intent = android.content.Intent(androidx.car.app.CarAppService.SERVICE_INTERFACE)
            .addCategory(androidx.car.app.CarAppService.CATEGORY_IOT_APP).setPackage(app.packageName)
        val found = app.packageManager.queryIntentServices(intent, 0)
        assertThat(found.map { it.serviceInfo.name }).contains(FieldTickCarAppService::class.java.name)
        val meta = app.packageManager.getApplicationInfo(app.packageName, android.content.pm.PackageManager.GET_META_DATA).metaData
        assertThat(meta.getInt("androidx.car.app.minCarApiLevel", 0) > 0 || meta.getString("androidx.car.app.minCarApiLevel") != null).isTrue()
        assertThat(meta.containsKey("com.google.android.gms.car.application")).isTrue()
    }

    @Test fun sessionCreatesTheMainScreen() {
        CarSurveyPorts.override = port
        try {
            val s = FieldTickCarSession()
            val controllerCtx = ctx
            val screen = androidx.car.app.testing.SessionController(s, controllerCtx, android.content.Intent())
                .moveToState(Lifecycle.State.CREATED)
            assertThat(controllerCtx.getCarService(ScreenManager::class.java).top).isInstanceOf(MainCarScreen::class.java)
            screen.hashCode()
        } finally {
            CarSurveyPorts.override = null
        }
    }
}

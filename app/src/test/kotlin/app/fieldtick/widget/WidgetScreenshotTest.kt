package app.fieldtick.widget

import android.app.Application
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceTheme
import androidx.glance.appwidget.ExperimentalGlanceRemoteViewsApi
import androidx.glance.appwidget.GlanceRemoteViews
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.R
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.Trend
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The home-screen widget at the picker sizes, light and dark (local only; pictures go to build/outputs/roborazzi). */
@OptIn(ExperimentalGlanceRemoteViewsApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h800dp-xxhdpi")
class WidgetScreenshotTest {
    private val now = 1_766_570_400_000L

    private fun live(level: AlarmLevel = AlarmLevel.NONE, value: String = "0.12", trend: Trend? = Trend.STEADY) = WidgetSnapshot(
        updatedAtWallMs = now, connection = WidgetConnection.LIVE, surveyRunning = true, surveyStartedWallMs = now - 72 * 60_000L,
        value = value, unit = "\u03BCSv/h", level = level, trend = trend,
    )

    private fun render(name: String, snapshot: WidgetSnapshot, size: DpSize) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val views = runBlocking {
            GlanceRemoteViews().compose(context, size) { GlanceTheme { WidgetContent(snapshot, now, startNeedsApp = false) } }.remoteViews
        }
        val d = context.resources.displayMetrics.density
        val activity = org.robolectric.Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup().get()
        val parent = FrameLayout(activity)
        parent.addView(views.apply(activity, parent))
        activity.setContentView(parent, ViewGroup.LayoutParams((size.width.value * d).toInt(), (size.height.value * d).toInt()))
        parent.measure(
            View.MeasureSpec.makeMeasureSpec((size.width.value * d).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((size.height.value * d).toInt(), View.MeasureSpec.EXACTLY),
        )
        parent.layout(0, 0, parent.measuredWidth, parent.measuredHeight)
        parent.captureRoboImage("build/outputs/roborazzi/$name.png")
    }

    private val small = DpSize(110.dp, 40.dp)
    private val medium = DpSize(110.dp, 110.dp)
    private val wide = DpSize(180.dp, 110.dp)
    private val xwide = DpSize(360.dp, 110.dp)

    @Test fun light_sizes() {
        render("widget_small_light", live(), small)
        render("widget_small_danger_light", live(AlarmLevel.DANGER, "12.3", Trend.RISING), small)
        render("widget_medium_danger_light", live(AlarmLevel.DANGER, "12.3", Trend.RISING), medium)
        render("widget_medium_light", live(trend = Trend.RISING), medium)
        render("widget_wide_light", live(trend = Trend.RISING), wide)
        render("widget_wide_danger_light", live(AlarmLevel.DANGER, "12.3", Trend.RISING), wide)
        render("widget_xwide_light", live(AlarmLevel.NOTICE, "0.85", Trend.RISING), xwide)
        render("widget_wide_warning_light", live(AlarmLevel.WARNING, "3.40", Trend.RISING), medium)
        render("widget_wide_idle_light", WidgetSnapshot.IDLE.copy(updatedAtWallMs = now), wide)
        render("widget_medium_lost_light", live().copy(connection = WidgetConnection.LOST, level = AlarmLevel.CONNECTION_LOST), medium)
    }

    @Config(qualifiers = "w400dp-h800dp-night-xxhdpi")
    @Test fun dark_sizes() {
        render("widget_small_dark", live(), small)
        render("widget_small_danger_dark", live(AlarmLevel.DANGER, "12.3", Trend.RISING), small)
        render("widget_medium_danger_dark", live(AlarmLevel.DANGER, "12.3", Trend.RISING), medium)
        render("widget_medium_dark", live(AlarmLevel.NOTICE, "0.85", Trend.RISING), medium)
        render("widget_wide_dark", live(), wide)
        render("widget_wide_danger_dark", live(AlarmLevel.DANGER, "12.3", Trend.RISING), wide)
        render("widget_xwide_dark", live(AlarmLevel.NOTICE, "0.85", Trend.RISING), xwide)
        render("widget_wide_idle_dark", WidgetSnapshot.IDLE.copy(updatedAtWallMs = now), wide)
    }

    @Config(qualifiers = "cs-w400dp-h800dp-xxhdpi")
    @Test fun lost_cs() {
        render("widget_medium_lost_cs_light", live().copy(connection = WidgetConnection.LOST, level = AlarmLevel.CONNECTION_LOST), medium)
    }

    @Config(qualifiers = "w400dp-h800dp-night-xxhdpi")
    @Test fun lost_dark() {
        render("widget_medium_lost_dark", live().copy(connection = WidgetConnection.LOST, level = AlarmLevel.CONNECTION_LOST), medium)
    }

    /** The level word is one line at 12 sp in a 2x2 widget, so it has to stay short ("Connection lost" was cut to "Connection..."). */
    @Test fun levelWordsFitTheTwoByTwoWidgetInEveryLanguage() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        for (tag in listOf("en", "cs", "sk")) {
            val cfg = android.content.res.Configuration(base.resources.configuration).apply { setLocale(java.util.Locale.forLanguageTag(tag)) }
            val c = base.createConfigurationContext(cfg)
            for (id in listOf(R.string.widget_level_none, R.string.widget_level_notice, R.string.widget_level_warning, R.string.widget_level_danger, R.string.widget_level_lost)) {
                org.junit.Assert.assertTrue("$tag ${c.getString(id)}", c.getString(id).length <= 12)
            }
        }
    }

    /** Padding follows the launcher corner radius, but never eats the 110 dp height. */
    @Test fun cornerInsetFollowsTheRadiusWithinBounds() {
        assertEquals(4f, WidgetInsets.inset(8.dp).value, 0.001f)
        assertEquals(16 * 0.29f, WidgetInsets.inset(16.dp).value, 0.001f)
        assertEquals(28 * 0.29f, WidgetInsets.inset(28.dp).value, 0.001f)
        assertEquals(10f, WidgetInsets.inset(100.dp).value, 0.001f)
        val inset = WidgetInsets.cornerInset(ApplicationProvider.getApplicationContext<Context>())
        assertTrue(inset.value in 4f..10f)
    }
}

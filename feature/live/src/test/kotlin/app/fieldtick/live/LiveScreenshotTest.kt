package app.fieldtick.live

import android.content.res.Resources
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.model.DisplayConfig
import app.fieldtick.model.HeroValue
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Screenshot catalogue of the Live screen. Record with
 * `./gradlew :feature:live:testDebugUnitTest -Proborazzi.test.record=true`; images land in
 * `feature/live/build/outputs/roborazzi/`. A curated subset is committed under `feature/live/screenshots/`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w400dp-h880dp-xxhdpi")
class LiveScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private fun shoot(
        name: String,
        buildState: (Resources) -> LiveUiState,
        dark: Boolean = false,
        fontScale: Float? = null,
        qualifiers: String? = null,
        screen: Boolean = false,
        settleMs: Long = 2_500,
        beforeCapture: () -> Unit = {},
    ) {
        qualifiers?.let { RuntimeEnvironment.setQualifiers(it) }
        if (dark) RuntimeEnvironment.setQualifiers("+night")
        // Dialogs and sheets are their own windows and ignore a LocalDensity override: scale the real configuration too.
        if (fontScale != null) RuntimeEnvironment.setFontScale(fontScale)
        val state = buildState(RuntimeEnvironment.getApplication().resources)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            FieldTickTheme(
                display = state.display,
                darkTheme = dark,
                colorScheme = if (state.display.sunlightMode) null else if (dark) FieldTickPalettes.dark else FieldTickPalettes.light,
            ) {
                val d = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale ?: d.fontScale)) {
                    Surface(Modifier.fillMaxSize()) {
                        LiveScreen(state, LiveActions())
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(settleMs)
        beforeCapture()
        compose.mainClock.advanceTimeBy(500)
        @OptIn(ExperimentalRoborazziApi::class)
        if (screen) captureScreenRoboImage("build/outputs/roborazzi/$name.png")
        else compose.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")
    }

    @Test fun calm() = shoot("live_calm", { LiveSamples.calm() })
    @Test fun calmDark() = shoot("live_calm_dark", { LiveSamples.calm() }, dark = true)
    @Test fun cpsHero() = shoot("live_cps_hero", { LiveSamples.calm(DisplayConfig(hero = HeroValue.CPS)) })
    @Test fun notice() = shoot("live_notice_hotspot", { LiveSamples.notice(it) })
    @Test fun noticeDark() = shoot("live_notice_dark", { LiveSamples.notice(it) }, dark = true)
    @Test fun warning() = shoot("live_warning", { LiveSamples.danger(it).copy(reduceMotion = false) })
    @Test fun danger() = shoot("live_danger_100", { LiveSamples.extreme(it) })
    @Test fun dangerAcknowledged() = shoot(
        "live_warning_acknowledged",
        { res -> LiveSamples.danger(res).let { it.copy(alarms = it.alarms.copy(acknowledged = true)) } },
    )
    @Test fun connectionLost() = shoot("live_connection_lost", { LiveSamples.connectionLost(it) })
    @Test fun connectionLostDark() = shoot("live_connection_lost_dark", { LiveSamples.connectionLost(it) }, dark = true)
    @Test fun reconnecting() = shoot("live_reconnecting", { LiveSamples.reconnecting().copy(reduceMotion = false) })
    @Test fun connecting() = shoot("live_connecting", { LiveSamples.connecting().copy(reduceMotion = false) })
    @Test fun disconnected() = shoot("live_disconnected", { LiveSamples.disconnected() })
    @Test fun simulator() = shoot("live_simulator", { LiveSamples.simulator(it) })
    @Test fun backgroundCapture() = shoot("live_background_capture", { LiveSamples.backgroundCapture() })
    @Test fun noBackground() = shoot("live_no_background", { LiveSamples.noBackground() })
    @Test fun unsteadyBackground() = shoot("live_background_unsteady", { LiveSamples.unsteadyBackground() })
    @Test fun unsteadyBackgroundCs360() = shoot("live_background_unsteady_cs_360", { LiveSamples.unsteadyBackground() }, qualifiers = "cs-w360dp-h740dp-xxhdpi")
    @Test fun notificationsBlocked() = shoot("live_notifications_blocked", { LiveSamples.calm().copy(alarmNotificationsBlocked = true) })
    @Test fun rockMeasuring() = shoot("live_rock_measuring", { LiveSamples.rockMeasuring() }, screen = true)
    @Test fun rockResult() = shoot("live_rock_result", { LiveSamples.rockResult(it) }, screen = true)
    @Test fun sunlight() = shoot("live_sunlight", { LiveSamples.notice(it, DisplayConfig(sunlightMode = true)) })
    @Test fun sunlightDark() = shoot("live_sunlight_dark", { LiveSamples.calm(DisplayConfig(sunlightMode = true)) }, dark = true)
    @Test fun glove() = shoot("live_glove", { LiveSamples.notice(it, DisplayConfig(gloveMode = true)) })
    @Test fun landscape() = shoot("live_landscape", { LiveSamples.notice(it) }, qualifiers = "w880dp-h400dp-land-xxhdpi")
    @Test fun landscapeCalm() = shoot("live_landscape_calm", { LiveSamples.calm() }, qualifiers = "w880dp-h400dp-land-xxhdpi")
    @Test fun landscapeLost() = shoot("live_landscape_lost", { LiveSamples.connectionLost(it) }, qualifiers = "w880dp-h400dp-land-xxhdpi", dark = true)
    @Test fun tablet() = shoot("live_tablet", { LiveSamples.danger(it) }, qualifiers = "w840dp-h900dp-xhdpi")
    @Test fun fontScale130() = shoot("live_font_130", { LiveSamples.notice(it) }, fontScale = 1.3f, qualifiers = "w360dp-h780dp-xxhdpi")
    @Test fun fontScale150() = shoot("live_font_150", { LiveSamples.notice(it) }, fontScale = 1.5f, qualifiers = "w360dp-h780dp-xxhdpi")
    @Test fun fontScale200() = shoot("live_font_200", { LiveSamples.notice(it) }, fontScale = 2.0f, qualifiers = "w360dp-h1600dp-xxhdpi")
    @Test fun fontScale200Dark() = shoot("live_font_200_dark", { LiveSamples.calm() }, fontScale = 2.0f, dark = true, qualifiers = "w360dp-h1600dp-xxhdpi")
    @Test fun smallWidth() = shoot("live_small_360", { LiveSamples.danger(it) }, qualifiers = "w360dp-h740dp-xxhdpi")
    @Test fun notice411() = shoot("live_notice_411", { LiveSamples.notice(it) }, qualifiers = "w411dp-h915dp-xxhdpi")

    // Czech and Slovak locales: verify longer labels, single-line anomaly pill and localised alarm texts.
    /** large phone width: the banner takes its space from the hero, so tiles/chart don't move (compare live_calm_448). */
    @Test fun calm448() = shoot("live_calm_448", { LiveSamples.calm() }, qualifiers = "w448dp-h997dp-xxhdpi")
    @Test fun notice448() = shoot("live_notice_448", { LiveSamples.notice(it) }, qualifiers = "w448dp-h997dp-xxhdpi")
    @Test fun noticeCs() = shoot("live_notice_hotspot_cs", { LiveSamples.notice(it) }, qualifiers = "+cs")
    @Test fun noticeCs360() = shoot("live_notice_cs_360", { LiveSamples.notice(it) }, qualifiers = "cs-w360dp-h740dp-xxhdpi")
    @Test fun noticeSk() = shoot("live_notice_hotspot_sk", { LiveSamples.notice(it) }, qualifiers = "+sk")
    @Test fun noticeSk360() = shoot("live_notice_sk_360", { LiveSamples.notice(it) }, qualifiers = "sk-w360dp-h740dp-xxhdpi")
    @Test fun calmSk360() = shoot("live_calm_sk_360", { LiveSamples.calm() }, qualifiers = "sk-w360dp-h740dp-xxhdpi")
    @Test fun noticeSkFont130() = shoot("live_notice_sk_font_130", { LiveSamples.notice(it) }, fontScale = 1.3f, qualifiers = "sk-w360dp-h780dp-xxhdpi")
    @Test fun noticeSkFont150() = shoot("live_notice_sk_font_150", { LiveSamples.notice(it) }, fontScale = 1.5f, qualifiers = "sk-w360dp-h780dp-xxhdpi")
    @Test fun warningSk() = shoot("live_warning_sk", { LiveSamples.danger(it).copy(reduceMotion = false) }, qualifiers = "+sk")
    @Test fun dangerSk() = shoot("live_danger_sk", { LiveSamples.extreme(it) }, qualifiers = "+sk")
    @Test fun reconnectingCs() = shoot("live_reconnecting_cs", { LiveSamples.reconnecting() }, qualifiers = "+cs")
    @Test fun backgroundCaptureCs() = shoot("live_background_capture_cs", { LiveSamples.backgroundCapture() }, qualifiers = "+cs")
    @Test fun rockResultCs() = shoot("live_rock_result_cs", { LiveSamples.rockResult(it) }, qualifiers = "+cs", screen = true)

    @Test fun chartScrub() = shoot("live_chart_scrub", { LiveSamples.notice(it) }, qualifiers = "w400dp-h1400dp-xxhdpi") {
        compose.onNode(hasContentDescription("Chart of", substring = true)).performTouchInput {
            down(center.copy(x = width * 0.6f))
            moveBy(androidx.compose.ui.geometry.Offset(width * 0.2f, 0f))
        }
    }
}

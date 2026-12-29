package app.fieldtick.ui.shell

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.FieldTickApp
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.designsystem.ProvideTickingNow
import app.fieldtick.engine.SurveyState
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.DisplayConfig
import app.fieldtick.settings.SettingsDestination
import app.fieldtick.ui.adaptive.ProvideAdaptiveInfo
import app.fieldtick.ui.live.LiveFixtures
import app.fieldtick.ui.map.LocalMapSurface
import app.fieldtick.ui.map.MapFocus
import app.fieldtick.ui.nav.AppNavigator
import app.fieldtick.ui.nav.Route
import app.fieldtick.ui.nav.Tab
import app.fieldtick.ui.nav.rememberAppNavigator
import app.fieldtick.ui.nav.toRoute
import kotlinx.coroutines.flow.receiveAsFlow
import app.fieldtick.ui.onboarding.OnboardingRoute
import app.fieldtick.ui.onboarding.PermissionsRoute
import app.fieldtick.ui.onboarding.ReadyScreen
import app.fieldtick.settings.ui.SafetyScreen
import com.github.takahirom.roborazzi.captureRoboImage
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The app shell under Robolectric with a fake survey (simulator-like state), fake commands and a
 * placeholder map surface (MapLibre needs GL). Screenshots: `./gradlew :app:testDebugUnitTest
 * -Proborazzi.test.record=true --tests '*AppShellTest*'` → app/build/outputs/roborazzi/.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class AppShellTest {
    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private val app: FieldTickApp = ApplicationProvider.getApplicationContext()
    private lateinit var navigator: AppNavigator

    @After fun tearDown() {
        app.graphOverride = null
    }

    private fun graph(state: SurveyState = LiveFixtures.simulatorSurvey(now = LiveFixtures.NOW)): TestGraph =
        TestGraph(app, state).also { app.graphOverride = it }

    /**
     * Screenshot tests of the live tab: the badge's infinite shape animation would otherwise be sampled at a moment that depends on
     * real time, so the image differs run to run. With the clock frozen from the first frame the animation is at the same phase.
     */
    private var freezeClock = false

    private fun setShell(display: DisplayConfig = DisplayConfig(dynamicColor = false), dark: Boolean = false, alarm: AlarmLevel = AlarmLevel.NONE) {
        if (freezeClock) compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalMapSurface provides { _, m -> FakeMap(m) }) {
                FieldTickTheme(display = display, darkTheme = dark, colorScheme = if (display.sunlightMode) null else if (dark) FieldTickPalettes.dark else FieldTickPalettes.light) {
                    ProvideTickingNow(clock = { LiveFixtures.NOW }) {
                        navigator = rememberAppNavigator()
                        ProvideAdaptiveInfo { AppShell(ShellState(loaded = true, display = display, alarm = alarm), navigator = navigator) }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun shot(name: String) {
        compose.mainClock.advanceTimeBy(1_500)
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/shell_$name.png")
    }

    @Test
    fun `every tab renders`() {
        graph()
        setShell()
        for (tab in Tab.entries) {
            compose.onNodeWithTag("tab_${tab.name.lowercase()}").performClick()
            compose.waitForIdle()
            assertThat(navigator.tab).isEqualTo(tab)
            assertThat(navigator.current).isEqualTo(tabRoot(tab))
        }
    }

    @Test
    fun `live alarm badge has a localized content description`() {
        graph()
        setShell(alarm = AlarmLevel.DANGER)
        compose.onNodeWithTag("tab_settings").performClick()
        compose.onNodeWithContentDescription("FieldTick: HIGH ALARM").assertExists()
    }

    @Test
    fun `a find that does not exist leaves the detail page instead of spinning`() {
        graph()
        setShell()
        // From another tab, like a find link: the page closes itself while the cross-tab jump is still animating
        // (the frame that animation ends used to crash NavDisplay, see PageShownTest).
        compose.runOnIdle { navigator.navigateIn(Tab.SETTINGS, Route.Settings) }
        compose.waitForIdle()
        compose.runOnIdle { navigator.navigateIn(Tab.RECORDS, Route.FindDetail(Long.MAX_VALUE)) }
        // "Not found" arrives from the database on its own executor (Compose idling does not cover it), then the page waits
        // for its enter transition before it leaves: wait for the navigation itself, not for an idle moment.
        compose.waitUntil(10_000) { navigator.current == Route.Records }
        compose.runOnIdle { assertThat(navigator.current).isEqualTo(Route.Records) }
    }

    @Test
    fun `every destination renders and back returns through the tab to Live`() {
        graph()
        setShell()
        val pages = listOf(
            Tab.RECORDS to Route.SessionDetail(1),
            Tab.SPECTRUM to Route.SpectrumList, Tab.SPECTRUM to Route.SpectrumSnapshot(1),
            Tab.MAP to Route.OfflineMaps,
        ) + SettingsDestination.entries.filter { it != SettingsDestination.ROOT }.map { Tab.SETTINGS to it.toRoute() } +
            listOf(Tab.SETTINGS to Route.Safety, Tab.SETTINGS to Route.Debug)
        for ((tab, route) in pages) {
            compose.runOnIdle { navigator.navigateIn(tab, route) }
            compose.waitForIdle()
            assertThat(navigator.current).isEqualTo(route)
        }
        // Back: settings pages pop one by one, then the tab root returns to Live.
        compose.runOnIdle { while (navigator.tab == Tab.SETTINGS) navigator.back() }
        compose.waitForIdle()
        assertThat(navigator.tab).isEqualTo(Tab.LIVE)
        assertThat(navigator.backStack).containsExactly(Route.Live)
    }

    @Test
    fun `re-selecting a tab pops it to its root and sub-pages survive tab switches`() {
        graph()
        setShell()
        compose.runOnIdle { navigator.navigateIn(Tab.SETTINGS, Route.Device) }
        compose.onNodeWithTag("tab_map").performClick()
        compose.onNodeWithTag("tab_settings").performClick()
        compose.waitForIdle()
        assertThat(navigator.current).isEqualTo(Route.Device)
        compose.onNodeWithTag("tab_settings").performClick()
        compose.waitForIdle()
        assertThat(navigator.current).isEqualTo(Route.Settings)
    }

    @Test
    fun `notification request resets to Live and navigate-to opens the map`() {
        val g = graph()
        val requests = kotlinx.coroutines.channels.Channel<AppRequest>(8)
        if (freezeClock) compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalMapSurface provides { _, m -> FakeMap(m) }) {
                FieldTickTheme(colorScheme = FieldTickPalettes.light) {
                    navigator = rememberAppNavigator()
                    ProvideAdaptiveInfo {
                        AppShell(
                            ShellState(loaded = true),
                            requests = requests.receiveAsFlow(),
                            onMapFocus = { g.mapFocus.value = it },
                            navigator = navigator,
                        )
                    }
                }
            }
        }
        requests.trySend(AppRequest.NavigateTo(MapFocus.Target(50.0, 12.0, "Find 1")))
        compose.waitForIdle()
        assertThat(navigator.tab).isEqualTo(Tab.MAP)
        assertThat(g.mapFocus.value).isEqualTo(MapFocus.Target(50.0, 12.0, "Find 1"))
        compose.runOnIdle { navigator.navigateIn(Tab.SETTINGS, Route.About) }
        requests.trySend(AppRequest.OpenLive)
        compose.waitForIdle()
        assertThat(navigator.tab).isEqualTo(Tab.LIVE)
        compose.runOnIdle { navigator.selectTab(Tab.SETTINGS) }
        assertThat(navigator.current).isEqualTo(Route.Settings)
    }

    /** The shell with a switchable picture-in-picture flag (what MainActivity's PiP mode feeds it). */
    private fun setShellWithPip(pip: androidx.compose.runtime.State<Boolean>) {
        if (freezeClock) compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalMapSurface provides { _, m -> FakeMap(m) }) {
                FieldTickTheme(colorScheme = FieldTickPalettes.light) {
                    ProvideTickingNow(clock = { LiveFixtures.NOW }) {
                        navigator = rememberAppNavigator()
                        ProvideAdaptiveInfo {
                            AppShell(ShellState(loaded = true), navigator = navigator, inPictureInPicture = pip.value)
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun `picture-in-picture shows only the live view and expanding returns to the same page`() {
        graph()
        val pip = androidx.compose.runtime.mutableStateOf(false)
        setShellWithPip(pip)
        compose.runOnIdle { navigator.navigateIn(Tab.SETTINGS, Route.Device) }
        compose.waitForIdle()

        compose.runOnIdle { pip.value = true }
        compose.waitForIdle()
        compose.onNodeWithTag("live_pip").assertExists()
        // No navigation, toolbars or pages in the small window.
        compose.onNodeWithTag("tab_settings").assertDoesNotExist()
        compose.onNodeWithTag("tab_live").assertDoesNotExist()

        compose.runOnIdle { pip.value = false }
        compose.waitForIdle()
        compose.onNodeWithTag("live_pip").assertDoesNotExist()
        compose.onNodeWithTag("tab_settings").assertExists()
        assertThat(navigator.tab).isEqualTo(Tab.SETTINGS)
        assertThat(navigator.current).isEqualTo(Route.Device)
        // Back still walks the same stack it did before the window shrank.
        compose.runOnIdle { navigator.back() }
        compose.waitForIdle()
        assertThat(navigator.current).isEqualTo(Route.Settings)
    }

    // ---- screenshots --------------------------------------------------------------------------------

    @Test
    @Config(qualifiers = "w240dp-h180dp-xxhdpi")
    fun `shot picture-in-picture window`() {
        freezeClock = true
        graph()
        setShellWithPip(androidx.compose.runtime.mutableStateOf(true))
        compose.onNodeWithTag("live_pip").assertExists()
        shot("pip")
    }

    @Test
    fun `shot live tab simulator`() {
        freezeClock = true
        graph()
        setShell()
        shot("live")
    }

    @Test
    fun `shot live tab dark`() {
        freezeClock = true
        graph()
        setShell(dark = true)
        shot("live_dark")
    }

    @Test
    fun `shot live tab sunlight glove`() {
        freezeClock = true
        graph()
        setShell(display = DisplayConfig(sunlightMode = true, gloveMode = true, dynamicColor = false))
        shot("live_sunlight_glove")
    }

    @Test
    fun `shot live tab disconnected`() {
        freezeClock = true
        graph(SurveyState())
        setShell()
        shot("live_disconnected")
    }

    @Test
    fun `shot map tab`() {
        graph()
        setShell()
        compose.onNodeWithTag("tab_map").performClick()
        shot("map")
    }

    @Test
    fun `shot map navigate to find`() {
        val g = graph()
        g.mapFocus.value = MapFocus.Target(50.2135, 12.8702, "Uraninite vein")
        setShell()
        compose.onNodeWithTag("tab_map").performClick()
        shot("map_navigate")
    }

    @Test
    fun `shot settings tab`() {
        graph()
        setShell()
        compose.onNodeWithTag("tab_settings").performClick()
        shot("settings")
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp-xxhdpi")
    fun `shot landscape rail`() {
        freezeClock = true
        graph()
        setShell()
        shot("live_landscape")
    }

    @Test
    fun `shot onboarding welcome`() {
        graph()
        compose.setContent {
            FieldTickTheme(colorScheme = FieldTickPalettes.light) { OnboardingRoute(onFinished = {}, onTrySimulator = {}) }
        }
        shot("onboarding_welcome")
    }

    @Test
    fun `shot onboarding safety`() {
        graph()
        compose.setContent {
            FieldTickTheme(colorScheme = FieldTickPalettes.light) { SafetyScreen(onAccept = {}) }
        }
        shot("onboarding_safety")
    }

    @Test
    fun `shot onboarding checklist`() {
        graph()
        compose.setContent {
            FieldTickTheme(colorScheme = FieldTickPalettes.light) { PermissionsRoute(onBack = {}) }
        }
        shot("onboarding_checklist")
    }

    @Test
    fun `shot onboarding ready`() {
        graph()
        compose.setContent {
            FieldTickTheme(colorScheme = FieldTickPalettes.light) {
                ReadyScreen(onFinish = {}, onTrySimulator = {}, onBack = {})
            }
        }
        shot("onboarding_ready")
    }

    private fun tabRoot(tab: Tab): Route = when (tab) {
        Tab.LIVE -> Route.Live
        Tab.MAP -> Route.Map
        Tab.RECORDS -> Route.Records
        Tab.SPECTRUM -> Route.Spectrum
        Tab.SETTINGS -> Route.Settings
    }
}

/** Placeholder for the MapLibre map: a faint topo-like grid. */
@Composable
private fun FakeMap(modifier: Modifier) {
    Box(modifier.background(Color(0xFFE9EEE4)).semantics { testTag = "fake_map" }) {
        Canvas(Modifier.matchParentSize()) {
            val step = 48.dp.toPx()
            var x = 0f
            while (x < size.width) { drawLine(Color(0x22000000), Offset(x, 0f), Offset(x, size.height)); x += step }
            var y = 0f
            while (y < size.height) { drawLine(Color(0x22000000), Offset(0f, y), Offset(size.width, y)); y += step }
        }
        Text("map", Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.outline)
    }
}

private val Int.dp get() = androidx.compose.ui.unit.Dp(this.toFloat())

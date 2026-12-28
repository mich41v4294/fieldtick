package app.fieldtick.ui.shell

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.core.view.WindowCompat
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.FieldTickApp
import app.fieldtick.data.db.Find
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.designsystem.ProvideTickingNow
import app.fieldtick.model.AppearanceMode
import app.fieldtick.model.DisplayConfig
import app.fieldtick.screenshotkit.STATUS_BAR_DP
import app.fieldtick.screenshotkit.SimulatedSystemBars
import app.fieldtick.settings.SettingsDestination
import app.fieldtick.ui.live.LiveFixtures
import app.fieldtick.ui.map.LocalMapSurface
import app.fieldtick.ui.nav.AppNavigator
import app.fieldtick.ui.nav.Route
import app.fieldtick.ui.nav.Tab
import app.fieldtick.ui.nav.rememberAppNavigator
import app.fieldtick.ui.nav.toRoute
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Edge-to-edge: on every screen the status bar is transparent and the screen's own top area (its top
 * app bar, or the screen background) continues behind it in the same colour, also once a collapsing
 * bar has changed colour. Robolectric has no system bars, so the shell runs with simulated insets
 * ([SimulatedSystemBars]) and the test compares the pixels in the status-bar band with those just
 * below it. Captures: `app/build/outputs/statusbar/`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class StatusBarTest {
    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private val app: FieldTickApp = ApplicationProvider.getApplicationContext()
    private lateinit var navigator: AppNavigator

    /** The find [check] adds; the database is one per process, so it is removed again for the tests that follow. */
    private var seededFind: Long? = null

    @After fun tearDown() {
        seededFind?.let { id -> runBlocking { app.graph.dataAsync().finds.delete(id) } }
        app.graphOverride = null
    }

    /** Every top-level and sub screen except the Map tab, whose map deliberately runs under the status bar. */
    private val pages: List<Pair<Tab, Route>> =
        listOf(Tab.LIVE to Route.Live, Tab.RECORDS to Route.Records, Tab.SPECTRUM to Route.Spectrum, Tab.SETTINGS to Route.Settings) +
            listOf(
                Tab.RECORDS to Route.FindDetail(0), Tab.RECORDS to Route.SessionDetail(1),
                Tab.SPECTRUM to Route.SpectrumList, Tab.SPECTRUM to Route.SpectrumSnapshot(1),
                Tab.MAP to Route.OfflineMaps, Tab.LIVE to Route.RockWizard, Tab.LIVE to Route.RockHelp(),
            ) +
            SettingsDestination.entries.filter { it != SettingsDestination.ROOT }.map { Tab.SETTINGS to it.toRoute() } +
            listOf(Tab.SETTINGS to Route.DetectorDetails, Tab.SETTINGS to Route.Safety)

    private fun setShell(display: DisplayConfig, dark: Boolean) {
        TestGraph(app, LiveFixtures.simulatorSurvey(now = System.currentTimeMillis())).also { app.graphOverride = it }
        compose.setContent {
            SimulatedSystemBars()
            CompositionLocalProvider(LocalMapSurface provides { _, m -> Box(m.background(Color(0xFFDDE3D6))) }) {
                FieldTickTheme(
                    display = display,
                    darkTheme = dark,
                    colorScheme = if (display.sunlightMode) null else if (dark) FieldTickPalettes.dark else FieldTickPalettes.light,
                ) {
                    ProvideTickingNow {
                        navigator = rememberAppNavigator()
                        AppShell(ShellState(loaded = true, display = display), navigator = navigator)
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun check(variant: String, display: DisplayConfig = DisplayConfig(dynamicColor = false), dark: Boolean = false) {
        setShell(display, dark)
        // A real find, so the find page is captured rather than closing itself as a missing one would.
        val findId = runBlocking { app.graph.dataAsync().finds.create(Find(wallMs = 1_700_000_000_000, lat = 48.15, lon = 17.11, name = "Find", note = "")) }
            .also { seededFind = it }
        val bad = mutableListOf<String>()
        for ((tab, page) in pages) {
            val route = if (page is Route.FindDetail) Route.FindDetail(findId) else page
            compose.runOnIdle { navigator.navigateIn(tab, route) }
            compose.mainClock.advanceTimeBy(1_500)
            compose.waitForIdle()
            val name = route.toString().substringBefore('(').substringAfterLast('.').substringBefore('@')
            bad += mismatches("${variant}_$name")
            // Scrolled: collapsing top bars switch to their scrolled colour, which must reach behind the status bar too.
            // (Live has no top bar: its content scrolls up to a status band in the screen background, by design.)
            if (route == Route.Live) continue
            val scrollers = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).fetchSemanticsNodes()
            if (scrollers.isNotEmpty()) {
                val px = 600 * app.resources.displayMetrics.density
                compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).onFirst()
                    .performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, px) }
                compose.mainClock.advanceTimeBy(1_000)
                compose.waitForIdle()
                bad += mismatches("${variant}_${name}_scrolled")
            }
        }
        assertWithMessage("status bar colour differs from the screen's top area ($variant)").that(bad).isEmpty()
    }

    /** Saves the capture as [name] and compares the status band with the area just below it at three columns. */
    private fun mismatches(name: String): List<String> {
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        File("build/outputs/statusbar").apply { mkdirs() }.resolve("$name.png")
            .outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val status = (STATUS_BAR_DP * bmp.density / 160f).toInt()
        // Columns right of centre: empty in the status band and in the top padding of every top app bar.
        return listOf(0.55f, 0.7f, 0.85f).mapNotNull { f ->
            val x = (bmp.width * f).toInt()
            val above = bmp.getPixel(x, status / 2)
            val below = bmp.getPixel(x, status + 2)
            if (close(above, below)) null else "$name @x=$x: status bar #${hex(above)} vs top area #${hex(below)}"
        }
    }

    @Test fun light() = check("light")

    @Test fun dark() = check("dark", dark = true)

    @Test fun sunlight() = check("sunlight", display = DisplayConfig(sunlightMode = true, dynamicColor = false))

    /** Icons follow the app theme, not the system: sunlight mode is light even when the system is dark. */
    @Test @Config(qualifiers = "+night")
    fun iconsFollowTheAppTheme() {
        var sunlight by mutableStateOf(true)
        compose.setContent {
            FieldTickTheme(display = DisplayConfig(sunlightMode = sunlight, dynamicColor = false), darkTheme = true) { SystemBarsFollowTheme() }
        }
        compose.waitForIdle()
        val window = compose.activity.window
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        assertWithMessage("dark icons on the light sunlight scheme").that(bars.isAppearanceLightStatusBars).isTrue()
        sunlight = false
        compose.waitForIdle()
        assertWithMessage("light icons on the dark scheme").that(bars.isAppearanceLightStatusBars).isFalse()
    }

    /** Explicit appearance wins over the system night mode for both the app palette and system bars. */
    @Test @Config(qualifiers = "+night")
    fun explicitAppearanceOverridesSystemForStatusBar() {
        var appearance by mutableStateOf(AppearanceMode.LIGHT)
        compose.setContent {
            FieldTickTheme(display = DisplayConfig(appearance = appearance, dynamicColor = false)) {
                SystemBarsFollowTheme()
            }
        }
        compose.waitForIdle()
        val window = compose.activity.window
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        assertWithMessage("explicit light theme on a dark system").that(bars.isAppearanceLightStatusBars).isTrue()
        appearance = AppearanceMode.DARK
        compose.waitForIdle()
        assertWithMessage("explicit dark theme").that(bars.isAppearanceLightStatusBars).isFalse()
    }

    private fun close(a: Int, b: Int): Boolean =
        listOf(16, 8, 0).all { s -> abs(((a shr s) and 0xFF) - ((b shr s) and 0xFF)) <= 3 }

    private fun hex(c: Int) = Integer.toHexString(c and 0xFFFFFF).padStart(6, '0')
}

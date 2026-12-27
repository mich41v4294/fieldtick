package app.fieldtick.ui.shell

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.FieldTickApp
import app.fieldtick.data.db.Find
import app.fieldtick.data.db.Session
import app.fieldtick.data.storage.FileStore
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.designsystem.ProvideTickingNow
import app.fieldtick.model.DisplayConfig
import app.fieldtick.sessions.model.PhotoRef
import app.fieldtick.settings.SettingsDestination
import app.fieldtick.sessions.photo.PhotoLoader
import app.fieldtick.ui.adaptive.AdaptiveInfo
import app.fieldtick.ui.adaptive.LocalAdaptiveInfo
import app.fieldtick.ui.adaptive.Posture
import app.fieldtick.ui.adaptive.ProvideAdaptiveInfo
import app.fieldtick.ui.live.LiveFixtures
import app.fieldtick.ui.map.LocalMapSurface
import app.fieldtick.ui.nav.AppNavigator
import app.fieldtick.ui.nav.Route
import app.fieldtick.ui.nav.Tab
import app.fieldtick.ui.nav.rememberAppNavigator
import app.fieldtick.ui.records.FakeRecordsStore
import app.fieldtick.ui.records.FakeSpectrumDevice
import app.fieldtick.ui.records.LocalRecordsDeps
import app.fieldtick.ui.records.LocalRecordsMapEnabled
import app.fieldtick.ui.records.MemoryRecordsPrefs
import app.fieldtick.ui.records.RecordsDeps
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The shell and the list-detail pairs at the Material 3 window widths (compact 411, medium 600, expanded 840, large
 * 1200 dp), plus a half-open foldable. Window size comes from Robolectric qualifiers (the real `ProvideAdaptiveInfo`
 * path); posture and mid-test resizes use a synthetic [AdaptiveInfo].
 *
 * Screenshots (PNG, never goldens): set `ADAPTIVE_SHOT_DIR` to a directory and they are written there.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class AdaptiveShellTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val tmp = TemporaryFolder()

    private val app: FieldTickApp = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val files by lazy { FileStore(app, tmp.newFolder("f"), tmp.newFolder("c"), null) }
    private val store by lazy { FakeRecordsStore(files) }
    private val deps by lazy {
        RecordsDeps(
            store, files, FakeSpectrumDevice(), MemoryRecordsPrefs(),
            object : PhotoLoader {
                override fun peek(ref: PhotoRef, maxSidePx: Int) = null
                override suspend fun load(ref: PhotoRef, maxSidePx: Int) = null
            },
            scope, null,
        )
    }
    private lateinit var nav: AppNavigator
    private var info by mutableStateOf<AdaptiveInfo?>(null)
    private var sessionId = 0L

    @After fun tearDown() {
        app.graphOverride = null
        scope.cancel()
    }

    private fun seed() {
        val t0 = 1_766_400_000_000L
        sessionId = store.addSession(
            Session(startWallMs = t0, endWallMs = t0 + 3_600_000, deviceSerial = "SIM-0001", deviceModel = "Simulator", name = "Svornost walk", maxDoseRate = 2.0, backgroundMicroSvH = 0.12),
        )
        store.addSession(Session(startWallMs = t0 - 86_400_000, endWallMs = t0 - 80_000_000, deviceSerial = "SIM-0001", deviceModel = "Simulator", name = "Jachymov spoil heap", maxDoseRate = 0.9))
        store.addFind(Find(sessionId = sessionId, wallMs = t0 + 30_000, lat = 50.3702, lon = 12.9102, name = "Torbernite crust", peakDoseRate = 2.0, peakCps = 160.0))
    }

    private fun setShell(synthetic: AdaptiveInfo? = null) {
        app.graphOverride = TestGraph(app, LiveFixtures.simulatorSurvey(now = System.currentTimeMillis()))
        info = synthetic
        compose.setContent {
            CompositionLocalProvider(
                LocalMapSurface provides { _, m -> PlaceholderMap(m) },
                LocalRecordsDeps provides deps,
                LocalRecordsMapEnabled provides false,
            ) {
                FieldTickTheme(display = DisplayConfig(dynamicColor = false), darkTheme = false, colorScheme = FieldTickPalettes.light) {
                    ProvideTickingNow {
                        nav = rememberAppNavigator()
                        val fixed = info
                        if (fixed == null) {
                            ProvideAdaptiveInfo { AppShell(ShellState(loaded = true), navigator = nav) }
                        } else {
                            CompositionLocalProvider(LocalAdaptiveInfo provides fixed) { AppShell(ShellState(loaded = true), navigator = nav) }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun shot(name: String) {
        compose.mainClock.advanceTimeBy(1_500)
        compose.waitForIdle()
        val dir = System.getenv("ADAPTIVE_SHOT_DIR") ?: return
        File(dir).mkdirs()
        File(dir, "$name.png").outputStream().use { compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun openRecords() {
        compose.onNodeWithTag("tab_records").performClick()
        compose.waitForIdle()
    }

    private fun textCount(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().size

    private fun openSession() {
        compose.onAllNodesWithText("Svornost walk").onFirst().performClick()
        compose.waitUntil(10_000) { textCount("Torbernite crust") > 0 }
    }

    // ---- shell navigation per size class ---------------------------------------------------------------

    @Test
    fun `compact width shows the bottom bar`() {
        setShell()
        val root = compose.onRoot().getBoundsInRoot()
        val live = compose.onNodeWithTag("tab_live").getBoundsInRoot()
        assertThat(live.top.value).isGreaterThan(root.height.value / 2)
        shot("shell_compact_w411")
    }

    @Config(qualifiers = "w600dp-h900dp-xhdpi")
    @Test
    fun `medium width shows a rail on the start edge`() {
        setShell()
        val root = compose.onRoot().getBoundsInRoot()
        val live = compose.onNodeWithTag("tab_live").getBoundsInRoot()
        assertThat(live.left.value).isLessThan(120f)
        assertThat(live.top.value).isLessThan(root.height.value / 2)
        assertThat(live.width.value).isLessThan(120f)
        shot("shell_medium_w600")
    }

    @Config(qualifiers = "w840dp-h900dp-xhdpi")
    @Test
    fun `expanded width keeps the narrow rail and still reaches every tab`() {
        setShell()
        assertThat(compose.onNodeWithTag("tab_live").getBoundsInRoot().width.value).isLessThan(120f)
        for (tab in Tab.entries) {
            compose.onNodeWithTag("tab_${tab.name.lowercase()}").performClick()
            compose.waitForIdle()
            assertThat(nav.tab).isEqualTo(tab)
        }
        shot("shell_expanded_w840_settings")
    }

    /** A phone on its side with the largest font: the rail labels are capped, so every tab still fits the short height. */
    @Config(qualifiers = "w891dp-h411dp-land-xhdpi")
    @Test
    fun `landscape phone at font scale 2 keeps every tab inside the rail`() {
        org.robolectric.RuntimeEnvironment.setFontScale(2.0f)
        setShell()
        val root = compose.onRoot().getBoundsInRoot()
        for (tab in Tab.entries) {
            val b = compose.onNodeWithTag("tab_${tab.name.lowercase()}").getBoundsInRoot()
            assertThat(b.left.value).isAtLeast(0f)
            assertThat(b.top.value).isAtLeast(0f)
            assertThat(b.bottom.value).isAtMost(root.bottom.value)
            // Touch target stays at least 48 dp tall.
            assertThat(b.height.value).isAtLeast(48f)
        }
        shot("shell_landscape_font200")
    }

    @Config(qualifiers = "w1200dp-h900dp-xhdpi")
    @Test
    fun `large width shows the labelled expanded rail`() {
        setShell()
        shot("shell_large_w1200")
        // Icon beside the label (wider than tall); the narrow rail stacks them (taller than wide).
        val live = compose.onNodeWithTag("tab_live").getBoundsInRoot()
        assertThat(live.width.value).isGreaterThan(live.height.value)
    }

    // ---- list-detail pairs ------------------------------------------------------------------------------

    @Test
    fun `compact width opens a session as a full page and back returns to the list`() {
        seed()
        setShell()
        openRecords()
        compose.waitUntil(10_000) { textCount("Svornost walk") > 0 }
        assertThat(textCount("Select a session")).isEqualTo(0)
        openSession()
        assertThat(nav.current).isEqualTo(Route.SessionDetail(sessionId))
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        assertThat(nav.current).isEqualTo(Route.Records)
    }

    @Config(qualifiers = "w600dp-h900dp-xhdpi")
    @Test
    fun `medium width keeps one pane`() {
        seed()
        setShell()
        openRecords()
        compose.waitUntil(10_000) { textCount("Svornost walk") > 0 }
        assertThat(textCount("Select a session")).isEqualTo(0)
        shot("records_medium_w600")
    }

    @Config(qualifiers = "w840dp-h900dp-xhdpi")
    @Test
    fun `expanded width shows records list with a placeholder then the session beside it`() {
        seed()
        setShell()
        openRecords()
        compose.waitUntil(10_000) { textCount("Svornost walk") > 0 }
        assertThat(textCount("Select a session")).isEqualTo(1)
        shot("records_expanded_w840_placeholder")
        openSession()
        assertThat(textCount("Select a session")).isEqualTo(0)
        // The list is still on screen beside the detail.
        assertThat(textCount("Jachymov spoil heap")).isEqualTo(1)
        shot("records_expanded_w840_detail")
        // Another row swaps the detail; one back returns to the placeholder, not through every row.
        compose.onAllNodesWithText("Jachymov spoil heap").onFirst().performClick()
        compose.waitForIdle()
        assertThat(nav.stackOf(Tab.RECORDS)).hasSize(2)
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        assertThat(nav.current).isEqualTo(Route.Records)
        assertThat(textCount("Select a session")).isEqualTo(1)
    }

    @Config(qualifiers = "w1200dp-h900dp-xhdpi")
    @Test
    fun `large width records list-detail`() {
        seed()
        setShell()
        openRecords()
        compose.waitUntil(10_000) { textCount("Svornost walk") > 0 }
        openSession()
        shot("records_large_w1200_detail")
    }

    @Config(qualifiers = "w840dp-h900dp-xhdpi")
    @Test
    fun `settings root is the list and a section opens beside it`() {
        setShell()
        compose.onNodeWithTag("tab_settings").performClick()
        compose.waitForIdle()
        assertThat(textCount("Select a setting")).isEqualTo(1)
        shot("settings_expanded_w840_placeholder")
        compose.runOnIdle { nav.openDetail(Route.SettingsSection(SettingsDestination.SOUND)) }
        compose.waitForIdle()
        assertThat(textCount("Select a setting")).isEqualTo(0)
        shot("settings_expanded_w840_section")
        compose.runOnIdle { nav.openDetail(Route.Integrations) }
        compose.waitForIdle()
        assertThat(nav.stackOf(Tab.SETTINGS)).containsExactly(Route.Settings, Route.Integrations).inOrder()
    }

    @Config(qualifiers = "w840dp-h900dp-xhdpi")
    @Test
    fun `group home is a list with a group detail beside it`() {
        setShell()
        compose.onNodeWithTag("tab_settings").performClick()
        compose.runOnIdle { nav.openDetail(Route.GroupHome) }
        compose.waitForIdle()
        assertThat(textCount("Select a group")).isEqualTo(1)
        shot("group_expanded_w840_placeholder")
    }

    // ---- state across resize / fold --------------------------------------------------------------------

    @Test
    fun `back stack and tab survive growing to two panes and shrinking again`() {
        seed()
        setShell(AdaptiveInfo(411, 891))
        openRecords()
        compose.waitUntil(10_000) { textCount("Svornost walk") > 0 }
        openSession()
        val stack = nav.stackOf(Tab.RECORDS)
        compose.runOnIdle { info = AdaptiveInfo(1000, 900) } // unfold
        compose.waitForIdle()
        assertThat(nav.tab).isEqualTo(Tab.RECORDS)
        assertThat(nav.stackOf(Tab.RECORDS)).isEqualTo(stack)
        assertThat(nav.twoPane).isTrue()
        assertThat(textCount("Select a session")).isEqualTo(0)
        compose.runOnIdle { info = AdaptiveInfo(411, 891) } // fold
        compose.waitForIdle()
        assertThat(nav.stackOf(Tab.RECORDS)).isEqualTo(stack)
        assertThat(textCount("Torbernite crust")).isGreaterThan(0)
    }

    @Test
    fun `half-open foldable in tabletop stays single pane with a bar or rail and no split lists`() {
        seed()
        val hinge = Rect(0f, 500f, 900f, 500f)
        setShell(AdaptiveInfo(900, 700, Posture.TABLETOP, hinge))
        openRecords()
        compose.waitUntil(10_000) { textCount("Svornost walk") > 0 }
        assertThat(textCount("Select a session")).isEqualTo(0)
        shot("records_tabletop")
    }

    // ---- keyboard ---------------------------------------------------------------------------------------

    @Test
    fun `ctrl plus digit switches tabs and alt left goes back`() {
        setShell()
        compose.onRoot().performKeyInput { keyDown(Key.CtrlLeft); pressKey(Key.Three); keyUp(Key.CtrlLeft) }
        compose.waitForIdle()
        assertThat(nav.tab).isEqualTo(Tab.RECORDS)
        compose.onRoot().performKeyInput { keyDown(Key.CtrlLeft); pressKey(Key.Comma); keyUp(Key.CtrlLeft) }
        compose.waitForIdle()
        assertThat(nav.tab).isEqualTo(Tab.SETTINGS)
        compose.runOnIdle { nav.navigate(Route.Device) }
        compose.onRoot().performKeyInput { keyDown(Key.AltLeft); pressKey(Key.DirectionLeft); keyUp(Key.AltLeft) }
        compose.waitForIdle()
        assertThat(nav.current).isEqualTo(Route.Settings)
        compose.runOnIdle { nav.navigate(Route.About) }
        compose.onRoot().performKeyInput { pressKey(Key.Escape) }
        compose.waitForIdle()
        assertThat(nav.current).isEqualTo(Route.Settings)
    }
}

@Composable
private fun PlaceholderMap(modifier: Modifier) {
    Box(modifier.background(Color(0xFFE9EEE4)).semantics { testTag = "fake_map" }) {
        Text("map", Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.outline)
    }
}

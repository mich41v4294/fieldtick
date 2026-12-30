package app.fieldtick.ui.map

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.data.CoverageRepository
import app.fieldtick.data.db.AreaKind
import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.geo.Geo
import app.fieldtick.map.LatLon
import app.fieldtick.model.DisplayConfig
import app.fieldtick.model.coverage.GeoPoint
import app.fieldtick.model.coverage.GeoPolygon
import app.fieldtick.geo.LocalProjection
import app.fieldtick.model.terrain.DemGrid
import app.fieldtick.R
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertIsNotEnabled
import app.fieldtick.model.terrain.TerrainInfo
import app.fieldtick.model.terrain.TerrainKind
import app.fieldtick.prefs.UiPrefs
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.cos

/**
 * Capture-only sheets of the area editor and sweep planning cards (editor, saved areas, an area's panel, plan preview on steep ground with
 * contour lines, circle tool, running sweep) in light, dark, Czech at font scale 1.5 and a tablet window. The group proposal cards are
 * not part of this file. Output: `app/build/roborazzi-compare/map_cov_*` with `-Proborazzi.test.compare=true`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class MapCoverageScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var db: FieldTickDatabase
    private lateinit var repo: CoverageRepository
    private val scope = CoroutineScope(Dispatchers.Default.limitedParallelism(1) + SupervisorJob())
    private val proj = LocalProjection(50.0, 14.0)
    private lateinit var c: CoverageSweepController

    /** A hillside rising to the north at 14 degrees around the test area. */
    private object Hill : TerrainSource {
        private val proj = LocalProjection(50.0, 14.0)
        private fun load(): TerrainLoad {
            val cell = 2.0; val rows = 120; val cols = 120
            val dLat = cell / Geo.METERS_PER_DEG_LAT
            val dLon = cell / (Geo.METERS_PER_DEG_LAT * cos(Math.toRadians(50.0)))
            val rise = Math.tan(Math.toRadians(14.0))
            val z = FloatArray(rows * cols) { i -> val r = i / cols; (300 + (rows - r - 0.5) * cell * rise).toFloat() }
            return TerrainLoad(DemGrid(proj.lat(-rows * cell / 2), proj.lon(-cols * cell / 2), dLat, dLon, rows, cols, z), TerrainInfo("test", "Test DEM", 2.0, TerrainKind.NATIONAL, "credit"), savedOnDevice = true)
        }
        override suspend fun cached(areaId: Long, polygon: GeoPolygon, walkSamples: String?) = load()
        override suspend fun fetch(areaId: Long, polygon: GeoPolygon, walkSamples: String?, onProgress: (String) -> Unit) = load()
    }

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), FieldTickDatabase::class.java).allowMainThreadQueries().build()
        repo = CoverageRepository(db, Dispatchers.IO) { 1_000L }
        c = CoverageSweepController(
            scope = scope, repo = { repo }, prefs = flowOf(UiPrefs()), updatePrefs = {}, activeSessionId = { null }, group = MutableStateFlow(null),
            speak = {}, nowMs = { 1_000L + 47 * 60_000L }, tickMs = 3_600_000, ownFix = { null }, terrain = Hill,
        )
        c.start()
        // Let the collectors started above deliver their first values before a test changes state from the test thread:
        // their read-modify-writes could otherwise overwrite the test's change (seen as a flaky "timed out" on CI).
        runBlocking { delay(300) }
        runBlocking(scope.coroutineContext) { }
    }

    @After fun tearDown() { c.stop(); scope.cancel(); db.close() }

    private fun pt(x: Double, y: Double) = proj.toGeo(LocalProjection.Pt(x, y)).let { LatLon(it.lat, it.lon) }
    private fun rect(w: Double, h: Double) = GeoPolygon(listOf(pt(-w / 2, -h / 2), pt(w / 2, -h / 2), pt(w / 2, h / 2), pt(-w / 2, h / 2)).map { GeoPoint(it.lat, it.lon) })
    private fun waitFor(what: String, cond: () -> Boolean) = runBlocking {
        repeat(500) { if (cond()) return@runBlocking; delay(20) }
        error("timed out: $what")
    }

    private fun savedArea(): Long = runBlocking { repo.saveAreaOf("Old dump north", rect(80.0, 50.0), AreaKind.DRAWN)!! }

    private enum class Variant(val dark: Boolean, val qualifiers: String?, val font: Float, val suffix: String) {
        LIGHT(false, null, 1f, "light"), DARK(true, null, 1f, "dark"), CS_FONT(false, "+cs", 1.5f, "cs_font15"), SK_FONT13(false, "+sk", 1.3f, "sk_font13"), TABLET(false, "w1000dp-h700dp-xhdpi", 1f, "tablet")
    }

    private fun shoot(name: String, v: Variant) {
        v.qualifiers?.let { RuntimeEnvironment.setQualifiers(it) }
        if (v.dark) RuntimeEnvironment.setQualifiers("+night")
        RuntimeEnvironment.setFontScale(v.font)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            FieldTickTheme(display = DisplayConfig(dynamicColor = false), darkTheme = v.dark, colorScheme = if (v.dark) FieldTickPalettes.dark else FieldTickPalettes.light) {
                CompositionLocalProvider(LocalInspectionMode provides true) {
                    Box(Modifier.fillMaxSize().background(if (v.dark) Color(0xFF22301E) else Color(0xFFE8EBD9))) {
                        Column(Modifier.align(Alignment.BottomStart).widthIn(max = 560.dp).padding(4.dp)) { CoverageBottomCard(c) }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/map_cov_${name}_${v.suffix}.png")
    }

    /** Like [shoot] but captures the dialog window (the sweep end dialog is a Compose dialog, not part of the activity content). */
    private fun shootDialog(name: String, v: Variant, pace: app.fieldtick.model.coverage.Pace? = null) {
        v.qualifiers?.let { RuntimeEnvironment.setQualifiers(it) }
        if (v.dark) RuntimeEnvironment.setQualifiers("+night")
        RuntimeEnvironment.setFontScale(v.font)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            FieldTickTheme(display = DisplayConfig(dynamicColor = false), darkTheme = v.dark, colorScheme = if (v.dark) FieldTickPalettes.dark else FieldTickPalettes.light) {
                CompositionLocalProvider(LocalInspectionMode provides true) {
                    Box(Modifier.fillMaxSize().background(if (v.dark) Color(0xFF22301E) else Color(0xFFE8EBD9))) {
                        Column(Modifier.align(Alignment.BottomStart).widthIn(max = 560.dp).padding(4.dp)) {
                            if (pace != null) c.ui.sweep?.let { SweepCard(c, it.copy(pace = pace), Modifier) } else CoverageBottomCard(c)
                        }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        val node = if (pace != null) compose.onRoot() else compose.onNode(androidx.compose.ui.test.isDialog())
        node.captureRoboImage("build/outputs/roborazzi/map_cov_${name}_${v.suffix}.png")
    }

    private fun endAsk() { sweep(); c.askStopSweep(); waitFor("confirm") { c.ui.endSweep != null } }
    private fun endDone() { sweep(); c.askStopSweep(); waitFor("confirm") { c.ui.endSweep != null }; c.stopSweep(); waitFor("summary") { c.ui.endSweep?.ended == true } }

    @Test fun endAskLight() { endAsk(); shootDialog("end_ask", Variant.LIGHT) }
    @Test fun endAskDark() { endAsk(); shootDialog("end_ask", Variant.DARK) }
    @Test fun endAskSkFont() { endAsk(); shootDialog("end_ask", Variant.SK_FONT13) }
    @Test fun endDoneLight() { endDone(); shootDialog("end_done", Variant.LIGHT) }
    @Test fun endDoneSkFont() { endDone(); shootDialog("end_done", Variant.SK_FONT13) }
    @Test fun paceTooFastSkFont() { sweep(); shootDialog("pace", Variant.SK_FONT13, app.fieldtick.model.coverage.Pace.TOO_FAST) }
    @Test fun paceTooFastDark() { sweep(); shootDialog("pace", Variant.DARK, app.fieldtick.model.coverage.Pace.TOO_FAST) }

    private fun editor() {
        c.startDrawing()
        listOf(pt(0.0, 0.0), pt(60.0, 0.0), pt(60.0, 40.0), pt(0.0, 40.0)).forEach(c::editorAdd)
    }

    private fun plan() {
        val id = savedArea()
        waitFor("listed") { c.ui.areas.size == 1 }
        c.openPlan(id)
        waitFor("preview") { c.ui.plan?.computation?.preview != null }
    }

    private fun areas() { savedArea(); waitFor("listed") { c.ui.areas.size == 1 }; c.openAreas() }
    private fun panel() { val id = savedArea(); waitFor("listed") { c.ui.areas.size == 1 }; c.openArea(id); waitFor("coverage measured") { c.ui.panelCoverage != null } }
    private fun circle() { c.startCircle() }
    private fun sweep() { plan(); c.startPlanned(); waitFor("sweep") { c.ui.sweep != null } }

    private fun all(name: String, setup: () -> Unit, tablet: Boolean = false, v: Variant) { setup(); shoot(name, v) }

    @Test fun editorLight() = all("editor", ::editor, v = Variant.LIGHT)
    @Test fun editorDark() = all("editor", ::editor, v = Variant.DARK)
    @Test fun editorCsFont() = all("editor", ::editor, v = Variant.CS_FONT)
    @Test fun areasLight() = all("areas", ::areas, v = Variant.LIGHT)
    @Test fun areasDark() = all("areas", ::areas, v = Variant.DARK)
    @Test fun areasCsFont() = all("areas", ::areas, v = Variant.CS_FONT)
    @Test fun panelLight() = all("panel", ::panel, v = Variant.LIGHT)
    @Test fun panelDark() = all("panel", ::panel, v = Variant.DARK)
    @Test fun panelCsFont() = all("panel", ::panel, v = Variant.CS_FONT)
    /** Renders [name] as a PNG (build/outputs/partial-sheets) so the peek and the expanded sheet can be looked at. */
    private fun snap(name: String) {
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        val dir = java.io.File("build/outputs/partial-sheets").apply { mkdirs() }
        java.io.File(dir, "$name.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun setCards() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            FieldTickTheme(display = DisplayConfig(dynamicColor = false), darkTheme = false, colorScheme = FieldTickPalettes.light) {
                CompositionLocalProvider(LocalInspectionMode provides true) {
                    Box(Modifier.fillMaxSize().background(Color(0xFFE8EBD9))) {
                        Column(Modifier.align(Alignment.BottomStart).widthIn(max = 560.dp).padding(4.dp)) { CoverageBottomCard(c) }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
    }

    @Test fun theSweepPlanSheetPeeksFirstAndOpensItsOptions() {
        plan()
        setCards()
        snap("plan_peek")
        compose.onNodeWithText("Line spacing", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("Start sweep").assertExists()
        compose.mainClock.autoAdvance = true
        compose.onNodeWithContentDescription("Show options").performClick()
        compose.waitForIdle()
        snap("plan_expanded")
        compose.onNodeWithText("Line spacing", useUnmergedTree = true).assertExists()
    }

    private fun str(id: Int) = ApplicationProvider.getApplicationContext<Context>().getString(id)

    @Test fun theDirectionControlIsGreyedOutWhenAutomaticFollowsTheTerrain() {
        RuntimeEnvironment.setQualifiers("+cs-w360dp-h800dp-xhdpi")
        plan() // the hillside: Automatic resolves to terrain-following lines
        setCards()
        compose.mainClock.autoAdvance = true
        compose.onNodeWithContentDescription(str(R.string.ft_cov_sheet_expand)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(str(R.string.ft_cov_dir_manual)).assertIsNotEnabled()
        compose.onNodeWithText(str(R.string.ft_cov_dir_manual)).performScrollTo()
        compose.waitForIdle()
        snap("plan_direction_automatic")
        c.setPlanMode(app.fieldtick.model.coverage.SweepMode.STRAIGHT)
        waitFor("straight") { c.ui.plan?.computation?.preview?.plan?.mode == app.fieldtick.model.coverage.SweepMode.STRAIGHT }
        compose.waitForIdle()
        compose.onNodeWithText(str(R.string.ft_cov_dir_manual)).assertIsEnabled()
        c.setPlanBearing(40f)
        compose.waitForIdle()
        compose.onNodeWithText(str(R.string.ft_cov_dir_manual)).performScrollTo()
        compose.waitForIdle()
        snap("plan_direction_manual")
    }

    @Test fun theRunningSweepSheetPeeksFirstAndKeepsStopOnScreen() {
        sweep()
        setCards()
        snap("sweep_peek")
        compose.onNodeWithText("Stop sweep").assertExists()
        compose.onNodeWithText("Voice cues").assertDoesNotExist()
        compose.mainClock.autoAdvance = true
        compose.onNodeWithContentDescription("Show options").performClick()
        compose.waitForIdle()
        snap("sweep_expanded")
    }

    @Test fun planLight() = all("plan", ::plan, v = Variant.LIGHT)
    @Test fun planDark() = all("plan", ::plan, v = Variant.DARK)
    @Test fun planCsFont() = all("plan", ::plan, v = Variant.CS_FONT)
    @Test fun planTablet() = all("plan", ::plan, v = Variant.TABLET)
    @Test fun circleLight() = all("circle", ::circle, v = Variant.LIGHT)
    @Test fun circleCsFont() = all("circle", ::circle, v = Variant.CS_FONT)
    @Test fun sweepLight() = all("sweep", ::sweep, v = Variant.LIGHT)
    @Test fun sweepDark() = all("sweep", ::sweep, v = Variant.DARK)
    @Test fun sweepCsFont() = all("sweep", ::sweep, v = Variant.CS_FONT)
}

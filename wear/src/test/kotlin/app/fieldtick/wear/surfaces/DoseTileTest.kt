package app.fieldtick.wear.surfaces

import android.app.Activity
import android.content.Context
import android.view.ViewGroup
import android.os.Handler
import android.view.PixelCopy
import org.robolectric.Robolectric
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import androidx.wear.protolayout.DeviceParametersBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ProtoLayoutScope
import androidx.wear.protolayout.material3.materialScopeWithResources
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.renderer.TileRenderer
import androidx.wear.tiles.testing.TestTileClient
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LinkState
import app.fieldtick.model.Trend
import app.fieldtick.wear.WatchPrefs
import app.fieldtick.wear.logic.FrameSnapshot
import app.fieldtick.wear.logic.SurfaceModel
import app.fieldtick.wear.logic.SurfaceRules
import app.fieldtick.wear.logic.TileClicks
import app.fieldtick.wearbridge.LiveFrame
import app.fieldtick.wearbridge.WatchAction
import com.google.common.truth.Truth.assertThat
import com.google.common.util.concurrent.MoreExecutors
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The tile builds for every state, and renders (Robolectric native graphics) to PNGs under
 * `wear/build/tile-screenshots/` for a visual check. The live render is also the tile-picker preview image.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w225dp-h225dp-round-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DoseTileTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val wall0 = 1_766_000_000_000L
    private val el0 = 50_000_000L
    private val frame = LiveFrame(
        timestampMs = wall0, doseRateMicroSvH = 0.124f, cps = 21.3f, cpsErrPct = 8f, backgroundRatio = 1.4f,
        link = LinkState.CONNECTED, alarm = AlarmLevel.NONE, deviceBatteryPct = 82, muted = false,
        // Same scene as the watch app's LIVE screenshots (WatchScreenshotTest), for a side-by-side comparison.
        sigma = 1.2f, trend = Trend.RISING, recording = true,
        sessionDoseMicroSv = 0.42f, deviceDoseMicroSv = 118f, sessionDoseAlarmMicroSv = 10f,
    )

    private fun device(sizeDp: Int) = DeviceParametersBuilders.DeviceParameters.Builder()
        .setScreenWidthDp(sizeDp).setScreenHeightDp(sizeDp).setScreenDensity(2f)
        // Required: Material 3 converts non-scalable (numeral) sizes with it; the system always sets it.
        .setFontScale(1f)
        .setScreenShape(DeviceParametersBuilders.SCREEN_SHAPE_ROUND)
        .setDevicePlatform(DeviceParametersBuilders.DEVICE_PLATFORM_WEAR_OS)
        .build()

    private val device = device(225)

    private fun model(f: LiveFrame? = frame, ageMs: Long = 0, heroCps: Boolean = false): SurfaceModel =
        SurfaceRules.model(f?.let { FrameSnapshot(it, wall0, el0) }, wall0 + ageMs, el0 + ageMs, heroCps)

    private val states by lazy {
        mapOf(
            "live" to model(),
            "live_cps" to model(heroCps = true),
            "warning" to model(frame.copy(doseRateMicroSvH = 14.2f, cps = 2_400f, backgroundRatio = 95f, sigma = 38f, alarm = AlarmLevel.WARNING)),
            "lagging" to model(ageMs = 8_000),
            "offline" to model(frame.copy(link = LinkState.RECONNECTING)),
            "stale" to model(ageMs = 180_000),
            "ended" to model(frame.copy(link = LinkState.DISCONNECTED)),
            "no_data" to model(f = null),
        )
    }

    @Before fun reset() = Surfaces.resetForTest()

    @After fun cleanUp() {
        Surfaces.resetForTest()
        // render() switches PixelCopy to the hardware renderer: don't leak that into other test classes.
        System.clearProperty("robolectric.pixelCopyRenderMode")
    }

    private fun build(
        m: SurfaceModel,
        feedback: TileFeedback? = null,
        sizeDp: Int = 225,
    ): Pair<LayoutElementBuilders.Layout, androidx.wear.protolayout.ResourceBuilders.Resources> {
        val scope = ProtoLayoutScope()
        val element = materialScopeWithResources(context, scope, device(sizeDp), allowDynamicTheme = false, defaultColorScheme = DoseTile.colorScheme()) {
            with(DoseTile) { layout(m, feedback, nonce = 42, nowWallMs = wall0) }
        }
        return LayoutElementBuilders.Layout.fromLayoutElement(element) to scope.collectResources()
    }

    @Test fun everyStateBuildsAndRenders() {
        for ((name, m) in states) {
            val (layout, resources) = build(m)
            val png = render(layout, resources, name)
            assertThat(png.length()).isGreaterThan(1_000L)
        }
        render(build(states.getValue("live"), TileFeedback(app.fieldtick.wear.R.string.tile_find_marked)), "live_feedback")
    }

    /** Small round watches (40 mm): the same states at 192 dp, for comparison with the app's 192 dp screenshots. */
    @Test @Config(qualifiers = "w192dp-h192dp-round-xhdpi")
    fun compactStatesRender() {
        for (name in listOf("live", "live_cps", "warning", "lagging", "offline", "stale", "ended", "no_data")) {
            val png = render(build(states.getValue(name), sizeDp = 192), "192_$name", px = 384)
            assertThat(png.length()).isGreaterThan(1_000L)
        }
    }


    /** Czech and Slovak tiles on the small watch: the longest texts must still fit. */
    @Test @Config(qualifiers = "sk-w192dp-h192dp-round-xhdpi")
    fun compactStatesRenderSlovak() = renderLocalised("sk")

    @Test @Config(qualifiers = "cs-w192dp-h192dp-round-xhdpi")
    fun compactStatesRenderCzech() = renderLocalised("cs")

    private fun renderLocalised(lang: String) {
        for (name in listOf("live", "warning", "lagging", "offline", "stale", "ended", "no_data")) {
            val png = render(build(states.getValue(name), sizeDp = 192), "192_${lang}_$name", px = 384)
            assertThat(png.length()).isGreaterThan(1_000L)
        }
        render(build(states.getValue("live"), TileFeedback(app.fieldtick.wear.R.string.tile_find_marked), sizeDp = 192), "192_${lang}_live_feedback", px = 384)
    }

    @Test fun liveTileHasAnExpiringLiveEntryAndAStaleFallback() {
        val tile = DoseTile.tile(context, device, ProtoLayoutScope(), model(), null, nowWallMs = wall0, nonce = 1, dynamicTheme = false)
        val entries = tile.tileTimeline!!.timelineEntries
        assertThat(entries).hasSize(2)
        val live = entries.first { it.validity != null }
        assertThat(live.validity!!.startMillis).isEqualTo(wall0)
        assertThat(live.validity!!.endMillis).isEqualTo(wall0 + 15_000 + DoseTile.GRACE_MS)
        assertThat(entries.count { it.validity == null }).isEqualTo(1)
        assertThat(tile.freshnessIntervalMillis).isEqualTo(60_000)

        val stale = DoseTile.tile(context, device, ProtoLayoutScope(), model(ageMs = 60_000), null, nowWallMs = wall0 + 60_000, nonce = 1, dynamicTheme = false)
        assertThat(stale.tileTimeline!!.timelineEntries).hasSize(1)
        assertThat(stale.freshnessIntervalMillis).isEqualTo(0)
    }

    @Test fun serviceAnswersThroughTheTileClient() {
        WatchPrefs.get(context).setHeroCps(false)
        Surfaces.onFrame(context, frame.copy(timestampMs = System.currentTimeMillis()))
        val client = TestTileClient(DoseTileService(), MoreExecutors.directExecutor())
        val request = RequestBuilders.TileRequest.Builder().setDeviceConfiguration(device).build()
        val future = client.requestTile(request)
        shadowOf(Looper.getMainLooper()).idle()
        val tile = future.get(5, TimeUnit.SECONDS)
        assertThat(tile.tileTimeline!!.timelineEntries).hasSize(2)

        // "open" and empty ids are not phone actions (handled by the launch action, no message sent).
        kotlinx.coroutines.runBlocking {
            assertThat(DoseTileService.handleClick(context, TileClicks.OPEN)).isNull()
            assertThat(DoseTileService.handleClick(context, "")).isNull()
            assertThat(DoseTileService.handleClick(context, null)).isNull()
        }
    }

    @Test fun clickableIdsAreUniquePerRender() {
        assertThat(TileClicks.id(WatchAction.MARK_FIND, 1)).isNotEqualTo(TileClicks.id(WatchAction.MARK_FIND, 2))
    }

    private fun render(
        built: Pair<LayoutElementBuilders.Layout, androidx.wear.protolayout.ResourceBuilders.Resources>,
        name: String,
        px: Int = 450,
    ): File = render(built.first, built.second, name, px)

    private fun render(
        layout: LayoutElementBuilders.Layout,
        resources: androidx.wear.protolayout.ResourceBuilders.Resources,
        name: String,
        px: Int = 450,
    ): File {
        // Rendered in a real (Robolectric) window and captured through the hardware renderer: ProtoLayout rounds
        // filled shapes (buttons, the edge button) by clipping to the outline, which a software canvas ignores.
        System.setProperty("robolectric.pixelCopyRenderMode", "hardware")
        val controller = Robolectric.buildActivity(Activity::class.java)
        controller.get().setTheme(android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen)
        val activity = controller.setup().get()
        val parent = FrameLayout(activity).apply { setBackgroundColor(Color.BLACK) }
        activity.setContentView(parent, ViewGroup.LayoutParams(px, px))
        val renderer = TileRenderer(activity, MoreExecutors.directExecutor()) { }
        val future = renderer.inflateAsync(layout, resources, parent)
        shadowOf(Looper.getMainLooper()).idle()
        future.get(5, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()
        if (System.getenv("TILE_DUMP") != null) dump(parent, 0)
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        var result = -1
        PixelCopy.request(activity.window, android.graphics.Rect(0, 0, px, px), bmp, { result = it }, Handler(Looper.getMainLooper()))
        shadowOf(Looper.getMainLooper()).idle()
        assertThat(result).isEqualTo(PixelCopy.SUCCESS)
        val dir = File(System.getProperty("user.dir"), "build/tile-screenshots").apply { mkdirs() }
        return File(dir, "tile_$name.png").also { f -> f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    private fun dump(v: View, depth: Int) {
        val t = (v as? android.widget.TextView)?.let { " text='${it.text}' size=${it.textSize} color=${Integer.toHexString(it.currentTextColor)}" } ?: ""
        println("  ".repeat(depth) + v.javaClass.simpleName + " [${v.left},${v.top} ${v.width}x${v.height}] vis=${v.visibility} a=${v.alpha}" + t)
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) dump(v.getChildAt(i), depth + 1)
    }
}

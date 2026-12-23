package app.fieldtick.wear.surfaces

import android.content.Context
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
import androidx.wear.protolayout.material3.ColorScheme
import androidx.wear.protolayout.material3.createMaterialScope
import androidx.wear.protolayout.material3.materialScopeWithResources
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.renderer.TileRenderer
import androidx.wear.tiles.testing.TestTileClient
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LinkState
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
        link = LinkState.CONNECTED, alarm = AlarmLevel.NONE, deviceBatteryPct = 80, muted = false,
        sessionDoseMicroSv = 0.42f, deviceDoseMicroSv = 118f, sessionDoseAlarmMicroSv = 10f,
    )

    private val device = DeviceParametersBuilders.DeviceParameters.Builder()
        .setScreenWidthDp(225).setScreenHeightDp(225).setScreenDensity(2f)
        // Required: Material 3 converts non-scalable (numeral) sizes with it; the system always sets it.
        .setFontScale(1f)
        .setScreenShape(DeviceParametersBuilders.SCREEN_SHAPE_ROUND)
        .setDevicePlatform(DeviceParametersBuilders.DEVICE_PLATFORM_WEAR_OS)
        .build()

    private fun model(f: LiveFrame? = frame, ageMs: Long = 0, heroCps: Boolean = false): SurfaceModel =
        SurfaceRules.model(f?.let { FrameSnapshot(it, wall0, el0) }, wall0 + ageMs, el0 + ageMs, heroCps)

    private val states by lazy {
        mapOf(
            "live" to model(),
            "live_cps" to model(heroCps = true),
            "warning" to model(frame.copy(doseRateMicroSvH = 14.2f, cps = 2_400f, backgroundRatio = 95f, alarm = AlarmLevel.WARNING)),
            "lagging" to model(ageMs = 8_000),
            "offline" to model(frame.copy(link = LinkState.RECONNECTING)),
            "stale" to model(ageMs = 180_000),
            "ended" to model(frame.copy(link = LinkState.DISCONNECTED)),
            "no_data" to model(f = null),
        )
    }

    @Before fun reset() = Surfaces.resetForTest()

    @After fun cleanUp() = Surfaces.resetForTest()

    private fun build(m: SurfaceModel, feedback: TileFeedback? = null): Pair<LayoutElementBuilders.Layout, androidx.wear.protolayout.ResourceBuilders.Resources> {
        val scope = ProtoLayoutScope()
        val element = materialScopeWithResources(context, scope, device, allowDynamicTheme = false) {
            with(DoseTile) { layout(m, feedback, nonce = 42) }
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

    private fun scope() = createMaterialScope(context, device, allowDynamicTheme = false, defaultColorScheme = ColorScheme(), protoLayoutScope = ProtoLayoutScope())

    @Test fun liveTileHasAnExpiringLiveEntryAndAStaleFallback() {
        val tile = DoseTile.tile(scope(), model(), null, nowWallMs = wall0, nonce = 1)
        val entries = tile.tileTimeline!!.timelineEntries
        assertThat(entries).hasSize(2)
        val live = entries.first { it.validity != null }
        assertThat(live.validity!!.startMillis).isEqualTo(wall0)
        assertThat(live.validity!!.endMillis).isEqualTo(wall0 + 15_000 + DoseTile.GRACE_MS)
        assertThat(entries.count { it.validity == null }).isEqualTo(1)
        assertThat(tile.freshnessIntervalMillis).isEqualTo(60_000)

        val stale = DoseTile.tile(scope(), model(ageMs = 60_000), null, nowWallMs = wall0 + 60_000, nonce = 1)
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
    ): File = render(built.first, built.second, name)

    private fun render(layout: LayoutElementBuilders.Layout, resources: androidx.wear.protolayout.ResourceBuilders.Resources, name: String): File {
        val px = 450
        val parent = FrameLayout(context).apply { setBackgroundColor(Color.BLACK) }
        val renderer = TileRenderer(context, MoreExecutors.directExecutor()) { }
        val future = renderer.inflateAsync(layout, resources, parent)
        shadowOf(Looper.getMainLooper()).idle()
        future.get(5, TimeUnit.SECONDS)
        val spec = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)
        parent.measure(spec, spec)
        parent.layout(0, 0, px, px)
        shadowOf(Looper.getMainLooper()).idle()
        if (System.getenv("TILE_DUMP") != null) dump(parent, 0)
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        parent.draw(Canvas(bmp))
        val dir = File(System.getProperty("user.dir"), "build/tile-screenshots").apply { mkdirs() }
        return File(dir, "tile_$name.png").also { f -> f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    private fun dump(v: View, depth: Int) {
        val t = (v as? android.widget.TextView)?.let { " text='${it.text}' size=${it.textSize} color=${Integer.toHexString(it.currentTextColor)}" } ?: ""
        println("  ".repeat(depth) + v.javaClass.simpleName + " [${v.left},${v.top} ${v.width}x${v.height}] vis=${v.visibility} a=${v.alpha}" + t)
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) dump(v.getChildAt(i), depth + 1)
    }
}

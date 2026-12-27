package app.fieldtick.wear.ui

import android.graphics.Bitmap
import android.app.Activity
import android.graphics.Rect
import android.os.Handler
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.TimeSource
import androidx.wear.protolayout.DeviceParametersBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.LayoutElementBuilders.LayoutElement
import androidx.wear.protolayout.material3.MaterialScope
import androidx.wear.protolayout.ProtoLayoutScope
import androidx.wear.protolayout.material3.materialScopeWithResources
import androidx.wear.tiles.renderer.TileRenderer
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LinkState
import app.fieldtick.model.Trend
import app.fieldtick.wear.ActiveAlarm
import app.fieldtick.wear.AlarmScreen
import app.fieldtick.wear.LiveStore
import app.fieldtick.wear.WatchPrefs
import app.fieldtick.wear.logic.FrameSnapshot
import app.fieldtick.wear.logic.SurfaceModel
import app.fieldtick.wear.logic.SurfaceRules
import app.fieldtick.wear.surfaces.DoseTile
import app.fieldtick.wear.surfaces.Surfaces
import app.fieldtick.wearbridge.LiveFrame
import com.google.common.truth.Truth.assertThat
import com.google.common.util.concurrent.MoreExecutors
import java.io.File
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlin.math.sin
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * README screenshots of the watch app on a 225 dp round display (Wear OS watch class), run by
 * `./gradlew readmeScreenshots`. The time text is pinned to [TIME] so the images are stable.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-rUS-w225dp-h225dp-round-xhdpi")
class WatchReadmeShots {
    @get:Rule val compose = createComposeRule()

    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val prefs by lazy { WatchPrefs.get(context) }

    private val frame = LiveFrame(
        timestampMs = 1_798_034_400_000, doseRateMicroSvH = 0.124f, cps = 21.3f, cpsErrPct = 8f, backgroundRatio = 1.4f,
        link = LinkState.CONNECTED, alarm = AlarmLevel.NONE, deviceBatteryPct = 82, muted = false, sigma = 1.2f,
        trend = Trend.RISING, sessionDoseMicroSv = 0.42f, recording = true, deviceDoseMicroSv = 118f, sessionDoseAlarmMicroSv = 10f,
    )

    private val fixedTime = object : TimeSource {
        @Composable override fun currentTime(): String = TIME
    }

    @Before fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Prague"))
        // Store listing renders (-Pfieldtick.shotLocale=cs|sk) switch the resources to that language.
        val lang = System.getProperty("fieldtick.shot.locale")?.takeIf { it.isNotBlank() && it != "en" }
        if (lang != null) org.robolectric.RuntimeEnvironment.setQualifiers("+$lang")
        Locale.setDefault(if (lang != null) Locale.forLanguageTag(lang) else Locale.US)
        LiveStore.resetForTest()
        Surfaces.resetForTest()
        prefs.setHeroCps(false)
    }

    @After fun tearDown() {
        LiveStore.resetForTest()
        Surfaces.resetForTest()
    }

    /** A minute of gently varying history ending now, then [last]. */
    private fun feed(last: LiveFrame) {
        val now = SystemClock.elapsedRealtime()
        for (i in 60 downTo 1) {
            val wobble = 1f + 0.15f * sin(i / 4f)
            // Each frame is a new reading (its own timestamp), or the watch would show the detector as stalled.
            val earlier = last.copy(
                timestampMs = last.timestampMs - i * 1_000L,
                doseRateMicroSvH = last.doseRateMicroSvH * wobble * (1f - i / 200f),
                cps = last.cps * wobble,
            )
            LiveStore.update(earlier, now - i * 1_000L)
        }
        LiveStore.update(last, now)
        LiveStore.phoneReachable.value = true
        LiveStore.phoneName.value = "Pixel"
    }

    private fun shot(name: String, content: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            FieldTickTheme {
                CompositionLocalProvider(LocalAmbient provides AmbientUi(), LocalWatchTimeSource provides fixedTime) { content() }
            }
        }
        compose.mainClock.advanceTimeBy(3_000)
        save(compose.onRoot().captureToImage().asAndroidBitmap(), name)
    }

    @Composable private fun Scaffolded(content: @Composable () -> Unit) =
        AppScaffold(timeText = { WatchTimeText() }) { content() }

    @Test fun live() {
        feed(frame)
        shot("watch_live") { Scaffolded { ScreenScaffold { _ -> LiveScreen(prefs) } } }
    }

    @Test fun actions() {
        feed(frame)
        shot("watch_actions") { Scaffolded { ActionsScreen(prefs) } }
    }

    @Test fun alarm() {
        feed(frame.copy(doseRateMicroSvH = 14.2f, cps = 2_400f, backgroundRatio = 95f, sigma = 38f, alarm = AlarmLevel.WARNING))
        shot("watch_alarm") { AlarmScreen(ActiveAlarm(AlarmLevel.WARNING, "Above 10 μSv/h", 0L, local = false)) {} }
    }

    /**
     * The tile through its production layout ([DoseTile]) and the tile renderer, set up like the tile's
     * own tests: inside a real (Robolectric) window, captured through the hardware renderer, because
     * ProtoLayout rounds buttons by clipping to their outline and a software canvas would draw squares.
     */
    @Test fun tile() {
        val wall = frame.timestampMs
        val el = 50_000_000L
        val model = SurfaceRules.model(FrameSnapshot(frame, wall, el), wall, el, false)
        val device = DeviceParametersBuilders.DeviceParameters.Builder()
            .setScreenWidthDp(225).setScreenHeightDp(225).setScreenDensity(2f).setFontScale(1f)
            .setScreenShape(DeviceParametersBuilders.SCREEN_SHAPE_ROUND)
            .setDevicePlatform(DeviceParametersBuilders.DEVICE_PLATFORM_WEAR_OS)
            .build()
        val scope = ProtoLayoutScope()
        val element = materialScopeWithResources(context, scope, device, allowDynamicTheme = false, defaultColorScheme = DoseTile.colorScheme()) { tileLayout(this, model, wall) }
        val layout = LayoutElementBuilders.Layout.fromLayoutElement(element)
        val px = 450
        System.setProperty("robolectric.pixelCopyRenderMode", "hardware")
        try {
            val controller = Robolectric.buildActivity(Activity::class.java)
            controller.get().setTheme(android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen)
            val activity = controller.setup().get()
            val parent = FrameLayout(activity).apply { setBackgroundColor(Color.BLACK) }
            activity.setContentView(parent, ViewGroup.LayoutParams(px, px))
            val future = TileRenderer(activity, MoreExecutors.directExecutor()) { }.inflateAsync(layout, scope.collectResources(), parent)
            shadowOf(Looper.getMainLooper()).idle()
            future.get(5, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()
            pinClockText(parent)
            shadowOf(Looper.getMainLooper()).idle()
            val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
            var result = -1
            PixelCopy.request(activity.window, Rect(0, 0, px, px), bmp, { result = it }, Handler(Looper.getMainLooper()))
            shadowOf(Looper.getMainLooper()).idle()
            assertThat(result).isEqualTo(PixelCopy.SUCCESS)
            save(bmp, "watch_tile")
        } finally {
            // Don't leak the hardware renderer into other test classes.
            System.clearProperty("robolectric.pixelCopyRenderMode")
        }
    }

    /**
     * Newer tiles show a clock that the renderer evaluates from the real platform time (java.time, which
     * Robolectric cannot pin). Replace the rendered time text with [TIME] so the image is reproducible.
     */
    private fun pinClockText(v: View) {
        if (v is TextView && CLOCK.matches(v.text)) v.text = TIME
        if (v is ViewGroup) for (i in 0 until v.childCount) pinClockText(v.getChildAt(i))
    }

    /**
     * `DoseTile.layout(model, feedback, nonce[, nowWallMs])`. Newer tiles draw a clock and take the
     * wall time; pass the pinned one when the parameter exists so the image stays reproducible.
     */
    private fun tileLayout(scope: MaterialScope, model: SurfaceModel, wallMs: Long): LayoutElement {
        val methods = DoseTile::class.java.methods.filter { it.name == "layout" && it.parameterTypes.firstOrNull() == MaterialScope::class.java }
        methods.firstOrNull { it.parameterCount == 5 }?.let { return it.invoke(DoseTile, scope, model, null, 42L, wallMs) as LayoutElement }
        return with(DoseTile) { scope.layout(model, null, nonce = 42) }
    }

    private fun save(bmp: Bitmap, name: String) {
        val dir = (System.getProperty("fieldtick.readme.out")?.let(::File) ?: File("build/readme-raw")).apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private companion object {
        const val TIME = "15:00"
        val CLOCK = Regex("""\d{1,2}:\d{2}""")
    }
}

package app.fieldtick.zhava.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.map.BaseMap
import app.fieldtick.map.DoseColorScale
import app.fieldtick.model.DisplayConfig
import app.fieldtick.zhava.data.ZhavaColors
import app.fieldtick.zhava.data.ZhavaImageLoader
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
 * Screenshot catalogue of the Žhavá místa viewer with the schematic map surface (MapLibre needs GL).
 * Images land in `feature/zhava/build/outputs/roborazzi/`; a curated subset is committed under
 * `feature/zhava/screenshots/`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w400dp-h880dp-xxhdpi")
class ZhavaScreenshotTest {
    @get:Rule val compose = createComposeRule()

    /** Fake photos: warm gradient "rocks" so the carousel layout is visible. */
    private val fakePhotos = ZhavaImageLoader { url, _ ->
        val bmp = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val h = url.hashCode()
        val a = 0xFF000000.toInt() or (0x6B4F2A + (h and 0x1F1F1F))
        val b = 0xFF000000.toInt() or (0xC9B27A - (h and 0x0F0F0F))
        c.drawRect(0f, 0f, 320f, 180f, Paint().apply { shader = LinearGradient(0f, 0f, 320f, 180f, a, b, Shader.TileMode.CLAMP) })
        c.drawCircle(160f, 100f, 46f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF3D3A35.toInt() })
        c.drawCircle(150f, 92f, 14f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF8FA33B.toInt() })
        bmp
    }

    private fun shoot(
        name: String,
        state: ZhavaUiState,
        dark: Boolean = false,
        qualifiers: String? = null,
        display: DisplayConfig = DisplayConfig(dynamicColor = false),
        screen: Boolean = false,
        bgMicroSvH: Double? = null,
    ) {
        qualifiers?.let { RuntimeEnvironment.setQualifiers(it) }
        if (dark) RuntimeEnvironment.setQualifiers("+night")
        compose.mainClock.autoAdvance = false
        compose.setContent {
            FieldTickTheme(display = display, darkTheme = dark) {
                CompositionLocalProvider(
                    LocalZhavaMapSurface provides { p, m -> ZhavaSchematicMap(p, m) },
                    LocalZhavaImageLoader provides fakePhotos,
                ) {
                    Surface(Modifier.fillMaxSize()) {
                        ZhavaMapScreen(
                            state = state,
                            actions = ZhavaActions(onOpenOwnFind = {}),
                            baseMap = BaseMap.TOPO,
                            colors = ZhavaColors(DoseColorScale(backgroundMicroSvH = bgMicroSvH)),
                            nowMs = ZhavaSamples.NOW,
                        )
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        @OptIn(ExperimentalRoborazziApi::class)
        if (screen) captureScreenRoboImage("build/outputs/roborazzi/$name.png")
        else compose.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")
    }

    @Test fun overview() = shoot("zhava_overview", ZhavaSamples.overview())
    @Test fun overviewDark() = shoot("zhava_overview_dark", ZhavaSamples.overview(), dark = true)
    @Test fun intro() = shoot("zhava_intro", ZhavaSamples.intro())
    @Test fun pointDetail() = shoot("zhava_point_detail", ZhavaSamples.pointSelected())
    @Test fun pointDetailOwnBackground() = shoot("zhava_point_detail_own_bg", ZhavaSamples.pointSelected(), bgMicroSvH = 0.1)
    @Test fun pointDetailDark() = shoot("zhava_point_detail_dark", ZhavaSamples.pointSelected(), dark = true)
    @Test fun pointDetailCs() = shoot("zhava_point_detail_cs", ZhavaSamples.pointSelected(), qualifiers = "+cs")
    /** Tall screen so the whole sheet (comparison with own finds, actions, credit) is visible. */
    @Test fun pointDetailFull() = shoot("zhava_point_detail_full", ZhavaSamples.pointSelected(), qualifiers = "w400dp-h1900dp-xhdpi")
    @Test fun routeDetailFull() = shoot("zhava_route_detail_full", ZhavaSamples.routeSelected(), qualifiers = "w400dp-h1900dp-xhdpi")
    @Test fun pointLoading() = shoot("zhava_point_loading", ZhavaSamples.pointLoading())
    @Test fun routeDetail() = shoot("zhava_route_detail", ZhavaSamples.routeSelected())
    @Test fun stationDetail() = shoot("zhava_station_detail", ZhavaSamples.stationSelected())
    @Test fun spectrumDetail() = shoot("zhava_spectrum_detail", ZhavaSamples.spectrumSelected())
    @Test fun nearMe() = shoot("zhava_near_me", ZhavaSamples.nearMe())
    @Test fun nearMeSk() = shoot("zhava_near_me_sk", ZhavaSamples.nearMe(), qualifiers = "+sk")
    @Test fun filters() = shoot("zhava_filters", ZhavaSamples.filters())
    @Test fun legend() = shoot("zhava_legend", ZhavaSamples.legend())
    @Test fun routesPanel() = shoot("zhava_routes_panel", ZhavaSamples.routesPanel())
    @Test fun search() = shoot("zhava_search", ZhavaSamples.search())
    @Test fun offlineCached() = shoot("zhava_offline_cached", ZhavaSamples.offlineCached())
    @Test fun empty() = shoot("zhava_empty_offline", ZhavaSamples.empty())
    @Test fun heatmap() = shoot("zhava_heatmap", ZhavaSamples.heatmap())
    @Test fun sunlight() = shoot("zhava_sunlight", ZhavaSamples.pointSelected(), display = DisplayConfig(sunlightMode = true, dynamicColor = false))
    @Test fun glove() = shoot("zhava_glove", ZhavaSamples.overview(), display = DisplayConfig(gloveMode = true, dynamicColor = false))
    @Test fun small360Cs() = shoot("zhava_small_360_cs", ZhavaSamples.routeSelected(), qualifiers = "cs-w360dp-h740dp-xxhdpi")
    @Test fun landscape() = shoot("zhava_landscape", ZhavaSamples.pointSelected(), qualifiers = "w880dp-h400dp-land-xxhdpi")
}

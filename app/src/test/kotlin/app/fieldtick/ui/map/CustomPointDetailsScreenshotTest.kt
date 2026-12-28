package app.fieldtick.ui.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import app.fieldtick.community.data.CommunityImageLoader
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.export.PointRecord
import app.fieldtick.map.CustomPointInfo
import app.fieldtick.model.CustomMapLink
import app.fieldtick.model.DisplayConfig
import com.github.takahirom.roborazzi.captureRoboImage
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The details card of a tapped imported-layer point, from synthetic data in the shapes real files use: an OsmAnd point
 * with HTML fields and photo links, a GDAL/OGR point without <name>, a nameless USGS-style point and a plain-text one.
 * Capture-only (`app/build/outputs/roborazzi/`), plus checks that fields show as label/value and links open.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h900dp-xxhdpi")
class CustomPointDetailsScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private val fakePhotos = CommunityImageLoader { url, _ ->
        if (url.contains("broken")) return@CommunityImageLoader null
        val bmp = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
        val h = url.hashCode()
        val a = 0xFF000000.toInt() or (0x5B4F3A + (h and 0x1F1F1F))
        val b = 0xFF000000.toInt() or (0xB9A27A - (h and 0x0F0F0F))
        Canvas(bmp).drawRect(0f, 0f, 320f, 240f, Paint().apply { shader = LinearGradient(0f, 0f, 320f, 240f, a, b, Shader.TileMode.CLAMP) })
        bmp
    }

    private val osmand = CustomPointInfo(
        "Ukázková vrstva",
        PointRecord.of(
            "Štola Nová naděje",
            "<b>img:</b> <a href=\"https://photos.example.org/get.php?id=1&amp;type=photo\">Photo 1</a><br/>" +
                "<b>img:</b> <a href=\"https://photos.example.org/get.php?id=2&amp;type=photo\">Photo 2</a><br/>" +
                "<b>img:</b> <a href=\"https://photos.example.org/broken.php?id=3&amp;type=photo\">Photo 3</a><br/>" +
                "<b>druh_objektu:</b> Štola<br/><b>ident:</b> 9001<br/><b>kategorie:</b> Opuštěné dílo (ukázka)<br/>" +
                "<b>nazev_objektu:</b> Štola Nová naděje<br/><b>surovina:</b> Fluorit<br/>" +
                "<b>zdroj:</b> Vymyšlená zpráva o průzkumu, 1970",
            type = "Area 0042",
        ).details(),
        50.12340, 14.56780,
    )

    private val ogr = CustomPointInfo(
        "ogr_vrstva",
        PointRecord.of(
            "",
            extensions = linkedMapOf(
                "ogr:ident" to "9002",
                "ogr:iri" to "https://registry.example.org/od/9002",
                "ogr:obr" to "(0:)",
                "ogr:nazev_objektu" to "Štola Pod Skalou",
                "ogr:druh_objektu" to "Štola",
            ),
        ).details(),
        49.23450, 16.54320,
    )

    private val usgs = CustomPointInfo(
        "Mines (example)",
        PointRecord.of("", "<b>county:</b> Example County<br/><b>ftr_type:</b> Adit<br/><b>topo_name:</b> Big Butte<br/><b>topo_scale:</b> 24000").details(),
        38.10000, -110.40000,
    )

    private val plain = CustomPointInfo(
        "Adits (example)",
        PointRecord.of("Adit 7", "Upper valley. Z=300.00 m.", type = "adit entrance", links = listOf(CustomMapLink("https://example.org/plan", "Plan"))).details(),
        48.50000, 18.00000,
    )

    private fun sheet(name: String, dark: Boolean, qualifiers: String? = null, font: Float = 1f, content: @Composable () -> Unit) {
        qualifiers?.let { RuntimeEnvironment.setQualifiers(it) }
        if (dark) RuntimeEnvironment.setQualifiers("+night")
        RuntimeEnvironment.setFontScale(font)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            FieldTickTheme(display = DisplayConfig(dynamicColor = false), darkTheme = dark, colorScheme = if (dark) FieldTickPalettes.dark else FieldTickPalettes.light) {
                CompositionLocalProvider(LocalInspectionMode provides true) {
                    Box(Modifier.fillMaxSize().background(if (dark) Color(0xFF22301E) else Color(0xFFE8EBD9))) {
                        Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/custom_point_${name}.png")
    }

    private fun card(info: CustomPointInfo, onLink: (String) -> Unit = {}): @Composable () -> Unit = {
        CustomPointCallout(info, onClose = {}, onNavigate = {}, onShare = {}, onOpenLink = onLink, photoLoader = fakePhotos, maxHeight = 640.dp)
    }

    @Test fun osmandLight() = sheet("osmand_light", false, content = card(osmand))
    @Test fun osmandDark() = sheet("osmand_dark", true, content = card(osmand))
    @Test fun osmandCzechLargeFont() = sheet("osmand_cs_font15", false, "+cs", 1.5f, card(osmand))
    @Test fun ogrAndUsgs() = sheet("ogr_usgs", false) { card(ogr)(); card(usgs)() }
    @Test fun plainText() = sheet("plain", false, content = card(plain))

    @Test fun fieldsShowAsLabelAndValueAndLinksOpen() {
        val opened = ArrayList<String>()
        compose.setContent {
            FieldTickTheme(display = DisplayConfig(dynamicColor = false)) {
                CustomPointCallout(ogr, onClose = {}, onOpenLink = { opened += it }, photoLoader = fakePhotos, maxHeight = 900.dp)
            }
        }
        // Title (from the nazev_objektu field, the file has no <name>) and the field itself: nothing is hidden.
        compose.onAllNodesWithText("Štola Pod Skalou", useUnmergedTree = true).assertCountEquals(2)
        compose.onNodeWithText("ident", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("9002", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("iri", useUnmergedTree = true).performClick()
        assertThat(opened).containsExactly("https://registry.example.org/od/9002")
    }
}

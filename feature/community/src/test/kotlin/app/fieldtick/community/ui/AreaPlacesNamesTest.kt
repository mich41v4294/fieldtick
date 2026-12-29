package app.fieldtick.community.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import app.fieldtick.community.R
import app.fieldtick.community.data.CommunityArea
import app.fieldtick.community.data.CommunityColors
import app.fieldtick.community.data.CommunityPoint
import app.fieldtick.community.data.Coverage
import app.fieldtick.community.data.Licence
import app.fieldtick.community.data.MarkerShape
import app.fieldtick.community.data.NearbyItem
import app.fieldtick.community.data.Reading
import app.fieldtick.community.data.RecordKind
import app.fieldtick.community.data.SourceInfo
import app.fieldtick.community.data.SourceTexts
import app.fieldtick.map.Attribution
import app.fieldtick.map.LatLon
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Every place a community point is named goes through the shared label (`pointDisplayName`). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "cs-rCZ-w412dp-h892dp-xhdpi")
class AreaPlacesNamesTest {
    @get:Rule val compose = createComposeRule()

    private val info = SourceInfo(
        id = "t", displayName = "Test", badge = "T", domain = "example.org", homepage = "https://example.org",
        attribution = Attribution("© T", "https://example.org"), licence = Licence("CC0", "https://example.org"),
        capabilities = emptySet(), coverage = Coverage.Bulk, pointShape = MarkerShape.DIAMOND, layerPrefix = "t",
        texts = SourceTexts(R.string.cm_legend, R.string.cm_legend, R.string.cm_legend),
    )
    private val area = CommunityArea(
        5, "Zkušební oblast", null,
        listOf(listOf(LatLon(50.0, 14.0), LatLon(50.0, 14.02), LatLon(50.02, 14.02), LatLon(50.02, 14.0))), null, null,
    )

    private fun pt(id: Long, lat: Double, title: String?) =
        CommunityPoint(id, lat, 14.01, Reading(0.3, "µSv/h", 0.3), title, null, null, null, null, false, false)

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) =
        compose.setContent { MaterialTheme { Column(androidx.compose.ui.Modifier.height(1600.dp)) { content() } } }

    @Test
    fun areaDetailListsRealNamesAndOnlyFallsBackWhenUnnamed() {
        val points = listOf(pt(1, 50.011, "Testovací louka"), pt(2, 50.012, "Vzorový pařez"), pt(3, 50.013, null))
        val state = CommunityUiState(layers = listOf(LayerState(info = info, enabled = true, allPoints = points)))
        show { DetailContent(Selection.Area("t", area, area.id), state, CommunityColors(), 0L, CommunityActions()) }
        compose.onNodeWithText("Testovací louka").assertIsDisplayed()
        compose.onNodeWithText("Vzorový pařez").assertIsDisplayed()
        compose.onAllNodesWithText("Měření").assertCountEquals(1)
        System.getenv("ZHAVA_SHOT_DIR")?.let { dir ->
            File(dir).mkdirs()
            File(dir, "area-detail-cs.png").outputStream().use {
                compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        }
    }

    @Test
    fun nearbyListUsesRealNameThenSharedFallback() {
        val r = Reading(0.3, "µSv/h", 0.3)
        val state = CommunityUiState(
            layers = listOf(LayerState(info = info, enabled = true)),
            nearMe = NearMeState.Ready(
                LatLon(50.0, 14.0), true,
                listOf(
                    NearbyItem(RecordKind.POINT, 1, "Pojmenovaný bod", 50.0, 14.0, r, 100.0, 0.0, false, "t"),
                    NearbyItem(RecordKind.POINT, 2, null, 50.0, 14.0, r, 200.0, 0.0, false, "t"),
                ),
            ),
        )
        show { NearMeContent(state, CommunityColors(), CommunityActions()) }
        compose.onNodeWithText("Pojmenovaný bod").assertIsDisplayed()
        compose.onNodeWithText("Měření").assertIsDisplayed()
    }

    @Test
    fun searchRowsUseRealNameThenSharedFallback() {
        val state = CommunityUiState(layers = listOf(LayerState(info = info, enabled = true)))
        show {
            Column {
                SearchRowItem(SearchRow(RecordKind.POINT, 1, "Hledaný bod", 50.0, 14.0, 0.3, "t"), state, CommunityColors(), false) {}
                SearchRowItem(SearchRow(RecordKind.POINT, 2, "#2", 50.0, 14.0, 0.3, "t", unnamed = true), state, CommunityColors(), false) {}
            }
        }
        compose.onNodeWithText("Hledaný bod").assertIsDisplayed()
        compose.onNodeWithText("Měření").assertIsDisplayed()
    }

    @Test
    fun pointSheetHeaderFallsBackToDatedLabelWhenUnnamed() {
        val p = pt(9, 50.01, null).copy(createdMs = 1_766_000_000_000L)
        val state = CommunityUiState(layers = listOf(LayerState(info = info, enabled = true, allPoints = listOf(p))))
        show { DetailContent(Selection.Point("t", p, 9, Remote.Loading), state, CommunityColors(), 0L, CommunityActions()) }
        compose.onNodeWithText("Měření ·", substring = true).assertIsDisplayed()
    }
}

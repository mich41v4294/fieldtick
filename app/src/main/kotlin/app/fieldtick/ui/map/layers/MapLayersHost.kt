package app.fieldtick.ui.map.layers

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.fieldtick.R
import app.fieldtick.community.ui.PullDownSheet
import app.fieldtick.designsystem.LocalGloveMode

/**
 * The map's layer window: the same non-modal pull-down sheet as before (the map stays visible and live behind it), with a
 * `Base map | Prospecting` switch at the top so a user can hop between the two without reaching back to the buttons.
 * On wide / landscape screens the caller puts it on the start side (a side sheet) with the same content.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MapLayersSheetHost(
    page: LayersPage,
    onPage: (LayersPage) -> Unit,
    onClose: () -> Unit,
    maxHeight: Dp,
    baseMap: @Composable () -> Unit,
    prospecting: @Composable () -> Unit,
) {
    val glove = LocalGloveMode.current
    val pages = listOf(LayersPage.BASE_MAP to R.string.ft_map_page_base, LayersPage.PROSPECTING to R.string.ft_map_page_prospecting)
    val label = stringResource(R.string.ft_map_pages_label)
    PullDownSheet(maxHeight = maxHeight, onClose = onClose) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 12.dp)) {
            SingleChoiceSegmentedButtonRow(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 4.dp)
                    .semantics { contentDescription = label },
            ) {
                pages.forEachIndexed { index, (p, text) ->
                    SegmentedButton(
                        selected = page == p,
                        onClick = { onPage(p) },
                        shape = SegmentedButtonDefaults.itemShape(index, pages.size),
                        modifier = Modifier.heightIn(min = if (glove) 56.dp else 48.dp),
                    ) { Text(stringResource(text), maxLines = 1) }
                }
            }
            when (page) {
                LayersPage.BASE_MAP -> baseMap()
                LayersPage.PROSPECTING -> prospecting()
            }
        }
    }
}

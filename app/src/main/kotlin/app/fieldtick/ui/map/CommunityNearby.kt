package app.fieldtick.ui.map

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FtActionChip
import app.fieldtick.designsystem.LocalGloveMode
import app.fieldtick.zhava.R as ZR

/**
 * A record's map preview with a "Žhavá místa nearby" chip that opens the Map tab there with the
 * community layer on. [preview] draws the map into the given modifier (fills this box).
 */
@Composable
internal fun WithCommunityNearby(
    lat: Double?,
    lon: Double?,
    onShow: ((Double, Double) -> Unit)?,
    modifier: Modifier,
    chipAlignment: Alignment = Alignment.BottomEnd,
    preview: @Composable (Modifier) -> Unit,
) {
    if (onShow == null || lat == null || lon == null || !lat.isFinite() || !lon.isFinite()) {
        preview(modifier)
        return
    }
    Box(modifier) {
        preview(Modifier.matchParentSize())
        FtActionChip(
            onClick = { onShow(lat, lon) },
            label = { Text(stringResource(ZR.string.zm_nearby_link)) },
            leadingIcon = { Icon(Icons.Rounded.Radar, null, Modifier.size(18.dp)) },
            colors = AssistChipDefaults.assistChipColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            elevation = AssistChipDefaults.assistChipElevation(elevation = 3.dp),
            modifier = Modifier.align(chipAlignment).padding(8.dp).heightIn(min = if (LocalGloveMode.current) 56.dp else 40.dp),
        )
    }
}

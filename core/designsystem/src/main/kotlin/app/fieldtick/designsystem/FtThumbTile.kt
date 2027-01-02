package app.fieldtick.designsystem

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalDensity

/**
 * One choice of an exclusive picture choice (the map background): a drawn [preview] with its [label] underneath, a check on the
 * selected one, announced as a selected radio button. The preview is a slot (the design system does not know what it depicts) and
 * is sized by the tile. [wide] lays the tile out as a full-width row (preview at the start), used at large font scales.
 * [selectedDescription] is the spoken state ("Selected").
 */
@Composable
fun FtThumbTile(
    label: String,
    selected: Boolean,
    selectedDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    wide: Boolean = false,
    preview: @Composable (Modifier) -> Unit,
) {
    val glove = LocalGloveMode.current
    val outline = if (selected) BorderStroke(3.dp, MaterialTheme.colorScheme.primary) else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    val minSide: Dp = if (glove) 112.dp else 96.dp
    val thumb: @Composable () -> Unit = {
        Box {
            preview(
                Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .then(if (wide) Modifier.size(64.dp) else Modifier.fillMaxWidth().heightIn(min = minSide - 28.dp).aspectRatio(1.25f)),
            )
            if (selected) {
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary, modifier = Modifier.align(Alignment.TopEnd).padding(FtSpacing.xs).size(FtSize.iconSmall)) {
                    Icon(Icons.Rounded.Check, null, Modifier.padding(FtSpacing.xxs), tint = MaterialTheme.colorScheme.onPrimary)
                }
            }
        }
    }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        border = outline,
        modifier = modifier
            .heightIn(min = minSide)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = label
                if (selected) stateDescription = selectedDescription
            },
    ) {
        if (wide) {
            Row(Modifier.padding(FtSpacing.s), verticalAlignment = Alignment.CenterVertically) {
                thumb()
                Spacer(Modifier.width(FtSpacing.m))
                Text(label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            }
        } else {
            Column(Modifier.padding(FtSpacing.xs), horizontalAlignment = Alignment.CenterHorizontally) {
                thumb()
                // Several tiles share a row: a long Czech or Slovak name shrinks a little instead of breaking mid-word.
                Text(
                    label,
                    style = MaterialTheme.typography.labelMedium.let { if (label.length > 10) it.copy(fontSize = 11.sp, letterSpacing = 0.sp) else it },
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    modifier = Modifier.padding(top = FtSpacing.xs),
                )
            }
        }
    }
}

/** Tiles per row for a picture choice: four normally, two from font scale 1.3, one full-width row each from 1.8 (nothing clips). */
@Composable
fun ftThumbTilesPerRow(): Int {
    val scale = LocalDensity.current.fontScale
    return when {
        scale >= 1.8f -> 1
        scale >= 1.3f -> 2
        else -> 4
    }
}

/** Lays [count] [FtThumbTile]s out in rows of [ftThumbTilesPerRow]; an odd last row keeps the tile width of the others. */
@Composable
fun FtThumbTileGrid(count: Int, modifier: Modifier = Modifier, tile: @Composable (index: Int, rowModifier: Modifier, wide: Boolean) -> Unit) {
    val perRow = ftThumbTilesPerRow()
    Column(modifier, verticalArrangement = Arrangement.spacedBy(FtSpacing.s)) {
        for (row in (0 until count).chunked(perRow)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(FtSpacing.s)) {
                for (i in row) tile(i, Modifier.weight(1f), perRow == 1)
                repeat(perRow - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

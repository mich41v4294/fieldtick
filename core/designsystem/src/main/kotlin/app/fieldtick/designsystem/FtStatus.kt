@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.designsystem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Default icon of a [FtTone]; state is carried by icon and text, never by colour alone. */
fun ftToneIcon(tone: FtTone): ImageVector = when (tone) {
    FtTone.Neutral -> Icons.Rounded.Info
    FtTone.Ok -> Icons.Rounded.CheckCircle
    FtTone.Warn -> Icons.Rounded.Warning
    FtTone.Error -> Icons.Rounded.Error
    FtTone.Offline -> Icons.Rounded.CloudOff
    FtTone.Syncing -> Icons.Rounded.Sync
}

/**
 * Read-only status: icon + short label in a tinted rounded container. Not interactive (no ripple,
 * no button role). Keep labels to 1-3 words. Where a longer translated label must stay whole (a status
 * line under a list row), raise [maxLines] instead of letting it end in an ellipsis.
 */
@Composable
fun FtStatusChip(
    label: String,
    tone: FtTone,
    modifier: Modifier = Modifier,
    icon: ImageVector = ftToneIcon(tone),
    maxLines: Int = 2,
) {
    val colors = ftToneColors(tone)
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.small,
        color = colors.container,
        contentColor = colors.content,
        border = ftSunlightBorder(1.dp),
    ) {
        Row(
            Modifier.defaultMinSize(minHeight = 32.dp).padding(start = FtSpacing.s, end = FtSpacing.m, top = FtSpacing.xs, bottom = FtSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FtSpacing.xs + 2.dp),
        ) {
            Icon(icon, contentDescription = null, tint = colors.accent, modifier = Modifier.size(18.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Expressive silhouettes cycled by [FtAvatar] so neighbouring members look different. */
@Composable
private fun avatarShape(seed: Int): Shape = when (((seed % 5) + 5) % 5) {
    0 -> MaterialShapes.Cookie9Sided.toShape()
    1 -> MaterialShapes.Clover4Leaf.toShape()
    2 -> MaterialShapes.Sunny.toShape()
    3 -> MaterialShapes.Pill.toShape()
    else -> MaterialShapes.SoftBurst.toShape()
}

/**
 * Member avatar: initials on an expressive shape in the member's colour. Text colour is chosen for
 * contrast. Pass [describe] = null to hide it from TalkBack when the row already names the member.
 */
@Composable
fun FtAvatar(
    initials: String,
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    shapeSeed: Int = initials.hashCode(),
    describe: String? = null,
) {
    val ink = if (color.luminance() > 0.5f) Color(0xFF1B1B1B) else Color.White
    Surface(
        modifier = modifier.size(size),
        shape = avatarShape(shapeSeed),
        color = color,
        contentColor = ink,
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                initials,
                fontWeight = FontWeight.Bold,
                fontSize = (size.value * 0.4f).sp,
                maxLines = 1,
                modifier = if (describe != null) Modifier.semantics { contentDescription = describe } else Modifier.clearAndSetSemantics { },
            )
        }
    }
}

/** One entry of an [FtLegend]. */
data class FtLegendItem(val label: String, val color: Color, val shape: Shape = CircleShape)

/** Swatch + label pairs that wrap onto several lines. */
@Composable
fun FtLegend(items: List<FtLegendItem>, modifier: Modifier = Modifier) {
    FlowRow(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(FtSpacing.l),
        verticalArrangement = Arrangement.spacedBy(FtSpacing.s),
    ) {
        items.forEach { item ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(FtSpacing.s)) {
                Box(Modifier.size(12.dp).background(item.color, item.shape))
                Text(item.label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * A live value tile: a small caption (up to two lines), the value and an optional unit. Used for
 * the live screen chips and any "metric" grid. The whole tile is one TalkBack node.
 */
@Composable
fun FtMetricTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    unit: String? = null,
    tone: FtTone = FtTone.Neutral,
) {
    val colors = ftToneColors(tone)
    Surface(
        modifier = modifier.semantics(mergeDescendants = true) {},
        shape = MaterialTheme.shapes.large,
        color = colors.container,
        contentColor = colors.content,
        border = ftSunlightBorder(),
    ) {
        Column(
            Modifier.padding(FtSpacing.m).defaultMinSize(minHeight = 88.dp),
            verticalArrangement = Arrangement.spacedBy(FtSpacing.xs),
        ) {
            // Two reserved lines, wraps on words, no ellipsis at normal font size. Keep labels short.
            Row(horizontalArrangement = Arrangement.spacedBy(FtSpacing.xs)) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.content,
                    minLines = 2,
                    maxLines = 3,
                    modifier = Modifier.weight(1f),
                )
            }
            FtHeroValue(value = value, unit = unit, valueStyle = MaterialTheme.typography.titleLargeEmphasized)
        }
    }
}

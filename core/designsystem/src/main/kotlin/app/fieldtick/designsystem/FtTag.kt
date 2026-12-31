package app.fieldtick.designsystem

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

/**
 * A read-only label that looks like a Material 3 assist chip but is not interactive: no ripple, no
 * button role for TalkBack. Use it for status/value tags; use a real chip when it can be tapped.
 * With a [tone] it is filled with the tone container (like [FtStatusChip] without the icon). [shape]
 * and [contentColor] reshape the one tag surface (a round transport badge on a container colour);
 * [icon] draws a small decorative symbol before the text. [border] overrides the default outline.
 */
@Composable
fun FtTag(
    text: String,
    modifier: Modifier = Modifier,
    tone: FtTone? = null,
    containerColor: Color = Color.Transparent,
    outlined: Boolean = true,
    shape: Shape = MaterialTheme.shapes.small,
    contentColor: Color = Color.Unspecified,
    icon: ImageVector? = null,
    border: BorderStroke? = null,
) {
    val colors = tone?.let { ftToneColors(it) }
    val ink = if (contentColor != Color.Unspecified) contentColor else colors?.content ?: MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        modifier = modifier,
        shape = shape,
        color = colors?.container ?: containerColor,
        contentColor = ink,
        border = border ?: if (colors != null) ftSunlightBorder(1.dp) else if (outlined) BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant) else null,
    ) {
        Row(
            modifier = Modifier.defaultMinSize(minHeight = FtSize.chip).padding(horizontal = FtSpacing.m),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = if (icon != null) Arrangement.spacedBy(FtSpacing.xs) else Arrangement.Start,
        ) {
            if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.size(FtSize.iconXs))
            Text(text, style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** Former name of [FtTag] (no tone); kept so existing call sites compile. */
@Composable
fun StaticChip(
    text: String,
    modifier: Modifier = Modifier,
    containerColor: Color = Color.Transparent,
    outlined: Boolean = true,
) = FtTag(text, modifier, containerColor = containerColor, outlined = outlined)

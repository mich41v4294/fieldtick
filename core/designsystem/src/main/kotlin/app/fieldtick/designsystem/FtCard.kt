package app.fieldtick.designsystem

import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape

/**
 * The one card surface of the app: [androidx.compose.material3.Shapes.extraLarge] (28 dp), `surfaceContainerHigh` and the
 * sunlight outline. [FtSection] is built on it (a titled card), so there is exactly one definition of the look.
 *
 * Use [FtCard] for a bare card whose content you lay out yourself, [FtSection] when it also needs a title or supporting text.
 * Give it [onClick] to make the whole card tappable. It adds no inner padding: the content decides (16 dp is the default).
 * There is no tone: a notice that needs attention is an [FtBanner], a status tint on a metric is an `FtMetricTile`.
 *
 * A card that sits on a coloured container takes [color], [contentColor], [shape] and [border]; in sunlight mode the
 * app outline always wins over [border], so the card never disappears into the page.
 */
@Composable
fun FtCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    shape: Shape = MaterialTheme.shapes.extraLarge,
    color: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    contentColor: Color = Color.Unspecified,
    border: BorderStroke? = null,
    content: @Composable () -> Unit,
) {
    val outline = ftSunlightBorder() ?: border
    // Surface's own default is contentColorFor(color); resolve Unspecified here so the content never loses its ink.
    val ink = if (contentColor != Color.Unspecified) contentColor else contentColorFor(color)
    if (onClick == null) {
        Surface(modifier, shape = shape, color = color, contentColor = ink, border = outline, content = content)
    } else {
        Surface(onClick = onClick, modifier = modifier, shape = shape, color = color, contentColor = ink, border = outline, content = content)
    }
}

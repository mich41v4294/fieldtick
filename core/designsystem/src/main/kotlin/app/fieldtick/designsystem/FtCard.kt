package app.fieldtick.designsystem

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * The one card surface of the app: [androidx.compose.material3.Shapes.extraLarge] (28 dp), `surfaceContainerHigh` and the
 * sunlight outline. [FtSection] is built on it (a titled card), so there is exactly one definition of the look.
 *
 * Use [FtCard] for a bare card whose content you lay out yourself, [FtSection] when it also needs a title or supporting text.
 * Give it [onClick] to make the whole card tappable. It adds no inner padding: the content decides (16 dp is the default).
 * There is no tone: a notice that needs attention is an [FtBanner], a status tint on a metric is an `FtMetricTile`.
 */
@Composable
fun FtCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val shape = MaterialTheme.shapes.extraLarge
    val color = MaterialTheme.colorScheme.surfaceContainerHigh
    val border = ftSunlightBorder()
    if (onClick == null) {
        Surface(modifier, shape = shape, color = color, border = border, content = content)
    } else {
        Surface(onClick = onClick, modifier = modifier, shape = shape, color = color, border = border, content = content)
    }
}

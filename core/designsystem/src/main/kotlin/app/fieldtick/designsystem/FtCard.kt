package app.fieldtick.designsystem

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape

/**
 * The standard card: [androidx.compose.material3.Shapes.extraLarge] (28 dp), `surfaceContainerHigh` and the sunlight outline.
 * Give it [tone] for a status tint (then the colours come from [ftToneColors]), or [onClick] to make it tappable.
 * It adds no inner padding: the content decides (16 dp is the guide's default).
 */
@Composable
fun FtCard(
    modifier: Modifier = Modifier,
    tone: FtTone? = null,
    onClick: (() -> Unit)? = null,
    shape: Shape = MaterialTheme.shapes.extraLarge,
    content: @Composable () -> Unit,
) {
    val container = if (tone == null) MaterialTheme.colorScheme.surfaceContainerHigh else ftToneColors(tone).container
    val contentColor = if (tone == null) MaterialTheme.colorScheme.onSurface else ftToneColors(tone).content
    cardSurface(modifier, onClick, shape, container, contentColor, content)
}

/** A smaller card for items inside a list or grid: like [FtCard] with the `large` (16 dp) shape. */
@Composable
fun FtTile(
    modifier: Modifier = Modifier,
    tone: FtTone? = null,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) = FtCard(modifier, tone, onClick, MaterialTheme.shapes.large, content)

@Composable
private fun cardSurface(
    modifier: Modifier,
    onClick: (() -> Unit)?,
    shape: Shape,
    container: Color,
    contentColor: Color,
    content: @Composable () -> Unit,
) {
    val border = ftSunlightBorder()
    if (onClick == null) {
        Surface(modifier, shape = shape, color = container, contentColor = contentColor, border = border, content = content)
    } else {
        Surface(onClick = onClick, modifier = modifier, shape = shape, color = container, contentColor = contentColor, border = border, content = content)
    }
}

@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package app.fieldtick.designsystem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * A group title: titleSmallEmphasized in the primary colour, announced as a heading. [trailing] sits at the end
 * of the line and drops under a long title (large font, Czech/Slovak) instead of squeezing it into a
 * narrow column. [padding] is the title's own inset; the default (16 dp sides, 20 dp top, 8 dp bottom)
 * aligns with `FtSection`/`FtRowGroup` content. In a screen whose parent column is already inset, pass
 * that inset (or `PaddingValues()` when the column insets it) so the header aligns with the content
 * below instead of double-indenting.
 */
@Composable
fun FtSectionHeader(
    text: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    padding: androidx.compose.foundation.layout.PaddingValues = androidx.compose.foundation.layout.PaddingValues(
        start = FtSpacing.l, end = FtSpacing.l, top = FtSpacing.xl - FtSpacing.xs, bottom = FtSpacing.s,
    ),
) {
    val style = MaterialTheme.typography.titleSmallEmphasized
    val color = MaterialTheme.colorScheme.primary
    val frame = modifier
        .fillMaxWidth()
        .padding(padding)
    if (trailing == null) {
        Text(
            text = text,
            style = style,
            color = color,
            modifier = frame.semantics { heading() },
        )
    } else {
        FlowRow(
            frame,
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(FtSpacing.xs),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text, style = style, color = color, modifier = Modifier.padding(end = FtSpacing.s).semantics { heading() })
            trailing()
        }
    }
}

/**
 * Small explanatory text under a group. [padding] overrides the default 16/4 dp margins, e.g. to align
 * with list content inset by the parent column.
 */
@Composable
fun FtSupportingText(
    text: String,
    modifier: Modifier = Modifier,
    padding: androidx.compose.foundation.layout.PaddingValues = androidx.compose.foundation.layout.PaddingValues(
        horizontal = FtSpacing.l, vertical = FtSpacing.xs,
    ),
) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.fillMaxWidth().padding(padding),
    )
}

/**
 * Free-form grouping: a header, optional supporting text and an [FtCard] that
 * holds any content (use [FtRowGroup] when the content is a run of list rows).
 */
@Composable
fun FtSection(
    modifier: Modifier = Modifier,
    header: String? = null,
    supporting: String? = null,
    contentPadding: androidx.compose.foundation.layout.PaddingValues = androidx.compose.foundation.layout.PaddingValues(FtSpacing.l),
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.fillMaxWidth()) {
        if (header != null) FtSectionHeader(header)
        FtCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(contentPadding), verticalArrangement = Arrangement.spacedBy(FtSpacing.s), content = content)
        }
        if (supporting != null) FtSupportingText(supporting)
    }
}

/** Collects the rows of an [FtRowGroup] so each can get its segmented (top / middle / bottom) shape. */
class FtRowScope internal constructor() {
    internal val rows = mutableListOf<@Composable (ListItemShapes) -> Unit>()

    /** Adds a row; call one of the `Ft*Row` composables with the given [shapes]. */
    fun row(content: @Composable (shapes: ListItemShapes) -> Unit) {
        rows += content
    }
}

/**
 * A run of expressive segmented list rows: large outer corners, small corners between rows, a
 * hairline gap. Use plain Kotlin `if` inside [build] to show rows conditionally.
 */
@Composable
fun FtRowGroup(
    modifier: Modifier = Modifier,
    header: String? = null,
    supporting: String? = null,
    build: FtRowScope.() -> Unit,
) {
    val scope = FtRowScope().apply(build)
    Column(modifier.fillMaxWidth()) {
        if (header != null) FtSectionHeader(header)
        Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            scope.rows.forEachIndexed { i, row -> row(ftSegmentedShapes(i, scope.rows.size)) }
        }
        if (supporting != null) FtSupportingText(supporting, Modifier.padding(top = FtSpacing.xs))
    }
}

/**
 * Segmented outer corners with the same geometry in every interaction state (the Material defaults
 * round a selected or pressed middle row fully, which makes it look like a separate card).
 */
@Composable
fun ftSegmentedShapes(index: Int, count: Int): ListItemShapes {
    val shapes = ListItemDefaults.segmentedShapes(index = index, count = count)
    val shape = shapes.shape
    return shapes.copy(
        selectedShape = shape, pressedShape = shape, focusedShape = shape, hoveredShape = shape, draggedShape = shape,
    )
}

/** Shapes for a row that is not part of a group. */
@Composable
fun ftStandaloneShapes(): ListItemShapes = ftSegmentedShapes(0, 1)

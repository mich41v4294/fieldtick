@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.designsystem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** A group title: titleSmall in the primary colour, announced as a heading. */
@Composable
fun FtSectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmallEmphasized,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier
            .fillMaxWidth()
            .padding(start = FtSpacing.l, end = FtSpacing.l, top = FtSpacing.xl - FtSpacing.xs, bottom = FtSpacing.s)
            .semantics { heading() },
    )
}

/** Small explanatory text under a group. */
@Composable
fun FtSupportingText(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.fillMaxWidth().padding(horizontal = FtSpacing.l, vertical = FtSpacing.xs),
    )
}

/**
 * Free-form grouping: a header, optional supporting text and a rounded surface-container card that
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
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = ftSunlightBorder(),
            modifier = Modifier.fillMaxWidth(),
        ) {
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

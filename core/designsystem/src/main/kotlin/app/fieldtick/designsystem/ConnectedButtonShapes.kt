@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.designsystem

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.ToggleButtonShapes
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Shape

/**
 * Shapes for one item in a Material 3 connected toggle-button group.
 *
 * The default checked shape is fully round on every corner. That is useful for a standalone
 * [ToggleButton], but in a connected group it leaves the neighbouring button with a visibly sharper
 * corner at the seam. Here the selected button and the button next to it both round the shared
 * corners, so selection never introduces a mismatched edge. The outer ends keep the connected
 * group's Material 3 shapes.
 */
@Composable
fun connectedToggleButtonShapes(index: Int, count: Int, selectedIndex: Int): ToggleButtonShapes {
    if (count <= 1) return ToggleButtonDefaults.shapesFor(ButtonDefaults.MinHeight)

    val base = when (index) {
        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
        count - 1 -> ButtonGroupDefaults.connectedTrailingButtonShapes()
        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
    }
    val selected = index == selectedIndex
    val touchesSelectedOnStart = index > 0 && selectedIndex == index - 1
    val touchesSelectedOnEnd = index < count - 1 && selectedIndex == index + 1
    val full = ButtonGroupDefaults.connectedButtonCheckedShape

    fun Shape.withMatchingCorners(): Shape {
        if (this !is RoundedCornerShape) return this
        return copy(
            topStart = if (selected || touchesSelectedOnStart) full.topStart else topStart,
            topEnd = if (selected || touchesSelectedOnEnd) full.topEnd else topEnd,
            bottomStart = if (selected || touchesSelectedOnStart) full.bottomStart else bottomStart,
            bottomEnd = if (selected || touchesSelectedOnEnd) full.bottomEnd else bottomEnd,
        )
    }

    val shape = base.shape.withMatchingCorners()
    val pressedShape = base.pressedShape.withMatchingCorners()
    return ToggleButtonShapes(
        shape = shape,
        pressedShape = pressedShape,
        checkedShape = if (selected) full else shape,
    )
}

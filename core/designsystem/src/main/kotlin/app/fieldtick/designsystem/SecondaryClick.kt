package app.fieldtick.designsystem

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput

/**
 * Right mouse button (or a trackpad two-finger click) does what a long press does on touch: starts a selection, opens
 * the row's menu. Large-screen and desktop-mode users have no long press, so every long-press action also needs this.
 * Touch input is unaffected (a secondary click only exists with a mouse or trackpad); the primary click still reaches
 * the element's own click handler.
 */
@Composable
fun Modifier.onSecondaryClick(enabled: Boolean = true, action: () -> Unit): Modifier {
    if (!enabled) return this
    val current by rememberUpdatedState(action)
    return pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (down.type == PointerType.Mouse && currentEvent.buttons.isSecondaryPressed) {
                down.consume()
                val up = waitForUpOrCancellation(PointerEventPass.Initial)
                if (up != null) {
                    up.consume()
                    current()
                }
            }
        }
    }
}

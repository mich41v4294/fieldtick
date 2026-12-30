package app.fieldtick.wear.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback

/**
 * The watch UI's touch feedback in one place (UI haptics only: the alarm, Geiger and locator vibrations are the safety path of
 * [app.fieldtick.wear.Haptics] and never go through here). Each event has one meaning on every page:
 * [toggle] a switch flipped, [select] a value was switched (hero units), [confirm] an action reached the phone, [reject] it could not be sent, [tick] one step of a stepped
 * control (the crown on the sparkline window).
 */
class WearHaptics(private val feedback: HapticFeedback) {
    fun toggle(on: Boolean) = feedback.performHapticFeedback(if (on) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)

    fun select() = feedback.performHapticFeedback(HapticFeedbackType.ToggleOn)

    fun confirm() = feedback.performHapticFeedback(HapticFeedbackType.Confirm)

    fun reject() = feedback.performHapticFeedback(HapticFeedbackType.Reject)

    fun tick() = feedback.performHapticFeedback(HapticFeedbackType.SegmentTick)
}

@Composable
fun rememberWearHaptics(): WearHaptics {
    val feedback = LocalHapticFeedback.current
    return remember(feedback) { WearHaptics(feedback) }
}

package app.fieldtick.designsystem

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback

/**
 * The haptic vocabulary of the app: which feedback means what. Controls in the design system fire these themselves
 * (switch, checkbox, radio, stepped slider, segmented choice), so a screen never picks a [HapticFeedbackType] for a
 * plain tap. Long-press is for long-press gestures only.
 */
@Immutable
class FtHaptics internal constructor(private val feedback: HapticFeedback) {
    /** A switch, checkbox or radio changed: [on] picks the "on" or "off" click. */
    fun toggle(on: Boolean) = feedback.performHapticFeedback(if (on) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)

    /** One notch of a slider or stepper. */
    fun tick() = feedback.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)

    /** An action went through (scan accepted, saved). */
    fun confirm() = feedback.performHapticFeedback(HapticFeedbackType.Confirm)

    /** An action was refused (scan rejected, invalid input). */
    fun reject() = feedback.performHapticFeedback(HapticFeedbackType.Reject)

    /** A long-press gesture was recognised. */
    fun longPress() = feedback.performHapticFeedback(HapticFeedbackType.LongPress)
}

@Composable
fun rememberFtHaptics(): FtHaptics {
    val feedback = LocalHapticFeedback.current
    return remember(feedback) { FtHaptics(feedback) }
}

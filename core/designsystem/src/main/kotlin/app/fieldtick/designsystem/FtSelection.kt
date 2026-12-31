package app.fieldtick.designsystem

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxColors
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonColors
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription

/*
 * Stand-alone selection controls. Inside a list row use FtSwitchRow / FtRadioRow / FtCheckboxRow (the row is the touch
 * target); inside a clickable container of your own pass `null` as the change callback, exactly as with the Material
 * controls: the control then only draws the state and the container handles the tap (and its haptic).
 * Glove mode already raises the minimum touch target of these controls to 56 dp (see FieldTickTheme).
 * Each control that handles its own tap fires the toggle haptic of FtHaptics.
 */

/** Switch with the toggle haptic. [onCheckedChange] = null draws the state only. */
@Composable
fun FtSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    thumbContent: (@Composable () -> Unit)? = null,
    colors: SwitchColors = SwitchDefaults.colors(),
    interactionSource: MutableInteractionSource? = null,
) {
    val haptics = rememberFtHaptics()
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange?.let { change -> { on: Boolean -> haptics.toggle(on); change(on) } },
        modifier = modifier,
        thumbContent = thumbContent,
        enabled = enabled,
        colors = colors,
        interactionSource = interactionSource,
    )
}

/** Checkbox with the toggle haptic. [onCheckedChange] = null draws the state only. */
@Composable
fun FtCheckbox(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: CheckboxColors = CheckboxDefaults.colors(),
    interactionSource: MutableInteractionSource? = null,
) {
    val haptics = rememberFtHaptics()
    Checkbox(
        checked = checked,
        onCheckedChange = onCheckedChange?.let { change -> { on: Boolean -> haptics.toggle(on); change(on) } },
        modifier = modifier,
        enabled = enabled,
        colors = colors,
        interactionSource = interactionSource,
    )
}

/** Radio button with the toggle haptic. [onClick] = null draws the state only. */
@Composable
fun FtRadioButton(
    selected: Boolean,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: RadioButtonColors = RadioButtonDefaults.colors(),
    interactionSource: MutableInteractionSource? = null,
) {
    val haptics = rememberFtHaptics()
    RadioButton(
        selected = selected,
        onClick = onClick?.let { click -> { haptics.toggle(true); click() } },
        modifier = modifier,
        enabled = enabled,
        colors = colors,
        interactionSource = interactionSource,
    )
}

/** Above this many steps the stop dots get too dense; [FtSlider] snaps a continuous slider and ticks by hand instead. */
internal const val MAX_VISIBLE_STEPS = 12

/** [value] moved to the nearest of the `steps + 1` equal intervals of [range]. */
internal fun snapSliderValue(value: Float, range: ClosedFloatingPointRange<Float>, steps: Int): Float {
    if (steps <= 0) return value
    val stepSize = (range.endInclusive - range.start) / (steps + 1)
    return (range.start + kotlin.math.round((value - range.start) / stepSize) * stepSize).coerceIn(range)
}

/**
 * Slider with the app's feedback: with up to [MAX_VISIBLE_STEPS] steps Material draws the stops and ticks itself; with
 * more steps the track stays continuous, the value is snapped here and the thumb ticks on every new stop.
 * [onValueChange] receives the snapped value after [coerce] (limit it, e.g. above a paired threshold); it must feed
 * back into [value]. [description] names the slider for TalkBack and [valueDescription] is its spoken value.
 */
@Composable
fun FtSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
    colors: SliderColors = SliderDefaults.colors(),
    interactionSource: MutableInteractionSource? = null,
    description: String? = null,
    valueDescription: String? = null,
    coerce: (Float) -> Float = { it },
) {
    val haptics = rememberFtHaptics()
    val semantic = if (description != null || valueDescription != null) {
        Modifier.semantics {
            if (description != null) contentDescription = description
            if (valueDescription != null) stateDescription = valueDescription
        }
    } else Modifier
    Slider(
        value = value,
        onValueChange = {
            val next = coerce(snapSliderValue(it, valueRange, steps))
            if (next != value && steps > MAX_VISIBLE_STEPS) haptics.tick()
            onValueChange(next)
        },
        modifier = modifier.then(semantic),
        enabled = enabled,
        onValueChangeFinished = onValueChangeFinished,
        colors = colors,
        interactionSource = interactionSource ?: remember { MutableInteractionSource() },
        steps = if (steps > MAX_VISIBLE_STEPS) 0 else steps,
        valueRange = valueRange,
    )
}

/**
 * Range slider (two handles) with the same feedback as [FtSlider]: up to [MAX_VISIBLE_STEPS] steps Material draws
 * the stops and ticks itself; with more the track stays continuous, both handles snap here and tick on every new
 * stop. [description] names the slider for TalkBack and [valueDescription] is its spoken value (the current range).
 * [onValueChange] receives the snapped range; it must feed back into [value].
 */
@Composable
fun FtRangeSlider(
    value: ClosedFloatingPointRange<Float>,
    onValueChange: (ClosedFloatingPointRange<Float>) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
    colors: SliderColors = SliderDefaults.colors(),
    description: String? = null,
    valueDescription: String? = null,
) {
    val haptics = rememberFtHaptics()
    val semantic = if (description != null || valueDescription != null) {
        Modifier.semantics {
            if (description != null) contentDescription = description
            if (valueDescription != null) stateDescription = valueDescription
        }
    } else Modifier
    RangeSlider(
        value = value,
        onValueChange = {
            val start = snapSliderValue(it.start, valueRange, steps)
            val end = snapSliderValue(it.endInclusive, valueRange, steps)
            if (steps > MAX_VISIBLE_STEPS && (start != value.start || end != value.endInclusive)) haptics.tick()
            onValueChange(start..end)
        },
        modifier = modifier.then(semantic),
        enabled = enabled,
        valueRange = valueRange,
        steps = if (steps > MAX_VISIBLE_STEPS) 0 else steps,
        onValueChangeFinished = onValueChangeFinished,
        colors = colors,
    )
}

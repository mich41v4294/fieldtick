@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.designsystem

import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LoadingIndicatorDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProgressIndicatorDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.WavyProgressIndicatorDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign

/**
 * The expressive morphing loading indicator. Freezes (determinate, half way) when the user turned
 * animations off. Announces "Loading" to TalkBack unless [description] says otherwise. [color]
 * overrides the indicator colour (the contained variant keeps its own default when null).
 */
@Composable
fun FtLoadingIndicator(
    modifier: Modifier = Modifier,
    size: androidx.compose.ui.unit.Dp = FtSize.loading,
    description: String = stringResource(R.string.ft_ds_loading),
    contained: Boolean = false,
    color: Color? = null,
) {
    val reduce = rememberReduceMotion()
    val m = modifier.size(size).semantics { contentDescription = description }
    when {
        contained && reduce -> ContainedLoadingIndicator(progress = { 0.5f }, modifier = m, indicatorColor = color ?: LoadingIndicatorDefaults.containedIndicatorColor)
        contained -> ContainedLoadingIndicator(modifier = m, indicatorColor = color ?: LoadingIndicatorDefaults.containedIndicatorColor)
        reduce -> LoadingIndicator(progress = { 0.5f }, modifier = m, color = color ?: LoadingIndicatorDefaults.indicatorColor)
        else -> LoadingIndicator(modifier = m, color = color ?: LoadingIndicatorDefaults.indicatorColor)
    }
}

/** A centred loading indicator with an optional line of text under it, filling the available space. */
@Composable
fun FtLoadingBox(modifier: Modifier = Modifier, message: String? = null) {
    Column(
        modifier.fillMaxWidth().padding(FtSpacing.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(FtSpacing.l, Alignment.CenterVertically),
    ) {
        FtLoadingIndicator(contained = true, size = FtSize.loadingContained)
        if (message != null) {
            Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
    }
}

/**
 * Linear progress: the wavy bar by default, the plain bar with [wavy] = false (a determinate download,
 * a level meter). Null [progress] is indeterminate; [color] and [trackColor] override the indicator
 * colours. The wave stops when animations are off.
 */
@Composable
fun FtProgressBar(
    modifier: Modifier = Modifier,
    progress: (() -> Float)? = null,
    wavy: Boolean = true,
    color: Color? = null,
    trackColor: Color? = null,
) {
    val reduce = rememberReduceMotion()
    val m = modifier.fillMaxWidth()
    val amplitude: (Float) -> Float = { if (reduce) 0f else 1f }
    if (wavy) {
        val c = color ?: WavyProgressIndicatorDefaults.indicatorColor
        val t = trackColor ?: WavyProgressIndicatorDefaults.trackColor
        if (progress != null) LinearWavyProgressIndicator(progress = progress, modifier = m, color = c, trackColor = t, amplitude = amplitude)
        else LinearWavyProgressIndicator(modifier = m, color = c, trackColor = t, amplitude = if (reduce) 0f else 1f)
    } else {
        val c = color ?: ProgressIndicatorDefaults.linearColor
        val t = trackColor ?: ProgressIndicatorDefaults.linearTrackColor
        if (progress != null) LinearProgressIndicator(progress = progress, modifier = m, color = c, trackColor = t)
        else LinearProgressIndicator(modifier = m, color = c, trackColor = t)
    }
}

/**
 * Circular wavy progress ring: a measurement under way ([progress]: the rock wizard, the background
 * capture) or an indeterminate one. [stroke] and [trackStroke] override the ring weight. The wave
 * stops when animations are off. For a busy indicator with no value use [FtLoadingIndicator].
 */
@Composable
fun FtProgressRing(
    modifier: Modifier = Modifier,
    progress: (() -> Float)? = null,
    color: Color? = null,
    trackColor: Color? = null,
    stroke: Stroke? = null,
    trackStroke: Stroke? = null,
) {
    val reduce = rememberReduceMotion()
    val amplitude: (Float) -> Float = { if (reduce) 0f else 1f }
    val c = color ?: WavyProgressIndicatorDefaults.indicatorColor
    val t = trackColor ?: WavyProgressIndicatorDefaults.trackColor
    val s = stroke ?: WavyProgressIndicatorDefaults.circularIndicatorStroke
    val ts = trackStroke ?: WavyProgressIndicatorDefaults.circularTrackStroke
    if (progress != null) {
        CircularWavyProgressIndicator(progress = progress, modifier = modifier, color = c, trackColor = t, stroke = s, trackStroke = ts, amplitude = amplitude)
    } else {
        CircularWavyProgressIndicator(modifier = modifier, color = c, trackColor = t, stroke = s, trackStroke = ts, amplitude = if (reduce) 0f else 1f)
    }
}

/** An inline "busy" line for sheets and cards: a small loading indicator and the [message] beside it. */
@Composable
fun FtLoadingRow(message: String, modifier: Modifier = Modifier) {
    androidx.compose.foundation.layout.Row(
        // One node for TalkBack: the indicator's description and the text say the same thing.
        modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = message },
        horizontalArrangement = Arrangement.spacedBy(FtSpacing.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FtLoadingIndicator(size = FtSize.icon + FtSpacing.s, description = message)
        Text(message, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
}

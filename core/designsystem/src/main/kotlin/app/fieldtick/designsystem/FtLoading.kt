@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.designsystem

import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/**
 * The expressive morphing loading indicator. Freezes (determinate, half way) when the user turned
 * animations off. Announces "Loading" to TalkBack unless [description] says otherwise.
 */
@Composable
fun FtLoadingIndicator(
    modifier: Modifier = Modifier,
    size: androidx.compose.ui.unit.Dp = FtSize.loading,
    description: String = stringResource(R.string.ft_ds_loading),
    contained: Boolean = false,
) {
    val reduce = rememberReduceMotion()
    val m = modifier.size(size).semantics { contentDescription = description }
    when {
        contained && reduce -> ContainedLoadingIndicator(progress = { 0.5f }, modifier = m)
        contained -> ContainedLoadingIndicator(modifier = m)
        reduce -> LoadingIndicator(progress = { 0.5f }, modifier = m)
        else -> LoadingIndicator(modifier = m)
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

/** Wavy linear progress; null [progress] is indeterminate. The wave stops when animations are off. */
@Composable
fun FtProgressBar(modifier: Modifier = Modifier, progress: (() -> Float)? = null) {
    val reduce = rememberReduceMotion()
    val m = modifier.fillMaxWidth()
    val amplitude: (Float) -> Float = { if (reduce) 0f else 1f }
    if (progress != null) LinearWavyProgressIndicator(progress = progress, modifier = m, amplitude = amplitude)
    else LinearWavyProgressIndicator(modifier = m, amplitude = if (reduce) 0f else 1f)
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

package app.fieldtick.wear.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.wear.compose.material3.TimeSource

/** A constant clock for screenshot tests: the TimeText would otherwise render the real time and differ on every run. */
internal object PinnedWatchTime : TimeSource {
    const val TIME = "10:09"
    @Composable override fun currentTime(): String = TIME
}

/** Renders [content] with the watch clock pinned to [PinnedWatchTime]. */
@Composable
internal fun WithPinnedWatchTime(content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalWatchTimeSource provides PinnedWatchTime) { content() }

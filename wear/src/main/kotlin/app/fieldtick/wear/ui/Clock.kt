package app.fieldtick.wear.ui

import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.TimeSource
import androidx.wear.compose.material3.TimeText
import androidx.wear.compose.material3.TimeTextDefaults
import androidx.wear.compose.material3.timeTextCurvedText

/** Overrides the clock of [WatchTimeText] (screenshots pin it); null = the system time. */
internal val LocalWatchTimeSource = staticCompositionLocalOf<TimeSource?> { null }

/**
 * The small curved clock at the top of every watch screen (LIVE, ACTIONS, STATUS, alarm; ambient too), so the
 * wearer always knows the time while the app replaces the watch face. It sits on TimeText's own dark backing,
 * so the default light text stays readable on the coloured alarm screen as well; [color] is there for special
 * cases. In always-on mode it shifts with the LIVE content for burn-in protection.
 */
@Composable
fun WatchTimeText(color: Color = Color.Unspecified) = CapFontScale { WatchTimeTextContent(color) }

@Composable
private fun WatchTimeTextContent(color: Color) {
    val (dx, dy) = burnInShift(LocalAmbient.current)
    val modifier = Modifier.offset(x = dx.dp, y = dy.dp)
    val source = LocalWatchTimeSource.current ?: TimeTextDefaults.rememberTimeSource(TimeTextDefaults.timeFormat())
    if (color == Color.Unspecified) {
        TimeText(modifier = modifier, timeSource = source)
    } else {
        val style = TimeTextDefaults.timeTextStyle(color = color)
        TimeText(modifier = modifier, timeSource = source) { time -> timeTextCurvedText(time, style) }
    }
}

/**
 * Caps the font scale for screens whose geometry is fixed to the round display (the LIVE gauge, the curved clock):
 * beyond ~1.5x the status row, clock and readout overlap and clip at the bezel. Scrolling lists are not capped.
 */
@Composable
fun CapFontScale(max: Float = 1.5f, content: @Composable () -> Unit) {
    val d = androidx.compose.ui.platform.LocalDensity.current
    if (d.fontScale <= max) {
        content()
    } else {
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(d.density, max),
        ) { content() }
    }
}

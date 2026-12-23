package app.fieldtick.wear.ui

import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.TimeText
import androidx.wear.compose.material3.TimeTextDefaults
import androidx.wear.compose.material3.timeTextCurvedText

/**
 * The small curved clock at the top of every watch screen (LIVE, ACTIONS, STATUS, alarm; ambient too), so the
 * wearer always knows the time while the app replaces the watch face. It sits on TimeText's own dark backing,
 * so the default light text stays readable on the coloured alarm screen as well; [color] is there for special
 * cases. In always-on mode it shifts with the LIVE content for burn-in protection.
 */
@Composable
fun WatchTimeText(color: Color = Color.Unspecified) {
    val (dx, dy) = burnInShift(LocalAmbient.current)
    val modifier = Modifier.offset(x = dx.dp, y = dy.dp)
    if (color == Color.Unspecified) {
        TimeText(modifier = modifier)
    } else {
        val style = TimeTextDefaults.timeTextStyle(color = color)
        TimeText(modifier = modifier) { time -> timeTextCurvedText(time, style) }
    }
}

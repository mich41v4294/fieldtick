package app.fieldtick.wear.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.wear.compose.material3.TimeText
import androidx.wear.compose.material3.TimeTextDefaults
import androidx.wear.compose.material3.timeTextCurvedText

/**
 * The small curved clock at the top of every watch screen (LIVE, ACTIONS, STATUS, alarm; ambient too), so the
 * wearer always knows the time while the app replaces the watch face. [color] overrides the text colour (e.g.
 * black on the coloured alarm screen).
 */
@Composable
fun WatchTimeText(color: Color = Color.Unspecified) {
    if (color == Color.Unspecified) {
        TimeText()
    } else {
        val style = TimeTextDefaults.timeTextStyle(color = color)
        TimeText { time -> timeTextCurvedText(time, style) }
    }
}

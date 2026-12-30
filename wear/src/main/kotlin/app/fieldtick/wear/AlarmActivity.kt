package app.fieldtick.wear

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.EdgeButtonSize
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.Text
import app.fieldtick.model.AlarmLevel
import app.fieldtick.wear.logic.Fmt
import app.fieldtick.wear.ui.CapFontScale
import app.fieldtick.wear.ui.FieldTickTheme
import app.fieldtick.wear.ui.WatchPalette
import app.fieldtick.wear.ui.WatchTimeText
import app.fieldtick.wear.ui.WearType
import app.fieldtick.wear.ui.levelColor
import app.fieldtick.wear.ui.levelName
import app.fieldtick.wear.ui.onLevelColor

/**
 * Full-screen alarm, launched by the alarm notification's full-screen intent (screen off / other
 * app) or by WatchActivity when it is in front. It can't be swiped away or backed out of: the
 * wearer must acknowledge (or the alarm clears). Closes itself when the alarm is acknowledged or
 * the phone reports "back to normal".
 */
class AlarmActivity : ComponentActivity() {
    private val handler = Handler(Looper.getMainLooper())
    private val releaseScreen = Runnable { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        AlarmCenter.load(this)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Ignored on purpose: an alarm must be acknowledged.
            }
        })
        setContent {
            FieldTickTheme {
                val active by AlarmCenter.active.collectAsStateWithLifecycle()
                val a = active
                LaunchedEffect(a) {
                    if (!AlarmCenter.needsScreen(a)) finish()
                }
                if (a != null) {
                    AlarmScreen(a, onAck = {
                        AlarmCenter.acknowledge(this@AlarmActivity)
                        finish()
                    })
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        visible = true
        // Keep the alarm readable for a while, but don't burn the battery if nobody looks.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        handler.removeCallbacks(releaseScreen)
        handler.postDelayed(releaseScreen, KEEP_ON_MS)
    }

    override fun onStop() {
        visible = false
        handler.removeCallbacks(releaseScreen)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onStop()
    }

    companion object {
        private const val KEEP_ON_MS = 60_000L

        /** True while the alarm screen is on screen (the guard then skips re-posting the full-screen intent). */
        @Volatile var visible: Boolean = false
            private set
    }
}

@Composable
internal fun AlarmScreen(a: ActiveAlarm, onAck: () -> Unit) {
    val bg = levelColor(a.level)
    val fg = onLevelColor(a.level)
    val latest by LiveStore.latest.collectAsStateWithLifecycle()
    val f = latest?.frame
    val title = levelName(a.level)
    AppScaffold(timeText = { WatchTimeText() }) {
      // Fixed geometry on the round display: beyond 1.5x the value line and the OK button collide.
      CapFontScale {
        Box(Modifier.fillMaxSize().background(bg), contentAlignment = Alignment.Center) {
            // Small (40 mm) watches: drop the icon and keep one line of text so the value stays above the button.
            val compact = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 210
            Column(
                Modifier.fillMaxSize().padding(start = 24.dp, end = 24.dp, top = if (compact) 24.dp else 30.dp, bottom = if (compact) 74.dp else 80.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                if (!compact) {
                    Icon(
                        painterResource(if (a.level == AlarmLevel.CONNECTION_LOST) R.drawable.ic_phone else R.drawable.ic_warning),
                        contentDescription = null,
                        tint = fg,
                        modifier = Modifier.size(22.dp),
                    )
                }
                BasicText(
                    text = title,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(34.dp)
                        .semantics { liveRegion = LiveRegionMode.Assertive },
                    style = WearType.alarmTitle().copy(color = fg),
                    maxLines = 1,
                    autoSize = WearType.alarmTitleAutoSize,
                )
                // 40 mm: a local alarm (title + hint) drops its text line, which only repeats the title and was cut to "Z telefónu neprich…".
                if (a.text.isNotEmpty() && a.text != title && !(compact && a.local)) {
                    Text(
                        app.fieldtick.wear.logic.SurfaceFormat.display(a.text),
                        color = fg,
                        style = WearType.alarmDetail(),
                        maxLines = if (compact) 1 else 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(2.dp))
                if (a.local) {
                    Text(
                        stringResource(R.string.alarm_local_hint),
                        color = fg,
                        style = WearType.alarmHint(),
                        // Two lines also on 40 mm watches: the hint is the only instruction on the phone-lost alarm.
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else if (f != null && f.doseRateMicroSvH.isFinite()) {
                    // The alarm text usually already names the dose rate: do not print it twice.
                    val rate = app.fieldtick.wear.logic.SurfaceFormat.rate(f.doseRateMicroSvH)
                    val valueLine = if (a.text.contains(rate.value)) Fmt.ratio(f.backgroundRatio) else "$rate · ${Fmt.ratio(f.backgroundRatio)}"
                    if (compact) {
                        // One line that shrinks to fit: the ratio (the key info) must never be cut off.
                        BasicText(
                            valueLine,
                            modifier = Modifier.fillMaxWidth(),
                            style = WearType.alarmValueCompact().copy(color = fg),
                            maxLines = 1,
                            autoSize = WearType.alarmValueCompactAutoSize,
                        )
                    } else {
                        Text(
                            valueLine,
                            color = fg,
                            style = WearType.alarmValue(),
                            maxLines = 2,
                        )
                    }
                }
            }
            EdgeButton(
                onClick = onAck,
                modifier = Modifier.align(Alignment.BottomCenter),
                buttonSize = EdgeButtonSize.Medium,
                colors = ButtonDefaults.buttonColors(containerColor = Color.Black, contentColor = Color(WatchPalette.ON_BLACK), iconColor = Color(WatchPalette.ON_BLACK)),
            ) {
                // Short label so it never wraps; TalkBack still says "Acknowledge".
                val ack = stringResource(R.string.action_acknowledge)
                Icon(painterResource(R.drawable.ic_check), contentDescription = null, modifier = Modifier.size(26.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.action_ack_short), style = WearType.alarmAction(), modifier = Modifier.semantics { contentDescription = ack })
            }
        }
      }
    }
}

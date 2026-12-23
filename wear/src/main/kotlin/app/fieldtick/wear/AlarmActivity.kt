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
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.EdgeButtonSize
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.Text
import app.fieldtick.model.AlarmLevel
import app.fieldtick.wear.logic.Fmt
import app.fieldtick.wear.ui.FieldTickTheme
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
private fun AlarmScreen(a: ActiveAlarm, onAck: () -> Unit) {
    val bg = levelColor(a.level)
    val fg = onLevelColor(a.level)
    val latest by LiveStore.latest.collectAsStateWithLifecycle()
    val f = latest?.frame
    val title = levelName(a.level)
    AppScaffold(timeText = {}) {
        Box(Modifier.fillMaxSize().background(bg), contentAlignment = Alignment.Center) {
            Column(
                Modifier.fillMaxSize().padding(start = 24.dp, end = 24.dp, top = 30.dp, bottom = 78.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(
                    painterResource(if (a.level == AlarmLevel.CONNECTION_LOST) R.drawable.ic_phone else R.drawable.ic_warning),
                    contentDescription = null,
                    tint = fg,
                    modifier = Modifier.size(22.dp),
                )
                BasicText(
                    text = title,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(34.dp)
                        .semantics { liveRegion = LiveRegionMode.Assertive },
                    style = TextStyle(color = fg, fontWeight = FontWeight.Black, textAlign = TextAlign.Center),
                    maxLines = 1,
                    autoSize = TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = 28.sp, stepSize = 1.sp),
                )
                if (a.text.isNotEmpty() && a.text != title) {
                    // Shrinks (down to 11 sp) rather than losing its second line: on a small round screen the
                    // reason ("Hot: ×13.6 background") was cut to "Hot:" by the space left above the button.
                    BasicText(
                        a.text,
                        modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                        style = TextStyle(color = fg, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        autoSize = TextAutoSize.StepBased(minFontSize = 11.sp, maxFontSize = 15.sp, stepSize = 1.sp),
                    )
                }
                Spacer(Modifier.height(2.dp))
                if (a.local) {
                    BasicText(
                        stringResource(R.string.alarm_local_hint),
                        modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                        style = TextStyle(color = fg, fontSize = 12.sp, textAlign = TextAlign.Center),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = 12.sp, stepSize = 1.sp),
                    )
                } else if (f != null && f.doseRateMicroSvH.isFinite()) {
                    Text(
                        "${Fmt.doseRate(f.doseRateMicroSvH)} ${stringResource(R.string.unit_usvh)} · ${Fmt.ratio(f.backgroundRatio)}",
                        color = fg,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                    )
                }
            }
            EdgeButton(
                onClick = onAck,
                modifier = Modifier.align(Alignment.BottomCenter),
                buttonSize = EdgeButtonSize.Medium,
                colors = ButtonDefaults.buttonColors(containerColor = Color.Black, contentColor = Color.White, iconColor = Color.White),
            ) {
                Icon(painterResource(R.drawable.ic_check), contentDescription = null)
                // One line, shrinking if needed: "Acknowledge" used to break mid-word ("Acknowle|dge").
                BasicText(
                    stringResource(R.string.action_acknowledge),
                    style = TextStyle(color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium),
                    maxLines = 1,
                    softWrap = false,
                    autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = 15.sp, stepSize = 1.sp),
                )
            }
        }
    }
}

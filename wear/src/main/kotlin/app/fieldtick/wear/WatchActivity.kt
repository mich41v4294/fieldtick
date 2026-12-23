package app.fieldtick.wear

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.os.SystemClock
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import app.fieldtick.wearbridge.AlarmLevel
import app.fieldtick.wearbridge.LinkState
import app.fieldtick.wearbridge.WatchAction
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

class WatchActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WatchNotifications.ensureChannels(this)
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        setContent { MaterialTheme { WatchApp() } }
    }

    override fun onResume() {
        super.onResume()
        // Foreground start is always allowed; covers the case where a background start was refused.
        if (LiveStore.armed) WatchGuardService.tryStart(this)
    }
}

private fun levelColor(level: AlarmLevel): Color = when (level) {
    AlarmLevel.NONE -> Color(0xFF3DDC97)
    AlarmLevel.NOTICE -> Color(0xFFFFB300)
    AlarmLevel.WARNING -> Color(0xFFFF7043)
    AlarmLevel.DANGER -> Color(0xFFFF3B30)
    AlarmLevel.CONNECTION_LOST -> Color(0xFFCE93D8)
}

private fun fmt(uSvH: Float): String = when {
    uSvH.isNaN() -> "–"
    uSvH < 1 -> String.format(Locale.ROOT, "%.3f", uSvH)
    uSvH < 10 -> String.format(Locale.ROOT, "%.2f", uSvH)
    uSvH < 100 -> String.format(Locale.ROOT, "%.1f", uSvH)
    else -> String.format(Locale.ROOT, "%.0f", uSvH)
}

@Composable
fun WatchApp() {
    val frame by LiveStore.frame.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            now = SystemClock.elapsedRealtime()
        }
    }
    val f = frame
    val age = now - LiveStore.receivedAtElapsed
    val stale = f != null && f.link != LinkState.DISCONNECTED && age > 10_000
    val level = when {
        f == null -> AlarmLevel.NONE
        stale -> AlarmLevel.CONNECTION_LOST
        else -> f.alarm
    }
    AppScaffold {
        val scroll = rememberLazyListState()
        ScreenScaffold(
            scrollState = scroll,
            edgeButton = {
                EdgeButton(onClick = { scope.launch { sendAction(context, WatchAction.ANNOUNCE) } }) { Text("Announce") }
            },
        ) { _ ->
          LazyColumn(state = scroll, modifier = Modifier.fillMaxSize()) { item {
            Box(Modifier.fillParentMaxSize().padding(bottom = 40.dp), contentAlignment = Alignment.Center) {
                if (f != null && !stale && f.link == LinkState.CONNECTED) {
                    CircularProgressIndicator(
                        progress = { (f.doseRateMicroSvH / 1f).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxSize().padding(4.dp),
                        strokeWidth = 8.dp,
                    )
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    when {
                        f == null -> Text("Waiting for phone…", textAlign = TextAlign.Center)
                        f.link == LinkState.DISCONNECTED -> Text("Session ended", textAlign = TextAlign.Center)
                        stale -> {
                            Text("NO DATA", color = levelColor(level), fontSize = 26.sp, fontWeight = FontWeight.Black)
                            Text("phone silent ${age / 1000}s", style = MaterialTheme.typography.bodySmall)
                        }
                        f.link != LinkState.CONNECTED -> {
                            Text(f.link.name.lowercase().replace('_', ' '), color = levelColor(AlarmLevel.CONNECTION_LOST), fontSize = 20.sp, fontWeight = FontWeight.Bold)
                            Text("last ${fmt(f.doseRateMicroSvH)} µSv/h", style = MaterialTheme.typography.bodySmall)
                        }
                        else -> {
                            Text(fmt(f.doseRateMicroSvH), color = levelColor(level), fontSize = 44.sp, fontWeight = FontWeight.Black)
                            Text("µSv/h", style = MaterialTheme.typography.titleSmall)
                            Text("${f.cps.toInt()} cps ±${f.cpsErrPct.toInt()}%", style = MaterialTheme.typography.bodyMedium)
                            if (f.deviceBatteryPct >= 0) Text("🔋 ${f.deviceBatteryPct}%", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
          } }
        }
    }
}

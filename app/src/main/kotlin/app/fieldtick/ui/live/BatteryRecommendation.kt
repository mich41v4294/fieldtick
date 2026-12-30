package app.fieldtick.ui.live

import app.fieldtick.prefs.SharedPreferencesKeyValueStore
import app.fieldtick.prefs.PrefsFiles
import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.fieldtick.R
import app.fieldtick.app
import app.fieldtick.designsystem.FtBanner
import app.fieldtick.designsystem.FtTone
import app.fieldtick.ui.connect.BatteryExemption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Battery optimisation is only ever a recommendation (Play policy flags apps that request the exemption
 * themselves): a dismissible card on the Live tab once a survey has been running for a while and Android may
 * still pause it with the screen off. It opens the system's battery list; nothing is changed by the app.
 */
object BatteryRecommendation {
    /** How long a survey must have been running before the hint appears. */
    const val MIN_RUNNING_MS = 20 * 60_000L

    /** Pure rule, unit tested. */
    fun shouldShow(running: Boolean, startedAtWallMs: Long?, nowWallMs: Long, exempt: Boolean, dismissed: Boolean): Boolean =
        running && !exempt && !dismissed && startedAtWallMs != null && nowWallMs - startedAtWallMs >= MIN_RUNNING_MS

    private const val KEY_DISMISSED = "battery_card_dismissed"

    fun dismissed(context: Context): Boolean = SharedPreferencesKeyValueStore.open(context, PrefsFiles.JIT_PERMISSIONS).getBoolean(KEY_DISMISSED, false)

    fun dismiss(context: Context) {
        SharedPreferencesKeyValueStore.open(context, PrefsFiles.JIT_PERMISSIONS).edit { putBoolean(KEY_DISMISSED, true) }
    }
}

/** The recommendation card for `LocalLiveRecommendation`, or null while it should not show. */
@Composable
fun rememberBatteryRecommendation(): (@Composable () -> Unit)? {
    val context = LocalContext.current
    val survey by context.app.graph.state.collectAsStateWithLifecycle()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    // Starts hidden and reads the stored choice off the main thread (the first SharedPreferences read is disk I/O).
    var dismissed by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) { dismissed = withContext(Dispatchers.IO) { BatteryRecommendation.dismissed(context) } }
    var exempt by remember { mutableStateOf(BatteryExemption.isExempt(context)) }
    LaunchedEffect(survey.isRunning) {
        while (survey.isRunning) {
            now = System.currentTimeMillis()
            delay(30_000)
        }
    }
    // Back from the system battery list: the exemption may have been granted.
    LifecycleResumeEffect(Unit) {
        exempt = BatteryExemption.isExempt(context)
        onPauseOrDispose { }
    }
    if (!BatteryRecommendation.shouldShow(survey.isRunning, survey.recording.startedAtWallMs, now, exempt, dismissed)) return null
    val title = stringResource(R.string.jit_battery_title)
    val body = stringResource(R.string.jit_battery_body)
    val action = stringResource(R.string.jit_battery_action)
    return {
        FtBanner(
            message = body,
            title = title,
            tone = FtTone.Neutral,
            icon = Icons.Rounded.BatterySaver,
            actionLabel = action,
            onAction = { BatteryExemption.request(context) },
            onDismiss = { BatteryRecommendation.dismiss(context); dismissed = true },
        )
    }
}

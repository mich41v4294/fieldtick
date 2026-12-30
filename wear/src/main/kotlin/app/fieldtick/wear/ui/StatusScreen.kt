package app.fieldtick.wear.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.ActivityNotFoundException
import androidx.core.net.toUri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnItemScope
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.AlertDialog
import androidx.wear.compose.material3.AlertDialogDefaults
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.TransformationSpec
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LinkState
import app.fieldtick.wear.AlarmCenter
import app.fieldtick.wear.GuardState
import app.fieldtick.wear.LiveStore
import app.fieldtick.wear.R
import app.fieldtick.wear.Received
import app.fieldtick.wear.WatchGuardService
import app.fieldtick.wear.WatchNotifications
import app.fieldtick.wear.logic.AlarmEvent
import app.fieldtick.wear.logic.Fmt
import kotlinx.coroutines.delay
import java.util.Date

@Composable
fun StatusScreen(inFront: Boolean = true) {
    val context = LocalContext.current
    // Frames arrive every second: the page reads only what it shows, so it recomposes when that changes (the phone
    // row's age reads the clock itself).
    val latestState = LiveStore.latest.collectAsStateWithLifecycle()
    val reachable by LiveStore.phoneReachable.collectAsStateWithLifecycle()
    val phoneName by LiveStore.phoneName.collectAsStateWithLifecycle()
    val guard by LiveStore.guardState.collectAsStateWithLifecycle()
    val history by AlarmCenter.historyFlow.collectAsStateWithLifecycle()
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    // Re-check permission-style state when the page is shown again.
    var permTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(inFront) {
        while (inFront) {
            now = SystemClock.elapsedRealtime()
            delay(1_000)
        }
    }
    val f by remember { derivedStateOf { StatusFrameUi.of(latestState.value) } }
    val armed by remember { derivedStateOf { latestState.value; now; LiveStore.armed } }
    // "Last message: 3 s ago" as shown (null = nothing received yet): a frame arriving within the same shown second
    // changes nothing on screen, and neither does a frame while the page is not in front (its clock is stopped).
    val phoneAge by remember { derivedStateOf { latestState.value?.let { Fmt.age(maxOf(0L, now - it.atElapsed)) } } }
    val timeFmt = remember(context) { android.text.format.DateFormat.getTimeFormat(context) }

    // Re-check permissions whenever the app comes back (e.g. from Settings).
    LifecycleResumeEffect(Unit) {
        permTick++
        onPauseOrDispose { }
    }
    var notifAsked by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { permTick++ }
    fun openNotificationSettings() {
        try {
            context.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
            )
        } catch (_: ActivityNotFoundException) {
            Log.w("FieldTick", "no notification settings screen on this watch")
        }
    }
    // System calls: asked again when the page resumes or the permission dialog returns, not on every recomposition.
    val notificationsDenied = remember(permTick) {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    }
    val fsiDenied = remember(permTick) { !WatchNotifications.canUseFullScreenIntent(context) }

    val listState = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    ScreenScaffold(scrollState = listState) { contentPadding ->
        TransformingLazyColumn(state = listState, contentPadding = contentPadding.withPageIndicatorRoom()) {
            item {
                ListHeader(Modifier.fillMaxWidth().transformedHeight(this, spec), transformation = SurfaceTransformation(spec)) {
                    Text(stringResource(R.string.status_title))
                }
            }
            if (notificationsDenied) {
                item {
                    WarnButton(this, spec, R.string.status_notifications_off, secondary = stringResource(R.string.status_tap_to_allow)) {
                        // After one refusal the system dialog may not show again: open Settings.
                        if (!notifAsked) {
                            notifAsked = true
                            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            openNotificationSettings()
                        }
                    }
                }
            }
            if (fsiDenied) {
                item {
                    WarnButton(this, spec, R.string.status_fsi_off, secondary = stringResource(R.string.status_tap_to_allow)) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                            try {
                                context.startActivity(
                                    Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, "package:${context.packageName}".toUri()),
                                )
                            } catch (_: ActivityNotFoundException) {
                                openNotificationSettings()
                            }
                        }
                    }
                }
            }
            item {
                val age = phoneAge
                val phoneText = when {
                    age == null && reachable == false -> stringResource(R.string.status_phone_unreachable)
                    age == null -> stringResource(R.string.status_phone_never)
                    else -> stringResource(R.string.status_phone_age, age) +
                        if (reachable == false) " · " + stringResource(R.string.status_phone_unreachable) else ""
                }
                InfoRow(this, spec, R.drawable.ic_phone, stringResource(R.string.status_phone) + (phoneName?.let { " · $it" } ?: ""), phoneText)
            }
            val fr = f
            if (fr != null) {
                item {
                    val batt = if (fr.batteryPct >= 0) {
                        stringResource(R.string.status_battery, fr.batteryPct)
                    } else {
                        stringResource(R.string.status_battery_unknown)
                    }
                    InfoRow(this, spec, R.drawable.ic_battery, stringResource(R.string.status_detector), "${linkName(fr.link)} · $batt")
                }
                item {
                    InfoRow(this, spec, R.drawable.ic_shield, stringResource(R.string.status_session_dose), fr.sessionDose)
                }
            }
            item {
                val guardText = stringResource(
                    when (guard) {
                        GuardState.IDLE -> R.string.guard_idle
                        GuardState.RUNNING -> R.string.guard_running
                        GuardState.REFUSED -> R.string.guard_refused
                        GuardState.STOPPED_BY_USER -> R.string.guard_stopped
                        GuardState.AUTO_STOPPED -> R.string.guard_auto_stopped
                    },
                )
                if (guard == GuardState.REFUSED && armed) {
                    // We are in the foreground now, so starting the service is allowed.
                    WarnButton(this, spec, R.string.action_arm_guard, secondary = stringResource(R.string.guard_tap_to_arm)) {
                        WatchGuardService.tryStart(context, fromForeground = true)
                    }
                } else {
                    InfoRow(this, spec, R.drawable.ic_shield, stringResource(R.string.status_guard), guardText)
                }
            }
            item {
                ListHeader(Modifier.fillMaxWidth().transformedHeight(this, spec), transformation = SurfaceTransformation(spec)) {
                    Text(stringResource(R.string.status_alarms))
                }
            }
            if (history.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.status_alarms_empty),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, spec).padding(8.dp),
                    )
                }
            } else {
                items(history) { e -> HistoryRow(this, spec, e, timeFmt.format(Date(e.wallMs))) }
                item {
                    Button(
                        onClick = { confirmClear = true },
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                        transformation = SurfaceTransformation(spec),
                        colors = ButtonDefaults.outlinedButtonColors(),
                        border = ButtonDefaults.outlinedButtonBorder(enabled = true),
                        icon = { Icon(painterResource(R.drawable.ic_delete), contentDescription = null) },
                        label = { Text(stringResource(R.string.status_clear_history)) },
                    )
                }
            }
        }
    }
    AlertDialog(
        visible = confirmClear,
        onDismissRequest = { confirmClear = false },
        title = { Text(stringResource(R.string.confirm_clear_history_title), textAlign = TextAlign.Center) },
        confirmButton = {
            AlertDialogDefaults.ConfirmButton(onClick = {
                confirmClear = false
                AlarmCenter.clearHistory(context)
            })
        },
        dismissButton = { AlertDialogDefaults.DismissButton(onClick = { confirmClear = false }) },
    )
}

/** The frame fields the STATUS page shows (equal → no recomposition); null before the first frame. */
@Immutable
private data class StatusFrameUi(val link: LinkState, val batteryPct: Int, val sessionDose: String) {
    companion object {
        fun of(rx: Received?): StatusFrameUi? = rx?.frame?.let {
            StatusFrameUi(it.link, it.deviceBatteryPct, app.fieldtick.wear.logic.SurfaceFormat.dose(it.sessionDoseMicroSv).toString())
        }
    }
}

@Composable
private fun InfoRow(scope: TransformingLazyColumnItemScope, spec: TransformationSpec, icon: Int, title: String, value: String) {
    Box(
        Modifier
            .fillMaxWidth()
            .transformedHeight(scope, spec)
            .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(24.dp))
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .semantics(mergeDescendants = true) {},
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(8.dp))
            Column {
                Text(title, style = MaterialTheme.typography.labelMedium)
                Text(value, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun WarnButton(
    scope: TransformingLazyColumnItemScope,
    spec: TransformationSpec,
    label: Int,
    secondary: String? = null,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().transformedHeight(scope, spec),
        transformation = with(scope) { SurfaceTransformation(spec) },
        colors = ButtonDefaults.buttonColors(
            containerColor = levelColor(AlarmLevel.NOTICE),
            contentColor = androidx.compose.ui.graphics.Color.Black,
            secondaryContentColor = androidx.compose.ui.graphics.Color.Black,
            iconColor = androidx.compose.ui.graphics.Color.Black,
        ),
        icon = { Icon(painterResource(R.drawable.ic_warning), contentDescription = null) },
        secondaryLabel = secondary?.let { { Text(it) } },
        label = { Text(stringResource(label)) },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HistoryRow(scope: TransformingLazyColumnItemScope, spec: TransformationSpec, e: AlarmEvent, time: String) {
    Box(
        Modifier
            .fillMaxWidth()
            .transformedHeight(scope, spec)
            .background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(20.dp))
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .semantics(mergeDescendants = true) {},
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(10.dp).background(levelColor(e.level), CircleShape))
            Column {
                // FlowRow: on small / large-font screens the level (or count) moves to the next line whole,
                // instead of the row squeezing "Normal" into "Nor/mal".
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(time, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, softWrap = false)
                    Text(levelName(e.level), style = MaterialTheme.typography.labelSmall, color = levelColor(e.level))
                    if (e.count > 1) Text(stringResource(R.string.alarm_count, e.count), style = MaterialTheme.typography.labelSmall, softWrap = false)
                }
                Text(app.fieldtick.wear.logic.SurfaceFormat.display(e.text), style = MaterialTheme.typography.bodySmall, maxLines = 2)
            }
        }
    }
}

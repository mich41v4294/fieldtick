package app.fieldtick.wear.ui

import android.content.Context
import android.os.SystemClock
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnItemScope
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.AlertDialog
import androidx.wear.compose.material3.AlertDialogDefaults
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.ConfirmationDialogDefaults
import androidx.compose.foundation.layout.heightIn
import androidx.wear.compose.material3.FailureConfirmationDialog
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SuccessConfirmationDialog
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.confirmationDialogCurvedText
import androidx.wear.compose.material3.lazy.TransformationSpec
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import app.fieldtick.model.LinkState
import app.fieldtick.wear.GuardState
import app.fieldtick.wear.LiveStore
import app.fieldtick.wear.PhoneLink
import app.fieldtick.wear.R
import app.fieldtick.wear.Received
import app.fieldtick.wear.SendResult
import app.fieldtick.wear.WatchGuardService
import app.fieldtick.wear.WatchPrefs
import app.fieldtick.wear.logic.Freshness
import app.fieldtick.wear.logic.FreshnessRules
import app.fieldtick.wearbridge.WatchAction
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import app.fieldtick.wear.AlarmCenter

private enum class Pending { NONE, SET_BACKGROUND, STOP_RECORDING, STOP_GUARD }

/**
 * Sends watch → phone actions in the process scope, so leaving the page or entering ambient
 * doesn't cancel a send; the outcome is shown when the page is visible.
 */
object WatchActions {
    val busy = MutableStateFlow(false)
    /** Outcome of the last send, consumed (set to null) by the UI. */
    val outcome = MutableStateFlow<SendResult?>(null)

    fun send(context: Context, action: WatchAction) {
        if (!busy.compareAndSet(expect = false, update = true)) return
        val app = context.applicationContext
        AlarmCenter.scope.launch {
            try {
                outcome.value = PhoneLink.send(app, action)
            } finally {
                busy.value = false
            }
        }
    }
}

@Composable
fun ActionsScreen(prefs: WatchPrefs, inFront: Boolean = true) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    // Only the few frame fields the buttons show: a new frame (1 Hz) recomposes the list only when one changes.
    val latestState = LiveStore.latest.collectAsStateWithLifecycle()
    val f by remember { derivedStateOf { ActionsFrameUi.of(latestState.value) } }
    val geiger by prefs.hapticGeiger.collectAsStateWithLifecycle()
    val guard by LiveStore.guardState.collectAsStateWithLifecycle()

    val alarm by AlarmCenter.active.collectAsStateWithLifecycle()
    val busy by WatchActions.busy.collectAsStateWithLifecycle()
    val outcome by WatchActions.outcome.collectAsStateWithLifecycle()
    var pending by remember { mutableStateOf(Pending.NONE) }
    // Last non-NONE dialog contents, kept so dialogs don't go blank while animating out.
    var shownPending by remember { mutableStateOf(Pending.SET_BACKGROUND) }
    var shownFailure by remember { mutableIntStateOf(R.string.confirm_failed) }
    LaunchedEffect(outcome) {
        when (outcome) {
            SendResult.SENT -> haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            SendResult.NO_PHONE -> {
                shownFailure = R.string.confirm_no_phone
                haptics.performHapticFeedback(HapticFeedbackType.Reject)
            }
            SendResult.FAILED -> {
                shownFailure = R.string.confirm_failed
                haptics.performHapticFeedback(HapticFeedbackType.Reject)
            }
            null -> Unit
        }
    }
    LaunchedEffect(pending) { if (pending != Pending.NONE) shownPending = pending }
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(inFront) {
        while (inFront) {
            now = SystemClock.elapsedRealtime()
            delay(1_000)
        }
    }

    // Re-judged every second and on every frame, but the list only recomposes when the answer flips.
    val lost by remember { derivedStateOf { latestState.value != null && (LiveStore.phoneLost(now) || AlarmCenter.localAlarmActive) } }

    fun send(action: WatchAction) = WatchActions.send(context, action)

    val listState = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    ScreenScaffold(scrollState = listState) { contentPadding ->
        TransformingLazyColumn(state = listState, contentPadding = contentPadding.withPageIndicatorRoom()) {
            item {
                ListHeader(Modifier.fillMaxWidth().transformedHeight(this, spec), transformation = SurfaceTransformation(spec)) {
                    Text(stringResource(R.string.actions_title))
                }
            }
            val alarmNow = alarm
            if (alarmNow != null && AlarmCenter.needsScreen(alarmNow)) {
                item {
                    Button(
                        onClick = { AlarmCenter.acknowledge(context) },
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                        transformation = SurfaceTransformation(spec),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = levelColor(alarmNow.level),
                            contentColor = onLevelColor(alarmNow.level),
                            iconColor = onLevelColor(alarmNow.level),
                            secondaryContentColor = onLevelColor(alarmNow.level),
                        ),
                        icon = { Icon(painterResource(R.drawable.ic_check), contentDescription = null) },
                        secondaryLabel = { Text(levelName(alarmNow.level)) },
                        label = { Text(stringResource(R.string.action_acknowledge)) },
                    )
                }
            }
            if (lost && guard == GuardState.RUNNING) {
                item {
                    ActionButton(this, spec, R.drawable.ic_shield, R.string.action_stop_guard, R.string.action_stop_guard_secondary, enabled = true) {
                        pending = Pending.STOP_GUARD
                    }
                }
            }
            item {
                // The primary action while prospecting: first, filled, big enough for gloves.
                Button(
                    onClick = { send(WatchAction.MARK_FIND) },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                    colors = ButtonDefaults.buttonColors(),
                    icon = { Icon(painterResource(R.drawable.ic_flag), contentDescription = null, modifier = Modifier.size(ButtonDefaults.LargeIconSize)) },
                    secondaryLabel = { Text(stringResource(R.string.action_mark_find_secondary)) },
                    label = { Text(stringResource(R.string.action_mark_find)) },
                )
            }
            item {
                val muted = f.muted
                ActionButton(
                    this, spec,
                    if (muted) R.drawable.ic_volume_up else R.drawable.ic_volume_off,
                    if (muted) R.string.action_unmute else R.string.action_mute,
                    null, enabled = !busy,
                ) { send(WatchAction.MUTE_TOGGLE) }
            }
            item {
                val rockPct = f.rockPct
                if (rockPct != null) {
                    Button(
                        onClick = {},
                        enabled = false,
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                        transformation = SurfaceTransformation(spec),
                        icon = { Icon(painterResource(R.drawable.ic_gem), contentDescription = null) },
                        label = { Text(stringResource(R.string.action_rock_running, rockPct)) },
                    )
                } else {
                    ActionButton(this, spec, R.drawable.ic_gem, R.string.action_rock, R.string.action_rock_secondary, enabled = !busy) {
                        send(WatchAction.START_ROCK_MEASUREMENT)
                    }
                }
            }
            item {
                val rec = f.recording
                ActionButton(
                    this, spec,
                    if (rec) R.drawable.ic_stop else R.drawable.ic_record,
                    if (rec) R.string.action_rec_stop else R.string.action_rec_start,
                    null, enabled = !busy,
                ) {
                    if (rec) pending = Pending.STOP_RECORDING else send(WatchAction.TOGGLE_RECORDING)
                }
            }
            item {
                ActionButton(this, spec, R.drawable.ic_terrain, R.string.action_set_background, R.string.action_set_background_secondary, enabled = !busy) {
                    pending = Pending.SET_BACKGROUND
                }
            }
            item {
                ActionButton(this, spec, R.drawable.ic_bell, R.string.action_locator, R.string.action_locator_secondary, enabled = !busy && f.connected) {
                    send(WatchAction.LOCATOR_BEEP)
                }
            }
            item {
                SwitchButton(
                    checked = geiger,
                    onCheckedChange = {
                        prefs.setHapticGeiger(it)
                        haptics.performHapticFeedback(if (it) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
                    },
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                    icon = { Icon(painterResource(R.drawable.ic_vibration), contentDescription = null) },
                    secondaryLabel = { Text(stringResource(R.string.action_haptic_geiger_secondary)) },
                    label = { Text(stringResource(R.string.action_haptic_geiger)) },
                )
            }
            item { WatchSpeakerButton(this, spec, prefs) }
            item {
                // Last: the page-indicator dots sit under it (an edge button would collide with them in the pager).
                Button(
                    onClick = { send(WatchAction.ANNOUNCE) },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                    colors = ButtonDefaults.buttonColors(),
                    label = { Text(stringResource(R.string.action_announce), maxLines = 1, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) },
                )
            }
        }
    }

    val curvedStyle = ConfirmationDialogDefaults.curvedTextStyle
    val sentText = stringResource(R.string.confirm_sent)
    SuccessConfirmationDialog(
        visible = outcome == SendResult.SENT,
        onDismissRequest = { WatchActions.outcome.value = null },
        curvedText = { confirmationDialogCurvedText(sentText, curvedStyle) },
    )
    val failText = stringResource(shownFailure)
    FailureConfirmationDialog(
        visible = outcome == SendResult.NO_PHONE || outcome == SendResult.FAILED,
        onDismissRequest = { WatchActions.outcome.value = null },
        curvedText = { confirmationDialogCurvedText(failText, curvedStyle) },
    )

    val (titleRes, textRes) = when (shownPending) {
        Pending.SET_BACKGROUND, Pending.NONE -> R.string.confirm_bg_title to R.string.confirm_bg_text
        Pending.STOP_RECORDING -> R.string.confirm_rec_stop_title to null
        Pending.STOP_GUARD -> R.string.confirm_stop_guard_title to R.string.confirm_stop_guard_text
    }
    AlertDialog(
        visible = pending != Pending.NONE,
        onDismissRequest = { pending = Pending.NONE },
        title = { Text(stringResource(titleRes), textAlign = TextAlign.Center) },
        text = textRes?.let { { Text(stringResource(it), textAlign = TextAlign.Center) } },
        confirmButton = {
            AlertDialogDefaults.ConfirmButton(onClick = {
                val p = pending
                pending = Pending.NONE
                when (p) {
                    Pending.SET_BACKGROUND -> send(WatchAction.SET_BACKGROUND)
                    Pending.STOP_RECORDING -> send(WatchAction.TOGGLE_RECORDING)
                    Pending.STOP_GUARD -> stopGuard(context)
                    Pending.NONE -> Unit
                }
            })
        },
        dismissButton = { AlertDialogDefaults.DismissButton(onClick = { pending = Pending.NONE }) },
    )
}

private fun stopGuard(context: Context) = WatchGuardService.stopByUser(context)

/** The frame fields the ACTIONS page shows (equal frames → no recomposition). */
@Immutable
private data class ActionsFrameUi(val muted: Boolean, val rockPct: Int?, val recording: Boolean, val connected: Boolean) {
    companion object {
        fun of(rx: Received?): ActionsFrameUi {
            val f = rx?.frame
            val rock = f?.rockProgress ?: -1f
            return ActionsFrameUi(
                muted = f?.muted == true,
                rockPct = if (rock >= 0f) (rock * 100).toInt().coerceIn(0, 100) else null,
                recording = f?.recording == true,
                connected = f?.link == LinkState.CONNECTED,
            )
        }
    }
}

@Composable
private fun ActionButton(
    scope: TransformingLazyColumnItemScope,
    spec: TransformationSpec,
    @DrawableRes icon: Int,
    label: Int,
    secondary: Int?,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().transformedHeight(scope, spec),
        transformation = with(scope) { SurfaceTransformation(spec) },
        colors = ButtonDefaults.filledTonalButtonColors(),
        icon = { Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize)) },
        secondaryLabel = secondary?.let { { Text(stringResource(it)) } },
        label = { Text(stringResource(label)) },
    )
}

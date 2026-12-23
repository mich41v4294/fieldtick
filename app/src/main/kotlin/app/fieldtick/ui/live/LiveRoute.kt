package app.fieldtick.ui.live

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.fieldtick.R
import app.fieldtick.app
import app.fieldtick.live.LiveScreen
import app.fieldtick.ui.map.MapFocus

/**
 * The Live tab: the feature/live screen over [LiveViewModel], plus snackbars for one-shot feedback
 * (find saved → Open).
 */
@Composable
fun LiveRoute(
    onConnect: () -> Unit,
    onOpenDevice: () -> Unit,
    onNavigateTo: (MapFocus) -> Unit,
    onOpenFind: (Long) -> Unit,
    onOpenRockWizard: () -> Unit = {},
) {
    val context = LocalContext.current
    val app = context.app
    val vm: LiveViewModel = viewModel(factory = LiveViewModel.factory(app))
    val state by vm.state.collectAsStateWithLifecycle()
    val connect by rememberUpdatedState(onConnect)
    val device by rememberUpdatedState(onOpenDevice)
    val navigate by rememberUpdatedState(onNavigateTo)
    val rockWizard by rememberUpdatedState(onOpenRockWizard)
    val detectorLabel = androidx.compose.ui.res.stringResource(R.string.ft_detector_last_seen)
    val actions = remember(vm) {
        vm.actions(
            onConnect = { connect() },
            onOpenDevice = { device() },
            onNavigateToDetector = { fix -> fix?.let { navigate(MapFocus.Target(it.lat, it.lon, detectorLabel, isDetector = true)) } },
            onFixAlarmNotifications = { AlarmNotificationAccess.openSettings(context) },
            onOpenRockWizard = { rockWizard() },
        )
    }
    LifecycleResumeEffect(vm) {
        vm.refreshSystemState()
        onPauseOrDispose { }
    }
    val snackbar = remember { SnackbarHostState() }
    val res = androidx.compose.ui.platform.LocalResources.current
    val openFind by rememberUpdatedState(onOpenFind)
    LaunchedEffect(vm) {
        vm.messages.collect { m ->
            val (text, findId) = when (m) {
                is LiveMessage.FindSaved -> res.getString(R.string.ft_live_find_saved, m.number) to m.findId
                LiveMessage.FindNotSaved -> res.getString(R.string.ft_live_find_not_saved) to null
                is LiveMessage.RockSaved -> res.getString(R.string.ft_live_rock_saved) to m.findId
                LiveMessage.RockDiscarded -> res.getString(R.string.ft_live_rock_discarded) to null
                is LiveMessage.Error -> res.getString(R.string.ft_live_error, m.text) to null
            }
            val result = snackbar.showSnackbar(
                message = text,
                actionLabel = findId?.let { res.getString(R.string.ft_action_open) },
                withDismissAction = findId == null,
                duration = SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed && findId != null) openFind(findId)
        }
    }
    Box(Modifier.fillMaxSize()) {
        LiveScreen(state, actions)
        SnackbarHost(
            snackbar,
            Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                // Above the floating field toolbar.
                .padding(bottom = 96.dp),
        )
    }
}

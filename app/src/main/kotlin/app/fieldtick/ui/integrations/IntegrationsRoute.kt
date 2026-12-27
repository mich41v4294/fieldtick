package app.fieldtick.ui.integrations

import app.fieldtick.designsystem.FtSnackbarHost
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHostState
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
import app.fieldtick.app
import app.fieldtick.integrations.IntegrationHub
import app.fieldtick.settings.BroadcastSettingsUi
import app.fieldtick.settings.IntegrationsActions
import app.fieldtick.settings.MqttSettingsUi
import app.fieldtick.settings.ui.IntegrationsScreen

/** Settings › Integrations route hosting [IntegrationsScreen] and runtime permission handling. */
@Composable
fun IntegrationsRoute(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val vm: IntegrationsViewModel = viewModel(factory = IntegrationsViewModel.factory(context.app))
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val back by rememberUpdatedState(onBack)

    val localNetLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        vm.refreshPermissions()
    }

    LaunchedEffect(vm) {
        vm.messages.collect { snackbar.showSnackbar(it) }
    }
    LifecycleResumeEffect(vm) {
        vm.refreshPermissions()
        onPauseOrDispose { }
    }

    val actions = remember(vm) {
        object : IntegrationsActions {
            override fun onBack() = back()
            override fun onBroadcastChange(config: BroadcastSettingsUi) = vm.updateBroadcast(config)
            override fun onMqttChange(config: MqttSettingsUi) = vm.updateMqtt(config)
            override fun onMqttUsernameChange(username: String) = vm.updateUsername(username)
            override fun onMqttPasswordChange(password: String) = vm.updatePassword(password)
            override fun onMqttCustomCaChange(pem: String) = vm.updateCustomCa(pem)
            override fun onTestBroadcast() = vm.testBroadcast()
            override fun onTestMqttConnection() = vm.testMqttConnection()
            override fun onForgetMqtt() = vm.forgetMqtt()
            override fun onRequestLocalNetworkPermission() {
                if (IntegrationHub.isLocalNetworkPermissionRequired()) {
                    localNetLauncher.launch(IntegrationHub.PERMISSION_ACCESS_LOCAL_NETWORK)
                }
            }
            override fun onRefreshApps() = vm.refreshApps()
        }
    }

    Box(modifier.fillMaxSize()) {
        IntegrationsScreen(state = state, actions = actions)
        FtSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(16.dp))
    }
}

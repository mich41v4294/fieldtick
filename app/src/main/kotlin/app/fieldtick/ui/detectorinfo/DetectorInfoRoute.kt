package app.fieldtick.ui.detectorinfo

import app.fieldtick.designsystem.FtSnackbarHost
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.fieldtick.R
import app.fieldtick.app
import app.fieldtick.detector.FirmwareUpdatePath
import app.fieldtick.detectorinfo.DetectorInfoActions
import app.fieldtick.detectorinfo.DetectorInfoScreen
import app.fieldtick.detectorinfo.OfficialAppLauncher

/** "Detector details" (Settings › Detector and Diagnostics). CONTRACT with the navigation graph. */
@Composable
fun DetectorInfoRoute(onBack: () -> Unit) {
    val context = LocalContext.current
    val vm: DetectorInfoViewModel = viewModel(factory = DetectorInfoViewModel.factory(context.app))
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val back by rememberUpdatedState(onBack)
    val noApp = stringResource(R.string.ft_setup_no_app)

    LaunchedEffect(vm) {
        vm.effect.collect { e ->
            when (e) {
                is DetectorInfoEffect.OpenVendorApp -> if (!OfficialAppLauncher.open(context, e.path)) snackbar.showSnackbar(noApp)
                is DetectorInfoEffect.Message -> snackbar.showSnackbar(e.text)
            }
        }
    }

    val actions = remember(vm) {
        object : DetectorInfoActions {
            override fun onBack() = back()
            override fun onRefresh() = vm.refresh()
            override fun onExperimentalChange(enabled: Boolean) = vm.setExperimental(enabled)
            override fun onRegisterQueryChange(query: String) = vm.setRegisterQuery(query)
            override fun onExportIncludesSerialsChange(include: Boolean) = vm.setExportIncludesSerials(include)
            override fun onExport(text: String) {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text.replace("\u2060", ""))
                    .putExtra(Intent.EXTRA_SUBJECT, "FieldTick detector details")
                runCatching { context.startActivity(app.fieldtick.ui.share.ShareChooser.create(context, send).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            override fun onHandOffToOfficialApp(path: FirmwareUpdatePath.VendorApp) = vm.handOffToVendorApp(path)
            override fun onOpenUrl(url: String) {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            override fun onRestoreSettings() = vm.restore(includeCalibration = false)
            override fun onRestoreCalibration() = vm.restore(includeCalibration = true)
            override fun onDismissHandOff() = vm.dismissHandOff()
            override fun onCheckAfterHandOff() = vm.checkAfterHandOff()
        }
    }

    Box(Modifier.fillMaxSize()) {
        DetectorInfoScreen(state, actions)
        FtSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
    }
}

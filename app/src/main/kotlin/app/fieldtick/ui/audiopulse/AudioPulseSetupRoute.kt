package app.fieldtick.ui.audiopulse

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.fieldtick.app
import app.fieldtick.audiopulse.InputMode
import app.fieldtick.audiopulse.Polarity
import app.fieldtick.audiopulse.ui.AudioPulseSetupActions
import app.fieldtick.audiopulse.ui.AudioPulseSetupScreen
import app.fieldtick.audiopulse.ui.MicPermission
import app.fieldtick.ui.connect.SurveyPermissions
import app.fieldtick.ui.connect.findActivity

/** Hosts WP-G's stateless [AudioPulseSetupScreen] with runtime `RECORD_AUDIO` permission handling. */
@Composable
fun AudioPulseSetupRoute(
    onBack: () -> Unit,
    onOpenSoundSettings: () -> Unit,
) {
    val context = LocalContext.current
    val vm: AudioPulseSetupViewModel = viewModel(factory = AudioPulseSetupViewModel.factory(context.app))
    val state by vm.state.collectAsStateWithLifecycle()

    fun currentPermission(): MicPermission {
        if (SurveyPermissions.granted(context, Manifest.permission.RECORD_AUDIO)) return MicPermission.GRANTED
        return if (SurveyPermissions.wasAsked(Manifest.permission.RECORD_AUDIO)) MicPermission.DENIED else MicPermission.NOT_ASKED
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        vm.setPermission(if (granted) MicPermission.GRANTED else MicPermission.DENIED)
    }

    LaunchedEffect(Unit) { vm.setPermission(currentPermission()) }
    LifecycleResumeEffect(Unit) {
        vm.setPermission(currentPermission())
        onPauseOrDispose { }
    }

    val actions = remember(vm, onBack, onOpenSoundSettings) {
        object : AudioPulseSetupActions {
            override fun back() = onBack()
            override fun requestPermission() {
                val activity = context.findActivity()
                if (SurveyPermissions.permanentlyDenied(activity, Manifest.permission.RECORD_AUDIO)) {
                    SurveyPermissions.openAppSettings(context)
                } else {
                    SurveyPermissions.markAsked(listOf(Manifest.permission.RECORD_AUDIO))
                    launcher.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
            override fun selectInput(id: Int) = vm.selectInput(id)
            override fun setMode(mode: InputMode) = vm.setMode(mode)
            override fun setPolarity(polarity: Polarity) = vm.setPolarity(polarity)
            override fun setThresholdSigma(k: Double) = vm.setThresholdSigma(k)
            override fun useAdaptiveThreshold() = vm.useAdaptiveThreshold()
            override fun startMonitoring() = vm.startMonitoring()
            override fun stopMonitoring() = vm.stopMonitoring()
            override fun calibrateThreshold() = vm.calibrateThreshold()
            override fun cancelCalibration() = vm.cancelCalibration()
            override fun applyCalibratedThreshold() = vm.applyCalibratedThreshold()
            override fun selectTube(id: String?) = vm.selectTube(id)
            override fun setCustomFactor(cpmPerMicroSvH: Double) = vm.setCustomFactor(cpmPerMicroSvH)
            override fun setScintillatorSensitivity(cpsPerMicroSvH: Double) = vm.setScintillatorSensitivity(cpsPerMicroSvH)
            override fun markPeak(index: Int, channel: Double) = vm.markPeak(index, channel)
            override fun setPeakEnergy(index: Int, energyKeV: Double) = vm.setPeakEnergy(index, energyKeV)
            override fun resetSpectrum() = vm.resetSpectrum()
            override fun openTickSettings() = onOpenSoundSettings()
        }
    }

    AudioPulseSetupScreen(state, actions)
}

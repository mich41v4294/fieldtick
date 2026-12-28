package app.fieldtick.ui.calibration

import androidx.activity.compose.BackHandler
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.fieldtick.FieldTickApp
import app.fieldtick.calibration.FileCalibrationStorage
import app.fieldtick.spectrum.R as SpR
import app.fieldtick.spectrum.calibration.CalibrationActions
import app.fieldtick.spectrum.calibration.CalibrationWizardScreen

class CalibrationViewModel(app: FieldTickApp) : ViewModel() {
    val controller = CalibrationController(
        viewModelScope, EngineCalibrationDevice(app.graph.state, app.graph.commands), app.graph.calibrationStore,
        // A run in progress survives FieldTick being closed by the system during a long measurement.
        draftStorage = FileCalibrationStorage(java.io.File(app.filesDir, "calibration-wizard.json")),
        draftContext = kotlinx.coroutines.Dispatchers.IO.limitedParallelism(1),
    )

    override fun onCleared() = controller.close()

    companion object {
        fun factory(app: FieldTickApp): ViewModelProvider.Factory = viewModelFactory { initializer { CalibrationViewModel(app) } }
    }
}

/** Energy calibration wizard for the connected detector (Spectrum › Calibrate energy). */
@Composable
fun CalibrationRoute(onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext as FieldTickApp
    val vm: CalibrationViewModel = viewModel(factory = CalibrationViewModel.factory(app))
    val c = vm.controller
    val state by c.ui.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val leave by rememberUpdatedState(onBack)
    val actions = remember(c) {
        object : CalibrationActions by c {
            override fun onBack() { if (!c.back()) { c.leave(); leave() } }
        }
    }
    BackHandler { actions.onBack() }
    val applied = state.appliedVersion
    val message = applied?.let { stringResource(SpR.string.ec_apply_done, it) }
    LaunchedEffect(applied) {
        if (message != null) {
            snackbar.showSnackbar(message)
            c.onAppliedShown()
        }
    }
    CalibrationWizardScreen(state, actions, snackbar)
}

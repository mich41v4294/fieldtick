package app.fieldtick.ui.importer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.fieldtick.FieldTickApp
import app.fieldtick.app
import app.fieldtick.importer.ImportHubUiState
import app.fieldtick.importer.ImportOptions
import app.fieldtick.importer.ImportSessionController
import app.fieldtick.importer.IncomingImportUri
import app.fieldtick.importer.OpenTarget
import app.fieldtick.importer.SafeIngestion
import app.fieldtick.importer.createDefaultImportRegistry
import app.fieldtick.importer.ui.ImportHubScreen
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File

class ImportHubViewModel(
    private val app: FieldTickApp,
) : ViewModel() {
    private val ingestion = SafeIngestion(File(app.cacheDir, "import_staging"))
    private val backend = AppImportBackend(app.graph)
    private val registry = createDefaultImportRegistry(backend, app.graph.detectorConfigRegistry)
    private val controller = ImportSessionController(ingestion, registry)

    val state: StateFlow<ImportHubUiState> = controller.state
    private var loadedUris: List<IncomingImportUri>? = null

    fun load(uris: List<IncomingImportUri>) {
        if (uris.isEmpty() || uris == loadedUris) return
        loadedUris = uris
        viewModelScope.launch {
            controller.inspectUris(app.contentResolver, uris)
        }
    }

    fun updateOptions(itemId: String, transform: (ImportOptions) -> ImportOptions) {
        controller.updateOptions(itemId, transform)
    }

    fun importAll() {
        viewModelScope.launch {
            controller.importAllReady()
        }
    }

    fun dismissAndCleanup() {
        loadedUris = null
        app.graph.pendingImportUris.value = emptyList()
        controller.clearAndCleanup()
    }

    override fun onCleared() {
        controller.clearAndCleanup()
    }

    companion object {
        fun factory(app: FieldTickApp): ViewModelProvider.Factory = viewModelFactory {
            initializer { ImportHubViewModel(app) }
        }
    }
}

@Composable
fun ImportHubRoute(
    onClose: () -> Unit,
    onOpenTarget: (OpenTarget) -> Unit,
) {
    val context = LocalContext.current
    val app = context.app
    val vm: ImportHubViewModel = viewModel(factory = ImportHubViewModel.factory(app))
    val pending by app.graph.pendingImportUris.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()

    LaunchedEffect(pending) {
        if (pending.isNotEmpty()) {
            vm.load(pending)
        }
    }

    ImportHubScreen(
        state = state,
        onUpdateOptions = vm::updateOptions,
        onImportAll = vm::importAll,
        onOpenTarget = { target ->
            vm.dismissAndCleanup()
            onOpenTarget(target)
        },
        onCancel = {
            vm.dismissAndCleanup()
            onClose()
        },
    )
}

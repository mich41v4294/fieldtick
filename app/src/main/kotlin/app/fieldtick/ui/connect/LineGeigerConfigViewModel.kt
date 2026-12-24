package app.fieldtick.ui.connect

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.fieldtick.FieldTickApp
import app.fieldtick.detector.linegeiger.GeigerTube
import app.fieldtick.detector.linegeiger.LineGeigerConfig
import app.fieldtick.detector.linegeiger.LineGeigerConfigRepository
import app.fieldtick.detector.linegeiger.LineGeigerPreset
import app.fieldtick.detector.linegeiger.SavedLineGeigerConfig
import app.fieldtick.linegeiger.ui.LineGeigerConfigUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

/** Stateful host for the stateless text-line Geiger configuration screen. */
class LineGeigerConfigViewModel(
    private val repository: LineGeigerConfigRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(LineGeigerConfigUiState())
    val state: StateFlow<LineGeigerConfigUiState> = _state.asStateFlow()

    private val _exportRequests = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val exportRequests = _exportRequests.asSharedFlow()
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val messages = _messages.asSharedFlow()

    init {
        viewModelScope.launch {
            repository.observeAll().collect { configs ->
                _state.update { it.copy(savedConfigs = configs) }
            }
        }
    }

    private fun update(transform: (LineGeigerConfigUiState) -> LineGeigerConfigUiState) {
        _state.update(transform)
    }

    fun setDisplayName(value: String) = update { it.copy(displayName = value) }

    fun selectPreset(preset: LineGeigerPreset) = update { state ->
        state.copy(
            config = state.config.copy(
                preset = preset,
                baudRate = preset.defaultBaudRate,
                nominalIntervalMs = preset.defaultIntervalMs,
                pollCommand = preset.defaultPollCommand,
            ),
            sampleLine = preset.sampleLine,
        )
    }

    fun setCustomRegex(value: String) = update { it.copy(config = it.config.copy(customRegex = value)) }
    fun selectTube(tube: GeigerTube) = update { it.copy(config = it.config.copy(tube = tube)) }
    fun setCustomCpmPerMicroSvH(value: Double) = update {
        it.copy(config = it.config.copy(customCpmPerMicroSvH = value))
    }
    fun setBaudRate(value: Int) = update { it.copy(config = it.config.copy(baudRate = value)) }
    fun setInitCommand(value: String) = update {
        it.copy(config = it.config.copy(initCommand = value.takeIf { it.isNotBlank() }))
    }
    fun setPollCommand(value: String) = update {
        it.copy(config = it.config.copy(pollCommand = value.takeIf { it.isNotBlank() }))
    }
    fun setPollIntervalMs(value: Long) = update { it.copy(config = it.config.copy(pollIntervalMs = value)) }
    fun setSampleLine(value: String) = update { it.copy(sampleLine = value) }
    fun usePresetSample() = update { it.copy(sampleLine = it.config.preset.sampleLine) }

    fun loadSaved(entry: SavedLineGeigerConfig) {
        _state.value = LineGeigerConfigUiState(
            editingId = entry.id,
            displayName = entry.displayName,
            config = entry.config,
            sampleLine = entry.config.preset.sampleLine,
            savedConfigs = _state.value.savedConfigs,
        )
    }

    private suspend fun saveCurrent(current: LineGeigerConfigUiState): String {
        val id = current.editingId ?: UUID.randomUUID().toString()
        val createdAt = repository.get(id)?.createdAt ?: System.currentTimeMillis()
        repository.save(
            SavedLineGeigerConfig(
                id = id,
                displayName = current.displayName.trim(),
                config = current.config,
                createdAt = createdAt,
            ),
        )
        _state.update { it.copy(editingId = id) }
        return id
    }

    fun save() {
        viewModelScope.launch {
            try {
                saveCurrent(_state.value)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _messages.emit(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun deleteSaved(id: String) {
        viewModelScope.launch {
            try {
                repository.delete(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _messages.emit(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun exportJson() {
        viewModelScope.launch {
            try {
                val id = saveCurrent(_state.value)
                val json = repository.exportJson(id) ?: error("Saved line-Geiger profile not found")
                _exportRequests.emit(json)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _messages.emit(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun importJson(json: String) {
        viewModelScope.launch {
            try {
                loadSaved(repository.importJson(json, UUID.randomUUID().toString()))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _messages.emit(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    companion object {
        fun factory(app: FieldTickApp): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                LineGeigerConfigViewModel(LineGeigerConfigRepository(app.graph.data.detectorConfigs))
            }
        }
    }
}

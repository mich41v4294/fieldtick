package app.fieldtick.ui.doselog

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.fieldtick.FieldTickApp
import app.fieldtick.data.doselog.DoseFilter
import app.fieldtick.data.doselog.DoseLog
import app.fieldtick.data.doselog.DoseLogRepository
import app.fieldtick.data.doselog.DoseReport
import app.fieldtick.data.doselog.DoseSessionInput
import app.fieldtick.model.AppSettings
import app.fieldtick.model.DoseLogConfig
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId

/** What the dose-log screen needs from storage (production: [DoseLogRepository] and the settings; tests: a fake). */
interface DoseLogPort {
    val config: Flow<DoseLogConfig>
    fun changes(): Flow<Int>
    suspend fun inputs(zone: ZoneId): List<DoseSessionInput>
    suspend fun updateConfig(transform: (DoseLogConfig) -> DoseLogConfig)
}

class DoseLogUiState(
    val loaded: Boolean = false,
    val config: DoseLogConfig = DoseLogConfig(),
    val report: DoseReport? = null,
    val today: LocalDate = LocalDate.now(),
    val zone: ZoneId = ZoneId.systemDefault(),
)

/** Builds the dose-log report for [config] on [today]; shared by the screen and the level notifier. */
fun buildDoseReport(inputs: List<DoseSessionInput>, config: DoseLogConfig, zone: ZoneId, today: LocalDate): DoseReport =
    DoseLog.report(
        inputs, zone, today,
        DoseFilter(includeImported = config.includeImported),
        startDate = config.startDate.takeIf { it.isNotBlank() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
    )

@OptIn(ExperimentalCoroutinesApi::class, kotlinx.coroutines.FlowPreview::class)
class DoseLogViewModel(
    private val port: DoseLogPort,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    private val today: () -> LocalDate = { LocalDate.now() },
) : ViewModel() {
    val state: StateFlow<DoseLogUiState> = combine(port.config, port.changes().onStart { emit(0) }.debounce(300)) { c, _ -> c }
        .mapLatest { c ->
            val z = zone()
            val d = today()
            DoseLogUiState(loaded = true, config = c, report = buildDoseReport(port.inputs(z), c, z, d), today = d, zone = z)
        }
        .flowOn(kotlinx.coroutines.Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DoseLogUiState())

    fun setStartDate(date: LocalDate?) = update { it.copy(startDate = date?.toString().orEmpty()) }
    fun setIncludeImported(on: Boolean) = update { it.copy(includeImported = on) }
    fun setBackground(microSvH: Double) = update { it.copy(backgroundMicroSvH = microSvH) }
    fun setDayLevel(microSv: Double) = update { it.copy(dayLevelMicroSv = microSv.coerceAtLeast(0.0)) }
    fun setMonthLevel(microSv: Double) = update { it.copy(monthLevelMicroSv = microSv.coerceAtLeast(0.0)) }
    fun setYearLevel(microSv: Double) = update { it.copy(yearLevelMicroSv = microSv.coerceAtLeast(0.0)) }

    private fun update(t: (DoseLogConfig) -> DoseLogConfig) {
        viewModelScope.launch { port.updateConfig(t) }
    }

    companion object {
        fun factory(app: FieldTickApp): ViewModelProvider.Factory = viewModelFactory {
            initializer { DoseLogViewModel(RepositoryDoseLogPort(app)) }
        }
    }
}

/** Production port: the data layer is resolved on first use, off the main thread. */
class RepositoryDoseLogPort(private val app: FieldTickApp) : DoseLogPort {
    override val config: Flow<DoseLogConfig> = flow { emitAll(app.graph.dataAsync().settings.settings.map { it.doseLog }.distinctUntilChanged()) }
    override fun changes(): Flow<Int> = flow { emitAll(app.graph.dataAsync().doseLog.changes()) }
    override suspend fun inputs(zone: ZoneId) = app.graph.dataAsync().doseLog.inputs(zone)
    override suspend fun updateConfig(transform: (DoseLogConfig) -> DoseLogConfig) {
        app.graph.dataAsync().settings.update { s: AppSettings -> s.copy(doseLog = transform(s.doseLog)) }
    }
}

package app.fieldtick.ui.map

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import app.fieldtick.map.LatLon
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.fieldtick.FieldTickApp
import app.fieldtick.app
import app.fieldtick.map.toMapPosition

/**
 * Holds the [CoverageSweepController] for the life of the activity, so a running sweep keeps marking, redrawing and
 * speaking its cues while another tab is open or the screen is off, exactly like the survey itself.
 */
internal class CoverageSweepViewModel(app: FieldTickApp) : ViewModel() {
    val controller: CoverageSweepController = run {
        val g = app.graph
        val core = g.groupCore
        // Group mode: the outing's roster, cells and shared plan (none without a group core or a running outing).
        val group: kotlinx.coroutines.flow.StateFlow<app.fieldtick.data.coverage.GroupCoverage?> =
            if (core != null) GroupCoverageAdapter(core, viewModelScope).active else kotlinx.coroutines.flow.MutableStateFlow(null)
        // Moving navigation targets: "Navigate to <member>" follows the member's live position.
        if (core != null) {
            viewModelScope.launch {
                core.presence.collect { p -> g.navLiveTargets.value = p.entries.associate { (id, v) -> id.hex to LatLon(v.lat, v.lon) } }
            }
        }
        CoverageSweepController(
            scope = viewModelScope,
            repo = { g.dataAsync().coverage },
            prefs = g.uiPrefs.prefs,
            updatePrefs = { f -> g.uiPrefs.update(f) },
            activeSessionId = { g.state.value.recording.activeSessionId },
            group = group,
            speak = { g.audio.speakGuidance(it) },
            ownPosition = { g.state.value.gps.lastFix?.let { f -> f.toMapPosition(stale = android.os.SystemClock.elapsedRealtime() - f.elapsedMs > 15_000) } },
            navTarget = { NavTargets.resolve(g.mapFocus.value, g.navLiveTargets.value) as? MapFocus.Target },
            ownFix = { g.state.value.gps.lastFix },
            flyTo = { b -> g.mapFocus.value = MapFocus.Area(b) },
            terrain = DemTerrainSource(app),
            proposalMemory = PrefsProposalMemory(app),
            passedStore = PrefsPassedLanesStore(app),
        ).also { it.start() }
    }

    override fun onCleared() {
        controller.stop()
    }

    companion object {
        fun factory(app: FieldTickApp): ViewModelProvider.Factory = viewModelFactory { initializer { CoverageSweepViewModel(app) } }
    }
}

@Composable
internal fun coverageController(): CoverageSweepController {
    val app = LocalContext.current.app
    val owner = LocalActivity.current as? ComponentActivity
    val vm: CoverageSweepViewModel = if (owner != null) viewModel(viewModelStoreOwner = owner, factory = CoverageSweepViewModel.factory(app))
    else viewModel(factory = CoverageSweepViewModel.factory(app))
    return vm.controller
}

/**
 * Declined and stopped shared sweep plans in private storage, so a restart does not ask again: the ids in a preferences file,
 * the details of the latest declined plans (for "Declined proposals", which can still accept one) in a small file in
 * `noBackupFilesDir` (group data never goes into backups). Details are written off the calling thread, in order.
 */
internal class PrefsProposalMemory(
    context: android.content.Context,
    private val detailsFile: java.io.File = java.io.File(context.applicationContext.noBackupFilesDir, DETAILS_FILE),
    private val writer: java.util.concurrent.Executor = WRITER,
    /** The store of the plan ids; tests use their own so the app's start-up purge of group preferences cannot race them. */
    private val prefs: app.fieldtick.prefs.KeyValueStore =
        app.fieldtick.prefs.SharedPreferencesKeyValueStore.open(context, app.fieldtick.prefs.PrefsFiles.SWEEP_PROPOSALS),
) : app.fieldtick.data.coverage.ProposalMemory {
    override fun load(): Pair<List<String>, List<String>> = split(prefs.getString(DECLINED, null)) to split(prefs.getString(STOPPED, null))

    override fun save(declined: List<String>, stopped: List<String>) {
        prefs.edit {
            putString(DECLINED, declined.joinToString(","))
            putString(STOPPED, stopped.joinToString(","))
        }
    }

    override fun loadDeclinedDetails(): List<app.fieldtick.data.coverage.DeclinedRecord> =
        runCatching { if (detailsFile.isFile) app.fieldtick.data.coverage.DeclinedProposalCodec.decode(detailsFile.readBytes()) else emptyList() }.getOrDefault(emptyList())

    override val wiped: kotlinx.coroutines.flow.Flow<Unit> get() = WIPES

    override fun saveDeclinedDetails(details: List<app.fieldtick.data.coverage.DeclinedRecord>) {
        val bytes = app.fieldtick.data.coverage.DeclinedProposalCodec.encode(details)
        writer.execute {
            runCatching {
                if (details.isEmpty()) { detailsFile.delete(); return@runCatching }
                detailsFile.parentFile?.mkdirs()
                val tmp = java.io.File(detailsFile.path + ".tmp")
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(detailsFile)) { detailsFile.delete(); tmp.renameTo(detailsFile) }
            }
        }
    }

    private fun split(s: String?) = s?.split(',')?.filter { it.isNotBlank() } ?: emptyList()

    companion object {
        // The ids live in `PrefsFiles.SWEEP_PROPOSALS`, purged with the other group preferences ([app.fieldtick.ui.group.GroupRuntime] GROUP_PREFS).
        private const val DECLINED = "declined"
        private const val STOPPED = "stopped"
        /** The same file the restore and identity wipe delete ([app.fieldtick.data.group.GroupDirs.declinedProposalsFile]). */
        const val DETAILS_FILE = app.fieldtick.data.group.GroupDirs.DECLINED_PROPOSALS_FILE

        private val WIPES = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 4)

        /**
         * A group was deleted or left: its declined sweep proposals (polygons and lines of the group's plans) go. Running
         * trackers forget their copy; the file is removed after any write still queued. Plan ids are kept (they hold nothing).
         */
        fun wipeDeclinedDetails(context: android.content.Context, file: java.io.File = java.io.File(context.applicationContext.noBackupFilesDir, DETAILS_FILE)) {
            WIPES.tryEmit(Unit)
            WRITER.execute { runCatching { file.delete(); java.io.File(file.path + ".tmp").delete() } }
        }

        /** One writer thread for the whole process (writes stay in order; idle when nothing is declined). */
        private val WRITER: java.util.concurrent.Executor by lazy {
            java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "sweep-proposals").apply { isDaemon = true } }
        }
    }
}

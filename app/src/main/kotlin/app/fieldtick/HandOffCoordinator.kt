package app.fieldtick

import app.fieldtick.prefs.SharedPreferencesKeyValueStore
import app.fieldtick.prefs.PrefsFiles
import app.fieldtick.prefs.KeyValueStore
import android.content.Context
import app.fieldtick.detector.Capability
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DeviceSettingsSnapshot
import app.fieldtick.detector.RestoreReport
import app.fieldtick.detector.SettingGroup
import app.fieldtick.detector.SettingKeys
import app.fieldtick.engine.SurveyCommands
import app.fieldtick.engine.SurveyState
import app.fieldtick.model.LinkState
import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.session.Target
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/** One setting that differs between the pre-hand-off snapshot and the detector now. */
data class SettingChange(
    val key: String,
    val before: String?,
    val after: String?,
    /** [DetectorCommand.RestoreSettings] can write it back. */
    val restorable: Boolean,
    /** Energy calibration: restoring needs an extra confirmation. */
    val calibration: Boolean,
)

/** Which kinds of setting the connected detector can write back. */
data class RestoreCaps(val settings: Boolean, val calibration: Boolean)

/** What the user sees after coming back from the vendor app. */
data class HandOffState(
    /** Handed off: the detector is released and FieldTick waits for the user to come back. */
    val pending: Boolean = false,
    /** Back, reconnecting to re-read versions and settings. */
    val checking: Boolean = false,
    val firmwareBefore: String? = null,
    val firmwareAfter: String? = null,
    /** Differences found on return (empty = nothing changed); null = not compared yet. */
    val changes: List<SettingChange>? = null,
    val restoring: Boolean = false,
    val lastRestore: RestoreReport? = null,
    /** Error of the last step (snapshot, reconnect, compare, restore). */
    val error: String? = null,
) {
    val firmwareChanged: Boolean get() = firmwareBefore != null && firmwareAfter != null && firmwareBefore != firmwareAfter
    val active: Boolean get() = pending || checking || changes != null || error != null
}

/** Where hand-off bookkeeping survives a process death (the vendor's firmware update often kills FieldTick). */
interface HandOffStore {
    /** The pending snapshot file, or null when nothing is handed off. */
    fun pendingFile(): File?
    fun setPending(file: File?)
    /** Folder of the snapshot files (JSON, [DeviceSettingsSnapshot.toJson]; included in backups). */
    val snapshotsDir: File
}

class PrefsHandOffStore(private val context: Context) : HandOffStore {
    private val prefs: KeyValueStore get() = SharedPreferencesKeyValueStore.open(context, PrefsFiles.HANDOFF)
    override fun pendingFile(): File? = prefs.getString("file", null)?.let(::File)?.takeIf { it.isFile }
    override fun setPending(file: File?) {
        // Recording a pending hand-off must be durable before the vendor app opens (commit, called
        // off the main thread by begin()); clearing it from dismiss() on the main thread can be async.
        if (file == null) prefs.edit { remove("file") }
        else prefs.edit(commit = true) { putString("file", file.absolutePath) }
    }
    // The folder core:data backs up and restores.
    override val snapshotsDir: File get() = File(context.filesDir, app.fieldtick.data.storage.FileStore.DEVICE_SNAPSHOTS)
}

/**
 * Hand-off to the detector vendor's app (firmware updates are never flashed by FieldTick):
 * 1. [begin]: read a settings snapshot ([DetectorCommand.ReadSettingsSnapshot]) and store it as a settings
 *    backup file (`fieldtick.detector-settings` JSON, the same format as "Save detector settings") under
 *    `files/device-snapshots/`, then release the detector and turn auto-reconnect off ([SurveyCommands.releaseDetector]:
 *    the survey stops, CompanionDeviceManager presence no longer restarts it), so the single-connection detector
 *    is free for the vendor app;
 * 2. [checkNow], only when the user confirms the vendor app is done (a glance back at FieldTick in the middle of a
 *    firmware update must not grab the link): reconnect to the same detector, re-read firmware and settings and
 *    publish the differences ([HandOffState.changes]). If the detector doesn't come back in time, it is released
 *    again (no endless reconnecting next to the vendor app) and the hand-off stays pending;
 * 3. [restore]: one tap writes the changed thresholds/settings back ([DetectorCommand.RestoreSettings], the
 *    same command as restoring a backup file: only differing values, each read back); the energy calibration
 *    only with `includeCalibration` (the UI asks a second time, the driver also requires the same unit).
 */
class HandOffCoordinator(
    private val commands: () -> SurveyCommands,
    private val survey: () -> StateFlow<SurveyState>,
    private val store: HandOffStore,
    private val scope: CoroutineScope,
    private val savedTarget: () -> Target?,
    private val now: () -> Long = System::currentTimeMillis,
    private val reconnectTimeoutMs: Long = RECONNECT_TIMEOUT_MS,
    private val io: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO,
) {
    constructor(app: FieldTickApp, scope: CoroutineScope) : this(
        commands = { app.graph.commands }, survey = { app.graph.state }, store = PrefsHandOffStore(app), scope = scope,
        savedTarget = { app.savedTarget() },
    )

    private val _state = MutableStateFlow(HandOffState())
    val state: StateFlow<HandOffState> = _state.asStateFlow()

    /** Set from IO ([load]) and main ([begin], [checkNow]). */
    @Volatile private var before: DeviceSettingsSnapshot? = null
    /** [before] came from a pre-JSON text snapshot: only its vendor values compare, nothing restores. */
    @Volatile private var legacyBefore = false
    @Volatile private var checkJob: Job? = null

    /** Restores the "handed off" flag after a process restart (call off the main thread). */
    fun load() {
        val f = store.pendingFile() ?: return
        val text = runCatching { f.readText() }.getOrNull() ?: return store.setPending(null)
        val snap = DeviceSettingsSnapshot.parse(text) ?: return store.setPending(null)
        before = snap
        legacyBefore = runCatching { DeviceSettingsSnapshot.fromJson(text) }.isFailure
        _state.value = HandOffState(pending = true, firmwareBefore = snap.identity.applicationFirmware?.version)
    }

    /**
     * Snapshot, store, release. Returns the stored file; on failure nothing is released (the caller may still
     * open the vendor app, but without a snapshot there is nothing to compare).
     */
    suspend fun begin(): Result<File> = runCatchingCancellable {
        val snap = commands().executeDetector(DetectorCommand.ReadSettingsSnapshot).getOrThrow()
        val dir = store.snapshotsDir
        val safeKey = snap.identity.storageKey.replace(Regex("[^A-Za-z0-9._:-]"), "_")
        val file = File(dir, "$safeKey-${now()}.json")
        withContext(io) {
            dir.mkdirs()
            file.writeText(snap.toJson(includeSerial = true))
            // Synchronous SharedPreferences commit: keep it off the caller's (main) thread.
            store.setPending(file)
        }
        before = snap
        legacyBefore = false
        _state.value = HandOffState(pending = true, firmwareBefore = snap.identity.applicationFirmware?.version)
        commands().releaseDetector()
        file
    }.onFailure { e -> _state.update { it.copy(error = e.message ?: e.javaClass.simpleName) } }

    /** The user is done in the vendor app: reconnect and compare (once at a time). */
    fun checkNow() {
        val snap = before ?: return
        if (!_state.value.pending || checkJob?.isActive == true) return
        checkJob = scope.launch { check(snap) }
    }

    private suspend fun check(snap: DeviceSettingsSnapshot) {
        _state.update { it.copy(checking = true, error = null) }
        val target = savedTarget()
        if (target == null) {
            _state.update { it.copy(checking = false, error = "no remembered detector") }
            return
        }
        val c = commands()
        if (!survey().value.isRunning) {
            // Starting the foreground service can be refused when the app is in the background: report it, don't crash.
            val started = runCatching { c.start(target) }
            if (started.isFailure) {
                _state.update { it.copy(checking = false, error = started.exceptionOrNull()?.message ?: "could not start the survey") }
                return
            }
        }
        // Same detector connected (the vendor app may still hold it for a while).
        val connected = withTimeoutOrNull(reconnectTimeoutMs) {
            survey().first { s -> s.link.state == LinkState.CONNECTED && s.device?.storageKey == snap.identity.storageKey }
        }
        if (connected == null) {
            // Don't keep reconnecting next to the vendor app: release again, stay pending, let the user retry.
            c.releaseDetector()
            _state.update { it.copy(checking = false, error = "the detector did not reconnect; close the vendor app (or finish its update) and try again") }
            return
        }
        compare(snap)
        store.setPending(null)
    }

    private suspend fun compare(snap: DeviceSettingsSnapshot) {
        val device = survey().value.device
        val fwAfter = runCatchingCancellable { commands().executeDetector(DetectorCommand.ReadFirmwareInfo).getOrThrow() }
            .getOrNull()?.components?.firstOrNull { it.id == "application" }?.version ?: device?.firmware
        val after = commands().executeDetector(DetectorCommand.ReadSettingsSnapshot)
        after.onSuccess { a ->
            _state.update {
                it.copy(pending = false, checking = false, firmwareAfter = fwAfter, changes = changes(snap, a, legacyBefore, restoreCaps()), error = null)
            }
        }.onFailure { e ->
            _state.update { it.copy(pending = false, checking = false, firmwareAfter = fwAfter, error = e.message ?: "settings not read") }
        }
    }

    /**
     * Writes the changed settings back ([includeCalibration] = also the energy calibration, after the second
     * confirmation), then compares again.
     */
    suspend fun restore(includeCalibration: Boolean): Result<RestoreReport> {
        val snap = before ?: return Result.failure(IllegalStateException("no snapshot"))
        val changes = _state.value.changes.orEmpty()
        val wanted = changes.filter { it.restorable && (includeCalibration || !it.calibration) }
        if (wanted.isEmpty()) return Result.success(RestoreReport(emptyList()))
        val calibration = includeCalibration && wanted.any { it.calibration }
        _state.update { it.copy(restoring = true, error = null) }
        // Only differing values are written, so restoring the whole snapshot touches exactly the changed keys.
        val groups = wanted.mapNotNullTo(HashSet()) { SettingKeys.groupOf(it.key) } - SettingGroup.CALIBRATION
        val r = commands().executeDetector(
            DetectorCommand.RestoreSettings(snap, include = groups, includeCalibration = calibration, confirmCalibration = calibration),
        )
        val after = commands().executeDetector(DetectorCommand.ReadSettingsSnapshot).getOrNull()
        _state.update {
            it.copy(
                restoring = false, lastRestore = r.getOrNull(),
                changes = after?.let { a -> changes(snap, a, legacyBefore, restoreCaps()) } ?: it.changes,
                error = r.exceptionOrNull()?.message,
            )
        }
        return r
    }

    /** Hides the result (the snapshot file stays). */
    fun dismiss() {
        checkJob?.cancel()
        before = null
        legacyBefore = false
        store.setPending(null)
        _state.value = HandOffState()
    }

    /** What the connected detector can write back: settings ([Capability.SETTINGS_BACKUP]) and calibration. */
    private fun restoreCaps(): RestoreCaps = survey().value.device.let { d ->
        RestoreCaps(settings = d?.has(Capability.SETTINGS_BACKUP) == true, calibration = d?.has(Capability.ENERGY_CALIBRATION_WRITE) == true)
    }

    /** The detector supports the settings snapshot this flow needs. */
    fun supported(s: SurveyState): Boolean = s.device?.has(Capability.DIAGNOSTICS) == true

    companion object {
        const val RECONNECT_TIMEOUT_MS = 120_000L

        /**
         * Differences [before] → [after], with what can be restored (typed keys the snapshot holds; vendor `reg.`
         * values and live state never). A [legacy] text snapshot has register keys only: compare just the keys
         * both sides have, else every new typed key would look like a change.
         */
        fun changes(
            before: DeviceSettingsSnapshot,
            after: DeviceSettingsSnapshot,
            legacy: Boolean = false,
            caps: RestoreCaps = RestoreCaps(settings = true, calibration = true),
        ): List<SettingChange> =
            before.diff(after).filter { (k, _) -> !legacy || (k in before.values && k in after.values) }.map { (k, v) ->
                val group = SettingKeys.groupOf(k)
                val calibration = group == SettingGroup.CALIBRATION
                SettingChange(
                    key = k, before = v.first, after = v.second,
                    restorable = !legacy && v.first != null && caps.settings &&
                        (group in SettingGroup.RESTORABLE || (calibration && caps.calibration)),
                    calibration = calibration,
                )
            }
    }
}

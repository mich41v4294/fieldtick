package app.fieldtick.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** App-shell preferences that are not part of [app.fieldtick.model.AppSettings] (and not backed up with it). */
data class UiPrefs(
    /** The first-run flow (welcome → safety → permissions) was completed or skipped. */
    val onboardingDone: Boolean = false,
    /** The safety note was accepted (shown once). */
    val safetyAccepted: Boolean = false,
    /** TTS engine package, null = system default. */
    val ttsEngine: String? = null,
    /** Shows developer tools (debug screen, simulator switch, raw capture). */
    val developerMode: Boolean = false,
    /** Offers the built-in simulated RC-110 as a target. */
    val simulatorEnabled: Boolean = false,
    /** Writes raw DATA_BUF frames to the captures folder (decoder fixtures). */
    val rawCapture: Boolean = true,
    /** Live chart range name ([app.fieldtick.live.ChartRange]) and scale. */
    val chartRange: String? = null,
    val chartLog: Boolean = false,
)

/** Small DataStore for [UiPrefs]. One instance per process (see [AppGraph][app.fieldtick.AppGraph]). */
class UiPrefsStore internal constructor(private val store: DataStore<Preferences>) {

    val prefs: Flow<UiPrefs> = store.data
        .catch { emit(androidx.datastore.preferences.core.emptyPreferences()) }
        .map(::read)
        .distinctUntilChanged()

    suspend fun current(): UiPrefs = prefs.first()

    suspend fun update(transform: (UiPrefs) -> UiPrefs) {
        store.edit { p ->
            val next = transform(read(p))
            p[ONBOARDING] = next.onboardingDone
            p[SAFETY] = next.safetyAccepted
            if (next.ttsEngine != null) p[TTS_ENGINE] = next.ttsEngine else p.remove(TTS_ENGINE)
            p[DEVELOPER] = next.developerMode
            p[SIMULATOR] = next.simulatorEnabled
            p[RAW_CAPTURE] = next.rawCapture
            if (next.chartRange != null) p[CHART_RANGE] = next.chartRange else p.remove(CHART_RANGE)
            p[CHART_LOG] = next.chartLog
        }
    }

    private fun read(p: Preferences) = UiPrefs(
        onboardingDone = p[ONBOARDING] ?: false,
        safetyAccepted = p[SAFETY] ?: false,
        ttsEngine = p[TTS_ENGINE],
        developerMode = p[DEVELOPER] ?: false,
        simulatorEnabled = p[SIMULATOR] ?: false,
        rawCapture = p[RAW_CAPTURE] ?: true,
        chartRange = p[CHART_RANGE],
        chartLog = p[CHART_LOG] ?: false,
    )

    companion object {
        const val FILE_NAME = "fieldtick_ui"
        private val ONBOARDING = booleanPreferencesKey("onboardingDone")
        private val SAFETY = booleanPreferencesKey("safetyAccepted")
        private val TTS_ENGINE = stringPreferencesKey("ttsEngine")
        private val DEVELOPER = booleanPreferencesKey("developerMode")
        private val SIMULATOR = booleanPreferencesKey("simulatorEnabled")
        private val RAW_CAPTURE = booleanPreferencesKey("rawCapture")
        private val CHART_RANGE = stringPreferencesKey("chartRange")
        private val CHART_LOG = booleanPreferencesKey("chartLog")

        @Volatile private var instance: UiPrefsStore? = null

        /** The process-wide store (a DataStore file must have exactly one instance per process). */
        fun get(context: Context): UiPrefsStore = instance ?: synchronized(this) {
            instance ?: create(context, CoroutineScope(SupervisorJob() + Dispatchers.IO)).also { instance = it }
        }

        /** A separate store (tests: give each a unique [fileName]). */
        fun create(context: Context, scope: CoroutineScope, fileName: String = FILE_NAME): UiPrefsStore =
            UiPrefsStore(
                PreferenceDataStoreFactory.create(
                    // A corrupt file is replaced with defaults instead of failing every read and write.
                    corruptionHandler = androidx.datastore.core.handlers.ReplaceFileCorruptionHandler { androidx.datastore.preferences.core.emptyPreferences() },
                    scope = scope,
                ) { context.applicationContext.preferencesDataStoreFile(fileName) },
            )
    }
}

package app.fieldtick.data.storage

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** How FieldTick opens a Preferences DataStore: file under `datastore/<name>.preferences_pb`, corruption resets to defaults. */
object PrefsDataStores {
    /** The scope of a process-wide store (never cancelled; the store lives as long as the process). */
    fun processScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun create(
        context: Context,
        scope: CoroutineScope,
        fileName: String,
        onCorrupt: (Throwable) -> Unit = {},
    ): DataStore<Preferences> = PreferenceDataStoreFactory.create(
        // A corrupt file is replaced with defaults instead of failing every read and write.
        corruptionHandler = ReplaceFileCorruptionHandler { e -> onCorrupt(e); emptyPreferences() },
        scope = scope,
    ) { context.applicationContext.preferencesDataStoreFile(fileName) }
}

/**
 * Holder of a process-wide store. A DataStore file may have exactly one instance per process, so
 * [get] builds it once (double-checked) with [PrefsDataStores.processScope].
 */
class DataStoreSingleton<T : Any>(private val build: (Context, CoroutineScope) -> T) {
    @Volatile private var instance: T? = null

    fun get(context: Context): T = instance ?: synchronized(this) {
        instance ?: build(context, PrefsDataStores.processScope()).also { instance = it }
    }
}

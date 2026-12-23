package app.fieldtick.backup

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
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

/** Where a backup went. */
enum class BackupKind { SHARE, FILE, FOLDER, DRIVE }

/** The most recent successful backup, whatever the route. */
data class BackupRecord(val wallMs: Long, val sizeBytes: Long?, val kind: BackupKind, val label: String? = null)

/** Why the automatic folder backup can't run. */
enum class FolderProblem {
    /** The folder's app doesn't let FieldTick create or list files there (typical for Google Drive). */
    UNSUPPORTED,
    /** The persisted folder permission is gone (folder deleted, app data cleared, provider uninstalled). */
    ACCESS_LOST,
    /** The last run failed for another reason (full storage, I/O error); it is retried. */
    FAILED,
}

/** Automatic backup into a user-picked SAF folder (`ACTION_OPEN_DOCUMENT_TREE`). */
data class FolderBackupConfig(
    /** Persisted tree URI, null = not set up. */
    val treeUri: String? = null,
    val folderName: String? = null,
    /** Back up once a day. */
    val daily: Boolean = true,
    /** Also back up shortly after a recording session ends. */
    val afterSession: Boolean = false,
    val chargingOnly: Boolean = false,
    /** Newest FieldTick backups kept in the folder; older ones are deleted after a successful run. */
    val keep: Int = DEFAULT_KEEP,
) {
    val configured: Boolean get() = treeUri != null

    companion object {
        const val DEFAULT_KEEP = 10
        val KEEP_OPTIONS = listOf(3, 10, 30)
    }
}

/**
 * Backup bookkeeping. Deliberately **not** part of [app.fieldtick.model.AppSettings]: those go into the
 * backup's `settings.json`, and a restore must not bring back a stale "last backup" time or a folder
 * permission that doesn't exist on this install.
 */
data class BackupPrefs(
    val last: BackupRecord? = null,
    /** When this install first looked at its backups (start of the "never backed up" clock). */
    val firstSeenWallMs: Long? = null,
    /** Remind after this many days without a backup; 0 = never remind. */
    val reminderDays: Int = DEFAULT_REMINDER_DAYS,
    val folder: FolderBackupConfig = FolderBackupConfig(),
    val folderLastRunWallMs: Long? = null,
    val folderProblem: FolderProblem? = null,
    val folderError: String? = null,
) {
    companion object {
        const val DEFAULT_REMINDER_DAYS = 7
        val REMINDER_OPTIONS = listOf(0, 7, 14, 30)
    }
}

/** DataStore for [BackupPrefs]; one instance per process ([get]). */
class BackupPrefsStore internal constructor(private val store: DataStore<Preferences>) {

    val prefs: Flow<BackupPrefs> = store.data
        .catch { emit(emptyPreferences()) }
        .map(::read)
        .distinctUntilChanged()

    suspend fun current(): BackupPrefs = prefs.first()

    suspend fun update(transform: (BackupPrefs) -> BackupPrefs): BackupPrefs {
        var result = BackupPrefs()
        store.edit { p ->
            val next = transform(read(p))
            write(p, next)
            result = next
        }
        return result
    }

    /** Records a successful backup. */
    suspend fun recordBackup(record: BackupRecord) {
        update { it.copy(last = if ((it.last?.wallMs ?: Long.MIN_VALUE) > record.wallMs) it.last else record) }
    }

    /** Starts the "never backed up" clock once. Returns the stored value. */
    suspend fun ensureFirstSeen(nowWallMs: Long): Long =
        update { if (it.firstSeenWallMs == null) it.copy(firstSeenWallMs = nowWallMs) else it }.firstSeenWallMs ?: nowWallMs

    private fun read(p: Preferences): BackupPrefs {
        val lastAt = p[LAST_AT]
        val kind = p[LAST_KIND]?.let { runCatching { BackupKind.valueOf(it) }.getOrNull() }
        return BackupPrefs(
            last = if (lastAt != null && kind != null) BackupRecord(lastAt, p[LAST_SIZE], kind, p[LAST_LABEL]) else null,
            firstSeenWallMs = p[FIRST_SEEN],
            reminderDays = p[REMINDER_DAYS] ?: BackupPrefs.DEFAULT_REMINDER_DAYS,
            folder = FolderBackupConfig(
                treeUri = p[TREE_URI],
                folderName = p[TREE_NAME],
                daily = p[DAILY] ?: true,
                afterSession = p[AFTER_SESSION] ?: false,
                chargingOnly = p[CHARGING_ONLY] ?: false,
                keep = (p[KEEP] ?: FolderBackupConfig.DEFAULT_KEEP).coerceIn(1, 100),
            ),
            folderLastRunWallMs = p[FOLDER_LAST_RUN],
            folderProblem = p[FOLDER_PROBLEM]?.let { runCatching { FolderProblem.valueOf(it) }.getOrNull() },
            folderError = p[FOLDER_ERROR],
        )
    }

    private fun write(p: androidx.datastore.preferences.core.MutablePreferences, b: BackupPrefs) {
        fun <T> put(key: Preferences.Key<T>, value: T?) { if (value != null) p[key] = value else p.remove(key) }
        put(LAST_AT, b.last?.wallMs)
        put(LAST_SIZE, b.last?.sizeBytes)
        put(LAST_KIND, b.last?.kind?.name)
        put(LAST_LABEL, b.last?.label)
        put(FIRST_SEEN, b.firstSeenWallMs)
        p[REMINDER_DAYS] = b.reminderDays
        put(TREE_URI, b.folder.treeUri)
        put(TREE_NAME, b.folder.folderName)
        p[DAILY] = b.folder.daily
        p[AFTER_SESSION] = b.folder.afterSession
        p[CHARGING_ONLY] = b.folder.chargingOnly
        p[KEEP] = b.folder.keep
        put(FOLDER_LAST_RUN, b.folderLastRunWallMs)
        put(FOLDER_PROBLEM, b.folderProblem?.name)
        put(FOLDER_ERROR, b.folderError)
    }

    companion object {
        const val FILE_NAME = "fieldtick_backup"
        private val LAST_AT = longPreferencesKey("lastAt")
        private val LAST_SIZE = longPreferencesKey("lastSize")
        private val LAST_KIND = stringPreferencesKey("lastKind")
        private val LAST_LABEL = stringPreferencesKey("lastLabel")
        private val FIRST_SEEN = longPreferencesKey("firstSeen")
        private val REMINDER_DAYS = intPreferencesKey("reminderDays")
        private val TREE_URI = stringPreferencesKey("treeUri")
        private val TREE_NAME = stringPreferencesKey("treeName")
        private val DAILY = booleanPreferencesKey("daily")
        private val AFTER_SESSION = booleanPreferencesKey("afterSession")
        private val CHARGING_ONLY = booleanPreferencesKey("chargingOnly")
        private val KEEP = intPreferencesKey("keep")
        private val FOLDER_LAST_RUN = longPreferencesKey("folderLastRun")
        private val FOLDER_PROBLEM = stringPreferencesKey("folderProblem")
        private val FOLDER_ERROR = stringPreferencesKey("folderError")

        @Volatile private var instance: BackupPrefsStore? = null

        fun get(context: Context): BackupPrefsStore = instance ?: synchronized(this) {
            instance ?: create(context, CoroutineScope(SupervisorJob() + Dispatchers.IO)).also { instance = it }
        }

        /** A separate store (tests: unique [fileName]). */
        fun create(context: Context, scope: CoroutineScope, fileName: String = FILE_NAME): BackupPrefsStore =
            BackupPrefsStore(
                PreferenceDataStoreFactory.create(
                    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                    scope = scope,
                ) { context.applicationContext.preferencesDataStoreFile(fileName) },
            )
    }
}

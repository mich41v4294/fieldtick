package app.fieldtick.drive

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/** Non-secret Drive backup bookkeeping (schedule, last backup, account e-mail). Tokens live in AuthStateStore. */
internal class DrivePrefs(private val sp: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences(FILE, Context.MODE_PRIVATE))

    var schedule: DriveSchedule
        get() = DriveSchedule(
            periodicEnabled = sp.getBoolean(K_PERIODIC, DEFAULT.periodicEnabled),
            intervalHours = sp.getLong(K_INTERVAL, DEFAULT.intervalHours),
            requireUnmetered = sp.getBoolean(K_UNMETERED, DEFAULT.requireUnmetered),
            requireCharging = sp.getBoolean(K_CHARGING, DEFAULT.requireCharging),
            backupAfterSession = sp.getBoolean(K_AFTER_SESSION, DEFAULT.backupAfterSession),
            keepCount = sp.getInt(K_KEEP, DEFAULT.keepCount),
        )
        set(v) = sp.edit {
            putBoolean(K_PERIODIC, v.periodicEnabled)
            putLong(K_INTERVAL, v.intervalHours)
            putBoolean(K_UNMETERED, v.requireUnmetered)
            putBoolean(K_CHARGING, v.requireCharging)
            putBoolean(K_AFTER_SESSION, v.backupAfterSession)
            putInt(K_KEEP, v.keepCount)
        }

    val lastBackupAt: Long? get() = sp.getLong(K_LAST_AT, -1).takeIf { it > 0 }
    val lastBackupSize: Long? get() = sp.getLong(K_LAST_SIZE, -1).takeIf { it >= 0 && lastBackupAt != null }

    fun recordBackup(atMs: Long, size: Long) = sp.edit { putLong(K_LAST_AT, atMs); putLong(K_LAST_SIZE, size) }

    var accountEmail: String?
        get() = sp.getString(K_EMAIL, null)
        set(v) = sp.edit { if (v == null) remove(K_EMAIL) else putString(K_EMAIL, v) }

    var folderId: String?
        get() = sp.getString(K_FOLDER, null)
        set(v) = sp.edit { if (v == null) remove(K_FOLDER) else putString(K_FOLDER, v) }

    /** An interrupted upload that the next run resumes instead of building a new archive. */
    data class PendingUpload(
        val path: String,
        val sessionUrl: String?,
        val size: Long,
        val md5: String,
        val startedAt: Long,
        val propsJson: String,
        /** Folder the upload session targets (null = unknown: never resumed). */
        val folderId: String? = null,
    )

    var pendingUpload: PendingUpload?
        get() {
            val path = sp.getString(K_PENDING_PATH, null) ?: return null
            return PendingUpload(
                path, sp.getString(K_PENDING_URL, null), sp.getLong(K_PENDING_SIZE, -1),
                sp.getString(K_PENDING_MD5, null) ?: return null, sp.getLong(K_PENDING_AT, 0),
                sp.getString(K_PENDING_PROPS, null) ?: "{}",
                sp.getString(K_PENDING_FOLDER, null),
            )
        }
        set(v) = sp.edit {
            if (v == null) {
                PENDING_KEYS.forEach(::remove)
            } else {
                putString(K_PENDING_PATH, v.path)
                if (v.sessionUrl == null) remove(K_PENDING_URL) else putString(K_PENDING_URL, v.sessionUrl)
                putLong(K_PENDING_SIZE, v.size)
                putString(K_PENDING_MD5, v.md5)
                putLong(K_PENDING_AT, v.startedAt)
                putString(K_PENDING_PROPS, v.propsJson)
                if (v.folderId == null) remove(K_PENDING_FOLDER) else putString(K_PENDING_FOLDER, v.folderId)
            }
        }

    /** Forgets account-specific data (keeps the schedule). */
    fun clearAccount() = sp.edit {
        remove(K_EMAIL); remove(K_FOLDER); remove(K_LAST_AT); remove(K_LAST_SIZE)
        PENDING_KEYS.forEach(::remove)
    }

    companion object {
        const val FILE = "fieldtick_drive"
        private val DEFAULT = DriveSchedule()
        private const val K_PERIODIC = "periodic"
        private const val K_INTERVAL = "interval_h"
        private const val K_UNMETERED = "unmetered"
        private const val K_CHARGING = "charging"
        private const val K_AFTER_SESSION = "after_session"
        private const val K_KEEP = "keep"
        private const val K_LAST_AT = "last_at"
        private const val K_LAST_SIZE = "last_size"
        private const val K_EMAIL = "email"
        private const val K_FOLDER = "folder"
        private const val K_PENDING_PATH = "pending_path"
        private const val K_PENDING_URL = "pending_url"
        private const val K_PENDING_SIZE = "pending_size"
        private const val K_PENDING_MD5 = "pending_md5"
        private const val K_PENDING_AT = "pending_at"
        private const val K_PENDING_PROPS = "pending_props"
        private const val K_PENDING_FOLDER = "pending_folder"
        private val PENDING_KEYS = listOf(K_PENDING_PATH, K_PENDING_URL, K_PENDING_SIZE, K_PENDING_MD5, K_PENDING_AT, K_PENDING_PROPS, K_PENDING_FOLDER)
    }
}

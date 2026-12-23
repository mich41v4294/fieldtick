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

    /** Forgets account-specific data (keeps the schedule). */
    fun clearAccount() = sp.edit { remove(K_EMAIL); remove(K_FOLDER); remove(K_LAST_AT); remove(K_LAST_SIZE) }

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
    }
}

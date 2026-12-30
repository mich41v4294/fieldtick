package app.fieldtick.crash

import android.app.Application
import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.model.crash.CrashRecord
import app.fieldtick.model.crash.CrashStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The crash records as the UI sees them (tests use an in-memory one). Every call does its own IO. */
interface CrashReportsAccess {
    /** Imports the system's exit history (ANRs, native crashes) once per process; call before reading. */
    suspend fun prepare()
    suspend fun list(): List<CrashRecord>
    suspend fun unseenCount(): Int
    suspend fun markSeen()
    suspend fun deleteAll()

    /** Redaction input for the bug report: all stored records as one text, or empty. */
    suspend fun combinedText(): String

    /** The prompt has been shown in this process (it appears at most once per launch). */
    var promptShown: Boolean

    /** Asks the connected watch for its crash records (about 3 s at most; never throws). */
    suspend fun watchCrashes(): WatchCrashFetch = WatchCrashFetch.Unreachable

    /** Asks the watch to delete its crash records; true once it confirmed. */
    suspend fun deleteWatchCrashes(): Boolean = false
}

object NoCrashReports : CrashReportsAccess {
    override suspend fun prepare() = Unit
    override suspend fun list(): List<CrashRecord> = emptyList()
    override suspend fun unseenCount(): Int = 0
    override suspend fun markSeen() = Unit
    override suspend fun deleteAll() = Unit
    override suspend fun combinedText(): String = ""
    override var promptShown: Boolean = false
}

class AppCrashReports(
    private val app: Application,
    private val store: CrashStore = CrashReporting.store(app),
    private val watch: () -> WatchCrashSource = { NoWatchCrashes },
) : CrashReportsAccess {
    private val lock = Mutex()
    private var prepared = false

    @Volatile override var promptShown: Boolean = false

    override suspend fun prepare() = lock.withLock {
        if (!prepared) {
            prepared = true
            withContext(Dispatchers.IO) { runCatching { ExitReasons.collect(app, store, CrashReporting.dir(app)) } }
        }
    }

    override suspend fun list(): List<CrashRecord> = withContext(Dispatchers.IO) { store.list() }
    override suspend fun unseenCount(): Int = withContext(Dispatchers.IO) { store.unseen().size }
    override suspend fun markSeen() = withContext(Dispatchers.IO) { store.markSeen() }
    override suspend fun deleteAll() = withContext(Dispatchers.IO) { store.deleteAll() }
    override suspend fun combinedText(): String = withContext(Dispatchers.IO) { store.combinedText() }

    override suspend fun watchCrashes(): WatchCrashFetch =
        runCatchingCancellable { watch().fetch() }.getOrDefault(WatchCrashFetch.Unreachable)

    override suspend fun deleteWatchCrashes(): Boolean = runCatchingCancellable { watch().deleteAll() }.getOrDefault(false)
}

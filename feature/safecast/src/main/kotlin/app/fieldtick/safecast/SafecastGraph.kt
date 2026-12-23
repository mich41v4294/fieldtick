package app.fieldtick.safecast

import android.content.Context
import app.fieldtick.community.data.PoliteHttpClient
import app.fieldtick.community.data.ResponseCache
import app.fieldtick.safecast.data.SafecastRepository
import app.fieldtick.safecast.data.SafecastUrls
import java.io.File

/** Process-wide Safecast source (one cache, one politeness gate for the whole app). */
object SafecastGraph {
    @Volatile private var repo: SafecastRepository? = null

    fun repository(context: Context, userAgent: String): SafecastRepository = repo ?: synchronized(this) {
        repo ?: SafecastRepository(
            PoliteHttpClient(SafecastUrls.API, userAgent, gate = SafecastSourceInfo.INFO.gate.newGate()),
            ResponseCache(File(context.applicationContext.cacheDir, "safecast/api"), maxBytes = 16L * 1024 * 1024),
        ).also { repo = it }
    }
}

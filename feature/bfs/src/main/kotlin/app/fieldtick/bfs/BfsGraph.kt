package app.fieldtick.bfs

import android.content.Context
import app.fieldtick.bfs.data.BfsRepository
import app.fieldtick.bfs.data.BfsUrls
import app.fieldtick.community.data.PoliteHttpClient
import app.fieldtick.community.data.ResponseCache
import java.io.File

/** Process-wide BfS source (one cache, one politeness gate for the whole app). */
object BfsGraph {
    @Volatile private var repo: BfsRepository? = null

    fun repository(context: Context): BfsRepository = repo ?: synchronized(this) {
        repo ?: BfsRepository(
            PoliteHttpClient(BfsUrls.API, gate = BfsSourceInfo.INFO.gate.newGate()),
            // Each answer is up to ~1.5 MB of GeoJSON: keep a handful of boxes.
            ResponseCache(File(context.applicationContext.cacheDir, "bfs/api"), maxBytes = 16L * 1024 * 1024),
        ).also { repo = it }
    }
}

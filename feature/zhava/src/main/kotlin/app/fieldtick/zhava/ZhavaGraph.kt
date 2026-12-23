package app.fieldtick.zhava

import android.content.Context
import app.fieldtick.community.data.ResponseCache
import app.fieldtick.zhava.data.ZhavaApi
import app.fieldtick.zhava.data.ZhavaRepository
import java.io.File

/** Process-wide Žhavá místa source (one cache, one politeness gate for the whole app). */
object ZhavaGraph {
    @Volatile private var repo: ZhavaRepository? = null

    fun repository(context: Context, userAgent: String): ZhavaRepository = repo ?: synchronized(this) {
        repo ?: ZhavaRepository(
            ZhavaApi(userAgent = userAgent),
            // Same directory as before the community refactor, so existing caches stay valid.
            ResponseCache(File(context.applicationContext.cacheDir, "zhava/api")),
        ).also { repo = it }
    }
}

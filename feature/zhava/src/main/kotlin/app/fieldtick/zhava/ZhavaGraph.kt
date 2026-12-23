package app.fieldtick.zhava

import android.content.Context
import app.fieldtick.zhava.data.CachingImageLoader
import app.fieldtick.zhava.data.ZhavaApi
import app.fieldtick.zhava.data.ZhavaCache
import app.fieldtick.zhava.data.ZhavaImageLoader
import app.fieldtick.zhava.data.ZhavaRepository
import app.fieldtick.zhava.ui.ZhavaPrefs
import app.fieldtick.zhava.ui.ZhavaViewModel
import java.io.File

/** Process-wide singletons of the Žhavá místa layer (one cache, one politeness gate for the whole app). */
object ZhavaGraph {
    @Volatile private var repo: ZhavaRepository? = null
    @Volatile private var images: ZhavaImageLoader? = null
    @Volatile private var prefs: ZhavaPrefs? = null

    fun repository(context: Context): ZhavaRepository = repo ?: synchronized(this) {
        repo ?: ZhavaRepository(
            ZhavaApi(userAgent = ZhavaApi.userAgent(appVersion(context))),
            ZhavaCache(File(context.applicationContext.cacheDir, "zhava/api")),
        ).also { repo = it }
    }

    fun imageLoader(context: Context): ZhavaImageLoader = images ?: synchronized(this) {
        images ?: CachingImageLoader(
            File(context.applicationContext.cacheDir, "zhava/photos"),
            ZhavaApi.userAgent(appVersion(context)),
        ).also { images = it }
    }

    fun prefs(context: Context): ZhavaPrefs = prefs ?: synchronized(this) {
        prefs ?: SharedZhavaPrefs(context.applicationContext).also { prefs = it }
    }

    /** The layer's state holder (create it activity-scoped so the layer survives tab switches). */
    fun viewModel(context: Context): ZhavaViewModel = ZhavaViewModel(repository(context), prefs(context))

    private fun appVersion(context: Context): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull() ?: "0"
}

private class SharedZhavaPrefs(context: Context) : ZhavaPrefs {
    private val sp = context.getSharedPreferences("zhava_layer", Context.MODE_PRIVATE)
    override var enabled: Boolean
        get() = sp.getBoolean("enabled", false)
        set(v) { sp.edit().putBoolean("enabled", v).apply() }
    override var introSeen: Boolean
        get() = sp.getBoolean("intro_seen", false)
        set(v) { sp.edit().putBoolean("intro_seen", v).apply() }
}

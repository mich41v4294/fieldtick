package app.fieldtick.community

import android.content.Context
import app.fieldtick.community.data.CachingImageLoader
import app.fieldtick.community.data.CommunityImageLoader
import app.fieldtick.community.data.CommunitySource
import app.fieldtick.community.data.PoliteHttpClient
import app.fieldtick.community.ui.CommunityPrefs
import app.fieldtick.community.ui.CommunityViewModel
import app.fieldtick.prefs.PrefsFiles
import app.fieldtick.prefs.SharedPreferencesKeyValueStore
import java.io.File

/** Process-wide plumbing shared by every community source (photo loader, layer prefs). */
object CommunityGraph {
    @Volatile private var images: CommunityImageLoader? = null
    @Volatile private var importedImages: CommunityImageLoader? = null
    @Volatile private var prefs: CommunityPrefs? = null

    fun userAgent(context: Context): String = PoliteHttpClient.userAgent(appVersion(context))

    /** One photo loader for every source; it fetches only from the sources' declared photo hosts. */
    fun imageLoader(context: Context, sources: List<CommunitySource>): CommunityImageLoader = images ?: synchronized(this) {
        images ?: CachingImageLoader(
            File(context.applicationContext.cacheDir, "community/photos"),
            userAgent(context),
            hosts = sources.flatMap { it.info.photoHosts }.toSet(),
        ).also { images = it }
    }

    /**
     * Loader for photos that imported map files (GPX) link to: any https host, fetched only when the user opens a
     * point's details, cached in its own capped folder.
     */
    fun importedPhotoLoader(context: Context): CommunityImageLoader = importedImages ?: synchronized(this) {
        importedImages ?: CachingImageLoader(
            File(context.applicationContext.cacheDir, "imported/photos"),
            userAgent(context),
            anyHttpsHost = true,
            maxDiskBytes = 64L * 1024 * 1024,
        ).also { importedImages = it }
    }

    fun prefs(context: Context): CommunityPrefs = prefs ?: synchronized(this) {
        prefs ?: SharedCommunityPrefs(context.applicationContext).also { prefs = it }
    }

    /** The layers' state holder (create it activity-scoped so the layers survive tab switches). */
    fun viewModel(context: Context, sources: List<CommunitySource>): CommunityViewModel = CommunityViewModel(sources, prefs(context))

    private fun appVersion(context: Context): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull() ?: "0"
}

/** One preferences file per source ("zhava_layer" is the file the Žhavá layer has always used). */
private class SharedCommunityPrefs(private val context: Context) : CommunityPrefs {
    private fun sp(id: String) = SharedPreferencesKeyValueStore.open(context, PrefsFiles.communityLayer(id))
    override fun enabled(sourceId: String, default: Boolean) = sp(sourceId).getBoolean("enabled", default)
    override fun setEnabled(sourceId: String, on: Boolean) = sp(sourceId).edit { putBoolean("enabled", on) }
    override fun introSeen(sourceId: String) = sp(sourceId).getBoolean("intro_seen", false)
    override fun setIntroSeen(sourceId: String) = sp(sourceId).edit { putBoolean("intro_seen", true) }
}

package app.fieldtick.map

import android.content.Context
import android.os.Looper
import android.os.StrictMode
import android.util.Log
import app.fieldtick.map.pack.PoliteHostInterceptor
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import org.maplibre.android.MapLibre
import org.maplibre.android.module.http.HttpRequestUtil
import org.maplibre.android.offline.OfflineManager
import java.util.concurrent.TimeUnit

/**
 * One-time map engine setup on the main thread. The composables and [OfflineMapManager] call [ensure]
 * lazily, so the app does not pay for the native library on cold starts that never show a map.
 */
object FieldTickMaps {
    private const val TAG = "FieldTickMaps"

    /** Ambient (non-region) tile cache. Downloaded regions do not count against it. */
    const val AMBIENT_CACHE_BYTES: Long = 150L * 1024 * 1024

    @Volatile
    private var initialized = false

    /**
     * @param userAgent unique app UA, e.g. "FieldTick/0.1.0 (Android; +https://github.com/…)".
     *   Required by OpenFreeMap for offline downloads.
     */
    fun init(context: Context, userAgent: String) {
        check(Looper.myLooper() == Looper.getMainLooper()) { "FieldTickMaps.init must run on the main thread" }
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val app = context.applicationContext
            // MapLibre must be initialised on the main thread; loading its native library reads the APK.
            // Unavoidable (and once per process), so don't let StrictMode flag it.
            val policy = StrictMode.allowThreadDiskReads()
            try {
                MapLibre.getInstance(app)
            } finally {
                StrictMode.setThreadPolicy(policy)
            }
            val base = OkHttpClient.Builder()
                .dispatcher(
                    Dispatcher().apply {
                        // OpenFreeMap: "use at most 4 parallel requests" for downloads. All map traffic
                        // goes to the single virtual host, so this caps every provider at 4 in flight.
                        maxRequestsPerHost = 4
                        maxRequests = 16
                    },
                )
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .addInterceptor(UserAgentInterceptor(userAgent))
                .build()
            // Real tile hosts are paced and backed off only while an offline pack downloads (PackActivity).
            val upstream = base.newBuilder().addInterceptor(PoliteHostInterceptor()).build()
            val mapClient = base.newBuilder().addInterceptor(MapProxy(upstream = upstream)).build()
            HttpRequestUtil.setOkHttpClient(mapClient)
            OfflineManager.getInstance(app).setMaximumAmbientCacheSize(
                AMBIENT_CACHE_BYTES,
                object : OfflineManager.FileSourceCallback {
                    override fun onSuccess() = Unit
                    override fun onError(message: String) { Log.w(TAG, "ambient cache size: $message") }
                },
            )
            initialized = true
        }
    }

    /** Idempotent init with a default UA (used if the app forgot to call [init]). */
    fun ensure(context: Context) {
        if (!initialized) init(context, defaultUserAgent(context))
    }

    fun defaultUserAgent(context: Context): String {
        val version = try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0"
        } catch (_: Exception) {
            "0"
        }
        return "FieldTick/$version (Android; ${context.packageName})"
    }
}

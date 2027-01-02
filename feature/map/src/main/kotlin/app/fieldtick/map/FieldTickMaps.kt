package app.fieldtick.map

import android.content.Context
import android.os.Looper
import android.os.StrictMode
import android.util.Log
import app.fieldtick.map.pack.PackActivity
import app.fieldtick.net.FieldTickHttp
import app.fieldtick.net.PoliteHostInterceptor
import org.maplibre.android.MapLibre
import org.maplibre.android.module.http.HttpRequestUtil
import org.maplibre.android.offline.OfflineManager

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
     * The client for requests the proxy and the app make on their own (source tiles of warped maps, the years of a merged
     * historic tile, the coverage probes): always paced per host, panning included. One instance, so one pacer per host.
     */
    internal val pacedClient: okhttp3.OkHttpClient by lazy {
        FieldTickHttp.client(FieldTickHttp.Profile.MAP).let { base -> base.newBuilder().addInterceptor(PoliteHostInterceptor(isActive = { true })).build() }
    }

    /** Starts the map engine and routes its network traffic through the shared client (the unique User-Agent OpenFreeMap requires comes with it). */
    fun init(context: Context) {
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
            val base = FieldTickHttp.client(FieldTickHttp.Profile.MAP)
            // Real tile hosts are paced and backed off only while an offline pack downloads (PackActivity).
            val upstream = base.newBuilder().addInterceptor(PoliteHostInterceptor(isActive = { PackActivity.active })).build()
            // MapLibre puts its own User-Agent on every request; the shared interceptor keeps a UA a request already
            // names, so drop MapLibre's first (index 0, before it): tile servers must see the FieldTick UA.
            // Source tiles of reprojected maps (historic CENIA WMTS) are always paced, panning included: one warped tile needs several.
            val paced = pacedClient
            val mapClient = base.newBuilder()
                .apply { interceptors().add(0, DropUserAgentInterceptor) }
                .addInterceptor(MapProxy(upstream = upstream, reprojectUpstream = paced))
                .build()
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

    /** Idempotent [init] (used by every map entry point). */
    fun ensure(context: Context) {
        if (!initialized) init(context)
    }
}

/** Removes the User-Agent a request brings along (MapLibre's own), so the shared interceptor sets the FieldTick one. */
internal object DropUserAgentInterceptor : okhttp3.Interceptor {
    override fun intercept(chain: okhttp3.Interceptor.Chain): okhttp3.Response =
        chain.proceed(chain.request().newBuilder().removeHeader("User-Agent").build())
}

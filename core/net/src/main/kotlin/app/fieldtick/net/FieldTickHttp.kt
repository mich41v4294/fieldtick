package app.fieldtick.net

import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * The app's OkHttp clients. Every client is derived from one [base] with `newBuilder()`, so they share one connection pool
 * (and, unless a profile asks for its own, one dispatcher); a profile only sets that service's timeouts.
 */
object FieldTickHttp {
    /**
     * The User-Agent every request carries unless it names its own: `FieldTick/<version> (Android; personal viewer)`, set
     * once at app start (the format lives in `:core:appinfo`). The placeholder is only seen before that and in tests.
     */
    @Volatile
    var userAgent: String = "FieldTick/0"

    /** The shared base: default OkHttp settings and the [UserAgentInterceptor]; every client derives from it. */
    val base: OkHttpClient by lazy { OkHttpClient.Builder().addInterceptor(UserAgentInterceptor { userAgent }).build() }

    /** Timeouts in seconds (0 = none) of one kind of traffic. OkHttp's defaults are 10 / 10 / 10 / no call timeout. */
    enum class Profile(val connect: Long, val read: Long, val write: Long, val call: Long) {
        /** Small one-shot requests: geocoders, terrain tiles, short-link resolving, offline-pack elevation tiles. */
        DEFAULT(10, 10, 10, 0),

        /** MapLibre tile/style/glyph traffic. Own dispatcher: OpenFreeMap allows at most 4 parallel requests. */
        MAP(15, 30, 10, 0),

        /** The Macrostrat geology identify call: a whole call must finish in 15 s or the card is dropped. */
        GEOLOGY(10, 10, 10, 15),

        /** Community data servers (Žhavá místa, Safecast): small JSON, a slow volunteer server. */
        COMMUNITY(15, 45, 10, 90),

        /** Photos linked from imported map files. */
        COMMUNITY_IMAGES(15, 30, 10, 0),

        /** A detector on the user's own network (HTTP poll): short timeouts, the call fails fast when the device is gone. */
        LAN(5, 10, 10, 15),

        /** Google Drive backup uploads and auth. */
        DRIVE(20, 60, 60, 0),
    }

    /**
     * A client with [profile]'s timeouts, derived from [from] (the shared [base] by default, so the connection pool is
     * shared). [configure] adds interceptors and the like.
     */
    fun client(
        profile: Profile = Profile.DEFAULT,
        from: OkHttpClient = base,
        configure: OkHttpClient.Builder.() -> Unit = {},
    ): OkHttpClient = from.newBuilder()
        .connectTimeout(profile.connect, TimeUnit.SECONDS)
        .readTimeout(profile.read, TimeUnit.SECONDS)
        .writeTimeout(profile.write, TimeUnit.SECONDS)
        .callTimeout(profile.call, TimeUnit.SECONDS)
        .apply { if (profile == Profile.MAP) dispatcher(mapDispatcher()) }
        .apply(configure)
        .build()

    private fun mapDispatcher() = Dispatcher().apply {
        // OpenFreeMap: "use at most 4 parallel requests" for downloads. All map traffic goes to the single virtual host,
        // so this caps every provider at 4 in flight.
        maxRequestsPerHost = 4
        maxRequests = 16
    }
}

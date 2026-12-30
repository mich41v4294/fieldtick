package app.fieldtick.geosearch

import app.fieldtick.model.coverage.GeoPoint
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import app.fieldtick.net.FieldTickHttp
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** A place from an online geocoder. */
data class OnlinePlace(
    val name: String,
    val subtitle: String,
    val lat: Double,
    val lon: Double,
    val kind: PlaceKind,
    val source: Source,
) {
    enum class Source { PHOTON, NOMINATIM }
}

sealed interface OnlineResult {
    data class Ok(val places: List<OnlinePlace>) : OnlineResult
    /** [offline]: no connection (vs. the service refusing or answering garbage). */
    data class Failed(val offline: Boolean) : OnlineResult
}

/**
 * Place search on the public OSM geocoders. Only the typed text, the map-view bias and the UI language go out (never a
 * device id, never the position unless it is the bias the user's map already shows).
 *
 * - Photon (komoot public instance, OSM data under ODbL): type-ahead is allowed by its usage notes if kept fair; the
 *   controller debounces and requires [MIN_CHARS].
 * - Nominatim (OSM Foundation): max 1 request/second, no autocomplete, identifying User-Agent, attribution; used only on
 *   an explicit submit when Photon failed.
 */
class OnlineGeocoder(
    client: OkHttpClient,
    private val userAgent: String,
    private val photonBase: String = PHOTON_URL,
    private val nominatimBase: String = NOMINATIM_URL,
    private val language: String = "en",
) {
    private val http = client.newBuilder()
        .callTimeout(10, TimeUnit.SECONDS)
        .build()

    suspend fun photon(query: String, near: GeoPoint?): OnlineResult {
        val url = photonBase.toHttpUrl().newBuilder()
            .addQueryParameter("q", query)
            .addQueryParameter("limit", "8")
            .apply {
                if (near != null && near.isValid) {
                    addQueryParameter("lat", "%.4f".format(java.util.Locale.ROOT, near.lat))
                    addQueryParameter("lon", "%.4f".format(java.util.Locale.ROOT, near.lon))
                }
                // Photon only knows a few languages and rejects the rest; names are then local.
                if (language in PHOTON_LANGUAGES) addQueryParameter("lang", language)
            }.build()
        return fetch(url) { parsePhoton(it) }
    }

    suspend fun nominatim(query: String, near: GeoPoint?): OnlineResult {
        val b = nominatimBase.toHttpUrl().newBuilder()
            .addQueryParameter("q", query)
            .addQueryParameter("format", "jsonv2")
            .addQueryParameter("limit", "8")
            .addQueryParameter("accept-language", language)
        if (near != null && near.isValid) {
            // A soft bias (bounded=0): a ~2 degree box around the map centre.
            val d = 1.0
            b.addQueryParameter("viewbox", "%.4f,%.4f,%.4f,%.4f".format(java.util.Locale.ROOT, near.lon - d, near.lat + d, near.lon + d, near.lat - d))
            b.addQueryParameter("bounded", "0")
        }
        return fetch(b.build()) { parseNominatim(it) }
    }

    private suspend fun fetch(url: HttpUrl, parse: (String) -> List<OnlinePlace>?): OnlineResult {
        val req = Request.Builder().url(url).header("User-Agent", userAgent).header("Accept", "application/json").build()
        val call = http.newCall(req)
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resume(OnlineResult.Failed(offline = e is java.net.UnknownHostException || e is java.net.ConnectException || e is java.net.SocketTimeoutException))
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { r ->
                        val result = if (!r.isSuccessful) OnlineResult.Failed(offline = false) else {
                            val body = runCatching { r.body?.string() }.getOrNull()
                            val parsed = body?.let { runCatching { parse(it) }.getOrNull() }
                            if (parsed == null) OnlineResult.Failed(offline = false) else OnlineResult.Ok(parsed)
                        }
                        if (cont.isActive) cont.resume(result)
                    }
                }
            })
        }
    }

    companion object {
        const val PHOTON_URL = "https://photon.komoot.io/api/"
        const val NOMINATIM_URL = "https://nominatim.openstreetmap.org/search"
        val PHOTON_LANGUAGES = setOf("en", "de", "fr", "it")
        private val json = Json { ignoreUnknownKeys = true }

        internal fun parsePhoton(body: String): List<OnlinePlace>? {
            val root = json.parseToJsonElement(body) as? JsonObject ?: return null
            val features = root["features"] as? JsonArray ?: return null
            return features.mapNotNull { f ->
                val o = f as? JsonObject ?: return@mapNotNull null
                val coords = o["geometry"]?.jsonObject?.get("coordinates")?.jsonArray ?: return@mapNotNull null
                val lon = coords.getOrNull(0)?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                val lat = coords.getOrNull(1)?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                val p = o["properties"]?.jsonObject ?: return@mapNotNull null
                fun s(k: String) = (p[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                val name = s("name") ?: s("street") ?: return@mapNotNull null
                val sub = listOfNotNull(
                    if (s("street") != null && s("name") != null) s("street") else null,
                    s("city") ?: s("town") ?: s("village") ?: s("district"),
                    s("state"),
                    s("country"),
                ).filter { it != name }.distinct().joinToString(", ")
                OnlinePlace(name, sub, lat, lon, kindOf(s("osm_key"), s("osm_value")), OnlinePlace.Source.PHOTON)
            }
        }

        internal fun parseNominatim(body: String): List<OnlinePlace>? {
            val arr = json.parseToJsonElement(body) as? JsonArray ?: return null
            return arr.mapNotNull { e ->
                val o = e as? JsonObject ?: return@mapNotNull null
                fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
                val lat = s("lat")?.toDoubleOrNull() ?: return@mapNotNull null
                val lon = s("lon")?.toDoubleOrNull() ?: return@mapNotNull null
                val display = s("display_name") ?: return@mapNotNull null
                val name = s("name")?.takeIf { it.isNotBlank() } ?: display.substringBefore(',')
                val sub = display.split(',').map { it.trim() }.drop(1).filter { it != name }.take(3).joinToString(", ")
                OnlinePlace(name, sub, lat, lon, kindOf(s("category"), s("type")), OnlinePlace.Source.NOMINATIM)
            }
        }

        internal fun kindOf(key: String?, value: String?): PlaceKind = when {
            key == "place" -> when (value) {
                "city" -> PlaceKind.CITY
                "town", "suburb" -> PlaceKind.TOWN
                "village", "hamlet", "isolated_dwelling", "locality", "neighbourhood" -> PlaceKind.VILLAGE
                else -> PlaceKind.OTHER
            }
            key == "boundary" && value == "administrative" -> PlaceKind.TOWN
            key == "natural" && value in setOf("peak", "hill", "volcano", "saddle") -> PlaceKind.MOUNTAIN
            (key == "man_made" && value in setOf("mineshaft", "adit", "mine")) || (key == "landuse" && value == "quarry") ||
                (key == "historic" && value in setOf("mine", "mine_shaft", "adit")) -> PlaceKind.MINE
            else -> PlaceKind.OTHER
        }
    }
}

/**
 * What the search sheet asks for: type-ahead (debounced, min length, cached, Photon only) and explicit submit (Photon,
 * Nominatim as the fallback, rate-limited to 1 req/s). One instance per screen; call from a coroutine that is cancelled
 * when the query changes, so a superseded debounce never reaches the network.
 */
class OnlineSearch(
    private val geocoder: OnlineGeocoder,
    private val debounceMs: Long = DEBOUNCE_MS,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    private val cache = object : LinkedHashMap<String, List<OnlinePlace>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<OnlinePlace>>?) = size > CACHE_SIZE
    }
    private var lastNominatimMs = 0L

    /** Null: too short to ask. Cached results are returned without waiting. */
    suspend fun typeAhead(query: String, near: GeoPoint?): OnlineResult? {
        val q = query.trim()
        if (q.length < MIN_CHARS) return null
        synchronized(cache) { cache[cacheKey(q, near)] }?.let { return OnlineResult.Ok(it) }
        sleep(debounceMs)
        return remember(q, near, geocoder.photon(q, near))
    }

    suspend fun submit(query: String, near: GeoPoint?): OnlineResult? {
        val q = query.trim()
        if (q.length < 2) return null
        synchronized(cache) { cache[cacheKey(q, near)] }?.let { return OnlineResult.Ok(it) }
        val first = geocoder.photon(q, near)
        if (first is OnlineResult.Ok) return remember(q, near, first)
        val wait = lastNominatimMs + NOMINATIM_GAP_MS - clock()
        if (wait > 0) sleep(wait)
        lastNominatimMs = clock()
        val second = geocoder.nominatim(q, near)
        return if (second is OnlineResult.Ok) remember(q, near, second) else if ((first as OnlineResult.Failed).offline) first else second
    }

    private fun remember(q: String, near: GeoPoint?, r: OnlineResult): OnlineResult {
        if (r is OnlineResult.Ok) synchronized(cache) { cache[cacheKey(q, near)] = r.places }
        return r
    }

    /** The bias is rounded to ~11 km cells so panning slightly does not defeat the cache. */
    private fun cacheKey(q: String, near: GeoPoint?) =
        Fold.fold(q) + "|" + (near?.let { "%.1f,%.1f".format(java.util.Locale.ROOT, it.lat, it.lon) } ?: "-")

    companion object {
        /** The app's instance: public Photon/Nominatim, the system language for names. */
        fun create(userAgent: String, language: String): OnlineSearch =
            OnlineSearch(OnlineGeocoder(FieldTickHttp.client(), userAgent, language = language))

        const val MIN_CHARS = 3
        const val DEBOUNCE_MS = 450L
        const val CACHE_SIZE = 40
        const val NOMINATIM_GAP_MS = 1_100L
    }
}

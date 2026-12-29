package app.fieldtick.map.geology

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.Call
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.net.UnknownHostException
import java.util.Locale

/** The identify result the UI shows. */
sealed interface GeologyResult {
    /** [fromCache]: answered without the network (offline, or already asked here). */
    data class Found(val unit: GeologyUnit, val fromCache: Boolean) : GeologyResult
    data class NoUnit(val fromCache: Boolean) : GeologyResult

    /** No connection and nothing cached for this place. */
    data object Offline : GeologyResult

    /** The service answered something unusable or an error status. */
    data class Failed(val httpCode: Int?) : GeologyResult
}

/** Source of an answer for a point; [GeologyIdentifier] adds the cache around it. */
fun interface GeologyFetcher {
    /** Returns the response body or throws [IOException] (no connection) / [GeologyHttpException] (error status). */
    suspend fun get(url: String): String
}

class GeologyHttpException(val code: Int) : IOException("HTTP $code")

/** Macrostrat point query URL; the host is the only third party that sees the tapped coordinates. */
object MacrostratApi {
    const val BASE = "https://macrostrat.org/api/v2"

    fun mapQueryUrl(lat: Double, lon: Double, zoom: Int, base: String = BASE): String =
        String.format(Locale.ROOT, "%s/mobile/map_query?lat=%.5f&lng=%.5f&z=%d", base, lat, lon, zoom.coerceIn(0, 16))
}

/**
 * Answers per place on disk: one small JSON file per key, newest-used kept up to [maxEntries]. The key is the tapped
 * coordinate rounded to about 10 m plus a coarse zoom bucket (the source returns a different map scale per zoom). Nothing is
 * prefetched; only places the user tapped are stored, and "clear map caches" style cleanup can delete the directory.
 */
class GeologyAnswerCache(
    private val dir: File,
    private val maxEntries: Int = 300,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class Entry(val savedMs: Long, val unit: GeologyUnit?)

    private fun encode(e: Entry): String = JsonObject(
        buildMap<String, kotlinx.serialization.json.JsonElement> {
            put("savedMs", JsonPrimitive(e.savedMs))
            e.unit?.let { u ->
                put(
                    "unit",
                    JsonObject(
                        buildMap<String, kotlinx.serialization.json.JsonElement> {
                            put("name", JsonPrimitive(u.name))
                            put("lithology", JsonArray(u.lithology.map { JsonPrimitive(it) }))
                            fun opt(k: String, v: Any?) { put(k, when (v) { null -> JsonNull; is Double -> JsonPrimitive(v); else -> JsonPrimitive(v.toString()) }) }
                            opt("topAgeMa", u.topAgeMa); opt("baseAgeMa", u.baseAgeMa)
                            opt("topInterval", u.topInterval); opt("baseInterval", u.baseInterval)
                            opt("description", u.description); opt("sourceCredit", u.sourceCredit)
                            opt("sourceUrl", u.sourceUrl); opt("provider", u.provider)
                        },
                    ),
                )
            }
        },
    ).toString()

    private fun decode(text: String): Entry {
        val o = Json.parseToJsonElement(text).jsonObject
        val saved = o["savedMs"]?.jsonPrimitive?.longOrNull ?: error("no savedMs")
        val u = o["unit"] as? JsonObject ?: return Entry(saved, null)
        fun str(k: String) = (u[k] as? JsonPrimitive)?.contentOrNull
        return Entry(
            saved,
            GeologyUnit(
                name = str("name") ?: error("no name"),
                lithology = (u["lithology"] as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty(),
                topAgeMa = (u["topAgeMa"] as? JsonPrimitive)?.doubleOrNull,
                baseAgeMa = (u["baseAgeMa"] as? JsonPrimitive)?.doubleOrNull,
                topInterval = str("topInterval"), baseInterval = str("baseInterval"),
                description = str("description"), sourceCredit = str("sourceCredit"), sourceUrl = str("sourceUrl"),
                provider = str("provider") ?: GeologyUnit.PROVIDER_MACROSTRAT,
            ),
        )
    }

    data class Hit(val answer: GeologyAnswer, val ageMs: Long)

    @Synchronized
    fun get(lat: Double, lon: Double, zoom: Int): Hit? {
        val file = File(dir, key(lat, lon, zoom) + ".json")
        if (!file.isFile) return null
        return try {
            val e = decode(file.readText())
            file.setLastModified(clock())
            Hit(e.unit?.let { GeologyAnswer.Found(it) } ?: GeologyAnswer.NoUnit, clock() - e.savedMs)
        } catch (_: Exception) {
            file.delete()
            null
        }
    }

    @Synchronized
    fun put(lat: Double, lon: Double, zoom: Int, answer: GeologyAnswer) {
        try {
            dir.mkdirs()
            val unit = (answer as? GeologyAnswer.Found)?.unit
            File(dir, key(lat, lon, zoom) + ".json").writeText(encode(Entry(clock(), unit)))
            trim()
        } catch (_: IOException) {
            // A full disk only loses the cache, never the answer.
        }
    }

    @Synchronized
    fun clear() { dir.listFiles()?.forEach { it.delete() } }

    private fun trim() {
        val files = dir.listFiles { f -> f.extension == "json" } ?: return
        if (files.size <= maxEntries) return
        files.sortedBy { it.lastModified() }.take(files.size - maxEntries).forEach { it.delete() }
    }

    companion object {
        const val FRESH_MS = 30L * 24 * 60 * 60 * 1000

        fun key(lat: Double, lon: Double, zoom: Int): String {
            val bucket = when {
                zoom <= 5 -> 0
                zoom <= 8 -> 1
                zoom <= 11 -> 2
                else -> 3
            }
            return String.format(Locale.ROOT, "%.4f_%.4f_%d", lat, lon, bucket)
        }
    }
}

/** Asks the source only on a cache miss; a stale cached answer beats an error while offline. */
class GeologyIdentifier(
    private val fetcher: GeologyFetcher,
    private val cache: GeologyAnswerCache,
    private val parse: (String) -> GeologyAnswer = MacrostratParser::parse,
    private val url: (Double, Double, Int) -> String = { lat, lon, z -> MacrostratApi.mapQueryUrl(lat, lon, z) },
) {
    suspend fun identify(lat: Double, lon: Double, zoom: Int): GeologyResult {
        val cached = cache.get(lat, lon, zoom)
        if (cached != null && cached.ageMs >= 0L && cached.ageMs <= GeologyAnswerCache.FRESH_MS) return cached.answer.toResult(fromCache = true)
        return try {
            val answer = parse(fetcher.get(url(lat, lon, zoom)))
            cache.put(lat, lon, zoom, answer)
            answer.toResult(fromCache = false)
        } catch (e: GeologyHttpException) {
            cached?.answer?.toResult(fromCache = true) ?: GeologyResult.Failed(e.code)
        } catch (e: GeologyFormatException) {
            cached?.answer?.toResult(fromCache = true) ?: GeologyResult.Failed(null)
        } catch (e: IOException) {
            cached?.answer?.toResult(fromCache = true) ?: if (e is UnknownHostException || e is java.net.ConnectException || e is java.net.SocketTimeoutException) GeologyResult.Offline else GeologyResult.Failed(null)
        }
    }

    private fun GeologyAnswer.toResult(fromCache: Boolean): GeologyResult = when (this) {
        is GeologyAnswer.Found -> GeologyResult.Found(unit, fromCache)
        GeologyAnswer.NoUnit -> GeologyResult.NoUnit(fromCache)
    }
}

/** OkHttp-backed [GeologyFetcher]; the client supplies the unique User-Agent and timeouts. */
class OkHttpGeologyFetcher(private val client: Call.Factory) : GeologyFetcher {
    override suspend fun get(url: String): String = withContext(Dispatchers.IO) {
        client.newCall(Request.Builder().url(url).header("Accept", "application/json").build()).execute().use { r ->
            if (!r.isSuccessful) throw GeologyHttpException(r.code)
            r.body?.string() ?: throw IOException("empty body")
        }
    }
}

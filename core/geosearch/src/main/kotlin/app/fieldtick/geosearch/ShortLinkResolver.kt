package app.fieldtick.geosearch

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import app.fieldtick.net.FieldTickHttp
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Resolves a map short link (maps.app.goo.gl, mapy.cz/s/..., osm.org/go/...) by following its redirects by hand, a few hops at
 * most. Called ONLY after the user confirmed: it contacts Google / Seznam / OpenStreetMap, which learn this phone's IP address
 * and which link was opened. Nothing else goes out: no cookies, no referrer, no identifying headers; the body is never read
 * and the resolved URL is used for its coordinates only (tracking parameters are dropped, never stored or forwarded).
 */
class ShortLinkResolver(
    client: OkHttpClient = FieldTickHttp.base,
    /** Hosts a redirect may lead to; the first hop must be on it too. A test replaces it to talk to a local server. */
    private val hostAllowed: (String) -> Boolean = ::defaultHostAllowed,
    private val maxHops: Int = 5,
) {
    private val http = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .cookieJar(okhttp3.CookieJar.NO_COOKIES)
        .callTimeout(10, TimeUnit.SECONDS)
        .build()

    sealed interface Result {
        data class Ok(val location: ReceivedLocation) : Result
        /** The link resolved but holds no coordinates (e.g. a place search). */
        data class NoCoordinates(val search: String?) : Result
        data class Failed(val offline: Boolean) : Result
    }

    /** Blocking: call off the main thread. */
    fun resolve(shortUrl: String): Result {
        var current = shortUrl
        var offline = false
        repeat(maxHops) {
            val httpUrl = current.toHttpUrlOrNull() ?: return Result.Failed(false)
            if (httpUrl.scheme != "https" || !hostAllowed(httpUrl.host)) return Result.Failed(false)
            val location = try {
                redirectOf(httpUrl.toString())
            } catch (_: IOException) {
                offline = true
                null
            } ?: return Result.Failed(offline)
            val next = absolute(httpUrl, location)
            // consent.google.com/...?continue=<the real link>: the redirect to the cookie wall still names the target.
            val target = consentTarget(next) ?: next
            when (val r = GeoLinks.parseUrl(target)) {
                is GeoLinkResult.Found -> return Result.Ok(r.location)
                is GeoLinkResult.Search -> return Result.NoCoordinates(r.text)
                is GeoLinkResult.ShortLink -> current = r.url
                GeoLinkResult.None -> current = target // an intermediate hop (e.g. a google.com/maps/place page): keep going
            }
        }
        return Result.Failed(false)
    }

    private fun redirectOf(url: String): String? {
        for (method in listOf("HEAD", "GET")) {
            val req = Request.Builder().url(url).method(method, null).header("User-Agent", USER_AGENT).header("Accept", "text/html").build()
            http.newCall(req).execute().use { resp ->
                if (resp.isRedirect) return resp.header("Location")
                // 405 = no HEAD here; anything else that is not a redirect has no new location.
                if (resp.code != 405) return null
            }
        }
        return null
    }

    private fun absolute(base: okhttp3.HttpUrl, location: String): String = base.resolve(location)?.toString() ?: location

    private fun consentTarget(url: String): String? {
        val u = url.toHttpUrlOrNull() ?: return null
        if (!u.host.startsWith("consent.")) return null
        val cont = u.queryParameter("continue") ?: return null
        return runCatching { URLDecoder.decode(cont, "UTF-8") }.getOrDefault(cont)
    }

    companion object {
        private const val USER_AGENT = "Mozilla/5.0 (Android) FieldTick"

        /** Google, Seznam (Mapy) and OpenStreetMap hosts a short link of those services may legitimately redirect through. */
        fun defaultHostAllowed(host: String): Boolean {
            val h = host.lowercase(Locale.ROOT)
            return h == "maps.app.goo.gl" || h == "goo.gl" || h == "app.goo.gl" || h == "g.co" ||
                Regex("^(?:www\\.|maps\\.|consent\\.)?google\\.[a-z]{2,3}(?:\\.[a-z]{2})?$").matches(h) ||
                h == "mapy.cz" || h == "mapy.com" || h.endsWith(".mapy.cz") || h.endsWith(".mapy.com") ||
                h == "osm.org" || h == "openstreetmap.org" || h == "www.openstreetmap.org"
        }
    }
}

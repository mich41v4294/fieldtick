package app.fieldtick.safecast.data

import java.util.Locale

/**
 * Every URL of api.safecast.org the viewer uses (read-only, no API key: reads need none).
 *
 * Sources (read 2026-12, see PLAN.md §17 / README "Data sources"):
 * - routes + query scopes: github.com/Safecast/safecastapi config/routes.rb,
 *   app/controllers/measurements_controller.rb, app/models/measurement.rb;
 * - `per_page` max 1000: config/initializers/kaminari_config.rb;
 * - documented examples: https://api.safecast.org/en-US/home
 *   (`/measurements.json?distance=100&latitude=34.5&longitude=135.5`, `/bgeigie_imports/10757.json`).
 *
 * There is **no bounding-box query**: only latitude + longitude + distance (metres, ST_DWithin on a
 * geography column). Callers ask for the circle around a quantised box and clip back to the box.
 */
object SafecastUrls {
    const val API = "https://api.safecast.org"
    const val HOME = "https://safecast.org"
    const val DATA_PAGE = "https://safecast.org/data/"
    const val CC0 = "https://creativecommons.org/publicdomain/zero/1.0/"

    /** Kaminari's `max_per_page` on api.safecast.org. */
    const val MAX_PER_PAGE = 1000

    /** One import is drawn from at most this many readings (one page; no crawling). */
    const val ROUTE_MAX_POINTS = 1000

    /**
     * Readings within [distanceM] of a centre captured after [capturedAfter] (`yyyy-MM-dd`, UTC),
     * newest first, one page of at most [perPage]. Lat/lon with 5 decimals (≈ 1 m) and whole metres
     * so a quantised box always produces the same URL (cache hit).
     */
    fun measurementsNear(lat: Double, lon: Double, distanceM: Int, capturedAfter: String, perPage: Int): String =
        String.format(
            Locale.ROOT,
            "/measurements.json?latitude=%.5f&longitude=%.5f&distance=%d&captured_after=%s&order=captured_at%%20desc&per_page=%d",
            lat, lon, distanceM.coerceAtLeast(1), capturedAfter, perPage.coerceIn(1, MAX_PER_PAGE),
        )

    /** The readings of one bGeigie import (drive), in capture order, one page. */
    fun importMeasurements(importId: Long, perPage: Int = ROUTE_MAX_POINTS): String =
        "/measurements.json?measurement_import_id=$importId&order=captured_at%20asc&per_page=${perPage.coerceIn(1, MAX_PER_PAGE)}"

    fun measurement(id: Long): String = "/measurements/$id.json"

    /** Import metadata (name, cities, credits, description, counts). */
    fun import(id: Long): String = "/bgeigie_imports/$id.json"

    /** Text search over approved imports (name, cities, credits, description); default page size. */
    fun searchImports(q: String): String = "/bgeigie_imports.json?q=${encode(q.trim())}&status=approved"

    // ---- original pages ("Open on …") ------------------------------------------------------------

    fun measurementPage(id: Long) = "$API/en-US/measurements/$id"
    fun importPage(id: Long) = "$API/en-US/bgeigie_imports/$id"
    fun devicePage(id: Long) = "$API/en-US/devices/$id"

    private fun encode(s: String): String = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}

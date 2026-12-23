package app.fieldtick.zhava.data

import app.fieldtick.community.data.ApiResult
import app.fieldtick.community.data.HttpGetter
import app.fieldtick.community.data.PoliteHttpClient
import app.fieldtick.community.data.RequestGate
import app.fieldtick.community.data.Validators
import app.fieldtick.zhava.ZhavaSourceInfo
import okhttp3.OkHttpClient

/**
 * Read-only HTTP client for the public Žhavá místa API: the shared [PoliteHttpClient] (one
 * [RequestGate]: ≤ 2 in flight, ≤ 1 start/s, back-off on 429/5xx; coalescing; conditional GET;
 * descriptive User-Agent; no credentials) plus their one quirk, `X-Requested-With`.
 */
class ZhavaApi(
    baseUrl: String = ZhavaUrls.SITE,
    userAgent: String,
    client: OkHttpClient? = null,
    gate: RequestGate = ZhavaSourceInfo.INFO.gate.newGate(),
    now: () -> Long = System::currentTimeMillis,
) : HttpGetter {
    private val http = PoliteHttpClient(
        baseUrl = baseUrl,
        userAgent = userAgent,
        client = client,
        gate = gate,
        now = now,
        // Their PHP backend answers JSON for AJAX-style requests; the web map sends this too.
        extraHeaders = mapOf("X-Requested-With" to "XMLHttpRequest"),
    )

    val backoffUntilMs: Long get() = http.backoffUntilMs

    /** GET [pathAndQuery] (starting with "/api/…"). Never throws except for cancellation. */
    override suspend fun get(pathAndQuery: String, validators: Validators): ApiResult = http.get(pathAndQuery, validators)

    companion object {
        const val MAX_WAIT_FOR_BACKOFF_MS = PoliteHttpClient.MAX_WAIT_FOR_BACKOFF_MS

        fun userAgent(appVersion: String) = PoliteHttpClient.userAgent(appVersion)
    }
}

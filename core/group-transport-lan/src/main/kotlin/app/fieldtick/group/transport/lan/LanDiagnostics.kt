package app.fieldtick.group.transport.lan

import app.fieldtick.codec.toHex
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * A bounded log of what the LAN transport did (interfaces used, beacons and probes heard, dial results, permission and NSD
 * errors), for "it does not connect" reports from real phones: Group settings > Developer options shows it with a Copy button,
 * and every line also goes to logcat under [TAG].
 *
 * No names, positions or keys are ever logged; group hints appear only as their first 4 hex digits, which is already less than
 * what the beacon itself puts on the local network.
 */
class LanDiagnostics(private val capacity: Int = 200, private val nowMs: () -> Long = System::currentTimeMillis) {
    private val lines = ArrayDeque<String>()
    /** Last value per key for [throttled] (so a beacon heard every 4 s is logged once a minute, not 900 times an hour). */
    private val lastByKey = HashMap<String, Long>()

    @Synchronized
    fun log(message: String) {
        val line = "${TIME.format(Instant.ofEpochMilli(nowMs()).atZone(ZoneId.systemDefault()))} $message"
        if (lines.size >= capacity) lines.removeFirst()
        lines.addLast(line)
        runCatching { android.util.Log.i(TAG, message) }
    }

    /** Logs [message] at most once per [everyMs] for [key]. */
    @Synchronized
    fun throttled(key: String, everyMs: Long = 60_000, message: () -> String) {
        val now = nowMs()
        val last = lastByKey[key]
        if (last != null && now - last < everyMs) return
        if (lastByKey.size > 512) lastByKey.clear()
        lastByKey[key] = now
        log(message())
    }

    @Synchronized
    fun snapshot(): List<String> = lines.toList()

    companion object {
        const val TAG = "FtGroupLan"
        private val TIME = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)

        /** The first 4 hex digits of a hint: enough to tell two groups apart in a report, nothing more. */
        fun shortHint(bytes: ByteArray): String = bytes.copyOf(minOf(2, bytes.size)).toHex()

        /** "EPERM"-style detail of a socket error: the class and message, which is how a missing local network permission shows. */
        fun describe(e: Throwable): String = "${e.javaClass.simpleName}: ${e.message ?: "-"}"
    }
}

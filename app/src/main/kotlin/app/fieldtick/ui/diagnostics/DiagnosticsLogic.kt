package app.fieldtick.ui.diagnostics

import app.fieldtick.engine.SurveyState
import app.fieldtick.session.Target
import app.fieldtick.settings.LogLevel
import app.fieldtick.settings.LogLine
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale

/** Pure helpers of the Diagnostics screen (log parsing, packet rate, bundle text). */
object DiagnosticsLogic {
    private val TIME = Regex("^(\\d{2}):(\\d{2}):(\\d{2}) (.*)$", RegexOption.DOT_MATCHES_ALL)

    /** Lines starting with these are routine detail (debug level). */
    private val debugPrefixes = listOf("device event", "device alarm registers", "device:", "watch action", "time sync: ok", "locator beep: ok")
    private val errorWords = listOf("error", "exception", "crash", "fatal")
    private val warnWords = listOf(
        "fail", "timeout", "timed out", "lost", "refused", "not delivered", "unavailable", "could not", "cannot", "can't",
        "too short", "not connected", "denied", "dropped", "bluetooth off", "did not answer", "no gps", "no detector data", "no data",
    )

    /**
     * Parses a session log line `"HH:mm:ss message"` (local time of day). The date is today in [zone], or
     * yesterday when that time is still ahead of [nowMs] (lines from before midnight).
     */
    fun parseLine(raw: String, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): LogLine {
        val m = TIME.find(raw)
        val message = m?.groupValues?.get(4) ?: raw
        val wallMs = m?.let {
            try {
                val time = LocalTime.of(it.groupValues[1].toInt(), it.groupValues[2].toInt(), it.groupValues[3].toInt())
                val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
                var t = today.atTime(time).atZone(zone).toInstant().toEpochMilli()
                if (t > nowMs + FUTURE_SLACK_MS) t = today.minusDays(1).atTime(time).atZone(zone).toInstant().toEpochMilli()
                t
            } catch (e: DateTimeException) {
                null
            }
        } ?: nowMs
        return LogLine(wallMs = wallMs, level = levelOf(message), tag = tagOf(message), message = message)
    }

    fun parse(lines: List<String>, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): List<LogLine> =
        lines.map { parseLine(it, nowMs, zone) }

    fun levelOf(message: String): LogLevel {
        val m = message.lowercase(Locale.ROOT)
        return when {
            errorWords.any { m.contains(it) } -> LogLevel.ERROR
            warnWords.any { m.contains(it) } -> LogLevel.WARN
            debugPrefixes.any { m.startsWith(it) } -> LogLevel.DEBUG
            else -> LogLevel.INFO
        }
    }

    fun tagOf(message: String): String {
        val m = message.lowercase(Locale.ROOT)
        return when {
            m.startsWith("connect") || m.startsWith("link") || m.startsWith("bluetooth") || m.startsWith("poll") ||
                m.contains("gatt") || m.contains("companion") -> "ble"
            m.startsWith("device") || m.startsWith("time sync") || m.startsWith("locator") || m.startsWith("dose reset") ||
                m.startsWith("display") -> "device"
            m.startsWith("watch") -> "watch"
            m.startsWith("alarm") -> "alarm"
            m.startsWith("audio") || m.contains("tts") || m.startsWith("speech") -> "audio"
            m.startsWith("location") || m.contains("gps") -> "gps"
            m.startsWith("recording") || m.startsWith("find") || m.startsWith("rock") || m.startsWith("spectrum") ||
                m.startsWith("background") || m.startsWith("hotspot") || m.startsWith("mark find") -> "survey"
            m.startsWith("survey") || m.startsWith("engine") -> "engine"
            else -> "app"
        }
    }

    /** RealTime record count of the running survey (key = record class simple name). */
    fun realTimeCount(s: SurveyState): Int? {
        if (!s.isRunning) return null
        val c = s.device?.recordCounts ?: return null
        return c["RealTime"] ?: c["RealTimeData"]
    }

    /**
     * A readable dump of the survey state for the bug-report ZIP (history and spectrum counts summarised).
     * Personal data is left out or hashed with [r]: no coordinates, altitudes or notes (finds and GPS are
     * summarised), the detector serial, Bluetooth address and watch node ids are salted hashes, and the whole
     * text goes through [DebugRedactor.text] as a safety net.
     */
    fun stateDump(s: SurveyState, r: DebugRedactor): String = r.text(
        buildString {
            appendLine("phase=${s.phase} target=${target(s.target, r)}")
            appendLine("link=${s.link.copy(lastError = s.link.lastError?.let(r::text))}")
            appendLine("device=${s.device?.let { it.copy(serial = r.serial(it.serial), storageKey = r.hash(it.storageKey)) }}")
            appendLine("reading=${s.reading}")
            appendLine("background=${s.background}")
            appendLine("alarms=${s.alarms.copy(active = s.alarms.active.map { item -> item.copy(text = r.text(item.text)) })}")
            appendLine("sessionDoseMicroSv=${s.sessionDoseMicroSv}")
            appendLine("recording=${s.recording}")
            appendLine("rock=${s.rock.copy(result = null, protocol = null, assessment = null, hint = null, error = s.rock.error?.let(r::text))}")
            appendLine("spectrum=${s.spectrum.copy(latest = null, error = s.spectrum.error?.let(r::text))} channels=${s.spectrum.latest?.counts?.size}")
            val last = s.finds.last
            appendLine(
                "finds=count=${s.finds.count}" + (
                    last?.let {
                        ", last(id=${it.id}, wallMs=${it.wallMs}, peakDoseRateMicroSvH=${it.peakDoseRateMicroSvH}, peakCps=${it.peakCps}, " +
                            "ratio=${it.ratio}, hasLocation=${it.lat != null && it.lon != null}, noteChars=${it.note.length})"
                    } ?: ""
                    ),
            )
            appendLine("audio=${s.audio.copy(outputRoute = if (s.audio.outputRoute == "NONE") "NONE" else r.hash(s.audio.outputRoute))}")
            appendLine("watch=${s.watch.copy(nodes = s.watch.nodes.map(r::hash), lastError = s.watch.lastError?.let(r::text))}")
            val g = s.gps
            val fixAge = g.lastFix?.let { s.reading?.elapsedMs?.minus(it.elapsedMs) }
            appendLine(
                "gps=status=${g.status}, accuracyM=${g.accuracyM}, satellitesUsed=${g.satellitesUsed}, hasFix=${g.lastFix != null}, " +
                    "fixAccuracyM=${g.lastFix?.accuracyM}, fixAgeVsReadingMs=$fixAge, backgroundCapable=${g.backgroundCapable}",
            )
            appendLine("history=${s.history.size} points" + (s.history.lastOrNull()?.let { ", last=$it" } ?: ""))
            appendLine("log=${s.log.size} lines")
        },
    )

    /** The connection target without its Bluetooth name/address (hashed). */
    fun target(t: Target?, r: DebugRedactor): String = when (t) {
        null -> "null"
        is Target.Ble -> "Ble(address=MAC${r.hash(t.address)}, name=${r.hash(t.name)})"
        is Target.Usb -> "Usb(id=${r.hash(t.deviceId)}, vidPid=${"%04X:%04X".format(t.vendorId, t.productId)}, driver=${t.driverId})"
        is Target.Spp -> "Spp(address=MAC${r.hash(t.address)}, name=${r.hash(t.name)})"
        is Target.Lan -> "Lan(host=HOST${r.hash(t.host)}, port=${t.port}, name=${r.hash(t.name)})"
        is Target.Audio -> "Audio(key=${r.hash(t.inputKey)}, name=${r.hash(t.inputName)})"
        Target.Simulator -> "Simulator"
        is Target.DriverSimulator -> "Simulator(${t.driverId})"
    }

    private const val FUTURE_SLACK_MS = 60_000L
}

/**
 * Packets (RealTime records) per second over a sliding window. Counts restart with every survey: a smaller
 * count than before starts a new window.
 */
class PacketRateMeter(private val windowMs: Long = 10_000) {
    private val samples = ArrayDeque<Pair<Long, Int>>()

    /** @param nowMs monotonic time; @param count cumulative count, null = no survey (resets). @return rate, null until ≥ 1 s of data. */
    @Synchronized
    fun update(nowMs: Long, count: Int?): Double? {
        if (count == null) {
            samples.clear()
            return null
        }
        if (samples.isNotEmpty() && (count < samples.last().second || nowMs < samples.last().first)) samples.clear()
        samples.addLast(nowMs to count)
        while (samples.size > 2 && nowMs - samples[1].first >= windowMs) samples.removeFirst()
        val (t0, c0) = samples.first()
        val dt = nowMs - t0
        if (dt < MIN_SPAN_MS) return null
        return (count - c0) * 1000.0 / dt
    }

    private companion object {
        const val MIN_SPAN_MS = 1_000L
    }
}

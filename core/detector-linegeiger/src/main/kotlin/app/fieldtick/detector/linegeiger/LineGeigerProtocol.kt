package app.fieldtick.detector.linegeiger

import app.fieldtick.detector.CustomDetectorConfig
import app.fieldtick.detector.DetectorSensorKind
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException

/** Built-in text-line protocol presets for [LineGeigerDriver]. */
@Serializable
enum class LineGeigerPreset(
    val id: String,
    val displayName: String,
    val sampleLine: String,
    val defaultBaudRate: Int,
    val defaultIntervalMs: Long,
    val defaultPollCommand: String? = null,
    val providesDoseRate: Boolean = false,
    /** Sensor physics of the hardware the preset targets (the Pocket Geiger is a PIN photodiode, not a tube). */
    val sensorKind: DetectorSensorKind = DetectorSensorKind.GEIGER,
) {
    MIGHTY_OHM(
        id = "mightyohm",
        displayName = "MightyOhm",
        sampleLine = "CPS, 2, CPM, 15, uSv/hr, 0.08, SLOW",
        defaultBaudRate = 9_600,
        defaultIntervalMs = 1_000L,
        providesDoseRate = true,
    ),
    CURIE_BT(
        id = "curiebt",
        displayName = "CurieBT / ESP32 / Rad Pro bridge",
        sampleLine = "CPS=1.5 VBAT=4120mV RATE=0.085 DEVICE=FS2011",
        defaultBaudRate = 115_200,
        defaultIntervalMs = 1_000L,
        providesDoseRate = true,
    ),
    BARE_CPM(
        id = "bare_cpm",
        displayName = "Bare CPM / GK-B5",
        sampleLine = "18",
        defaultBaudRate = 9_600,
        defaultIntervalMs = 1_000L,
        providesDoseRate = false,
    ),
    BGEIGIE(
        id = "bgeigie",
        displayName = "Safecast bGeigie (\$BNRDD)",
        sampleLine = "\$BNRDD,2108,2013-12-06T13:03:58Z,22,2,115,A,3145.7607,N,03510.1975,E,734.90,V,3,908*64",
        defaultBaudRate = 57_600,
        defaultIntervalMs = 5_000L,
        providesDoseRate = false,
    ),
    POCKET_GEIGER(
        id = "pocket_geiger",
        displayName = "Pocket Geiger (>hits,noise)",
        sampleLine = ">3,0",
        defaultBaudRate = 38_400,
        defaultIntervalMs = 1_000L,
        defaultPollCommand = "S\\n",
        providesDoseRate = false,
        sensorKind = DetectorSensorKind.SEMICONDUCTOR,
    ),
    CUSTOM(
        id = "custom",
        displayName = "Custom regex",
        sampleLine = "CPS=2.4 CPM=144 uSv=0.82 VBAT=3.91",
        defaultBaudRate = 9_600,
        defaultIntervalMs = 1_000L,
        providesDoseRate = false,
        sensorKind = DetectorSensorKind.UNKNOWN,
    );

    companion object {
        fun byId(id: String): LineGeigerPreset? = entries.firstOrNull { it.id.equals(id, ignoreCase = true) }
    }
}

/**
 * Standard Geiger-Müller tube Cs-137 conversion factors (CPM per µSv/h).
 * Values align with `:core:audiopulse` (`TubePresets`), `:core:detector-multigeiger`,
 * `:feature:safecast` (`SafecastUnits`), and Gissio/radpro `docs/reference-manual.md`.
 */
@Serializable
enum class GeigerTube(
    val id: String,
    val label: String,
    val cpmPerMicroSvH: Double,
    val deadTimeUs: Double = 0.0,
    val source: String,
) {
    SBM_20(
        id = "sbm20",
        label = "SBM-20 / STS-5",
        cpmPerMicroSvH = 175.43,
        deadTimeUs = 190.0,
        source = "0.0057 µSv/h per CPM (MightyOhm kit firmware, DIY Geiger table); dead time >= 190 µs",
    ),
    SBM_19(
        id = "sbm19",
        label = "SBM-19 / STS-6",
        cpmPerMicroSvH = 589.13,
        source = "MultiGeiger firmware datasheet table: 9.81888 cps per µSv/h",
    ),
    SI_3BG(
        id = "si3bg",
        label = "SI-3BG",
        cpmPerMicroSvH = 3.267,
        source = "Rad Pro reference manual default sensitivity: 3.267 CPM per µSv/h",
    ),
    SI_22G(
        id = "si22g",
        label = "SI-22G",
        cpmPerMicroSvH = 736.75,
        source = "MultiGeiger firmware datasheet table: 12.2792 cps per µSv/h",
    ),
    LND_712(
        id = "lnd712",
        label = "LND-712",
        cpmPerMicroSvH = 100.0,
        source = "Safecast LND 712 end-window tube table: 100 CPM per µSv/h",
    ),
    LND_7317(
        id = "lnd7317",
        label = "LND-7317",
        cpmPerMicroSvH = 334.0,
        deadTimeUs = 40.0,
        source = "Safecast bGeigie Nano default: 334 CPM per µSv/h; dead time >= 40 µs",
    ),
    J305(
        id = "j305",
        label = "J305",
        cpmPerMicroSvH = 153.8,
        source = "0.0065 µSv/h per CPM (DIY Geiger table)",
    ),
    M4011(
        id = "m4011",
        label = "M4011",
        cpmPerMicroSvH = 151.0,
        source = "Hobby reference average: 151 CPM per µSv/h",
    ),
    CUSTOM(
        id = "custom",
        label = "Custom",
        cpmPerMicroSvH = 175.43,
        source = "User-entered CPM per µSv/h",
    );

    companion object {
        fun byId(id: String): GeigerTube? = entries.firstOrNull { it.id.equals(id, ignoreCase = true) }
    }
}

/**
 * One problem found by [LineGeigerConfig.issues]. The UI maps [code] to a localised string and
 * formats [limit] (the bound that was violated, where there is one) or [detail] (regex only: the
 * validator's English text, which the UI may show verbatim or replace with a generic message).
 */
data class LineGeigerConfigIssue(val code: Code, val limit: Long? = null, val detail: String? = null) {
    enum class Code {
        TUBE_FACTOR_INVALID,
        BAUD_TOO_LOW,
        BAUD_TOO_HIGH,
        INTERVAL_TOO_SHORT,
        INTERVAL_TOO_LONG,
        INIT_COMMAND_TOO_LONG,
        POLL_COMMAND_TOO_LONG,
        INIT_COMMAND_CHARSET,
        POLL_COMMAND_CHARSET,
        POLL_INTERVAL_TOO_SHORT,
        REGEX_INVALID,
    }

    /** English text (logs, exceptions, tests); user-facing strings come from the UI's resources. */
    fun englishMessage(): String = when (code) {
        Code.TUBE_FACTOR_INVALID -> "Tube factor must be a positive finite number"
        Code.BAUD_TOO_LOW -> "Baud rate must be > 0"
        Code.BAUD_TOO_HIGH -> "Baud rate must be <= $limit"
        Code.INTERVAL_TOO_SHORT -> "Reading interval must be >= $limit ms"
        Code.INTERVAL_TOO_LONG -> "Reading interval must be <= $limit ms"
        Code.INIT_COMMAND_TOO_LONG -> "Init command must be at most $limit characters"
        Code.POLL_COMMAND_TOO_LONG -> "Poll command must be at most $limit characters"
        Code.INIT_COMMAND_CHARSET -> "Init command may only contain printable ASCII characters"
        Code.POLL_COMMAND_CHARSET -> "Poll command may only contain printable ASCII characters"
        Code.POLL_INTERVAL_TOO_SHORT -> "Poll interval must be >= $limit ms"
        Code.REGEX_INVALID -> detail ?: "Invalid regex"
    }
}

/**
 * Serializable configuration for [LineGeigerDriver]. Stored verbatim inside
 * [CustomDetectorConfig.configJson] using the `fieldtick.detector-config` v1 envelope.
 */
@Serializable
data class LineGeigerConfig(
    val preset: LineGeigerPreset = LineGeigerPreset.MIGHTY_OHM,
    val customRegex: String = DEFAULT_CUSTOM_REGEX,
    val tube: GeigerTube = GeigerTube.SBM_20,
    val customCpmPerMicroSvH: Double = GeigerTube.SBM_20.cpmPerMicroSvH,
    val baudRate: Int = preset.defaultBaudRate,
    val nominalIntervalMs: Long = preset.defaultIntervalMs,
    /** Optional string sent once after connect (supports `\r`, `\n`, `\t`, `\\` escapes). */
    val initCommand: String? = null,
    /** Optional string sent periodically while streaming (supports `\r`, `\n`, `\t`, `\\` escapes). */
    val pollCommand: String? = preset.defaultPollCommand,
    val pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
) {
    /** Effective CPM per µSv/h conversion factor (always positive and finite when valid). */
    val effectiveCpmPerMicroSvH: Double
        get() = if (tube == GeigerTube.CUSTOM) customCpmPerMicroSvH else tube.cpmPerMicroSvH

    /** Effective CPS per µSv/h sensitivity for [app.fieldtick.detector.DetectorProfile]. */
    val effectiveCpsPerMicroSvH: Double
        get() = effectiveCpmPerMicroSvH / 60.0

    /** True when the configured preset or custom regex provides a direct dose-rate field (`usvh`). */
    val providesDoseRate: Boolean
        get() = when (preset) {
            LineGeigerPreset.CUSTOM -> {
                val compiled = RegexValidator.validate(customRegex)
                compiled is RegexValidation.Valid && "usvh" in compiled.groups
            }
            else -> preset.providesDoseRate
        }

    /**
     * Validates this config as stable codes for the UI to map to localised strings (empty = valid).
     * [validate] is the English rendering of the same list, for logs and exceptions.
     */
    fun issues(): List<LineGeigerConfigIssue> = buildList {
        if (!effectiveCpmPerMicroSvH.isFinite() || effectiveCpmPerMicroSvH <= 0.0) {
            add(LineGeigerConfigIssue(LineGeigerConfigIssue.Code.TUBE_FACTOR_INVALID))
        }
        if (baudRate <= 0) add(LineGeigerConfigIssue(LineGeigerConfigIssue.Code.BAUD_TOO_LOW))
        if (baudRate > MAX_BAUD_RATE) add(LineGeigerConfigIssue(LineGeigerConfigIssue.Code.BAUD_TOO_HIGH, MAX_BAUD_RATE.toLong()))
        if (nominalIntervalMs < 100L) add(LineGeigerConfigIssue(LineGeigerConfigIssue.Code.INTERVAL_TOO_SHORT, 100L))
        if (nominalIntervalMs > MAX_INTERVAL_MS) add(LineGeigerConfigIssue(LineGeigerConfigIssue.Code.INTERVAL_TOO_LONG, MAX_INTERVAL_MS))
        // The commands are written to the device verbatim (also from imported share files): keep them short plain text.
        for ((isInit, cmd) in listOf(true to initCommand, false to pollCommand)) {
            if (cmd == null) continue
            val decoded = decodeEscapes(cmd)
            if (decoded.length > MAX_COMMAND_LENGTH) {
                add(LineGeigerConfigIssue(
                    if (isInit) LineGeigerConfigIssue.Code.INIT_COMMAND_TOO_LONG else LineGeigerConfigIssue.Code.POLL_COMMAND_TOO_LONG,
                    MAX_COMMAND_LENGTH.toLong(),
                ))
            }
            if (decoded.any { it != '\r' && it != '\n' && it != '\t' && (it < ' ' || it > '~') }) {
                add(LineGeigerConfigIssue(
                    if (isInit) LineGeigerConfigIssue.Code.INIT_COMMAND_CHARSET else LineGeigerConfigIssue.Code.POLL_COMMAND_CHARSET,
                ))
            }
        }
        if (!pollCommand.isNullOrBlank() && pollIntervalMs < MIN_POLL_INTERVAL_MS) {
            add(LineGeigerConfigIssue(LineGeigerConfigIssue.Code.POLL_INTERVAL_TOO_SHORT, MIN_POLL_INTERVAL_MS))
        }
        if (preset == LineGeigerPreset.CUSTOM) {
            when (val r = RegexValidator.validate(customRegex)) {
                is RegexValidation.Invalid -> add(LineGeigerConfigIssue(LineGeigerConfigIssue.Code.REGEX_INVALID, detail = r.error))
                is RegexValidation.Valid -> Unit
            }
        }
    }

    /** Validates this config and returns a list of English issues (empty = valid); see [issues] for UI codes. */
    fun validate(): List<String> = issues().map { it.englishMessage() }

    fun encodeConfigJson(): String = json.encodeToString(serializer(), this)

    fun toCustomDetectorConfig(
        id: String,
        displayName: String,
        createdAt: Long = 0L,
    ): CustomDetectorConfig = CustomDetectorConfig(
        id = id,
        driverId = LineGeigerDriver.ID,
        displayName = displayName,
        configJson = encodeConfigJson(),
        createdAt = createdAt,
    )

    /** Encodes as a single shareable `fieldtick.detector-config` v1 JSON envelope. */
    fun toShareJson(
        id: String,
        displayName: String,
        createdAt: Long = 0L,
        pretty: Boolean = true,
    ): String = CustomDetectorConfig.encode(toCustomDetectorConfig(id, displayName, createdAt), pretty = pretty)

    companion object {
        const val DEFAULT_CUSTOM_REGEX =
            """CPS=(?<cps>\d+(?:\.\d+)?)\s+CPM=(?<cpm>\d+(?:\.\d+)?)(?:\s+uSv=(?<usvh>\d+(?:\.\d+)?))?(?:\s+VBAT=(?<vbat>\d+(?:\.\d+)?))?"""
        const val DEFAULT_POLL_INTERVAL_MS = 1_000L
        const val MIN_POLL_INTERVAL_MS = 200L
        const val MAX_BAUD_RATE = 4_000_000
        const val MAX_INTERVAL_MS = 3_600_000L
        const val MAX_COMMAND_LENGTH = 64

        val DEFAULT = LineGeigerConfig()

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        fun decodeConfigJson(raw: String): LineGeigerConfig =
            json.decodeFromString(serializer(), raw)

        fun fromCustomDetectorConfig(custom: CustomDetectorConfig): LineGeigerConfig {
            require(custom.driverId == LineGeigerDriver.ID) {
                "Expected driverId '${LineGeigerDriver.ID}', got '${custom.driverId}'"
            }
            return decodeConfigJson(custom.configJson)
        }

        /** Decodes a portable `fieldtick.detector-config` v1 JSON envelope into `(CustomDetectorConfig, LineGeigerConfig)`. */
        fun fromShareJson(text: String, id: String): Pair<CustomDetectorConfig, LineGeigerConfig> {
            val custom = CustomDetectorConfig.decode(text, id)
            return custom to fromCustomDetectorConfig(custom)
        }

        /** Decodes `\r`, `\n`, `\t`, and `\\` escape sequences in user init/poll strings. */
        fun decodeEscapes(raw: String): String = buildString(raw.length) {
            var i = 0
            while (i < raw.length) {
                val c = raw[i]
                if (c == '\\' && i + 1 < raw.length) {
                    when (raw[i + 1]) {
                        'r' -> append('\r')
                        'n' -> append('\n')
                        't' -> append('\t')
                        '\\' -> append('\\')
                        else -> append(c).append(raw[i + 1])
                    }
                    i += 2
                } else {
                    append(c)
                    i++
                }
            }
        }
    }
}

/** Parsed measurement extracted from a single text line. */
data class LineReading(
    val cps: Double? = null,
    val cpm: Double? = null,
    val doseRateMicroSvH: Double? = null,
    /** Battery voltage in volts when reported (e.g. `4120mV` -> `4.12`, `3.91` -> `3.91`). */
    val batteryVolts: Double? = null,
    val backgroundMicroSvH: Double? = null,
    val deviceLabel: String? = null,
    val counts: Long? = null,
    val intervalMs: Long? = null,
    val rawLine: String,
) {
    /** Effective count rate in CPS (prefers explicit [cps], falls back to [cpm] / 60). */
    val effectiveCps: Double?
        get() = cps ?: cpm?.div(60.0)

    /** Effective dose rate in µSv/h: explicit [doseRateMicroSvH] or estimated from count rate and [cpmPerMicroSvH]. */
    fun effectiveDoseRate(cpmPerMicroSvH: Double): Pair<Double, Boolean>? {
        doseRateMicroSvH?.let { return it to false }
        val rateCps = effectiveCps ?: return null
        if (!cpmPerMicroSvH.isFinite() || cpmPerMicroSvH <= 0.0) return null
        return (rateCps * 60.0 / cpmPerMicroSvH) to true
    }
}

sealed interface ParsedLine {
    data class Reading(val value: LineReading) : ParsedLine
    data class Ignored(val reason: String) : ParsedLine
    data class Invalid(val reason: String) : ParsedLine
}

/** Result of validating a user-entered custom regex. */
sealed interface RegexValidation {
    data class Valid(
        val pattern: Pattern,
        val groups: Set<String>,
    ) : RegexValidation

    data class Invalid(val error: String) : RegexValidation
}

/**
 * Validates and compiles custom regexes with named groups (`cps`, `cpm`, `usvh`, `vbat`),
 * rejecting syntax errors and catastrophic-backtracking (ReDoS) constructs before matching.
 */
object RegexValidator {
    const val MAX_PATTERN_LENGTH = 256
    const val MAX_LINE_LENGTH = 1_024
    const val MAX_MATCH_STEPS = 50_000
    const val MAX_MATCH_NANOS = 10_000_000L // 10 ms
    const val MAX_QUANTIFIERS = 24
    const val MAX_GROUP_DEPTH = 8

    val SUPPORTED_GROUPS: Set<String> = setOf("cps", "cpm", "usvh", "vbat")
    val RATE_GROUPS: Set<String> = setOf("cps", "cpm", "usvh")

    private val NAMED_GROUP_DECL = Regex("""\(\?<([A-Za-z][A-Za-z0-9]*)>""")

    fun validate(rawPattern: String): RegexValidation {
        if (rawPattern.isBlank()) {
            return RegexValidation.Invalid("Regex pattern must not be blank")
        }
        if (rawPattern.length > MAX_PATTERN_LENGTH) {
            return RegexValidation.Invalid("Regex pattern is too long (max $MAX_PATTERN_LENGTH characters)")
        }
        detectBacktrackingRisk(rawPattern)?.let { return RegexValidation.Invalid(it) }

        val pattern = try {
            Pattern.compile(rawPattern)
        } catch (e: PatternSyntaxException) {
            val desc = e.description ?: e.message ?: "invalid syntax"
            return RegexValidation.Invalid("Invalid regex: $desc")
        }

        val groups = extractNamedGroups(rawPattern)
        if (groups.none { it in RATE_GROUPS }) {
            return RegexValidation.Invalid(
                "Regex must include at least one named group: (?<cps>...), (?<cpm>...), or (?<usvh>...)",
            )
        }
        return RegexValidation.Valid(pattern, groups)
    }

    /** Extracts named capturing group names declared outside character classes and escapes. */
    internal fun extractNamedGroups(pattern: String): Set<String> {
        val cleaned = stripEscapesAndCharClasses(pattern)
        return NAMED_GROUP_DECL.findAll(cleaned).mapTo(LinkedHashSet()) { it.groupValues[1] }
    }

    /**
     * Static ReDoS guard rejecting nested quantifiers, backreferences, repeated alternation with
     * quantifiers, excessive nesting, and excessive quantifier counts.
     */
    internal fun detectBacktrackingRisk(pattern: String): String? {
        data class GroupFrame(
            var hasQuantifier: Boolean = false,
            var hasAlternation: Boolean = false,
            var hasWildcardQuantifier: Boolean = false,
        )

        val stack = ArrayDeque<GroupFrame>()
        stack.addLast(GroupFrame())
        var inCharClass = false
        var totalQuantifiers = 0
        var i = 0

        fun readQuantifierAt(idx: Int): Pair<Int, Boolean>? {
            if (idx >= pattern.length) return null
            val ch = pattern[idx]
            return when (ch) {
                '+' -> {
                    val next = if (idx + 1 < pattern.length && (pattern[idx + 1] == '?' || pattern[idx + 1] == '+')) 2 else 1
                    next to true
                }
                '*' -> {
                    val next = if (idx + 1 < pattern.length && (pattern[idx + 1] == '?' || pattern[idx + 1] == '+')) 2 else 1
                    next to true
                }
                '{' -> {
                    val end = pattern.indexOf('}', idx + 1)
                    if (end < 0) return null
                    val body = pattern.substring(idx + 1, end)
                    val m = Regex("""^(\d+)(?:,(\d*))?$""").matchEntire(body) ?: return null
                    val min = m.groupValues[1].toIntOrNull() ?: return null
                    val maxPart = m.groupValues[2]
                    val repeatsMoreThanOnce = !body.contains(',') && min > 1 ||
                        body.contains(',') && (maxPart.isEmpty() || (maxPart.toIntOrNull() ?: 0) > 1)
                    val suffix = if (end + 1 < pattern.length && (pattern[end + 1] == '?' || pattern[end + 1] == '+')) 1 else 0
                    (end - idx + 1 + suffix) to repeatsMoreThanOnce
                }
                else -> null
            }
        }

        while (i < pattern.length) {
            val ch = pattern[i]
            if (ch == '\\') {
                if (i + 1 < pattern.length) {
                    val next = pattern[i + 1]
                    if (!inCharClass && (next in '1'..'9' || next == 'k')) {
                        return "Unsafe regex: backreferences are not allowed"
                    }
                    i += 2
                    continue
                }
                i++
                continue
            }
            if (inCharClass) {
                if (ch == ']') inCharClass = false
                i++
                continue
            }
            when (ch) {
                '[' -> {
                    inCharClass = true
                    i++
                }
                '(' -> {
                    if (stack.size > MAX_GROUP_DEPTH) {
                        return "Unsafe regex: nesting depth exceeds $MAX_GROUP_DEPTH"
                    }
                    stack.addLast(GroupFrame())
                    i++
                }
                ')' -> {
                    if (stack.size > 1) {
                        val closed = stack.removeLast()
                        val quant = readQuantifierAt(i + 1)
                        if (quant != null && quant.second) {
                            totalQuantifiers++
                            if (totalQuantifiers > MAX_QUANTIFIERS) {
                                return "Unsafe regex: too many quantifiers (max $MAX_QUANTIFIERS)"
                            }
                            if (closed.hasQuantifier) {
                                return "Unsafe regex: nested quantifiers can cause catastrophic backtracking"
                            }
                            if (closed.hasAlternation) {
                                return "Unsafe regex: repeated alternation can cause catastrophic backtracking"
                            }
                            val parent = stack.last()
                            parent.hasQuantifier = true
                            i += 1 + quant.first
                            continue
                        }
                        if (closed.hasQuantifier) stack.last().hasQuantifier = true
                        if (closed.hasWildcardQuantifier) stack.last().hasWildcardQuantifier = true
                    }
                    i++
                }
                '|' -> {
                    stack.last().hasAlternation = true
                    i++
                }
                '.' -> {
                    val quant = readQuantifierAt(i + 1)
                    if (quant != null && quant.second) {
                        stack.last().hasWildcardQuantifier = true
                    }
                    i++
                }
                '+', '*', '{' -> {
                    val quant = readQuantifierAt(i)
                    if (quant != null) {
                        if (quant.second) {
                            totalQuantifiers++
                            if (totalQuantifiers > MAX_QUANTIFIERS) {
                                return "Unsafe regex: too many quantifiers (max $MAX_QUANTIFIERS)"
                            }
                            stack.last().hasQuantifier = true
                        }
                        i += quant.first
                        continue
                    }
                    i++
                }
                else -> i++
            }
        }
        return null
    }

    private fun stripEscapesAndCharClasses(pattern: String): String = buildString(pattern.length) {
        var inClass = false
        var i = 0
        while (i < pattern.length) {
            val c = pattern[i]
            if (c == '\\') {
                i += 2
                continue
            }
            if (inClass) {
                if (c == ']') inClass = false
                i++
                continue
            }
            if (c == '[') {
                inClass = true
                i++
                continue
            }
            append(c)
            i++
        }
    }

    private class RegexTimeoutException(message: String) : RuntimeException(message)

    /** Bounds regex engine steps and elapsed time so even adversarial inputs fail fast. */
    private class BudgetedCharSequence(
        private val delegate: CharSequence,
        private val maxSteps: Int,
        private val deadlineNanos: Long,
    ) : CharSequence {
        private var steps = 0

        override val length: Int get() = delegate.length

        override fun get(index: Int): Char {
            if (++steps > maxSteps) throw RegexTimeoutException("Regex step budget exceeded")
            if (steps and 0x3FF == 0 && System.nanoTime() > deadlineNanos) {
                throw RegexTimeoutException("Regex execution timed out")
            }
            return delegate[index]
        }

        override fun subSequence(startIndex: Int, endIndex: Int): CharSequence =
            BudgetedCharSequence(delegate.subSequence(startIndex, endIndex), maxSteps - steps, deadlineNanos)

        override fun toString(): String = delegate.toString()
    }

    /** Executes [pattern] safely against [input] with length, step, and time bounds. */
    fun matchSafely(
        pattern: Pattern,
        groups: Set<String>,
        input: String,
    ): SafeMatchResult {
        if (input.length > MAX_LINE_LENGTH) {
            return SafeMatchResult.Error("Line too long (max $MAX_LINE_LENGTH characters)")
        }
        return try {
            val bounded = BudgetedCharSequence(input, MAX_MATCH_STEPS, System.nanoTime() + MAX_MATCH_NANOS)
            val matcher = pattern.matcher(bounded)
            if (!matcher.find()) {
                SafeMatchResult.NoMatch
            } else {
                val values = LinkedHashMap<String, String>()
                for (name in groups) {
                    val v = runCatching { matcher.group(name) }.getOrNull()
                    if (v != null) values[name] = v
                }
                SafeMatchResult.Matched(values)
            }
        } catch (e: RegexTimeoutException) {
            SafeMatchResult.Error("Regex timed out on input line (backtracking limit)")
        }
    }

    sealed interface SafeMatchResult {
        data class Matched(val groups: Map<String, String>) : SafeMatchResult
        data object NoMatch : SafeMatchResult
        data class Error(val reason: String) : SafeMatchResult
    }
}

/** Pure parser for all [LineGeigerPreset] formats and validated custom regexes. */
class LineGeigerParser(val config: LineGeigerConfig) {

    private val customValidation: RegexValidation? =
        if (config.preset == LineGeigerPreset.CUSTOM) RegexValidator.validate(config.customRegex) else null

    /** Non-null if a custom regex failed validation. */
    val regexError: String?
        get() = (customValidation as? RegexValidation.Invalid)?.error

    fun parse(rawLine: String): ParsedLine {
        val line = rawLine.trim()
        if (line.isEmpty()) return ParsedLine.Ignored("empty line")
        if (line.length > RegexValidator.MAX_LINE_LENGTH) {
            return ParsedLine.Invalid("line longer than ${RegexValidator.MAX_LINE_LENGTH} characters")
        }
        return when (config.preset) {
            LineGeigerPreset.MIGHTY_OHM -> parseMightyOhm(line)
            LineGeigerPreset.CURIE_BT -> parseCurieBt(line)
            LineGeigerPreset.BARE_CPM -> parseBareCpm(line)
            LineGeigerPreset.BGEIGIE -> parseBGeigie(line)
            LineGeigerPreset.POCKET_GEIGER -> parsePocketGeiger(line)
            LineGeigerPreset.CUSTOM -> parseCustom(line)
        }
    }

    private fun parseMightyOhm(line: String): ParsedLine {
        val m = MIGHTY_OHM_REGEX.matchEntire(line)
            ?: return ParsedLine.Invalid("does not match MightyOhm format (CPS, n, CPM, n, uSv/hr, x)")
        val cps = parseFiniteNonNegative(m.groupValues[1]) ?: return ParsedLine.Invalid("invalid CPS value")
        val cpm = parseFiniteNonNegative(m.groupValues[2]) ?: return ParsedLine.Invalid("invalid CPM value")
        val usvh = parseFiniteNonNegative(m.groupValues[3]) ?: return ParsedLine.Invalid("invalid uSv/hr value")
        return ParsedLine.Reading(
            LineReading(
                cps = cps,
                cpm = cpm,
                doseRateMicroSvH = usvh,
                rawLine = line,
            ),
        )
    }

    private fun parseCurieBt(line: String): ParsedLine {
        val pairs = KEY_VALUE_REGEX.findAll(line).associate {
            it.groupValues[1].uppercase() to it.groupValues[2]
        }
        if (pairs.isEmpty()) return ParsedLine.Invalid("no key=value fields found")
        val cps = pairs["CPS"]?.let(::parseFiniteNonNegative)
        val cpm = pairs["CPM"]?.let(::parseFiniteNonNegative)
        val rate = pairs["RATE"]?.let(::parseFiniteNonNegative)
        if (cps == null && cpm == null && rate == null) {
            return ParsedLine.Invalid("missing CPS, CPM, or RATE key")
        }
        val vbat = pairs["VBAT"]?.let(::parseVoltageVolts)
        val bg = pairs["BG"]?.let(::parseFiniteNonNegative)
        val device = pairs["DEVICE"]?.takeIf { it.isNotBlank() }
        return ParsedLine.Reading(
            LineReading(
                cps = cps,
                cpm = cpm,
                doseRateMicroSvH = rate,
                batteryVolts = vbat,
                backgroundMicroSvH = bg,
                deviceLabel = device,
                rawLine = line,
            ),
        )
    }

    private fun parseBareCpm(line: String): ParsedLine {
        val m = BARE_CPM_REGEX.matchEntire(line)
            ?: return ParsedLine.Invalid("expected numeric CPM value")
        val cpm = parseFiniteNonNegative(m.groupValues[1])
            ?: return ParsedLine.Invalid("invalid CPM value")
        return ParsedLine.Reading(LineReading(cpm = cpm, rawLine = line))
    }

    private fun parseBGeigie(line: String): ParsedLine {
        if (!line.startsWith("$")) return ParsedLine.Invalid("missing leading '\$'")
        val star = line.lastIndexOf('*')
        if (star < 0 || star + 3 != line.length) return ParsedLine.Invalid("missing *checksum")
        val body = line.substring(1, star)
        val expectedCk = line.substring(star + 1).toIntOrNull(16)
            ?: return ParsedLine.Invalid("invalid checksum hex")
        val actualCk = body.fold(0) { acc, c -> acc xor (c.code and 0xFF) }
        if (actualCk != expectedCk) return ParsedLine.Invalid("checksum mismatch")
        val fields = body.split(',')
        if (fields.size < 7) return ParsedLine.Invalid("expected at least 7 CSV fields")
        if (!BGEIGIE_HEADER.matches(fields[0])) return ParsedLine.Invalid("unknown header ${fields[0]}")
        val deviceId = fields[1].trim().takeIf { it.isNotEmpty() }
        val cpm = fields[3].toLongOrNull()?.takeIf { it >= 0 } ?: return ParsedLine.Invalid("invalid CPM field")
        val cp5s = fields[4].toLongOrNull()?.takeIf { it >= 0 }
        val validFlag = fields[6].trim().uppercase()
        if (validFlag == "V") return ParsedLine.Ignored("bGeigie count void (V)")
        if (validFlag != "A") return ParsedLine.Invalid("invalid validity flag '$validFlag'")
        return ParsedLine.Reading(
            LineReading(
                cpm = cpm.toDouble(),
                deviceLabel = deviceId,
                counts = cp5s,
                intervalMs = 5_000L,
                rawLine = line,
            ),
        )
    }

    private fun parsePocketGeiger(line: String): ParsedLine {
        val m = POCKET_GEIGER_REGEX.matchEntire(line)
            ?: return ParsedLine.Invalid("does not match Pocket Geiger format (>hits,noise)")
        val hits = m.groupValues[1].toLongOrNull()?.takeIf { it >= 0 }
            ?: return ParsedLine.Invalid("invalid hits value")
        val noise = m.groupValues[2].toLongOrNull()?.takeIf { it >= 0 }
            ?: return ParsedLine.Invalid("invalid noise value")
        if (noise > 0L) return ParsedLine.Ignored("Pocket Geiger noise flag set ($noise)")
        val intervalMs = config.nominalIntervalMs.coerceAtLeast(100L)
        val cps = hits.toDouble() * 1_000.0 / intervalMs.toDouble()
        return ParsedLine.Reading(
            LineReading(
                cps = cps,
                counts = hits,
                intervalMs = intervalMs,
                rawLine = line,
            ),
        )
    }

    private fun parseCustom(line: String): ParsedLine {
        val validation = customValidation ?: return ParsedLine.Invalid("custom regex not initialized")
        if (validation is RegexValidation.Invalid) return ParsedLine.Invalid(validation.error)
        validation as RegexValidation.Valid
        val matched = when (val res = RegexValidator.matchSafely(validation.pattern, validation.groups, line)) {
            is RegexValidator.SafeMatchResult.Matched -> res.groups
            RegexValidator.SafeMatchResult.NoMatch -> return ParsedLine.Invalid("line did not match custom regex")
            is RegexValidator.SafeMatchResult.Error -> return ParsedLine.Invalid(res.reason)
        }
        val cps = matched["cps"]?.let(::parseFiniteNonNegative)
        val cpm = matched["cpm"]?.let(::parseFiniteNonNegative)
        val usvh = matched["usvh"]?.let(::parseFiniteNonNegative)
        val vbat = matched["vbat"]?.let(::parseVoltageVolts)
        if (cps == null && cpm == null && usvh == null) {
            return ParsedLine.Invalid("matched regex had no valid cps, cpm, or usvh number")
        }
        return ParsedLine.Reading(
            LineReading(
                cps = cps,
                cpm = cpm,
                doseRateMicroSvH = usvh,
                batteryVolts = vbat,
                rawLine = line,
            ),
        )
    }

    companion object {
        private val MIGHTY_OHM_REGEX = Regex(
            """^CPS\s*,\s*([+-]?\d+(?:\.\d+)?)\s*,\s*CPM\s*,\s*([+-]?\d+(?:\.\d+)?)\s*,\s*(?:uSv/hr|µSv/hr|uSv/h|µSv/h)\s*,\s*([+-]?\d+(?:\.\d+)?)(?:\s*,\s*[A-Za-z0-9_-]+)?$""",
            RegexOption.IGNORE_CASE,
        )
        private val KEY_VALUE_REGEX = Regex("""([A-Za-z][A-Za-z0-9_]*)\s*=\s*([^\s,;]+)""")
        private val BARE_CPM_REGEX = Regex("""^(?:CPM\s*[:=]?\s*)?([+-]?\d+(?:\.\d+)?)$""", RegexOption.IGNORE_CASE)
        private val BGEIGIE_HEADER = Regex("""^B[A-Z]*RDD$""")
        private val POCKET_GEIGER_REGEX = Regex("""^>\s*(\d+)\s*,\s*(\d+)$""")

        private fun parseFiniteNonNegative(raw: String): Double? =
            raw.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }

        private fun parseVoltageVolts(raw: String): Double? {
            val s = raw.trim()
            return when {
                s.endsWith("mV", ignoreCase = true) ->
                    s.dropLast(2).trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }?.div(1_000.0)
                s.endsWith("V", ignoreCase = true) ->
                    s.dropLast(1).trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }
                else ->
                    s.replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }
            }
        }
    }
}

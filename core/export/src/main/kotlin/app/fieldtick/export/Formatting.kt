package app.fieldtick.export

import java.io.BufferedWriter
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.Writer
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Locale-independent number and time formatting shared by every file writer in this module.
 *
 * Every machine-readable output **must** go through these helpers: `String.format` without an
 * explicit locale (or `"%.2f".format(x)`) produces decimal commas on a Czech phone, which silently
 * corrupts `.rctrk`, CSV, XML and JSON files.
 */
object ExportFormat {
    /**
     * An elevation worth writing: finite and not exactly 0.0. Android reports 0.0 for "no altitude" on some fixes
     * (emulators, fixes without a vertical component), and an exact 0.0 m is not a real measurement; writing it would
     * put every point at sea level. Unknown elevations are omitted instead.
     */
    fun knownAltitude(altitudeM: Double?): Double? = altitudeM?.takeIf { it.isFinite() && it != 0.0 }


    /**
     * Formats [value] with at most [maxDecimals] fractional digits, rounding half-up on the
     * *decimal* representation (so `2.675` → `"2.68"`), then strips trailing zeros
     * (`3.10` → `"3.1"`, `3.00` → `"3"`). Never uses exponent notation and never prints `-0`.
     * Non-finite values throw [IllegalArgumentException]; callers decide how to represent them.
     */
    fun decimal(value: Double, maxDecimals: Int): String {
        require(value.isFinite()) { "Cannot format non-finite value $value" }
        require(maxDecimals >= 0) { "maxDecimals must be >= 0" }
        val bd = BigDecimal.valueOf(value).setScale(maxDecimals, RoundingMode.HALF_UP)
        if (bd.signum() == 0) return "0"
        return bd.stripTrailingZeros().toPlainString()
    }

    /** Like [decimal] but always prints exactly [decimals] fractional digits (`1.5` → `"1.50"`). */
    fun fixed(value: Double, decimals: Int): String {
        require(value.isFinite()) { "Cannot format non-finite value $value" }
        require(decimals >= 0) { "decimals must be >= 0" }
        val bd = BigDecimal.valueOf(value).setScale(decimals, RoundingMode.HALF_UP)
        return if (bd.signum() == 0) BigDecimal.ZERO.setScale(decimals).toPlainString() else bd.toPlainString()
    }

    /**
     * Shortest round-trip representation of a double as Java prints it (`3.706E-4`, `2774.7268`).
     * This mirrors what the RadiaCode app writes for calibration coefficients and live time and
     * is locale-independent. Non-finite values throw.
     */
    fun shortest(value: Double): String {
        require(value.isFinite()) { "Cannot format non-finite value $value" }
        if (value == 0.0) return "0"
        val s = value.toString()
        return if (s.endsWith(".0")) s.dropLast(2) else s
    }

    /** Value rounded to [significant] significant digits, at most [maxDecimals] decimals, trailing zeros stripped. */
    fun significant(value: Double, significant: Int = 3, maxDecimals: Int = 3): String {
        require(value.isFinite()) { "Cannot format non-finite value $value" }
        if (value == 0.0) return "0"
        val bd = BigDecimal.valueOf(value)
        val magnitude = bd.precision() - bd.scale() // digits left of the decimal point
        val decimals = (significant - magnitude).coerceIn(0, maxDecimals)
        return decimal(value, decimals)
    }

    private val ISO_UTC_MILLIS: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT).withZone(ZoneOffset.UTC)
    private val ISO_UTC_SECONDS: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT).withZone(ZoneOffset.UTC)

    /** `2026-12-23T09:15:02.123Z` — ISO-8601 UTC with fixed millisecond precision. */
    fun isoUtcMillis(wallMs: Long): String = ISO_UTC_MILLIS.format(Instant.ofEpochMilli(wallMs))

    /** `2026-12-23T09:15:02Z` — ISO-8601 UTC truncated to whole seconds. */
    fun isoUtcSeconds(wallMs: Long): String = ISO_UTC_SECONDS.format(Instant.ofEpochMilli(wallMs))

    /** Formats [wallMs] in [zone] with a `DateTimeFormatter` pattern, always with ASCII digits. */
    fun pattern(wallMs: Long, pattern: String, zone: ZoneId): String =
        DateTimeFormatter.ofPattern(pattern, Locale.ROOT).withZone(zone).format(Instant.ofEpochMilli(wallMs))
}

/** Replaces tabs, CR and LF (and other C0 controls) with a single space so a value fits in one TSV cell. */
internal fun String.singleLineCell(): String {
    if (none { it < ' ' || it == '\u007f' }) return this
    val sb = StringBuilder(length)
    for (c in this) sb.append(if (c < ' ' || c == '\u007f') ' ' else c)
    return sb.toString()
}

/** Wraps [out] in a buffered UTF-8 writer **without** a BOM. The caller owns closing/flushing. */
fun utf8Writer(out: OutputStream): Writer = BufferedWriter(OutputStreamWriter(out, Charsets.UTF_8))

/** Runs [block] against a UTF-8 writer over [out] and flushes (does not close [out]). */
internal inline fun writeUtf8(out: OutputStream, block: (Writer) -> Unit) {
    val w = utf8Writer(out)
    block(w)
    w.flush()
}

package app.fieldtick.model

/** Where the energy calibration of a spectrum came from. [code] is what storage and exports write. */
enum class CalibrationSourceKind(val code: String) {
    /** The detector's own coefficients, as it reported them with this spectrum. */
    DEVICE("device"),

    /** An energy calibration made in FieldTick's calibration wizard replaced the detector's coefficients. */
    IN_APP("in_app"),
    ;

    companion object {
        fun fromCode(code: String?): CalibrationSourceKind? = entries.firstOrNull { it.code == code }
    }
}

/**
 * Which energy calibration a saved or exported spectrum uses. The coefficients actually applied are the spectrum's own
 * a0..a3 (stored lower-edge convention); this says where they came from and what the detector itself reported, so a
 * spectrum saved under an in-app calibration can still be re-evaluated with the detector's own coefficients later.
 */
data class CalibrationProvenance(
    val source: CalibrationSourceKind,
    /** In-app calibration: record id, per-detector version (1, 2, …) and when it was made; null for [DEVICE]. */
    val inAppId: String? = null,
    val inAppVersion: Int? = null,
    val inAppCreatedWallMs: Long? = null,
    /** The detector's own coefficients a0, a1, a2 (, a3) reported with this spectrum; null when unknown. */
    val deviceCoefficients: List<Double>? = null,
    /** The detector's own coefficients have changed since the in-app calibration was made (it may no longer fit). */
    val stale: Boolean = false,
) {
    val isInApp: Boolean get() = source == CalibrationSourceKind.IN_APP

    /**
     * One line for export headers and N42 remarks, e.g. `in_app v3 id=… made=2026-12-24T10:00:00Z stale=false
     * device=[-6.1 2.95 2e-05]`. Parsed back by [parseSummary].
     */
    fun summary(isoTime: (Long) -> String): String = buildString {
        append(source.code)
        inAppVersion?.let { append(" v").append(it) }
        inAppId?.takeIf { it.isNotBlank() }?.let { append(" id=").append(it) }
        inAppCreatedWallMs?.let { append(" made=").append(isoTime(it)) }
        if (source == CalibrationSourceKind.IN_APP) append(" stale=").append(stale)
        deviceCoefficients?.let { append(" device=[").append(encodeCoefficients(it)).append(']') }
    }

    companion object {
        /** The detector's own calibration, with the coefficients it reported. */
        fun device(coefficients: List<Double>?): CalibrationProvenance =
            CalibrationProvenance(CalibrationSourceKind.DEVICE, deviceCoefficients = coefficients)

        /** Space-separated, round-trippable (`Double.toString`); empty list = empty string. */
        fun encodeCoefficients(c: List<Double>): String = c.joinToString(" ") { it.toString() }

        /** Inverse of [encodeCoefficients]; null for blank or malformed text (or a non-finite value). */
        fun decodeCoefficients(text: String?): List<Double>? {
            val t = text?.trim().orEmpty()
            if (t.isEmpty()) return null
            val values = t.split(Regex("\\s+")).map { it.toDoubleOrNull() ?: return null }
            return values.takeIf { v -> v.all { it.isFinite() } && v.size in 1..8 }
        }

        /** Inverse of [summary] (with [parseTime] for `made=`); null when [text] is not one. */
        fun parseSummary(text: String, parseTime: (String) -> Long?): CalibrationProvenance? {
            val t = text.trim()
            val kind = CalibrationSourceKind.fromCode(t.substringBefore(' ')) ?: return null
            val device = Regex("device=\\[([^\\]]*)]").find(t)?.groupValues?.get(1)?.let(::decodeCoefficients)
            val rest = t.replace(Regex("device=\\[[^\\]]*]"), "")
            val tokens = rest.split(Regex("\\s+")).drop(1)
            var version: Int? = null
            var id: String? = null
            var made: Long? = null
            var stale = false
            for (tok in tokens) when {
                tok.startsWith("v") && tok.drop(1).toIntOrNull() != null -> version = tok.drop(1).toInt()
                tok.startsWith("id=") -> id = tok.removePrefix("id=").ifBlank { null }
                tok.startsWith("made=") -> made = parseTime(tok.removePrefix("made="))
                tok.startsWith("stale=") -> stale = tok.removePrefix("stale=") == "true"
            }
            return CalibrationProvenance(kind, id, version, made, device, stale && kind == CalibrationSourceKind.IN_APP)
        }
    }
}

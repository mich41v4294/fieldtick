package app.fieldtick.export

import app.fieldtick.model.AlarmConfig
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.HeroValue
import app.fieldtick.model.SharingConfig
import java.text.DecimalFormatSymbols
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * Text content of a shareable "find card" that the app renders over a photo. Pure data: no
 * graphics, no Android. All strings are ready to draw.
 *
 * @property title find name (or a fallback like `"Find"`).
 * @property value the big number, e.g. `2,35` (formatted for the card's locale).
 * @property unit unit of [value], e.g. `µSv/h` or `cps`.
 * @property ratio `×12 background`-style line, or `null` if no background was captured.
 * @property secondary the other quantity, e.g. `182 cps` when the hero is dose rate.
 * @property device device line, e.g. `RadiaCode-110 · fw 4.15` (never the serial).
 * @property date localised date and time.
 * @property place optional place line (user-entered place name and/or blurred coordinates).
 * @property level severity of the value per the user's alarm ladder, for the fixed level colours.
 * @property footer small attribution line (`FieldTick`).
 * @property transport optional compact transport badge label (`BLE`, `USB`, `SPP`, `LAN`, `Audio`).
 */
data class FindCard(
    val title: String,
    val value: String,
    val unit: String,
    val ratio: String?,
    val secondary: String?,
    val device: String?,
    val date: String,
    val place: String?,
    val level: AlarmLevel,
    val footer: String,
    val transport: String? = null,
) {
    /** All lines in reading order (for accessibility descriptions and plain-text fallbacks). */
    fun lines(): List<String> = listOfNotNull(
        title, "$value $unit", ratio, secondary,
        listOfNotNull(device, transport?.takeIf { it.isNotBlank() }).joinToString(" · ").ifEmpty { null },
        date, place, footer,
    )

    /** Labels used on the card; the app passes localised strings. */
    data class Labels(
        val findFallbackTitle: String = "Find",
        /** Pattern for the ratio line, `%s` = number. */
        val ratioPattern: String = "×%s background",
        val footer: String = "FieldTick",
    )

    companion object {
        /**
         * Builds the card text for [find].
         *
         * @param hero which value is big (dose rate by default, cps optionally).
         * @param doseUnit unit for dose rate (µSv/h by default).
         * @param locale for the decimal separator and date format (user-facing, so **not** ROOT).
         * @param placeName optional human place name ("Jáchymov, Rovnost dump"). When given, the place line
         *   shows only the name (no coordinates).
         * @param blurMeters coordinates on the card are blurred by this, never by less than
         *   [SharingConfig.MIN_PUBLISH_BLUR_M] (a picture can't carry an "exact location" confirmation), and
         *   printed with coarse decimals; `null` hides coordinates.
         * @param firmware detector firmware of the measurement (from its session), e.g. `4.15`: the device line
         *   reads `RadiaCode-110 · fw 4.15`. Unknown → model only. The serial is never printed on a card.
         */
        fun build(
            find: ExportFind,
            hero: HeroValue = HeroValue.DOSE_RATE,
            doseUnit: DoseRateUnit = DoseRateUnit.MICRO_SV_H,
            locale: Locale = Locale.getDefault(),
            zone: ZoneId = ZoneId.systemDefault(),
            placeName: String? = null,
            blurMeters: Int? = null,
            alarms: AlarmConfig = AlarmConfig(),
            labels: Labels = Labels(),
            firmware: String? = null,
            transport: String? = null,
        ): FindCard {
            val sep = DecimalFormatSymbols.getInstance(locale).decimalSeparator
            fun loc(s: String) = if (sep == '.') s else s.replace('.', sep)
            val dose = doseUnit.fromMicroSvH(find.doseRateMicroSvH)
            val doseText = loc(FindValues.doseRate(dose))
            val cpsText = find.cps?.takeIf { it.isFinite() }?.let { loc(FindValues.cps(it)) }
            val (value, unit, secondary) = if (hero == HeroValue.CPS && cpsText != null) {
                Triple(cpsText, "cps", "$doseText ${doseUnit.label}")
            } else {
                Triple(doseText, doseUnit.label, cpsText?.let { "$it cps" })
            }
            val ratio = find.ratio?.takeIf { it.isFinite() && it > 0 }
                ?.let { labels.ratioPattern.replace("%s", loc(FindValues.ratio(it))) }
            val model = RadiaCodeNames.publicDevice(find.device)
            val fw = firmware?.trim()?.removePrefix("fw")?.removePrefix("v")?.trim()?.takeIf { it.isNotEmpty() }?.let { "fw $it" }
            val device = listOfNotNull(model, fw).joinToString(" · ").ifEmpty { null }
            val date = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
                .withLocale(locale).withZone(zone).format(Instant.ofEpochMilli(find.wallMs))
            val name = placeName?.trim()?.takeIf { it.isNotEmpty() }
            val coords = if (name == null && blurMeters != null && find.lat.isFinite() && find.lon.isFinite() &&
                find.lat in -90.0..90.0 && find.lon in -180.0..180.0
            ) {
                val m = maxOf(blurMeters, SharingConfig.MIN_PUBLISH_BLUR_M)
                CoordinateBlur.blur(find.lat, find.lon, m).let { it.copy(decimals = CoordinateBlur.coarseDecimalsFor(m)) }.format()
            } else {
                null
            }
            val place = name ?: coords
            return FindCard(
                title = find.name.trim().ifEmpty { labels.findFallbackTitle },
                value = value,
                unit = unit,
                ratio = ratio,
                secondary = secondary,
                device = device,
                date = date,
                place = place,
                level = levelFor(find.doseRateMicroSvH, find.ratio, alarms),
                footer = labels.footer,
                transport = transport?.trim()?.takeIf { it.isNotEmpty() },
            )
        }

        /**
         * Severity of a find: the higher of the absolute ladder (notice/warning/danger µSv/h)
         * and the relative ladder (interesting → NOTICE, hot → WARNING) when enabled.
         */
        fun levelFor(doseRateMicroSvH: Double, ratio: Double?, alarms: AlarmConfig = AlarmConfig()): AlarmLevel {
            val abs = when {
                !doseRateMicroSvH.isFinite() -> AlarmLevel.NONE
                doseRateMicroSvH >= alarms.doseRateDanger -> AlarmLevel.DANGER
                doseRateMicroSvH >= alarms.doseRateWarning -> AlarmLevel.WARNING
                doseRateMicroSvH >= alarms.doseRateNotice -> AlarmLevel.NOTICE
                else -> AlarmLevel.NONE
            }
            val rel = if (!alarms.relativeEnabled || ratio == null || !ratio.isFinite()) {
                AlarmLevel.NONE
            } else {
                when {
                    ratio >= alarms.relativeHot -> AlarmLevel.WARNING
                    ratio >= alarms.relativeInteresting -> AlarmLevel.NOTICE
                    else -> AlarmLevel.NONE
                }
            }
            return maxOf(abs, rel)
        }
    }
}

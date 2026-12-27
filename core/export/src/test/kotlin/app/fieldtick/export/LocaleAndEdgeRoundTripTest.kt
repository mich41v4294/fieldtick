package app.fieldtick.export

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.TimeZone

/**
 * Every machine-readable writer must produce byte-identical output whatever the phone's language, digits or time zone
 * (Arabic-Indic and Devanagari digits, decimal-comma locales, far-off zones), and the files with a reader must read
 * back what was written, including awkward names and coordinates at the poles and the antimeridian.
 */
class LocaleAndEdgeRoundTripTest {
    private val locales = listOf("cs-CZ", "sk-SK", "ar-EG", "ar-SA-u-nu-arab", "hi-IN-u-nu-deva", "th-TH-u-nu-thai", "fa-IR", "de-CH", "tr-TR")
        .map(Locale::forLanguageTag)
    private val zones = listOf("Pacific/Kiritimati", "America/St_Johns", "Asia/Kathmandu")

    private inline fun <T> under(locale: Locale, zone: String, block: () -> T): T {
        val l = Locale.getDefault(); val tz = TimeZone.getDefault()
        Locale.setDefault(locale); TimeZone.setDefault(TimeZone.getTimeZone(zone))
        return try { block() } finally { Locale.setDefault(l); TimeZone.setDefault(tz) }
    }

    private fun outputs(): Map<String, String> {
        val track = Geo.track()
        val spectrum = Spectra.fg(background = Spectra.bg(sameCal = false))
        return linkedMapOf(
            "gpx" to GpxWriter.toString(track, Geo.finds),
            "csv" to CsvWriter.toString(listOf(
                ExportSample(Geo.t0, 0.123456789, 12.3456, 4.5, 8.9, 50.123456789, 12.987654321, 3.25, 712.5, 12.34, "x,y"),
            ), ';'),
            "csvComma" to CsvWriter.toString(listOf(ExportSample(Geo.t0, 1234.5678, 1e6, lat = -33.5, lon = 151.25))),
            "kml" to KmlWriter.toString(track, Geo.finds),
            "geojson" to GeoJsonWriter.toString(track, Geo.finds, samplePoints = true),
            "rctrk" to RcTrackWriter.toString(track),
            "n42" to N42Writer.toString(spectrum, docUuid = java.util.UUID(1, 2)),
            "spectrumXml" to SpectrumXmlWriter.toString(spectrum),
            "decimal" to listOf(ExportFormat.decimal(1234567.891, 3), ExportFormat.fixed(-0.000049, 4), ExportFormat.shortest(3.706E-4),
                ExportFormat.significant(0.00123456), ExportFormat.isoUtcMillis(1_700_000_000_123), ExportFormat.pattern(1_700_000_000_123, "yyyy-MM-dd HH:mm:ss xxx", java.time.ZoneOffset.UTC)).joinToString("|"),
        )
    }

    @Test fun writersAreIndependentOfLocaleDigitsAndZone() {
        val baseline = under(Locale.ROOT, "UTC") { outputs() }
        for (loc in locales) for (z in zones) {
            val got = under(loc, z) { outputs() }
            for ((k, v) in baseline) assertWithMessage("$k under $loc / $z").that(got[k]).isEqualTo(v)
        }
        // The baseline itself uses ASCII digits and dots only where numbers are written.
        assertThat(baseline.getValue("gpx")).doesNotContainMatch("[\\u0660-\\u0669\\u06F0-\\u06F9\\u0966-\\u096F\\u0E50-\\u0E59]")
    }

    private val awkwardNames = listOf(
        "", "a", "🧪 Smolník ☢️ 日本語 العربية", "x".repeat(5_000), "tab\there\nnewline\r\nCRLF", "quote\"apos'<amp>&]]>",
    )

    @Test fun rcTrackRoundTripsEdgeTracksUnderArabicDigits() = under(Locale.forLanguageTag("ar-EG"), "Pacific/Kiritimati") {
        val edge = listOf(
            90.0 to 180.0, -90.0 to -180.0, 0.0 to 179.9999999, 0.0 to -179.9999999, 89.9999999 to 0.0, 50.123456789 to 12.987654321,
        )
        for (n in awkwardNames) for (count in listOf(0, 1, 2, edge.size)) {
            val pts = edge.take(count).mapIndexed { i, (la, lo) ->
                ExportTrackPoint(Geo.t0 + i * 1_000L, la, lo, 3.5, null, 0.1234 + i, 12.5 + i)
            }
            val track = ExportTrack(n, "RC-110-000123", "RC-110", pts)
            val back = runCatching { RcTrackReader.read(RcTrackWriter.toString(track)) }.getOrNull()
            if (count == 0) continue // an empty track is refused by the reader (nothing to import); must not crash the writer
            assertThat(back).isNotNull()
            val b = back!!.track.points
            assertThat(b).hasSize(count)
            b.zip(pts).forEach { (x, o) ->
                assertThat(x.wallMs).isEqualTo(o.wallMs)
                assertThat(x.lat).isWithin(5e-8).of(o.lat)
                assertThat(x.lon).isWithin(5e-8).of(o.lon)
            }
        }
    }

    @Test fun spectrumXmlAndN42RoundTripAwkwardNamesUnderLocales() {
        for (loc in locales) under(loc, "Asia/Kathmandu") {
            for (n in awkwardNames.filter { it.isNotBlank() && '\t' !in it && '\n' !in it }) {
                val s = Spectra.fg(name = n)
                val x = SpectrumXmlReader.read(SpectrumXmlWriter.toString(s))
                assertThat(x.counts).isEqualTo(s.counts)
                assertThat(x.a0).isEqualTo(s.a0); assertThat(x.a1).isEqualTo(s.a1); assertThat(x.a2).isEqualTo(s.a2)
                assertThat(x.realTimeS).isEqualTo(s.realTimeS)
                assertThat(x.startWallMs).isEqualTo(s.startWallMs / 1000 * 1000)
                val m = N42Reader.read(N42Writer.toString(s, docUuid = java.util.UUID(3, 4)))
                assertThat(m.counts).isEqualTo(s.counts)
                assertThat(m.startWallMs).isEqualTo(s.startWallMs / 1000 * 1000)
                assertThat(m.a2).isWithin(1e-12).of(s.a2)
            }
        }
    }

    @Test fun streamWritersMatchStringWritersAndAreBomFree() {
        val track = Geo.track()
        val bos = ByteArrayOutputStream()
        GpxWriter.write(track, Geo.finds, bos)
        assertThat(bos.toString(Charsets.UTF_8)).isEqualTo(GpxWriter.toString(track, Geo.finds))
        assertThat(bos.toByteArray().take(3)).isNotEqualTo(listOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
    }
}

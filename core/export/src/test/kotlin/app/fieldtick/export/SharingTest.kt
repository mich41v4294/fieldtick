package app.fieldtick.export

import app.fieldtick.model.AlarmConfig
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.HeroValue
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

class CoordinateBlurTest {

    private fun distM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_008.8
        val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
        val dp = p2 - p1; val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2).pow(2) + cos(p1) * cos(p2) * sin(dl / 2).pow(2)
        return 2 * r * asin(sqrt(a))
    }

    @Test
    fun exact_whenZero() {
        val s = CoordinateBlur.blur(50.1234567, 14.7654321, 0)
        assertThat(s.lat).isEqualTo(50.1234567)
        assertThat(s.lon).isEqualTo(14.7654321)
        assertThat(s.radiusM).isEqualTo(0)
        assertThat(s.format()).isEqualTo("50.123457, 14.765432")
    }

    @Test
    fun deterministic_sameCellSameOutput_andBoundedError() {
        for (meters in listOf(10, 100, 500, 1000, 5000)) {
            val a = CoordinateBlur.blur(50.0871234, 14.4205678, meters)
            val b = CoordinateBlur.blur(50.0871234, 14.4205678, meters)
            assertThat(a).isEqualTo(b)
            // Many points nearby: each lands at most half a cell diagonal away from its true spot.
            var i = 0
            while (i < 400) {
                val lat = 50.08 + (i % 20) * meters / 20.0 / CoordinateBlur.METERS_PER_DEGREE
                val lon = 14.42 + (i / 20) * meters / 20.0 / (CoordinateBlur.METERS_PER_DEGREE * cos(Math.toRadians(50.08)))
                val s = CoordinateBlur.blur(lat, lon, meters)
                assertThat(distM(lat, lon, s.lat, s.lon)).isAtMost(meters * 0.75)
                i++
            }
        }
    }

    @Test
    fun allPointsInACell_mapToOneCentre() {
        val m = 100
        val centres = HashSet<Pair<Double, Double>>()
        val base = CoordinateBlur.blur(49.5, 16.5, m)
        val dLat = m / CoordinateBlur.METERS_PER_DEGREE
        for (k in -4..4) for (j in -4..4) {
            val lat = base.lat + k * dLat / 10
            val dLon = m / (CoordinateBlur.METERS_PER_DEGREE * cos(Math.toRadians(base.lat)))
            val lon = base.lon + j * dLon / 10
            val s = CoordinateBlur.blur(lat, lon, m)
            centres += s.lat to s.lon
        }
        assertThat(centres).hasSize(1)
    }

    @Test
    fun edges_poleAndAntimeridian() {
        val n = CoordinateBlur.blur(90.0, 179.9999, 1000)
        assertThat(n.lat).isAtMost(90.0)
        assertThat(abs(n.lon)).isAtMost(180.0)
        val s = CoordinateBlur.blur(-89.99999, -180.0, 50_000)
        assertThat(s.lat).isAtLeast(-90.0)
        assertThat(abs(s.lon)).isAtMost(180.0)
        assertThrows(IllegalArgumentException::class.java) { CoordinateBlur.blur(91.0, 0.0, 10) }
        assertThrows(IllegalArgumentException::class.java) { CoordinateBlur.blur(Double.NaN, 0.0, 10) }
    }

    @Test
    fun nullIslandIsRejectedForBlurAndMapUrl() {
        assertThrows(IllegalArgumentException::class.java) { CoordinateBlur.blur(0.0, 0.0, 100) }
        assertThrows(IllegalArgumentException::class.java) { CoordinateBlur.blur(0.0, 0.0, 0) }
        assertThrows(IllegalArgumentException::class.java) { ZhavaMista.mapUrl(0.0, 0.0) }
        // Only the exact pair is a "no fix": the equator and the prime meridian alone are fine.
        assertThat(CoordinateBlur.blur(0.0, 14.5, 0).lat).isEqualTo(0.0)
        assertThat(ZhavaMista.mapUrl(0.0, 14.5)).contains("lat=0.000000")
    }

    @Test
    fun displayDecimals() {
        assertThat(CoordinateBlur.decimalsFor(0)).isEqualTo(6)
        assertThat(CoordinateBlur.decimalsFor(1)).isEqualTo(6)
        assertThat(CoordinateBlur.decimalsFor(10)).isEqualTo(5)
        assertThat(CoordinateBlur.decimalsFor(100)).isEqualTo(4)
        assertThat(CoordinateBlur.decimalsFor(1000)).isEqualTo(3)
        assertThat(CoordinateBlur.blur(50.1, 14.1, 1000).format()).matches("""\d+\.\d{3}, \d+\.\d{3}""")
    }
}

class ZhavaMistaTest {
    private val prague = ZoneId.of("Europe/Prague")
    private val find = ExportFind(
        name = "Smolník dump, uraninite",
        wallMs = Instant.parse("2025-12-23T13:05:00Z").toEpochMilli(),
        lat = 50.3712345, lon = 12.9123456,
        doseRateMicroSvH = 2.3456, cps = 182.4, ratio = 12.34,
        note = "Under the big rock", device = "RC-110-000123",
    )

    @Test
    fun mapUrl() {
        assertThat(ZhavaMista.mapUrl(50.0755, 14.4378)).isEqualTo("https://mapa.zhavamista.cz/?lat=50.075500&lng=14.437800&zoom=16")
        assertThat(ZhavaMista.mapUrl(-1.5, -70.25, 99)).isEqualTo("https://mapa.zhavamista.cz/?lat=-1.500000&lng=-70.250000&zoom=20")
        assertThrows(IllegalArgumentException::class.java) { ZhavaMista.mapUrl(Double.NaN, 1.0) }
        val blurred = CoordinateBlur.blur(50.0755, 14.4378, 1000)
        assertThat(ZhavaMista.mapUrl(blurred)).endsWith("&zoom=14")
        assertThat(ZhavaMista.mapUrl(blurred)).doesNotContain("14.437800")
    }

    @Test
    fun mapUrl_czechLocale() = TestSupport.withCzechDefaults {
        assertThat(ZhavaMista.mapUrl(50.5, 14.25)).isEqualTo("https://mapa.zhavamista.cz/?lat=50.500000&lng=14.250000&zoom=16")
    }

    @Test
    fun summary_exactOnlyWhenConfirmed_andNeverSerialOrNote() {
        // "Exact" (blur 0) confirmed for this share: exact coordinates, still no serial and no private note.
        assertThat(ZhavaMista.findSummary(find, 0, prague, exactConfirmed = true)).isEqualTo(
            """
            Find: Smolník dump, uraninite
            2.35 µSv/h (×12 background), 182 cps
            Device: RadiaCode-110
            Measured: 2025-12-23 14:05 CET
            Location: 50.371235, 12.912346
            Map: https://mapa.zhavamista.cz/?lat=50.371235&lng=12.912346&zoom=17
            """.trimIndent(),
        )
        // The note only when explicitly asked for (the app never does for public text).
        assertThat(ZhavaMista.findSummary(find, 500, prague, includeNote = true)).contains("Note: Under the big rock")
    }

    @Test
    fun summary_usesSelectedDoseUnit() {
        assertThat(ZhavaMista.findSummary(find, 500, prague, doseUnit = DoseRateUnit.NANO_SV_H)).contains("2346 nSv/h")
        assertThat(ZhavaMista.findSummary(find, 500, prague, doseUnit = DoseRateUnit.MICRO_R_H)).contains("235 µR/h")
    }

    @Test
    fun summary_exactWithoutConfirmationIsClampedTo100m() {
        for (blur in listOf(0, -5, 10, 99)) {
            val s = ZhavaMista.findSummary(find, blur, prague)
            assertThat(s).contains("(approx. ±100 m)")
            assertThat(s).doesNotContain("50.37123")
            assertThat(s).doesNotContain("12.91234")
            assertThat(s).doesNotContain("RC-110-000123")
            assertThat(s).doesNotContain("big rock")
            assertThat(s).contains("&zoom=16")
        }
        // The default blur is the model's default (500 m), not exact.
        assertThat(ZhavaMista.findSummary(find, zone = prague)).contains("(approx. ±500 m)")
    }

    @Test
    fun summary_blurred_neverLeaksExactCoordinates() = TestSupport.withCzechDefaults {
        val s = ZhavaMista.findSummary(find, 500, prague, labels = ZhavaMista.Labels(find = "Nález", approx = "cca ±%s m"))
        assertThat(s).startsWith("Nález: Smolník dump, uraninite\n2.35 µSv/h")
        assertThat(s).contains("(cca ±500 m)")
        assertThat(s).doesNotContain("50.3712")
        assertThat(s).doesNotContain("12.9123")
        assertThat(s).contains("&zoom=15")
    }

    /** An exact 0,0 is the "no fix" value: blur and mapUrl reject it, and the summary callers guard before calling them. */
    @Test
    fun nullIsland_isRejectedByTheHelpersAndSkippedByTheSummary() {
        assertThrows(IllegalArgumentException::class.java) { CoordinateBlur.blur(0.0, 0.0, 100) }
        assertThrows(IllegalArgumentException::class.java) { CoordinateBlur.blur(0.0, 0.0, 0) }
        assertThrows(IllegalArgumentException::class.java) { ZhavaMista.mapUrl(0.0, 0.0) }
        val s = ZhavaMista.findSummary(ExportFind("Nowhere", 0, 0.0, 0.0, 0.15), 100, ZoneId.of("UTC"))
        assertThat(s).doesNotContain("Location:")
        assertThat(s).doesNotContain("zhavamista")
    }

    @Test
    fun summary_minimalFind() {
        val s = ZhavaMista.findSummary(
            ExportFind("", 0, 50.0, 14.0, 0.15), 0, ZoneId.of("UTC"), includeMapLink = false, exactConfirmed = true,
        )
        assertThat(s).isEqualTo("Find: –\n0.15 µSv/h\nMeasured: 1970-01-01 00:00 UTC\nLocation: 50.000000, 14.000000")
    }
}

class FindCardTest {
    private val prague = ZoneId.of("Europe/Prague")
    private val find = ExportFind(
        name = "  Rovnost dump  ",
        wallMs = Instant.parse("2025-12-23T13:05:00Z").toEpochMilli(),
        lat = 50.3712345, lon = 12.9123456,
        doseRateMicroSvH = 2.3456, cps = 182.4, ratio = 12.34,
        device = "RC-110-000123",
    )

    @Test
    fun czechCard_usesDecimalComma() {
        val c = FindCard.build(find, locale = Locale.forLanguageTag("cs-CZ"), zone = prague, placeName = "Jáchymov", blurMeters = 100,
            labels = FindCard.Labels(ratioPattern = "×%s pozadí"))
        assertThat(c.title).isEqualTo("Rovnost dump")
        assertThat(c.value).isEqualTo("2,35")
        assertThat(c.unit).isEqualTo("\u03BCSv/h")
        assertThat(c.ratio).isEqualTo("×12 pozadí")
        assertThat(c.secondary).isEqualTo("182 cps")
        assertThat(c.device).isEqualTo("RadiaCode-110") // model only by default
        assertThat(c.date).contains("2025")
        assertThat(c.date).contains("14:05")
        assertThat(c.place).isEqualTo("Jáchymov") // a place name replaces the coordinates
        assertThat(c.level).isEqualTo(AlarmLevel.WARNING) // ×12 ≥ hot (10)
        assertThat(c.lines().first()).isEqualTo("Rovnost dump")
    }

    @Test
    fun card_showsModelAndFirmware_neverTheSerial() {
        val c = FindCard.build(find, locale = Locale.US, zone = prague, firmware = "4.15")
        assertThat(c.device).isEqualTo("RadiaCode-110 · fw 4.15")
        assertThat(c.lines().joinToString()).doesNotContain("000123")
        assertThat(FindCard.build(find, locale = Locale.US, zone = prague, firmware = " ").device).isEqualTo("RadiaCode-110")
        assertThat(FindCard.build(find.copy(device = "RC-110"), locale = Locale.US, zone = prague).device).isEqualTo("RadiaCode-110")
        assertThat(FindCard.build(find.copy(device = null), locale = Locale.US, zone = prague, firmware = "4.14").device).isEqualTo("fw 4.14")
    }

    @Test
    fun card_coordinatesAreNeverExact_andCoarse() {
        for (blur in listOf(0, 50, 100)) {
            val c = FindCard.build(find, locale = Locale.US, zone = prague, blurMeters = blur)
            // ≥ 100 m and at most 3 decimals (≈ 100 m): "50.371, 12.912"-style, never the 6-decimal position.
            assertThat(c.place).matches("""-?\d+\.\d{1,3}, -?\d+\.\d{1,3}""")
            assertThat(c.place).doesNotContain("50.3712")
        }
        val km = FindCard.build(find, locale = Locale.US, zone = prague, blurMeters = 5_000)
        assertThat(km.place).matches("""-?\d+\.\d, -?\d+\.\d""")
        assertThat(FindCard.build(find, locale = Locale.US, zone = prague, blurMeters = null).place).isNull()
    }

    @Test
    fun publicDevice() {
        assertThat(RadiaCodeNames.publicDevice("RC-110-000123")).isEqualTo("RadiaCode-110")
        assertThat(RadiaCodeNames.publicDevice(" RC-103 ")).isEqualTo("RadiaCode-103")
        assertThat(RadiaCodeNames.publicDevice("Some meter")).isEqualTo("Some meter")
        assertThat(RadiaCodeNames.publicDevice("  ")).isNull()
        assertThat(RadiaCodeNames.publicDevice(null)).isNull()
    }

    @Test
    fun englishCard_heroCps_andUnits() {
        val c = FindCard.build(find.copy(ratio = null, device = null), hero = HeroValue.CPS, doseUnit = DoseRateUnit.NANO_SV_H,
            locale = Locale.US, zone = prague)
        assertThat(c.value).isEqualTo("182")
        assertThat(c.unit).isEqualTo("cps")
        assertThat(c.secondary).isEqualTo("2346 nSv/h")
        assertThat(c.ratio).isNull()
        assertThat(c.device).isNull()
        assertThat(c.place).isNull()
        assertThat(c.level).isEqualTo(AlarmLevel.NOTICE) // 2.35 µSv/h ≥ 1
    }

    @Test
    fun heroCps_withoutCps_fallsBackToDose() {
        val c = FindCard.build(find.copy(cps = null, name = ""), hero = HeroValue.CPS, locale = Locale.US, zone = prague)
        assertThat(c.unit).isEqualTo("\u03BCSv/h")
        assertThat(c.title).isEqualTo("Find")
        assertThat(c.secondary).isNull()
    }

    @Test
    fun levels() {
        val cfg = AlarmConfig()
        assertThat(FindCard.levelFor(0.1, null, cfg)).isEqualTo(AlarmLevel.NONE)
        assertThat(FindCard.levelFor(0.1, 3.0, cfg)).isEqualTo(AlarmLevel.NOTICE)
        assertThat(FindCard.levelFor(0.1, 10.0, cfg)).isEqualTo(AlarmLevel.WARNING)
        assertThat(FindCard.levelFor(0.1, 10.0, cfg.copy(relativeEnabled = false))).isEqualTo(AlarmLevel.NONE)
        assertThat(FindCard.levelFor(15.0, null, cfg)).isEqualTo(AlarmLevel.WARNING)
        assertThat(FindCard.levelFor(150.0, 2.0, cfg)).isEqualTo(AlarmLevel.DANGER)
        assertThat(FindCard.levelFor(Double.NaN, Double.NaN, cfg)).isEqualTo(AlarmLevel.NONE)
    }

    @Test
    fun findValues() {
        assertThat(FindValues.doseRate(0.0834)).isEqualTo("0.083")
        assertThat(FindValues.doseRate(123.4)).isEqualTo("123")
        assertThat(FindValues.doseRate(Double.NaN)).isEqualTo("–")
        assertThat(FindValues.ratio(3.04)).isEqualTo("3.0")
        assertThat(FindValues.ratio(3.35)).isEqualTo("3.4")
        assertThat(FindValues.cps(3.214)).isEqualTo("3.21")
        assertThat(FindValues.cps(1234.5)).isEqualTo("1235")
    }
}

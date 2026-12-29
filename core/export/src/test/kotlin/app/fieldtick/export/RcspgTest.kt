package app.fieldtick.export

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class RcspgTest {
    private fun file(samples: List<RcspgSample> = defaultSamples(), channels: Int = 8) = RcspgFile(
        name = "Test walk", comment = "made up", serial = "RC-110-000000", startWallMs = 1_700_000_000_000L,
        accumulationTimeS = samples.sumOf { it.durationS.toLong() }, channels = channels, flags = RcspgFile.FLAG_CONTINUOUS,
        historicalDurationS = 90, a0 = -4.5, a1 = 2.8, a2 = 0.0005, historicalCounts = LongArray(channels) { it * 3L + 1 },
        samples = samples,
    )

    private fun defaultSamples() = listOf(
        RcspgSample(1_700_000_020_000L, 20, longArrayOf(0, 3, 0, 7, 1, 0, 0, 0)),
        RcspgSample(1_700_000_040_000L, 20, longArrayOf(1, 0, 0, 0, 0, 0, 0, 0)),
        RcspgSample(1_700_000_060_000L, 20, LongArray(8)),
        RcspgSample(1_700_000_080_000L, 20, longArrayOf(0, 0, 0, 0, 0, 0, 0, 4_000_000_000L)),
    )

    @Test fun roundTripKeepsEverything() {
        val text = RcspgFormat.toString(file())
        val back = RcspgFormat.read(text)
        assertThat(back.name).isEqualTo("Test walk")
        assertThat(back.comment).isEqualTo("made up")
        assertThat(back.serial).isEqualTo("RC-110-000000")
        assertThat(back.startWallMs).isEqualTo(1_700_000_000_000L)
        assertThat(back.channels).isEqualTo(8)
        assertThat(back.flags).isEqualTo(RcspgFile.FLAG_CONTINUOUS)
        assertThat(back.accumulationTimeS).isEqualTo(80)
        assertThat(back.historicalDurationS).isEqualTo(90)
        assertThat(back.a0).isWithin(1e-4).of(-4.5)
        assertThat(back.a1).isWithin(1e-5).of(2.8)
        assertThat(back.historicalCounts).isEqualTo(LongArray(8) { it * 3L + 1 })
        assertThat(back.samples).hasSize(4)
        for ((a, b) in file().samples.zip(back.samples)) {
            assertThat(b.endWallMs).isEqualTo(a.endWallMs)
            assertThat(b.durationS).isEqualTo(a.durationS)
            assertThat(b.counts).isEqualTo(a.counts)
        }
        // Writing what was read reproduces the file.
        assertThat(RcspgFormat.toString(back)).isEqualTo(text)
    }

    @Test fun layoutMatchesTheRadiaCodeFiles() {
        val lines = RcspgFormat.toString(file()).split("\n")
        assertThat(lines[0]).startsWith("Spectrogram: Test walk\tTime: 2023-11-14 22:13:20\tTimestamp: " + FileTime.fromEpochMs(1_700_000_000_000L) + "\t")
        assertThat(lines[0]).contains("\tAccumulation time: 80\tChannels: 8\tDevice serial: RC-110-000000\tFlags: 1\tComment: made up")
        assertThat(lines[1]).startsWith("Spectrum: 5A 00 00 00 ") // 90 s, little endian
        // 16 header bytes plus 8 channels of 4 bytes = 48 hex pairs.
        assertThat(lines[1].removePrefix("Spectrum: ").split(" ")).hasSize(48)
        assertThat(lines[2].split("\t").drop(1)).containsExactly("20", "0", "3", "0", "7", "1").inOrder() // trailing zeros left out
        assertThat(lines[5].split("\t")).hasSize(2 + 8) // last channel non-zero: every count written
        assertThat(lines[4].split("\t")).hasSize(2) // an empty row is just time and duration
        assertThat(lines.last()).isEmpty() // trailing newline
        assertThat(lines[2].split("\t")[0].toLong()).isEqualTo(FileTime.fromEpochMs(1_700_000_020_000L))
    }

    @Test fun readsRealFileQuirks() {
        // BOM, CRLF, space-separated rows, a blank line, fewer counts than channels, extra header fields in any order.
        val hex = (listOf("0A", "00", "00", "00") + List(12) { "00" } + List(16) { "00" }).joinToString(" ")
        val text = "\uFEFFSpectrogram: Imported\tChannels: 4\tComment: \tFuture: x\tFlags: 0\r\n" +
            "Spectrum: $hex\r\n\r\n" +
            "133443504000000000 60 1 2\r\n" +
            "133443504600000000\t60\t0\t0\t0\t9\r\n"
        val f = RcspgFormat.read(text)
        assertThat(f.name).isEqualTo("Imported")
        assertThat(f.channels).isEqualTo(4)
        assertThat(f.samples).hasSize(2)
        assertThat(f.samples[0].counts).isEqualTo(longArrayOf(1, 2, 0, 0))
        assertThat(f.samples[1].counts).isEqualTo(longArrayOf(0, 0, 0, 9))
        assertThat(f.samples[1].endWallMs - f.samples[0].endWallMs).isEqualTo(60_000L)
        assertThat(f.accumulationTimeS).isEqualTo(120) // no header value: the rows' sum
    }

    @Test fun rejectsMalformedFilesWithAnExportFormatException() {
        val good = RcspgFormat.toString(file())
        for (bad in listOf(
            "", "Track: a\tb\n", "Spectrogram: x\n", "Spectrogram: x\nSpectrum: zz\n", "Spectrogram: x\nSpectrum: 00 00\n",
            good.replace("Channels: 8", "Channels: 0"), good.replace("Channels: 8", "Channels: 99999999"),
            good + "133443504000000000\t20\t-1\n", good + "133443504000000000\tx\n", good + "abc\t20\n", good + "0\t20\n",
            good + "133443504000000000\t20\t" + List(9) { "1" }.joinToString("\t") + "\n",
        )) {
            assertThrows(bad.take(40), ExportFormatException::class.java) { RcspgFormat.read(bad) }
        }
    }

    @Test fun rowLimitAndNonFiniteCalibrationAreRefused() {
        val sb = StringBuilder(RcspgFormat.toString(file(samples = emptyList())))
        repeat(RcspgFormat.MAX_ROWS + 1) { sb.append("133443504000000000\t1\n") }
        assertThrows(ExportFormatException::class.java) { RcspgFormat.read(sb.toString()) }
        val nan = "Spectrogram: x\nSpectrum: 00 00 00 00 00 00 C0 7F 00 00 00 00 00 00 00 00 00 00 00 00\n"
        assertThrows(ExportFormatException::class.java) { RcspgFormat.read(nan) }
    }

    @Test fun newlinesInTextFieldsCannotBreakTheLayout() {
        val f = RcspgFile(
            "a\nb\tc", "x\ty\nz", "S\nN", 1_700_000_000_000L, 20, 8, 1, 0, 0.0, 3.0, 0.0, LongArray(8),
            listOf(RcspgSample(1_700_000_020_000L, 20, LongArray(8))),
        )
        val back = RcspgFormat.read(RcspgFormat.toString(f))
        assertThat(back.samples).hasSize(1)
        assertThat(back.name).doesNotContain("\n")
    }
}

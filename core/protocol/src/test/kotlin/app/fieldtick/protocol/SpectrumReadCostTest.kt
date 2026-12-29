package app.fieldtick.protocol

import app.fieldtick.protocol.sim.Scenarios
import app.fieldtick.protocol.sim.SimulatedRadiacode
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.math.ceil
import kotlin.random.Random

/**
 * What a periodic spectrum read (the spectrum along the walk, docs/design/SPECTRUM_ANALYSIS.md) costs on the link,
 * measured on the byte-level simulator: the size of the format-1 reply for a spectrum accumulated over a walk, the number
 * of notifications that is at the default 20-byte payload and at a negotiated 244-byte one, and the guarantee that
 * live readings are only *delayed* by a read, never lost (the detector buffers its records until DATA_BUF is read).
 * The simulator has no BLE timing model: the time estimates are bytes / throughput and must be confirmed on a real RC-110.
 */
class SpectrumReadCostTest {
    private var now = 1_000_000L

    private fun sim(cps: Double) = SimulatedRadiacode(Scenarios.constant(cps), { now }, Random(42))

    private suspend fun replyBytes(client: RadiacodeClient): Int = client.readVirtualString(VS.SPECTRUM, bulk = true).size

    /** A walk spectrum of [total] counts: a falling continuum (soft ground radiation) with Poisson-like noise, 1024 channels. */
    private fun accumulated(total: Long, rnd: Random): LongArray {
        val w = DoubleArray(1024) { Math.exp(-it / 220.0) + if (it in 470..500) 0.05 else 0.0 }
        val sum = w.sum()
        return LongArray(1024) { i ->
            val mean = total * w[i] / sum
            (mean + Math.sqrt(mean) * (rnd.nextDouble() + rnd.nextDouble() + rnd.nextDouble() - 1.5) * 2).toLong().coerceAtLeast(0)
        }
    }

    @Test fun replySizeGrowsOnlyWithTheAccumulatedCountsAndStaysSmall() {
        val table = StringBuilder("accumulated | reply bytes | notifications @20 B | @244 B\n")
        val sizes = HashMap<String, Int>()
        for ((label, total) in listOf(
            "1 min, 5 cps (300 counts)" to 300L, "20 min, 5 cps (6 k)" to 6_000L, "1 h, 5 cps (18 k)" to 18_000L,
            "4 h, 5 cps (72 k)" to 72_000L, "1 h, 40 cps (144 k)" to 144_000L, "4 h, 40 cps (576 k)" to 576_000L,
        )) {
            val bytes = SpectrumDecoder.encodeV1(60, 0f, 3f, 0f, accumulated(total, Random(42))).size
            sizes[label] = bytes
            table.append("$label | $bytes | ${ceil((bytes + 8) / 20.0).toInt()} | ${ceil((bytes + 8) / 244.0).toInt()}\n")
        }
        println(table)
        // Format 1 groups runs of small deltas: far below the 4 KiB of the raw u32 format, growing only slowly with the counts.
        assertThat(sizes.getValue("1 h, 5 cps (18 k)")).isLessThan(2_600)
        assertThat(sizes.getValue("4 h, 40 cps (576 k)")).isLessThan(4_200)
        assertThat(sizes.getValue("4 h, 40 cps (576 k)")).isGreaterThan(sizes.getValue("1 min, 5 cps (300 counts)"))
    }

    @Test fun theSimulatorsReplyIsTheSameOrderOfSize() = runTest {
        val client = RadiacodeClient(sim(5.0))
        client.handshake()
        now += 3_600_000L
        client.readDataBuf()
        assertThat(replyBytes(client)).isIn(com.google.common.collect.Range.closed(500, 4_200))
    }

    @Test fun aSpectrumReadBetweenPollsDelaysButNeverLosesLiveRecords() = runTest {
        val client = RadiacodeClient(sim(30.0))
        client.handshake()
        now += 1_000
        client.readDataBuf()
        now += 5_000
        // The poll loop waits behind this read; meanwhile the detector keeps buffering its records.
        client.readSpectrum()
        now += 1_000
        val records = client.readDataBuf().records.filterIsInstance<DataRecord.RealTime>()
        assertThat(records.size).isAtLeast(6)
    }

    @Test fun consecutiveSpectraDifferByTheCountsOfTheIntervalAndItsDuration() = runTest {
        val client = RadiacodeClient(sim(50.0))
        client.handshake()
        now += 20_000
        client.readDataBuf()
        val first = client.readSpectrum()
        now += 20_000
        client.readDataBuf()
        val second = client.readSpectrum()
        assertThat(second.durationS - first.durationS).isIn(com.google.common.collect.Range.closed(19L, 21L))
        val delta = second.counts.indices.sumOf { second.counts[it] - first.counts[it] }
        assertThat(delta).isIn(com.google.common.collect.Range.closed(600L, 1_400L)) // 50 cps x 20 s, Poisson
        assertThat(second.counts.indices.all { second.counts[it] >= first.counts[it] }).isTrue()
    }
}

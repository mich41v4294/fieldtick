package app.fieldtick.detector.opengamma

import app.fieldtick.detector.framing.DelimiterFramer
import app.fieldtick.detector.framing.FramerOutput
import app.fieldtick.detector.testkit.SimulatedStreamPeer
import app.fieldtick.detector.testkit.StreamPeerLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * In-memory simulator of an Open Gamma Detector over USB CDC, driven by virtual time.
 */
class FakeOpenGamma(
    private val scope: CoroutineScope,
    private val cps: Double = 25.0,
    val channels: Int = OpenGammaProtocol.DEFAULT_CHANNELS,
    private val random: Random = Random(42),
    private val firmware: String = "4.2.0",
    private val serial: String = "OGD-SIM-001",
    private val autoStream: Boolean = true,
) : SimulatedStreamPeer {
    private lateinit var link: StreamPeerLink
    private val rxFramer = DelimiterFramer(maxLength = 4096)
    private var job: Job? = null

    val histogram = LongArray(channels)
    var mode: OpenGammaProtocol.Mode = OpenGammaProtocol.Mode.ENERGY
    var outputMode: OpenGammaProtocol.OutputMode = OpenGammaProtocol.OutputMode.OFF
    @Volatile var truncateNextSpectrum = false

    override fun attach(link: StreamPeerLink) {
        this.link = link
        // Seed a modest peak around bin 662 so spectra are non-trivial.
        if (channels > 700) {
            histogram[662] = 40
            histogram[661] = 18
            histogram[663] = 20
        }
        job = scope.launch {
            while (isActive) {
                delay(1_000)
                addRandomCounts(cps)
                if (autoStream) {
                    when (outputMode) {
                        OpenGammaProtocol.OutputMode.SPECTRUM -> sendSpectrum()
                        OpenGammaProtocol.OutputMode.EVENTS -> sendEvents(cps.toInt().coerceAtLeast(1))
                        OpenGammaProtocol.OutputMode.OFF -> Unit
                    }
                }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    override suspend fun onWrite(data: ByteArray) {
        for (out in rxFramer.feed(data)) {
            if (out is FramerOutput.Frame) handleCommand(String(out.bytes, Charsets.US_ASCII).trim())
        }
    }

    private fun handleCommand(cmd: String) {
        when (cmd) {
            OpenGammaProtocol.CMD_READ_INFO -> sendLines(
                "Firmware: $firmware",
                "Hardware: Pico 2 Rev 4.2",
                "Serial: $serial",
                "Mode: ${mode.wireValue}",
                "Output: ${outputMode.wireValue}",
                "Channels: $channels",
            )
            OpenGammaProtocol.CMD_READ_SETTINGS -> sendLines(
                "baseline: on",
                "averaging: 1",
                "tickrate: 1",
                "ticker: off",
            )
            OpenGammaProtocol.CMD_READ_SPECTRUM -> sendSpectrum()
            OpenGammaProtocol.CMD_SET_MODE_GEIGER -> mode = OpenGammaProtocol.Mode.GEIGER
            OpenGammaProtocol.CMD_SET_MODE_ENERGY -> mode = OpenGammaProtocol.Mode.ENERGY
            OpenGammaProtocol.CMD_SET_OUT_EVENTS -> outputMode = OpenGammaProtocol.OutputMode.EVENTS
            OpenGammaProtocol.CMD_SET_OUT_SPECTRUM -> outputMode = OpenGammaProtocol.OutputMode.SPECTRUM
            OpenGammaProtocol.CMD_SET_OUT_OFF -> outputMode = OpenGammaProtocol.OutputMode.OFF
            OpenGammaProtocol.CMD_RESET_SPECTRUM -> histogram.fill(0L)
        }
    }

    private fun sendLines(vararg lines: String) {
        link.send((lines.joinToString("\n") + "\n").toByteArray(Charsets.US_ASCII))
    }

    fun sendSpectrum() {
        val sb = StringBuilder(channels * 3)
        for (c in histogram) {
            sb.append(c).append(';')
        }
        sb.append('\n')
        val bytes = sb.toString().toByteArray(Charsets.US_ASCII)
        if (truncateNextSpectrum) {
            truncateNextSpectrum = false
            link.send(bytes.copyOf(bytes.size / 3))
        } else {
            link.send(bytes)
        }
    }

    private fun sendEvents(n: Int) {
        val sb = StringBuilder(n * 5)
        repeat(n) {
            val bin = if (random.nextDouble() < 0.3 && channels > 700) 662 + random.nextInt(-5, 6) else random.nextInt(channels)
            sb.append(bin).append(';')
        }
        sb.append('\n')
        link.send(sb.toString().toByteArray(Charsets.US_ASCII))
    }

    private fun addRandomCounts(mean: Double) {
        // Simple reproducible spread around `mean` counts per second.
        val jitter = ((random.nextDouble() - 0.5) * 0.2 * mean).toInt()
        val n = (mean.toInt() + jitter).coerceAtLeast(1)
        repeat(n) {
            val bin = if (random.nextDouble() < 0.35 && channels > 700) 662 + random.nextInt(-3, 4) else random.nextInt(channels)
            histogram[bin]++
        }
    }
}

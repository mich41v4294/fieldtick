package app.fieldtick.detector.scinticore

import app.fieldtick.detector.PeripheralLink
import app.fieldtick.detector.SimulatedPeripheral
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.exp
import kotlin.random.Random

/**
 * Simulated ScintiCore WIM (ESP32-C6) BLE peripheral speaking the real [ScintiCoreWim] GATT
 * behavior, for tests and the developer-mode simulator:
 *
 * - 1 Hz 7-byte telemetry notifications (cps, dose µSv/h, battery %) once attached;
 * - readable hardware stats (temperature, bias — 0.0 V, faithfully reproducing the WIM firmware
 *   known issue that `$RBV` is never polled) and readable/writable detector/UI config, persisted
 *   in this instance like the real NVS/EEPROM stores;
 * - spectrum requests answered with MTU-sized chunks (`maxChannelsForMtu`), paced 15 ms apart
 *   exactly like `ble_app_task`, for any requested `[start, len]`;
 * - one-shot clear-spectrum command, click-stream notifications while `ble_clicks_enabled` is set
 *   (one per indicator-divider-th count, capped so the sim stays sane), and the graceful
 *   power-off: a ~3 s countdown, then the link drops.
 *
 * Its dose rate is `cps / [ScintiCoreCommon.CPS_PER_MICRO_SV_H]`, matching the driver profile's
 * placeholder sensitivity so simulated sessions stay self-consistent.
 *
 * Fault injection for tests: [truncateNextTelemetry] (the next telemetry notification arrives
 * half-sized), [stop].
 */
class ScintiCoreWimSimulator(
    private val scope: CoroutineScope,
    private val cps: Double = 40.0,
    private val random: Random = Random(1),
) : SimulatedPeripheral {

    // ---- simulated device state (NVS / DPU EEPROM equivalents) ------------------------------------------------

    var uiConfig = ScintiCoreWim.UiConfig(
        beepEnabled = true,
        clickEnabled = true,
        histogramLogScale = false,
        displaySleepEnabled = true,
        bleClicksEnabled = true,
    )
        private set

    var detConfig = ScintiCoreWim.DetectorConfig(
        buzzerEnabled = false,
        vibratorEnabled = false,
        energyMultKeVPerChannel = 1.0,
        energyOffsetKeV = 0,
        indicatorDivider = 10,
    )
        private set

    var batteryPct = 83
    var temperatureC = 22.4

    /** The real WIM reports 0.0 V here until its firmware polls `$RBV` (known issue). */
    var biasVolts = 0.0

    /** 4096-channel histogram with a Cs-137-shaped peak at channel 662. */
    val histogram = LongArray(ScintiCoreWim.CHANNELS).also { h ->
        for (i in 100 until 1500) if (i != 662) h[i] = random.nextInt(0, 40).toLong()
        h[662] = 50_000
    }

    // ---- observability for tests ---------------------------------------------------------------------------------

    var telemetryPushes = 0
        private set
    var clicksSent = 0
        private set
    var spectrumChunksSent = 0
        private set
    var spectrumTransfersCompleted = 0
        private set
    var clearCount = 0
        private set
    var uiWrites = 0
        private set
    var detConfigWrites = 0
        private set
    var powerOffRequested = false
        private set
    var poweredOff = false
        private set

    /** The next telemetry notification is delivered truncated (half the bytes). */
    var truncateNextTelemetry = false

    private lateinit var link: PeripheralLink
    private var job: Job? = null

    override fun attach(link: PeripheralLink) {
        this.link = link
        job = scope.launch {
            while (true) {
                delay(1_000)
                val sample = poisson(cps)
                accumulate(sample)
                telemetryPushes++
                pushTelemetry(
                    ScintiCoreWim.Telemetry(
                        cps = sample,
                        doseMicroSvH = sample / ScintiCoreCommon.CPS_PER_MICRO_SV_H,
                        batteryPct = batteryPct,
                    )
                )
                // Click stream: the DPU fires one burst per indicator-divider-th count; the WIM ISR
                // lockout turns each burst into one notification. Capped so the sim stays sane.
                if (uiConfig.bleClicksEnabled && sample > 0) {
                    val clicks = minOf(sample / maxOf(1, detConfig.indicatorDivider), 20)
                    repeat(clicks) {
                        link.notify(ScintiCoreWim.CLICK_STREAM, byteArrayOf(1))
                        clicksSent++
                    }
                }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    private fun accumulate(sample: Int) {
        // Most counts land in the 662-keV peak, the rest spread over the low-energy continuum.
        histogram[662] += (sample * 0.8).toLong()
        repeat((sample * 0.2).toInt()) { histogram[random.nextInt(50, 2000)]++ }
    }

    private fun pushTelemetry(t: ScintiCoreWim.Telemetry) {
        var bytes = ScintiCoreWim.encodeTelemetry(t)
        if (truncateNextTelemetry) {
            truncateNextTelemetry = false
            bytes = bytes.copyOf(bytes.size / 2)
        }
        link.notify(ScintiCoreWim.TELEMETRY, bytes)
    }

    override suspend fun onWrite(characteristic: UUID, chunk: ByteArray) {
        when (characteristic) {
            ScintiCoreWim.UI_CONFIG -> {
                ScintiCoreWim.decodeUiConfig(chunk)?.let { uiConfig = it; uiWrites++ }
            }
            ScintiCoreWim.DET_CONFIG -> {
                ScintiCoreWim.decodeDetectorConfig(chunk)?.let { detConfig = it; detConfigWrites++ }
            }
            ScintiCoreWim.CMD -> {
                if (chunk.isNotEmpty() && chunk[0] == ScintiCoreWim.CMD_CLEAR_SPECTRUM) {
                    histogram.fill(0)
                    clearCount++
                }
            }
            ScintiCoreWim.SPEC_REQ -> {
                if (chunk.size < 4) return
                val start = (chunk[0].toInt() and 0xFF) or ((chunk[1].toInt() and 0xFF) shl 8)
                val len = (chunk[2].toInt() and 0xFF) or ((chunk[3].toInt() and 0xFF) shl 8)
                if (start < 0 || start >= ScintiCoreWim.CHANNELS || len <= 0 || start + len > ScintiCoreWim.CHANNELS) return
                scope.launch { transferSpectrum(start, len) }
            }
            ScintiCoreWim.POWER -> {
                if (chunk.isNotEmpty() && chunk[0] == ScintiCoreWim.POWER_OFF) requestPowerOff()
            }
            else -> Unit // the real device rejects writes to the remaining characteristics
        }
    }

    override fun onRead(characteristic: UUID): ByteArray? = when (characteristic) {
        ScintiCoreWim.HW_STATS -> ScintiCoreWim.encodeHardwareStats(ScintiCoreWim.HardwareStats(temperatureC, biasVolts))
        ScintiCoreWim.DET_CONFIG -> ScintiCoreWim.encodeDetectorConfig(detConfig)
        ScintiCoreWim.UI_CONFIG -> ScintiCoreWim.encodeUiConfig(uiConfig)
        else -> null
    }

    /** MTU-sized chunks, 15 ms apart — the firmware's `ble_app_task` pacing. */
    private suspend fun transferSpectrum(start: Int, len: Int) {
        var sent = 0
        while (sent < len) {
            val n = minOf(ScintiCoreWim.maxChannelsForMtu(link.mtu), len - sent)
            link.notify(ScintiCoreWim.SPEC_DATA, ScintiCoreWim.encodeSpectrumChunk(start + sent, histogram.copyOfRange(start + sent, start + sent + n)))
            spectrumChunksSent++
            sent += n
            if (sent < len) delay(15)
        }
        spectrumTransfersCompleted++
    }

    /** Graceful shutdown: ~3 s "TURNING OFF" countdown, then battery power is cut. */
    private fun requestPowerOff() {
        if (powerOffRequested) return
        powerOffRequested = true
        scope.launch {
            delay(3_000)
            poweredOff = true
            link.disconnect("powered off")
        }
    }

    private fun poisson(lambda: Double): Int {
        if (lambda <= 0.0) return 0
        val l = exp(-lambda)
        var k = 0
        var p = 1.0
        do {
            k++; p *= random.nextDouble()
        } while (p > l && k < 10_000)
        return k - 1
    }
}
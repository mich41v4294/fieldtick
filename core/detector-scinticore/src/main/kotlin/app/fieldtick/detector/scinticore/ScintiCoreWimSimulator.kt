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
 * - spectrum requests answered **from the WIM's 4096-channel cache** with MTU-sized chunks
 *   (`maxChannelsForMtu`), paced 15 ms apart exactly like `ble_app_task`: the firmware's
 *   `detector_refresh_task` refreshes only one 128-channel `$RHB` block per second, so a full
 *   cache sweep takes 32 s — this sim mirrors that (the cache is warmed at attach, then one block
 *   rotates in per tick). `$SCH` zeroes only the simulated DPU histogram ([histogram]); the cache
 *   keeps serving the pre-clear counts until those blocks are refreshed, like the real device;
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
        // Like the firmware: ble_clicks_enabled boots OFF and is not persisted — a client must enable it explicitly.
        bleClicksEnabled = false,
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

    /** The real WIM never writes the bias field of characteristic 0003, so it always reads 0.0 V. */
    var biasVolts = 0.0

    /**
     * The simulated DPU's live 4096-channel histogram (Cs-137-shaped peak at channel 661, i.e. 661.7 keV): the
     * counts accumulate here and `$SCH` zeroes *this* array only. The WIM copies it into
     * [spectrumCache] one 128-channel block per second, exactly like the firmware's
     * `detector_refresh_task` polling `$RHB`.
     */
    val histogram = LongArray(ScintiCoreWim.CHANNELS).also { h ->
        // 1 keV per channel, lower-edge convention: 661.7 keV falls in channel 661 ([661, 662) keV).
        for (i in 100 until 1500) if (i != 661) h[i] = random.nextInt(0, 40).toLong()
        h[661] = 50_000
    }

    /**
     * The WIM's spectrum cache — what `SPEC_REQ` actually serves. Warm at attach (the real WIM has
     * been refreshing since power-on), then one 128-channel block per tick rotates in from
     * [histogram]; a full sweep therefore takes [ScintiCoreWim.BLOCKS] seconds. After `$SCH` the
     * cache keeps serving the pre-clear counts until its blocks are refreshed, mirroring the
     * firmware (which forwards `$SCH` to the DPU but does not zero its own cache).
     */
    val spectrumCache = LongArray(ScintiCoreWim.CHANNELS)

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

    /**
     * The DPU stopped answering: the WIM's cache of characteristic 0004 then holds its failure
     * sentinels (`en_mult = -1.0`, `en_offset = 65535`, `indicator_divider = 65535`), as in `detector.c`.
     */
    var dpuUnreachable = false

    /** When false, [HW_STATS] reads are rejected — like firmware without the characteristic. */
    var hwStatsReadable = true

    private lateinit var link: PeripheralLink
    private var job: Job? = null
    private var nextBlock = 0

    override fun attach(link: PeripheralLink) {
        this.link = link
        // The real WIM's cache is already warm by the time an app connects (it refreshes since
        // power-on); seeding it here keeps tests deterministic without a 32 s wait.
        histogram.copyInto(spectrumCache)
        job = scope.launch {
            while (true) {
                delay(1_000)
                val sample = poisson(cps)
                accumulate(sample)
                // detector_refresh_task: one of the 32 histogram blocks per second, not all 4096.
                val block = nextBlock
                nextBlock = (nextBlock + 1) % ScintiCoreWim.BLOCKS
                val from = block * ScintiCoreProtocol.BLOCK_CHANNELS
                histogram.copyInto(spectrumCache, from, from, from + ScintiCoreProtocol.BLOCK_CHANNELS)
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

    /** Stops the 1 Hz push loop (idempotent). */
    fun stop() {
        job?.cancel()
        job = null
    }

    /** The link is gone for good: stop the push loop so it cannot outlive the session. */
    override fun detach() = stop()

    private fun accumulate(sample: Int) {
        // Most counts land in the 661.7-keV peak (channel 661), the rest spread over the low-energy continuum.
        histogram[661] += (sample * 0.8).toLong()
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
                ScintiCoreWim.decodeDetectorConfig(chunk)?.let { c ->
                    // The WIM forwards (uint32_t)(f * 1000.f) as $SEM and a u16 offset as $SEO; the DPU then
                    // stores/reads back the slope through its own float truncation.
                    val milli = (c.energyMultKeVPerChannel.toFloat() * 1000f).toLong()
                    detConfig = c.copy(
                        energyMultKeVPerChannel = ScintiCoreProtocol.multiplierReadback(milli) / 1000.0,
                        energyOffsetKeV = c.energyOffsetKeV and 0xFFFF,
                    )
                    detConfigWrites++
                }
            }
            ScintiCoreWim.CMD -> {
                if (chunk.isNotEmpty() && chunk[0] == ScintiCoreWim.CMD_CLEAR_SPECTRUM) {
                    // The firmware forwards $SCH to the DPU (zeroing *its* histogram) but does not
                    // zero the WIM's own cache — it drains as the per-second block refresh runs.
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
        ScintiCoreWim.HW_STATS ->
            if (hwStatsReadable) ScintiCoreWim.encodeHardwareStats(ScintiCoreWim.HardwareStats(temperatureC, biasVolts)) else null
        ScintiCoreWim.DET_CONFIG -> ScintiCoreWim.encodeDetectorConfig(
            if (dpuUnreachable) {
                detConfig.copy(energyMultKeVPerChannel = -1.0, energyOffsetKeV = ScintiCoreWim.UNKNOWN_U16, indicatorDivider = ScintiCoreWim.UNKNOWN_U16)
            } else detConfig
        )
        ScintiCoreWim.UI_CONFIG -> ScintiCoreWim.encodeUiConfig(uiConfig)
        else -> null
    }

    /** MTU-sized chunks from the WIM cache, 15 ms apart — the firmware's `ble_app_task` pacing. */
    private suspend fun transferSpectrum(start: Int, len: Int) {
        var sent = 0
        while (sent < len) {
            val n = minOf(ScintiCoreWim.maxChannelsForMtu(link.mtu), len - sent)
            link.notify(ScintiCoreWim.SPEC_DATA, ScintiCoreWim.encodeSpectrumChunk(start + sent, spectrumCache.copyOfRange(start + sent, start + sent + n)))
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
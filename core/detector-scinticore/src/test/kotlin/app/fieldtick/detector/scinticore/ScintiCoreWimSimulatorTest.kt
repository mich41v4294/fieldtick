package app.fieldtick.detector.scinticore

import app.fieldtick.detector.LoopbackGattTransport
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.random.Random

/** The WIM simulator must behave like the real peripheral: chunk pacing, click gating, power-off. */
class ScintiCoreWimSimulatorTest {

    private class Harness(val scope: TestScope, mtu: Int, cps: Double = 40.0) {
        val fake = ScintiCoreWimSimulator(scope.backgroundScope, cps, Random(5))
        val transport = LoopbackGattTransport(ScintiCoreWim.profile(), fake, mtu = mtu, peerAddress = "SIM")

        fun advance(ms: Long) {
            scope.advanceTimeBy(ms)
            scope.runCurrent()
        }
    }

    @Test
    fun telemetryIsPushedAtOneHertz() = runTest {
        val h = Harness(this, mtu = 512)
        h.advance(5_500)
        assertThat(h.fake.telemetryPushes).isAtLeast(4)
        assertThat(h.fake.telemetryPushes).isAtMost(6)
    }

    @Test
    fun spectrumChunksRespectTheNegotiatedMtu() = runTest {
        val h = Harness(this, mtu = 512)
        // drive one transfer through a real connection-less write by using the driver path:
        val connection = ScintiCoreDriver().create(h.transport, app.fieldtick.detector.DriverEnvironment())
        connection.handshake()
        val s = connection.execute(app.fieldtick.detector.DetectorCommand.ReadSpectrum(false))
        assertThat(s.channels).isEqualTo(4096)
        assertThat(h.fake.spectrumChunksSent).isEqualTo(33)
        assertThat(h.fake.spectrumTransfersCompleted).isEqualTo(1)
    }

    @Test
    fun tinyMtuMeansMoreSmallerChunks() = runTest {
        val h = Harness(this, mtu = 23)
        val connection = ScintiCoreDriver().create(h.transport, app.fieldtick.detector.DriverEnvironment())
        connection.handshake()
        connection.execute(app.fieldtick.detector.DetectorCommand.ReadSpectrum(false))
        assertThat(h.fake.spectrumChunksSent).isEqualTo(1024) // 4 channels per notification at MTU 23
    }

    @Test
    fun clicksAreGatedByBleClicksEnabled() = runTest {
        val h = Harness(this, mtu = 512, cps = 60.0)
        // the WIM boots with the click stream off (ble_clicks_enabled is not persisted): nothing is sent yet
        h.advance(3_000)
        assertThat(h.fake.clicksSent).isEqualTo(0)
        // a client switches it on through the real GATT write path
        h.transport.write(
            ScintiCoreWim.encodeUiConfig(h.fake.uiConfig.copy(bleClicksEnabled = true)),
            app.fieldtick.detector.Channel.Gatt(ScintiCoreWim.UI_CONFIG),
        )
        h.advance(3_000)
        assertThat(h.fake.clicksSent).isGreaterThan(0)
        val connection = ScintiCoreDriver().create(h.transport, app.fieldtick.detector.DriverEnvironment())
        connection.handshake()
        connection.execute(app.fieldtick.detector.DetectorCommand.SetSoundEnabled(false)) // unrelated flag check below
        h.advance(500)
        val before = h.fake.clicksSent
        // turn the click *stream* off through the UI config characteristic
        h.transport.write(
            ScintiCoreWim.encodeUiConfig(h.fake.uiConfig.copy(bleClicksEnabled = false)),
            app.fieldtick.detector.Channel.Gatt(ScintiCoreWim.UI_CONFIG),
        )
        h.advance(3_000)
        assertThat(h.fake.clicksSent).isEqualTo(before)
    }

    @Test
    fun powerOffDropsTheLinkAfterAboutThreeSeconds() = runTest {
        val h = Harness(this, mtu = 512)
        var disconnected = false
        h.transport.setLinkListener { ev ->
            if (ev is app.fieldtick.detector.TransportEvent.Disconnected) disconnected = true
        }
        h.transport.write(byteArrayOf(ScintiCoreWim.POWER_OFF), app.fieldtick.detector.Channel.Gatt(ScintiCoreWim.POWER))
        h.advance(2_000)
        assertThat(disconnected).isFalse()
        assertThat(h.fake.powerOffRequested).isTrue()
        h.advance(2_000)
        assertThat(disconnected).isTrue()
        assertThat(h.fake.poweredOff).isTrue()
    }

    @Test
    fun clearCommandZerosTheDpuHistogramButNotTheWimCache() = runTest {
        val h = Harness(this, mtu = 512, cps = 0.0) // no new counts, so the drained cache is exactly zero
        h.transport.write(byteArrayOf(ScintiCoreWim.CMD_CLEAR_SPECTRUM), app.fieldtick.detector.Channel.Gatt(ScintiCoreWim.CMD))
        h.advance(100)
        assertThat(h.fake.clearCount).isEqualTo(1)
        assertThat(h.fake.histogram.all { it == 0L }).isTrue() // DPU side zeroed...
        assertThat(h.fake.spectrumCache.any { it != 0L }).isTrue() // ...WIM cache not (firmware forwards $SCH only)
        // The cache drains as the per-second block refresh runs: a full 32-block sweep zeroes it.
        h.advance(32_500)
        assertThat(h.fake.spectrumCache.all { it == 0L }).isTrue()
    }

    @Test
    fun theSpectrumCacheRefreshesOneBlockPerSecond() = runTest {
        val h = Harness(this, mtu = 512, cps = 0.0)
        // Warm at attach: the whole histogram is available immediately (the real WIM has been
        // refreshing since power-on by the time an app connects).
        assertThat(h.fake.spectrumCache.contentEquals(h.fake.histogram)).isTrue()
        // Move counts in the DPU histogram directly, then run one tick: only the first block
        // (nextBlock starts at 0) rotates into the cache, like detector_refresh_task's
        // one-of-32-blocks-per-second polling.
        h.fake.histogram[0] = 777_777
        h.fake.histogram[4095] = 888_888
        h.advance(1_200)
        assertThat(h.fake.spectrumCache[0]).isEqualTo(777_777L)
        assertThat(h.fake.spectrumCache[4095]).isEqualTo(0L) // block 31 not refreshed yet
        // After a full sweep (32 blocks) everything has cycled through.
        h.advance(31_500)
        assertThat(h.fake.spectrumCache[4095]).isEqualTo(888_888L)
    }

    @Test
    fun droppingTheLinkDetachesTheSimulatorAndStopsTheLoop() = runTest {
        val h = Harness(this, mtu = 512)
        h.advance(2_500)
        val pushes = h.fake.telemetryPushes
        assertThat(pushes).isGreaterThan(0)
        h.transport.drop("test drop")
        h.advance(5_000)
        assertThat(h.fake.telemetryPushes).isEqualTo(pushes) // detach() stopped the 1 Hz loop
    }

    @Test
    fun closingTheTransportDetachesTheSimulator() = runTest {
        val h = Harness(this, mtu = 512)
        h.advance(1_500)
        h.transport.close()
        val pushes = h.fake.telemetryPushes
        h.advance(5_000)
        assertThat(h.fake.telemetryPushes).isEqualTo(pushes)
        assertThat(h.transport.disconnectedReason).isNotNull()
    }

    @Test
    fun closingTheSimulatorConnectionStopsThePushLoop() = runTest {
        // The simulator driver ties the transport's lifetime to the connection: a session that
        // closes its connection must not leave the push loop running for the process lifetime.
        val sim = ScintiCoreWimSimulator(backgroundScope, random = Random(5))
        val transport = LoopbackGattTransport(ScintiCoreWim.profile(), sim, mtu = 512, peerAddress = "SIM")
        val connection = ScintiCoreSimulatorDriver().create(transport, app.fieldtick.detector.DriverEnvironment())
        connection.handshake()
        advanceTimeBy(2_500)
        runCurrent()
        assertThat(sim.telemetryPushes).isGreaterThan(0)
        connection.close()
        val pushes = sim.telemetryPushes
        advanceTimeBy(5_000)
        runCurrent()
        assertThat(sim.telemetryPushes).isEqualTo(pushes) // the loop died with the connection
        assertThat(transport.disconnectedReason).isNotNull()
    }

    @Test
    fun configWritesPersistLikeNvs() = runTest {
        val h = Harness(this, mtu = 512)
        val connection = ScintiCoreDriver().create(h.transport, app.fieldtick.detector.DriverEnvironment())
        connection.handshake()
        connection.execute(app.fieldtick.detector.DetectorCommand.SetSoundEnabled(false))
        assertThat(h.fake.uiConfig.clickEnabled).isFalse()
        assertThat(h.fake.uiConfig.beepEnabled).isTrue() // untouched
        // detector config write path (through restore would need calibration flags; write directly)
        h.transport.write(
            ScintiCoreWim.encodeDetectorConfig(
                h.fake.detConfig.copy(energyMultKeVPerChannel = 2.5, energyOffsetKeV = 12, indicatorDivider = 4)
            ),
            app.fieldtick.detector.Channel.Gatt(ScintiCoreWim.DET_CONFIG),
        )
        h.advance(100)
        assertThat(h.fake.detConfig.energyMultKeVPerChannel).isWithin(1e-6).of(2.5)
        assertThat(h.fake.detConfig.energyOffsetKeV).isEqualTo(12)
        assertThat(h.fake.detConfig.indicatorDivider).isEqualTo(4)
        assertThat(h.fake.detConfigWrites).isEqualTo(1)
    }
}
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
        h.advance(3_000)
        assertThat(h.fake.clicksSent).isGreaterThan(0)
        // disable via the real GATT write path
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
    fun clearCommandZerosTheHistogram() = runTest {
        val h = Harness(this, mtu = 512)
        h.transport.write(byteArrayOf(ScintiCoreWim.CMD_CLEAR_SPECTRUM), app.fieldtick.detector.Channel.Gatt(ScintiCoreWim.CMD))
        h.advance(100)
        assertThat(h.fake.clearCount).isEqualTo(1)
        assertThat(h.fake.histogram.all { it == 0L }).isTrue()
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
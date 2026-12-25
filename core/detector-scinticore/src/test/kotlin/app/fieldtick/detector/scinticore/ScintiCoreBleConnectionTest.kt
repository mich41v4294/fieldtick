package app.fieldtick.detector.scinticore

import app.fieldtick.detector.Capability
import app.fieldtick.detector.DetectorClock
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DetectorIdentity
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DetectorSpectrum
import app.fieldtick.detector.DetectorStateException
import app.fieldtick.detector.DetectorTimeoutException
import app.fieldtick.detector.DeviceSettingsSnapshot
import app.fieldtick.detector.DiagnosticSectionId
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.LoopbackGattTransport
import app.fieldtick.detector.RestoreStatus
import app.fieldtick.detector.SettingVerifyException
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.random.Random

/** Focused behaviour tests of the ScintiCore WIM BLE connection against [ScintiCoreWimSimulator]. */
class ScintiCoreBleConnectionTest {

    private class Rig(val scope: TestScope, cps: Double = 40.0, mtu: Int = 512) {
        val fake = ScintiCoreWimSimulator(scope.backgroundScope, cps, Random(2))
        val transport = LoopbackGattTransport(ScintiCoreWim.profile(), fake, mtu = mtu, peerAddress = "D0:00:00:00:00:42")
        val clock = object : DetectorClock {
            override fun elapsedMs() = scope.testScheduler.currentTime
            override fun wallMs() = 1_798_027_200_000L + scope.testScheduler.currentTime
        }
        val connection = ScintiCoreDriver().create(transport, DriverEnvironment(clock))
        val events = mutableListOf<DetectorEvent>()
        var failure: Throwable? = null
        fun collect() {
            scope.backgroundScope.launch {
                try {
                    connection.events().collect { events += it }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    failure = e
                }
            }
        }

        fun advance(ms: Long) {
            scope.advanceTimeBy(ms)
            scope.runCurrent()
        }
    }

    @Test
    fun handshakeYieldsIdentityCapabilitiesAndProfile() = runTest {
        val r = Rig(this)
        val h = r.connection.handshake()
        assertThat(h.identity.model).isEqualTo("ScintiCore V1")
        assertThat(h.identity.vendor).isEqualTo("ScintiCore")
        assertThat(h.identity.serial).isEqualTo("D0:00:00:00:00:42")
        assertThat(h.identity.storageKey).isEqualTo("scinticore:D0:00:00:00:00:42")
        assertThat(h.identity.firmware.first().version).isEqualTo("unreported")
        assertThat(h.identity.simulated).isFalse()
        val caps = h.capabilities
        assertThat(caps.supported).containsAtLeastElementsIn(
            listOf(
                Capability.LIVE_COUNT_RATE, Capability.DOSE_RATE, Capability.INTERVAL_COUNTS, Capability.BATTERY,
                Capability.TEMPERATURE, Capability.PULSE_EVENTS, Capability.SPECTRUM, Capability.SPECTRUM_ACCUMULATED,
                Capability.SPECTRUM_RESET, Capability.SOUND_CONTROL, Capability.SETTINGS_BACKUP,
                Capability.ENERGY_CALIBRATION_WRITE, Capability.POWER_OFF, Capability.DIAGNOSTICS, Capability.FIRMWARE_INFO,
            )
        )
        // The WIM stack does not forward buzzer/vibrator to the DPU (known issue) — never claim them.
        assertThat(Capability.VIBRATION_CONTROL in caps.supported).isFalse()
        assertThat(Capability.LOCATOR_BEEP in caps.supported).isFalse()
        assertThat(caps.spectrum!!.channels).isEqualTo(4096)
        assertThat(h.profile.channels).isEqualTo(4096)
        assertThat(h.profile.cpsPerMicroSvH).isEqualTo(ScintiCoreCommon.CPS_PER_MICRO_SV_H)
        assertThat(r.connection.firmwareManager).isNull()
    }

    @Test
    fun telemetryBecomesHonestReadingsAndBatteryStatus() = runTest {
        val r = Rig(this)
        r.connection.handshake()
        r.collect()
        r.advance(12_500)
        val readings = r.events.filterIsInstance<DetectorEvent.Reading>()
        assertThat(readings.size).isAtLeast(10)
        assertThat(readings.all { it.cps != null && it.cps!! >= 0.0 }).isTrue()
        assertThat(readings.all { it.doseRateMicroSvH != null && it.doseRateMicroSvH!! >= 0.0 }).isTrue()
        assertThat(readings.all { it.counts != null && it.intervalMs == 1_000L }).isTrue()
        // dose follows the simulator's sensitivity so the app's derived rate stays consistent
        val last = readings.last()
        assertThat(last.doseRateMicroSvH!!).isWithin(1e-6).of(last.cps!! / ScintiCoreCommon.CPS_PER_MICRO_SV_H) // f32 on the wire
        val statuses = r.events.filterIsInstance<DetectorEvent.Status>()
        assertThat(statuses).isNotEmpty()
        assertThat(statuses.first().batteryPct).isEqualTo(83)
        assertThat(r.failure).isNull()
    }

    @Test
    fun clickNotificationsBecomePulseEvents() = runTest {
        val r = Rig(this, cps = 60.0)
        r.connection.handshake()
        r.collect()
        r.advance(5_000)
        val pulses = r.events.filterIsInstance<DetectorEvent.Pulses>()
        assertThat(pulses).isNotEmpty()
        assertThat(pulses.all { it.offsetsNs.size == 1 && it.intervalMs >= 1 }).isTrue()
        assertThat(r.fake.clicksSent).isGreaterThan(0)
    }

    @Test
    fun spectrumTransferAssemblesAllChannelsAtRecommendedMtu() = runTest {
        val r = Rig(this)
        r.connection.handshake()
        val s = r.connection.execute(DetectorCommand.ReadSpectrum(accumulated = false))
        assertThat(s.channels).isEqualTo(4096)
        assertThat(s.totalCounts).isGreaterThan(0L)
        assertThat(s.counts[662]).isGreaterThan(0L) // Cs-137 peak
        assertThat(s.calibration).isEqualTo(listOf(0.0, 1.0))
        assertThat(s.accumulated).isFalse()
        assertThat(s.durationS).isAtLeast(0L)
        // 4096 / 125 = 32.77 → 33 chunks at MTU 512
        assertThat(r.fake.spectrumChunksSent).isEqualTo(33)
        assertThat(r.fake.spectrumTransfersCompleted).isEqualTo(1)
    }

    @Test
    fun spectrumTransferStillCompletesAtThe23ByteMtuFloor() = runTest {
        val r = Rig(this, mtu = 23)
        r.connection.handshake()
        val s = r.connection.execute(DetectorCommand.ReadSpectrum(accumulated = true))
        assertThat(s.channels).isEqualTo(4096)
        assertThat(r.fake.spectrumChunksSent).isEqualTo(1024) // 4 channels per chunk at MTU 23
        assertThat(s.accumulated).isTrue()
    }

    @Test
    fun clearSpectrumZerosTheHistogram() = runTest {
        val r = Rig(this)
        r.connection.handshake()
        assertThat(r.connection.execute(DetectorCommand.ReadSpectrum(false)).totalCounts).isGreaterThan(0L)
        r.connection.execute(DetectorCommand.ResetSpectrum)
        assertThat(r.fake.clearCount).isEqualTo(1)
        val after = r.connection.execute(DetectorCommand.ReadSpectrum(false))
        assertThat(after.totalCounts).isEqualTo(0L)
    }

    @Test
    fun soundSettingWritesAndVerifies() = runTest {
        val r = Rig(this)
        r.connection.handshake()
        assertThat(r.fake.uiConfig.clickEnabled).isTrue()
        r.connection.execute(DetectorCommand.SetSoundEnabled(false))
        assertThat(r.fake.uiConfig.clickEnabled).isFalse()
        assertThat(r.fake.uiWrites).isEqualTo(1)
        // other UI flags survive the 5-byte write
        assertThat(r.fake.uiConfig.beepEnabled).isTrue()
        assertThat(r.fake.uiConfig.bleClicksEnabled).isTrue()
        val settings = r.connection.execute(DetectorCommand.ReadDeviceSettings)
        assertThat(settings.soundOn).isFalse()
    }

    @Test
    fun settingsSnapshotAndCalibrationRestore() = runTest {
        val r = Rig(this)
        r.connection.handshake()
        val settings = r.connection.execute(DetectorCommand.ReadDeviceSettings)
        assertThat(settings.soundOn).isTrue()
        assertThat(settings.energyCalibration).isEqualTo(listOf(0.0, 1.0))
        assertThat(settings.vendorValues["indicator_divider"]).isEqualTo("10")
        assertThat(settings.vendorValues["ble_clicks"]).isEqualTo("true")

        // snapshot round trip
        val snap = DeviceSettingsSnapshot(r.connection.identity!!, 0, settings.toValues())
        val back = DeviceSettingsSnapshot.fromJson(snap.toJson())
        assertThat(back.values).isEqualTo(snap.values)
        val plain = r.connection.execute(DetectorCommand.RestoreSettings(back))
        assertThat(plain.written).isEqualTo(0)
        assertThat(plain.ok).isTrue()

        // confirmed calibration restore on the same unit
        val cal = DeviceSettingsSnapshot(
            r.connection.identity!!, 0,
            mapOf("calibration.a0" to "30", "calibration.a1" to "0.5"),
        )
        val report = r.connection.execute(DetectorCommand.RestoreSettings(cal, includeCalibration = true, confirmCalibration = true))
        assertThat(report.results.filter { it.status == RestoreStatus.WRITTEN }).hasSize(2)
        val after = r.connection.execute(DetectorCommand.ReadDeviceSettings)
        assertThat(after.energyCalibration!![0]).isEqualTo(30.0)
        assertThat(after.energyCalibration!![1]).isWithin(1e-6).of(0.5)
        assertThat(r.fake.detConfig.energyOffsetKeV).isEqualTo(30)

        // a snapshot from another unit is never calibrated onto this one
        val other = DeviceSettingsSnapshot(
            DetectorIdentity("scinticore", "ScintiCore", "ScintiCore V1", "OTHER", emptyList(), storageKey = "scinticore:OTHER"),
            0, mapOf("calibration.a0" to "99"),
        )
        val refused = r.connection.execute(DetectorCommand.RestoreSettings(other, includeCalibration = true, confirmCalibration = true))
        assertThat(refused.results.all { it.status == RestoreStatus.SKIPPED }).isTrue()
        assertThat(r.connection.execute(DetectorCommand.ReadDeviceSettings).energyCalibration!![0]).isEqualTo(30.0)
    }

    @Test
    fun powerOffCompletesTheStreamNormally() = runTest {
        val r = Rig(this)
        r.connection.handshake()
        r.collect()
        r.advance(2_000)
        val result = r.connection.execute(DetectorCommand.PowerOff(confirm = true))
        assertThat(result.acknowledged).isTrue()
        assertThat(r.fake.powerOffRequested).isTrue()
        r.advance(5_000)
        assertThat(r.failure).isNull()
        assertThat(r.events.last()).isInstanceOf(DetectorEvent.PoweredOffByUser::class.java)
        assertThat(r.events.count { it is DetectorEvent.PoweredOffByUser }).isEqualTo(1)
        assertThat(runCatching { r.connection.execute(DetectorCommand.ReadFirmwareInfo) }.exceptionOrNull())
            .isInstanceOf(DetectorStateException::class.java)
    }

    @Test
    fun garbageOnTelemetryIsReportedNotFatal() = runTest {
        val r = Rig(this)
        r.connection.handshake()
        r.collect()
        r.advance(2_000)
        val rnd = Random(7)
        repeat(20) {
            r.transport.inject(rnd.nextBytes(rnd.nextInt(1, 60)))
            r.advance(100)
        }
        val mark = r.events.count { it is DetectorEvent.Reading }
        r.advance(10_000)
        assertThat(r.failure).isNull()
        assertThat(r.events.count { it is DetectorEvent.Reading }).isGreaterThan(mark)
        assertThat(r.events.filterIsInstance<DetectorEvent.LinkDiagnostic>()).isNotEmpty()
    }

    @Test
    fun truncatedTelemetryIsReportedNotFatal() = runTest {
        val r = Rig(this)
        r.connection.handshake()
        r.collect()
        r.advance(1_500)
        r.fake.truncateNextTelemetry = true
        r.advance(10_000)
        assertThat(r.failure).isNull()
        assertThat(r.events.filterIsInstance<DetectorEvent.Reading>().size).isAtLeast(5)
        assertThat(r.events.filterIsInstance<DetectorEvent.LinkDiagnostic>()).isNotEmpty()
    }

    @Test
    fun diagnosticsCoverIdentityFirmwareLiveAndLink() = runTest {
        val r = Rig(this)
        r.connection.handshake()
        r.collect()
        r.advance(3_000)
        val d = r.connection.execute(DetectorCommand.ReadDiagnostics())
        assertThat(d.identity).isEqualTo(r.connection.identity)
        assertThat(d.section(DiagnosticSectionId.IDENTITY)!!.entries).isNotEmpty()
        assertThat(d.section(DiagnosticSectionId.FIRMWARE)!!.entries.map { it.key }).contains("fw.application")
        assertThat(d.section(DiagnosticSectionId.LIVE)!!.entries.map { it.key }).contains("live.cps")
        assertThat(d.section(DiagnosticSectionId.LINK)!!.entries.map { it.key }).contains("link.mtu")
        assertThat(d.firmware!!.components).isNotEmpty()
        // the WIM's bias-read firmware bug is disclosed, not hidden
        val bias = d.section(DiagnosticSectionId.LIVE)!!.entries.firstOrNull { it.key == app.fieldtick.detector.DiagnosticKeys.LIVE_SIPM_BIAS }
        assertThat(bias?.note).isNotNull()
        assertThat(d.errors).isEmpty()
    }

    @Test
    fun linkLossFailsTheStreamAndCommands() = runTest {
        val r = Rig(this)
        r.connection.handshake()
        r.collect()
        r.advance(2_000)
        r.transport.drop("simulated loss")
        r.advance(2_000)
        assertThat(r.failure).isInstanceOf(DetectorLinkLostException::class.java)
        assertThat(runCatching { r.connection.execute(DetectorCommand.ReadFirmwareInfo) }.exceptionOrNull())
            .isInstanceOf(DetectorLinkLostException::class.java)
    }

    @Test
    fun firmwareInfoDisclosesTheUsbOnlyUpdatePath() = runTest {
        val r = Rig(this)
        r.connection.handshake()
        val fw = r.connection.execute(DetectorCommand.ReadFirmwareInfo)
        assertThat(fw.components).isNotEmpty()
        assertThat(fw.details.map { it.key }).contains("fw.update_path")
        assertThat(fw.details.first { it.key == "fw.update_path" }.value).contains("USB")
    }
}
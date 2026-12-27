package app.fieldtick.detector.scinticore

import app.fieldtick.detector.Capability
import app.fieldtick.detector.DetectorClock
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DetectorIdentity
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DetectorProtocolException
import app.fieldtick.detector.DetectorTimeoutException
import app.fieldtick.detector.DeviceSettingsSnapshot
import app.fieldtick.detector.DiagnosticSectionId
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.LinkDiagnosticKind
import app.fieldtick.detector.RestoreStatus
import app.fieldtick.detector.testkit.LoopbackStreamTransport
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.random.Random

/** Focused behaviour tests of the ScintiCore DPU serial connection against [FakeScintiCoreDpu]. */
class ScintiCoreSerialConnectionTest {

    private class Rig(val scope: TestScope, cps: Double = 40.0) {
        val fake = FakeScintiCoreDpu(cps, Random(3))
        val transport = LoopbackStreamTransport(ScintiCoreDriver.DPU_SERIAL_PROFILE, fake, peerAddress = "/dev/ttyUSB-ScintiCore")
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
                } catch (e: CancellationException) {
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

    private fun TestScope.rig(cps: Double = 40.0) = Rig(this, cps)

    @Test
    fun handshakeReadsHeadCalibrationAndPeripherals() = runTest {
        val r = rig()
        r.fake.detectorType = 4
        r.fake.energyOffset = 30
        r.fake.energyMultMilli = 2000
        val h = r.connection.handshake()
        assertThat(h.identity.model).isEqualTo("ScintiCore V1")
        assertThat(h.identity.serial).isEqualTo("/dev/ttyUSB-ScintiCore")
        assertThat(h.identity.storageKey).isEqualTo("scinticore:/dev/ttyUSB-ScintiCore")
        assertThat(h.identity.extra["detector_head"]).isEqualTo("MicroFC + CsI")
        assertThat(h.profile.sensor).isEqualTo("MicroFC + CsI")
        assertThat(h.profile.channels).isEqualTo(4096)
        val caps = h.capabilities
        assertThat(caps.supported).containsAtLeastElementsIn(
            listOf(
                Capability.LIVE_COUNT_RATE, Capability.DOSE_RATE, Capability.INTERVAL_COUNTS, Capability.TEMPERATURE,
                Capability.SPECTRUM, Capability.SPECTRUM_ACCUMULATED, Capability.SPECTRUM_RESET,
                Capability.SOUND_CONTROL, Capability.VIBRATION_CONTROL, Capability.SETTINGS_BACKUP,
                Capability.ENERGY_CALIBRATION_WRITE, Capability.DIAGNOSTICS, Capability.FIRMWARE_INFO,
            )
        )
        // No battery, no power control and no click stream on the bare DPU UART.
        assertThat(Capability.BATTERY in caps.supported).isFalse()
        assertThat(Capability.POWER_OFF in caps.supported).isFalse()
        assertThat(Capability.PULSE_EVENTS in caps.supported).isFalse()
        assertThat(r.fake.commands.subList(0, 7)).containsExactly("RUS", "RST", "REO", "REM", "RPS", "RCE", "RID").inOrder()
    }

    @Test
    fun handshakeWithoutAnyReplyFailsWithAWiringHint() = runTest {
        val r = rig()
        r.fake.silent = true
        val e = runCatching { r.connection.handshake() }.exceptionOrNull()
        assertThat(e).isInstanceOf(DetectorTimeoutException::class.java)
        assertThat(e!!.message).contains("USB-C")
    }

    @Test
    fun informationalHandshakeReadsDegradeWithoutFailingTheSession() = runTest {
        val r = rig()
        // $RST (head), $RCE (click output) and $RID (divider) are informational: a firmware that
        // does not answer them degrades the session instead of breaking it. $RUS/$REO/$REM/$RPS
        // stay strict and still gate the connection.
        r.fake.errCommands += setOf("RST", "RCE", "RID")
        val h = r.connection.handshake()
        assertThat(h.identity.extra).doesNotContainKey("detector_head")
        assertThat(h.profile.sensor).isNull()
        assertThat(h.capabilities.supported).contains(Capability.TEMPERATURE)
        // The degraded reads are surfaced in diagnostics, not swallowed silently.
        r.collect()
        r.advance(2_000)
        assertThat(r.events.filterIsInstance<DetectorEvent.Reading>().size).isAtLeast(1)
        val d = r.connection.execute(DetectorCommand.ReadDiagnostics())
        val link = d.section(DiagnosticSectionId.LINK)!!
        assertThat(link.entries.first { it.key == "link.degraded_reads" }.value).contains("RST")
        // Settings lack the optional fields but keep the strict ones ($RPS answered).
        val settings = r.connection.execute(DetectorCommand.ReadDeviceSettings)
        assertThat(settings.vendorValues).doesNotContainKey("click_output")
        assertThat(settings.vendorValues).doesNotContainKey("indicator_divider")
        assertThat(settings.soundOn).isNotNull()
        assertThat(r.failure).isNull()
    }

    @Test
    fun pollingProducesReadingsWithDoseCountsAndTemperature() = runTest {
        val r = rig()
        r.connection.handshake()
        r.collect()
        r.advance(10_500)
        val readings = r.events.filterIsInstance<DetectorEvent.Reading>()
        assertThat(readings.size).isAtLeast(8)
        assertThat(readings.all { it.cps != null && it.cps!! >= 0.0 }).isTrue()
        assertThat(readings.all { it.doseRateMicroSvH != null && it.doseRateMicroSvH!! >= 0.0 }).isTrue()
        assertThat(readings.all { it.counts != null && it.intervalMs == 1_000L }).isTrue()
        val last = readings.last()
        assertThat(last.doseRateMicroSvH!!).isWithin(1e-6).of(last.cps!! / ScintiCoreCommon.CPS_PER_MICRO_SV_H)
        val temps = r.events.filterIsInstance<DetectorEvent.Status>().mapNotNull { it.temperatureC }
        assertThat(temps).isNotEmpty()
        assertThat(temps.first()).isWithin(1e-6).of(22.4)
        assertThat(r.failure).isNull()
    }

    @Test
    fun firmwareStyleBrokenChecksumsAreToleratedAndCounted() = runTest {
        val r = rig()
        r.fake.buggyChecksums = true
        r.connection.handshake()
        r.collect()
        r.advance(5_000)
        assertThat(r.failure).isNull()
        assertThat(r.events.filterIsInstance<DetectorEvent.Reading>().size).isAtLeast(3)
        val d = r.connection.execute(DetectorCommand.ReadDiagnostics())
        val mismatches = d.section(DiagnosticSectionId.LINK)!!.entries.first { it.key == "link.checksum_mismatches" }.value.toInt()
        assertThat(mismatches).isGreaterThan(0)
        // nothing was rejected: 16-byte frames are trusted despite the checksum bug
        assertThat(d.section(DiagnosticSectionId.LINK)!!.entries.first { it.key == "link.checksum_rejected" }.value).isEqualTo("0")
    }

    @Test
    fun firmwareStyleBrokenRhbChecksumsAreTolerated() = runTest {
        val r = rig()
        r.connection.handshake()
        r.fake.buggyRhbChecksums = true
        val s = r.connection.execute(DetectorCommand.ReadSpectrum(false))
        assertThat(s.channels).isEqualTo(4096)
        assertThat(s.counts[661]).isEqualTo(50_000L)
        assertThat(r.fake.commands.count { it == "RHB" }).isEqualTo(32)
        val d = r.connection.execute(DetectorCommand.ReadDiagnostics())
        val link = d.section(DiagnosticSectionId.LINK)!!
        assertThat(link.entries.first { it.key == "link.checksum_mismatches" }.value.toInt()).isAtLeast(32)
        assertThat(link.entries.first { it.key == "link.checksum_rejected" }.value).isEqualTo("0")
    }

    @Test
    fun spectrumAssembles32BlocksAndCarriesTheCalibration() = runTest {
        val r = rig()
        r.fake.energyOffset = 30
        r.fake.energyMultMilli = 2000
        r.connection.handshake()
        val s = r.connection.execute(DetectorCommand.ReadSpectrum(accumulated = true))
        assertThat(s.channels).isEqualTo(4096)
        assertThat(s.counts[661]).isEqualTo(50_000L)
        assertThat(s.calibration).isEqualTo(listOf(30.0, 2.0))
        assertThat(s.accumulated).isTrue()
        assertThat(r.fake.commands.count { it == "RHB" }).isEqualTo(32)
        // the driver never touches the provisioning-only commands
        assertThat(r.fake.commands).containsNoneOf("SBR", "SED")
    }

    @Test
    fun aLateSpectrumBlockIsNotTakenForTheNextReadsBlock() = runTest {
        val r = rig()
        r.connection.handshake()
        r.fake.holdNextRhb = true
        val e = runCatching { r.connection.execute(DetectorCommand.ReadSpectrum(false)) }.exceptionOrNull()
        assertThat(e).isInstanceOf(DetectorTimeoutException::class.java)
        // The device has moved on; the late block (old content) arrives while the next read is under way.
        r.fake.histogram[1] = 12_345
        val late = launch { delay(100); r.fake.releaseHeld() }
        r.fake.rhbDelayMs = 200
        val s = r.connection.execute(DetectorCommand.ReadSpectrum(false))
        late.join()
        assertThat(s.counts[1]).isEqualTo(12_345L)
        assertThat(s.counts.toList()).isEqualTo(r.fake.histogram.toList())
    }

    @Test
    fun clearSpectrumSendsSchAndZerosTheHistogram() = runTest {
        val r = rig()
        r.connection.handshake()
        assertThat(r.connection.execute(DetectorCommand.ReadSpectrum(false)).totalCounts).isGreaterThan(0L)
        r.connection.execute(DetectorCommand.ResetSpectrum)
        assertThat(r.fake.commands).contains("SCH")
        assertThat(r.fake.histogram.all { it == 0L }).isTrue()
        assertThat(r.connection.execute(DetectorCommand.ReadSpectrum(false)).totalCounts).isEqualTo(0L)
    }

    @Test
    fun errReplyIsReportedAsAProtocolErrorAndPollingContinues() = runTest {
        val r = rig()
        r.connection.handshake()
        r.fake.errNext = true
        r.collect()
        r.advance(5_000)
        val diags = r.events.filterIsInstance<DetectorEvent.LinkDiagnostic>()
        assertThat(diags.map { it.kind }).contains(LinkDiagnosticKind.POLL_FAILED)
        assertThat(diags.first { it.kind == LinkDiagnosticKind.POLL_FAILED }.message).contains("RCS")
        assertThat(r.events.filterIsInstance<DetectorEvent.Reading>().size).isAtLeast(2)
        assertThat(r.failure).isNull()
    }

    @Test
    fun soundAndVibrationWriteThroughSpsAndVerify() = runTest {
        val r = rig()
        r.connection.handshake()
        assertThat(r.fake.buzzerEnabled).isFalse()
        r.connection.execute(DetectorCommand.SetSoundEnabled(true))
        assertThat(r.fake.buzzerEnabled).isTrue()
        assertThat(r.fake.vibratorEnabled).isFalse() // untouched: apply mask keeps it
        r.connection.execute(DetectorCommand.SetVibrationEnabled(true))
        assertThat(r.fake.vibratorEnabled).isTrue()
        val settings = r.connection.execute(DetectorCommand.ReadDeviceSettings)
        assertThat(settings.soundOn).isTrue()
        assertThat(settings.vibrationOn).isTrue()
        assertThat(settings.vendorValues["click_output"]).isEqualTo("true")
        assertThat(settings.vendorValues["indicator_divider"]).isEqualTo("10")
    }

    @Test
    fun calibrationRestoreWritesSeoSemAndVerifies() = runTest {
        val r = rig()
        r.connection.handshake()
        val cal = DeviceSettingsSnapshot(
            r.connection.identity!!, 0,
            mapOf("calibration.a0" to "30", "calibration.a1" to "0.5"),
        )
        val report = r.connection.execute(DetectorCommand.RestoreSettings(cal, includeCalibration = true, confirmCalibration = true))
        assertThat(report.results.filter { it.status == RestoreStatus.WRITTEN }).hasSize(2)
        assertThat(r.fake.energyOffset).isEqualTo(30)
        assertThat(r.fake.energyMultMilli).isEqualTo(500L)
        assertThat(r.fake.commands).contains("SEO")
        assertThat(r.fake.commands).contains("SEM")
        val after = r.connection.execute(DetectorCommand.ReadDeviceSettings)
        assertThat(after.energyCalibration!![0]).isEqualTo(30.0)
        assertThat(after.energyCalibration!![1]).isWithin(1e-6).of(0.5)

        // unconfirmed / other-unit calibrations are refused without touching the link
        val other = DeviceSettingsSnapshot(
            DetectorIdentity("scinticore", "ScintiCore", "ScintiCore V1", "OTHER", emptyList(), storageKey = "scinticore:OTHER"),
            0, mapOf("calibration.a0" to "99"),
        )
        val refused = r.connection.execute(DetectorCommand.RestoreSettings(other, includeCalibration = true, confirmCalibration = true))
        assertThat(refused.results.all { it.status == RestoreStatus.SKIPPED }).isTrue()
        assertThat(r.fake.energyOffset).isEqualTo(30)
    }

    @Test
    fun negativeEnergyOffsetRestoreIsSkippedNotClamped() = runTest {
        val r = rig()
        r.fake.energyOffset = 30
        r.connection.handshake()
        // $SEO is an unsigned 16-bit keV offset: a negative calibrated offset cannot be stored.
        // It must be reported as skipped, never silently clamped to 0 (a different calibration).
        val cal = DeviceSettingsSnapshot(
            r.connection.identity!!, 0,
            mapOf("calibration.a0" to "-30", "calibration.a1" to "0.5"),
        )
        val report = r.connection.execute(DetectorCommand.RestoreSettings(cal, includeCalibration = true, confirmCalibration = true))
        val a0 = report.results.first { it.key == "calibration.a0" }
        assertThat(a0.status).isEqualTo(RestoreStatus.SKIPPED)
        assertThat(a0.message).contains("65535")
        val a1 = report.results.first { it.key == "calibration.a1" }
        assertThat(a1.status).isEqualTo(RestoreStatus.WRITTEN)
        // The stored offset is untouched; the multiplier was written.
        assertThat(r.fake.energyOffset).isEqualTo(30)
        assertThat(r.fake.energyMultMilli).isEqualTo(500L)
    }

    @Test
    fun calibrationMultiplierIsRoundedNotTruncatedWhenWrittenAsMilli() = runTest {
        val r = rig()
        r.connection.handshake()
        // 1.001 * 1000 = 1000.9999999999999 in binary floating point: truncation would store 1000.
        val cal = DeviceSettingsSnapshot(r.connection.identity!!, 0, mapOf("calibration.a1" to "1.001"))
        r.connection.execute(DetectorCommand.RestoreSettings(cal, includeCalibration = true, confirmCalibration = true))
        assertThat(r.fake.energyMultMilli).isEqualTo(1001L)
    }

    @Test
    fun nanDoseReplyDoesNotStallPollingOrRaiseFailureDiagnostics() = runTest {
        val r = rig()
        r.connection.handshake()
        r.fake.nanDose = true
        r.collect()
        r.advance(6_000)
        assertThat(r.failure).isNull()
        assertThat(r.events.count { it is DetectorEvent.Reading }).isAtLeast(3)
        // The rejected payload is noted as a discarded frame, never as a failed poll.
        val diags = r.events.filterIsInstance<DetectorEvent.LinkDiagnostic>()
        assertThat(diags.filter { it.kind == LinkDiagnosticKind.POLL_FAILED }).isEmpty()
    }

    @Test
    fun soundOnlyRestoreWritesTheBuzzerNotTheVibrator() = runTest {
        val r = rig()
        r.connection.handshake()
        // serial_comm.c:150-157: B4/B9 = vibrator value/apply flag, B5/B10 = buzzer value/apply flag
        val snap = DeviceSettingsSnapshot(r.connection.identity!!, 0, mapOf("sound.on" to "true"))
        val report = r.connection.execute(DetectorCommand.RestoreSettings(snap))
        assertThat(report.results.single().status).isEqualTo(RestoreStatus.WRITTEN)
        assertThat(r.fake.buzzerEnabled).isTrue()
        assertThat(r.fake.vibratorEnabled).isFalse()
    }

    @Test
    fun vibrationOnlyRestoreWritesTheVibratorNotTheBuzzer() = runTest {
        val r = rig()
        r.connection.handshake()
        val snap = DeviceSettingsSnapshot(r.connection.identity!!, 0, mapOf("vibration.on" to "true"))
        val report = r.connection.execute(DetectorCommand.RestoreSettings(snap))
        assertThat(report.results.single().status).isEqualTo(RestoreStatus.WRITTEN)
        assertThat(r.fake.vibratorEnabled).isTrue()
        assertThat(r.fake.buzzerEnabled).isFalse()
    }

    @Test
    fun soundAndVibrationRestoreTogether() = runTest {
        val r = rig()
        r.connection.handshake()
        val snap = DeviceSettingsSnapshot(r.connection.identity!!, 0, mapOf("sound.on" to "true", "vibration.on" to "true"))
        val report = r.connection.execute(DetectorCommand.RestoreSettings(snap))
        assertThat(report.results.map { it.status }).containsExactly(RestoreStatus.WRITTEN, RestoreStatus.WRITTEN)
        assertThat(r.fake.buzzerEnabled).isTrue()
        assertThat(r.fake.vibratorEnabled).isTrue()
    }

    @Test
    fun offsetOnlyRestoreDoesNotRewriteTheSlope() = runTest {
        val r = rig()
        r.fake.energyMultMilli = 700
        r.connection.handshake()
        val snap = DeviceSettingsSnapshot(r.connection.identity!!, 0, mapOf("calibration.a0" to "40"))
        r.connection.execute(DetectorCommand.RestoreSettings(snap, includeCalibration = true, confirmCalibration = true))
        assertThat(r.fake.commands).contains("SEO")
        assertThat(r.fake.commands).doesNotContain("SEM")
        assertThat(r.fake.energyOffset).isEqualTo(40)
    }

    @Test
    fun slopeIsPreCompensatedForTheDpuFloatTruncation() = runTest {
        val r = rig()
        r.connection.handshake()
        val snap = DeviceSettingsSnapshot(r.connection.identity!!, 0, mapOf("calibration.a1" to "4.002"))
        val report = r.connection.execute(DetectorCommand.RestoreSettings(snap, includeCalibration = true, confirmCalibration = true))
        assertThat(report.results.single().status).isEqualTo(RestoreStatus.WRITTEN)
        assertThat(report.results.single().message).isNull()
        assertThat(r.fake.energyMultMilli).isEqualTo(4002L)
    }

    @Test
    fun slopeTheDpuCannotHoldIsAcceptedWithinItsResolution() = runTest {
        val r = rig()
        r.connection.handshake()
        // 251 -> the DPU reads back 250 whatever is sent (float truncation in serial_comm.c)
        val snap = DeviceSettingsSnapshot(r.connection.identity!!, 0, mapOf("calibration.a1" to "0.251"))
        val report = r.connection.execute(DetectorCommand.RestoreSettings(snap, includeCalibration = true, confirmCalibration = true))
        val a1 = report.results.single()
        assertThat(a1.status).isEqualTo(RestoreStatus.WRITTEN)
        assertThat(a1.message).contains("0.001")
        assertThat(r.fake.energyMultMilli).isEqualTo(250L)
    }

    @Test
    fun handshakePingRetriesAfterAnErrReplyFromAMisalignedFrame() = runTest {
        // The DPU's RX ISR blocks for 15 bytes after '$': a partial frame left by an earlier session swallows
        // the start of our first ping and the DPU answers $ERR. The next attempt is aligned again.
        val r = rig()
        r.fake.errNext = true
        r.connection.handshake()
        assertThat(r.fake.commands.take(2)).containsExactly("RUS", "RUS").inOrder()
    }

    @Test
    fun rejectedDoseIsATypedFastFailNotAMessageMatch() = runTest {
        val r = rig()
        r.connection.handshake()
        r.fake.nanDose = true
        r.collect()
        r.advance(3_000)
        // one reading per second although every $RDS is rejected: nothing waited out the 2 s reply timeout
        val readings = r.events.filterIsInstance<DetectorEvent.Reading>()
        assertThat(readings.size).isAtLeast(3)
        assertThat(readings.all { it.doseRateMicroSvH == null && it.cps != null }).isTrue()
    }

    @Test
    fun aLongStreakOfInvalidDoseIsReportedOnceNotEverySecond() = runTest {
        val r = rig()
        r.connection.handshake()
        r.fake.nanDose = true
        r.collect()
        r.advance(28_000)
        assertThat(r.events.filterIsInstance<DetectorEvent.LinkDiagnostic>().filter { it.kind == LinkDiagnosticKind.POLL_FAILED }).isEmpty()
        r.advance(10_000)
        val failed = r.events.filterIsInstance<DetectorEvent.LinkDiagnostic>().filter { it.kind == LinkDiagnosticKind.POLL_FAILED }
        assertThat(failed).hasSize(1)
        assertThat(failed.single().message).contains("dose")
    }

    @Test
    fun garbageAndTruncatedRepliesDoNotBreakTheStream() = runTest {
        val r = rig()
        r.connection.handshake()
        r.collect()
        r.advance(2_000)
        val rnd = Random(11)
        repeat(20) {
            r.transport.injectGarbage(rnd.nextBytes(rnd.nextInt(1, 60)))
            r.advance(100)
        }
        r.fake.truncateNextResponse = true
        val mark = r.events.count { it is DetectorEvent.Reading }
        r.advance(10_000)
        assertThat(r.failure).isNull()
        assertThat(r.events.count { it is DetectorEvent.Reading }).isGreaterThan(mark)
        assertThat(r.events.filterIsInstance<DetectorEvent.LinkDiagnostic>()).isNotEmpty()
    }

    @Test
    fun linkLossFailsTheStreamAndCommands() = runTest {
        val r = rig()
        r.connection.handshake()
        r.collect()
        r.advance(2_000)
        r.transport.drop("simulated unplug")
        r.advance(2_000)
        assertThat(r.failure).isInstanceOf(DetectorLinkLostException::class.java)
        assertThat(runCatching { r.connection.execute(DetectorCommand.ReadFirmwareInfo) }.exceptionOrNull())
            .isInstanceOf(DetectorLinkLostException::class.java)
    }

    @Test
    fun diagnosticsExposeLiveHardwareAndLinkHealth() = runTest {
        val r = rig()
        r.connection.handshake()
        r.collect()
        r.advance(6_000)
        val d = r.connection.execute(DetectorCommand.ReadDiagnostics())
        val live = d.section(DiagnosticSectionId.LIVE)!!.entries.associateBy { it.key }
        assertThat(live).containsKey("live.cps")
        assertThat(live).containsKey("live.dose")
        assertThat(live).containsKey("live.temperature")
        assertThat(live["live.sipm_bias"]?.value).isNotNull()
        assertThat(live["live.sipm_bias_measured"]?.value).isNotNull()
        assertThat(live["live.int_level"]).isNotNull()
        assertThat(live["live.energy_rate"]).isNotNull()
        assertThat(live[app.fieldtick.detector.DiagnosticKeys.HW_SENSOR]?.value).isEqualTo("AFBR + LYSO")
        assertThat(d.section(DiagnosticSectionId.LINK)!!.entries.map { it.key }).contains("link.baud")
        assertThat(d.errors).isEmpty()
        // the measured bias carries the firmware's ~1.6 % integer-divider error
        val measured = live["live.sipm_bias_measured"]!!.value.toDouble()
        assertThat(measured).isWithin(0.6).of(30.5 * 0.984)
    }

    @Test
    fun protocolErrorsSurfaceAsProtocolExceptions() = runTest {
        val r = rig()
        // A firmware that answers $ERR to everything makes the handshake fail loudly, not silently.
        r.fake.errCommands += "RUS"
        val e = runCatching { r.connection.handshake() }.exceptionOrNull()
        assertThat(e).isInstanceOf(DetectorProtocolException::class.java)
        assertThat(e!!.message).contains("ERR")
    }
}
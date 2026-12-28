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

    private suspend fun enableClickStream(r: Rig) = r.transport.write(
        ScintiCoreWim.encodeUiConfig(r.fake.uiConfig.copy(bleClicksEnabled = true)),
        app.fieldtick.detector.Channel.Gatt(ScintiCoreWim.UI_CONFIG),
    )

    @Test
    fun handshakeYieldsIdentityCapabilitiesAndProfile() = runTest {
        val r = Rig(this)
        enableClickStream(r)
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
        enableClickStream(r) // boots off on the real WIM; the vendor app / user switches it on
        r.connection.handshake()
        r.collect()
        r.advance(5_000)
        val pulses = r.events.filterIsInstance<DetectorEvent.Pulses>()
        assertThat(pulses).isNotEmpty()
        assertThat(pulses.all { it.offsetsNs.size == 1 && it.intervalMs >= 1 }).isTrue()
        assertThat(r.fake.clicksSent).isGreaterThan(0)
    }

    @Test
    fun clickEventsAreOnlyClaimedWhenTheWimHasTheClickStreamOn() = runTest {
        // wim/nvs_config.c neither loads nor saves ble_clicks_enabled and UI.c:16 initialises it to 0, so a fresh
        // WIM does not stream clicks. The driver does not switch it on (every UI write also rewrites WIM flash).
        val off = Rig(this)
        assertThat(off.fake.uiConfig.bleClicksEnabled).isFalse()
        val offCaps = off.connection.handshake().capabilities
        assertThat(Capability.PULSE_EVENTS in offCaps.supported).isFalse()
        assertThat(off.fake.uiWrites).isEqualTo(0) // the handshake never writes the UI config

        val on = Rig(this)
        enableClickStream(on)
        assertThat(Capability.PULSE_EVENTS in on.connection.handshake().capabilities.supported).isTrue()
    }

    @Test
    fun failureSentinelsInTheWimCacheDoNotBreakTheHandshakeOrGetWrittenBack() = runTest {
        // detector.c:565/613/766: when the DPU does not answer, the WIM stores en_mult=-1.0, offset=0xFFFF, divider=0xFFFF.
        val r = Rig(this)
        r.fake.dpuUnreachable = true
        val h = r.connection.handshake()
        assertThat(Capability.ENERGY_CALIBRATION_WRITE in h.capabilities.supported).isFalse()
        val settings = r.connection.execute(DetectorCommand.ReadDeviceSettings)
        assertThat(settings.energyCalibration).isNull()
        assertThat(settings.vendorValues).doesNotContainKey("indicator_divider")
        val spectrum = r.connection.execute(DetectorCommand.ReadSpectrum(accumulated = true))
        assertThat(spectrum.calibration).isEqualTo(listOf(0.0, 1.0))
        val diag = r.connection.execute(DetectorCommand.ReadDiagnostics())
        assertThat(diag.sections.flatMap { it.entries }.map { it.value }.none { it == "65535" || it == "-1.0" || it == "-1" }).isTrue()
        // no calibration write is ever attempted while the sentinels are in place
        val snap = DeviceSettingsSnapshot(r.connection.identity!!, 0, mapOf("calibration.a0" to "30", "calibration.a1" to "0.5"))
        // the capability is withheld, so the restore is refused before anything is written
        assertThat(runCatching { r.connection.execute(DetectorCommand.RestoreSettings(snap, includeCalibration = true, confirmCalibration = true)) }.exceptionOrNull())
            .isInstanceOf(app.fieldtick.detector.UnsupportedCapabilityException::class.java)
        assertThat(r.fake.detConfigWrites).isEqualTo(0)
    }

    @Test
    fun sentinelsAppearingAfterTheHandshakeSkipTheCalibrationWriteInsteadOfForwardingThem() = runTest {
        val r = Rig(this)
        r.connection.handshake()
        r.fake.dpuUnreachable = true // the WIM cache now holds the failure markers
        val snap = DeviceSettingsSnapshot(r.connection.identity!!, 0, mapOf("calibration.a0" to "30"))
        val report = r.connection.execute(DetectorCommand.RestoreSettings(snap, includeCalibration = true, confirmCalibration = true))
        val a0 = report.results.first { it.key == app.fieldtick.detector.SettingKeys.calibration(0) }
        assertThat(a0.status).isEqualTo(RestoreStatus.SKIPPED)
        assertThat(r.fake.detConfigWrites).isEqualTo(0)
    }

    @Test
    fun slopeTheDpuCannotHoldIsWrittenWithinItsResolutionAndNoted() = runTest {
        // 0.251 keV/ch: the DPU's float truncation turns 251 into 250 and no $SEM value reads back 251.
        val r = Rig(this)
        r.connection.handshake()
        val snap = DeviceSettingsSnapshot(r.connection.identity!!, 0, mapOf("calibration.a1" to "0.251"))
        val report = r.connection.execute(DetectorCommand.RestoreSettings(snap, includeCalibration = true, confirmCalibration = true))
        val a1 = report.results.single()
        assertThat(a1.status).isEqualTo(RestoreStatus.WRITTEN)
        assertThat(a1.message).contains("0.001")
        assertThat(r.fake.detConfig.energyMultKeVPerChannel).isWithin(1e-9).of(0.250)
    }

    @Test
    fun slopeIsPreCompensatedForTheDpuTruncationWhereThatHelps() = runTest {
        // 4.002 reads back exactly only when 4.003 or 4.004 is sent (ScintiCoreProtocol.multiplierReadback).
        val r = Rig(this)
        r.connection.handshake()
        val snap = DeviceSettingsSnapshot(r.connection.identity!!, 0, mapOf("calibration.a1" to "4.002"))
        val report = r.connection.execute(DetectorCommand.RestoreSettings(snap, includeCalibration = true, confirmCalibration = true))
        assertThat(report.results.single().status).isEqualTo(RestoreStatus.WRITTEN)
        assertThat(report.results.single().message).isNull()
        assertThat(r.fake.detConfig.energyMultKeVPerChannel).isWithin(1e-9).of(4.002)
    }

    @Test
    fun calibrationReadBackWaitsForTheWimToRefreshFromTheDpu() = runTest {
        val r = Rig(this)
        r.connection.handshake()
        val before = testScheduler.currentTime
        val snap = DeviceSettingsSnapshot(r.connection.identity!!, 0, mapOf("calibration.a0" to "30"))
        r.connection.execute(DetectorCommand.RestoreSettings(snap, includeCalibration = true, confirmCalibration = true))
        assertThat(testScheduler.currentTime - before).isAtLeast(ScintiCoreCommon.CALIBRATION_VERIFY_DELAY_MS)
    }

    @Test
    fun anOffsetOnlyWriteDoesNotChangeTheStoredSlope() = runTest {
        val r = Rig(this)
        r.transport.write(
            ScintiCoreWim.encodeDetectorConfig(r.fake.detConfig.copy(energyMultKeVPerChannel = 0.7, energyOffsetKeV = 5)),
            app.fieldtick.detector.Channel.Gatt(ScintiCoreWim.DET_CONFIG),
        )
        val mult = r.fake.detConfig.energyMultKeVPerChannel
        r.connection.handshake()
        val snap = DeviceSettingsSnapshot(r.connection.identity!!, 0, mapOf("calibration.a0" to "40"))
        r.connection.execute(DetectorCommand.RestoreSettings(snap, includeCalibration = true, confirmCalibration = true))
        assertThat(r.fake.detConfig.energyOffsetKeV).isEqualTo(40)
        assertThat(r.fake.detConfig.energyMultKeVPerChannel).isWithin(1e-9).of(mult)
    }

    @Test
    fun spectrumTransferAssemblesAllChannelsAtRecommendedMtu() = runTest {
        val r = Rig(this)
        r.connection.handshake()
        val s = r.connection.execute(DetectorCommand.ReadSpectrum(accumulated = false))
        assertThat(s.channels).isEqualTo(4096)
        assertThat(s.totalCounts).isGreaterThan(0L)
        assertThat(s.counts[661]).isGreaterThan(0L) // Cs-137 peak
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
    fun clearSpectrumZerosTheDpuHistogramAndTheCacheDrains() = runTest {
        val r = Rig(this, cps = 0.0) // no new counts after the clear, so the drained cache is exactly zero
        r.connection.handshake()
        assertThat(r.connection.execute(DetectorCommand.ReadSpectrum(false)).totalCounts).isGreaterThan(0L)
        r.connection.execute(DetectorCommand.ResetSpectrum)
        assertThat(r.fake.clearCount).isEqualTo(1)
        // The DPU's histogram is zeroed at once...
        assertThat(r.fake.histogram.all { it == 0L }).isTrue()
        // ...but the WIM serves spectrum reads from its own cache, refreshed one 128-channel block
        // per second, and $SCH does not zero that cache — so an immediate read still returns the
        // pre-clear counts, exactly like the real firmware (ble_task.c / detector.c).
        assertThat(r.connection.execute(DetectorCommand.ReadSpectrum(false)).totalCounts).isGreaterThan(0L)
        // After a full 32-block sweep the cache reflects the zeroed DPU.
        r.advance(33_000)
        assertThat(r.connection.execute(DetectorCommand.ReadSpectrum(false)).totalCounts).isEqualTo(0L)
    }

    @Test
    fun temperatureIsPolledFromHardwareStatsOnTheBatteryCadence() = runTest {
        val r = Rig(this)
        r.fake.temperatureC = 25.0
        r.connection.handshake()
        r.collect()
        r.advance(12_500)
        val statuses = r.events.filterIsInstance<DetectorEvent.Status>()
        assertThat(statuses).isNotEmpty()
        // Battery behaviour retained: still reported on the same ~10 s cadence...
        assertThat(statuses.first().batteryPct).isEqualTo(83)
        // ...and HW_STATS (READ-only, no push) is polled so the TEMPERATURE claim is honoured.
        val temps = statuses.mapNotNull { it.temperatureC }
        assertThat(temps).isNotEmpty()
        assertThat(temps.first()).isWithin(1e-6).of(25.0)
        assertThat(r.failure).isNull()
    }

    /** Delays HW_STATS reads (a WIM busy with its DPU, or a read the stack never answers). */
    private class SlowHwStatsTransport(private val inner: LoopbackGattTransport) : app.fieldtick.detector.DetectorTransport by inner {
        @Volatile var hwStatsDelayMs = 0L
        override suspend fun read(channel: app.fieldtick.detector.Channel): ByteArray {
            if (channel == app.fieldtick.detector.Channel.Gatt(ScintiCoreWim.HW_STATS) && hwStatsDelayMs > 0) kotlinx.coroutines.delay(hwStatsDelayMs)
            return inner.read(channel)
        }
    }

    @Test
    fun aHungTemperatureReadDoesNotHoldBackLiveTelemetry() = runTest {
        val fake = ScintiCoreWimSimulator(backgroundScope, 40.0, Random(2))
        val transport = SlowHwStatsTransport(LoopbackGattTransport(ScintiCoreWim.profile(), fake, mtu = 512, peerAddress = "D0:00:00:00:00:42"))
        val clock = object : DetectorClock {
            override fun elapsedMs() = testScheduler.currentTime
            override fun wallMs() = 1_798_027_200_000L + testScheduler.currentTime
        }
        val connection = ScintiCoreDriver().create(transport, DriverEnvironment(clock))
        connection.handshake()
        transport.hwStatsDelayMs = 60_000 // never answers within the driver's read timeout
        val deliveredAt = mutableListOf<Long>()
        val stamps = mutableListOf<Long>()
        var failure: Throwable? = null
        backgroundScope.launch {
            try {
                connection.events().collect { e ->
                    if (e is DetectorEvent.Reading) { deliveredAt += testScheduler.currentTime; stamps += e.elapsedMs }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                failure = e
            }
        }
        advanceTimeBy(35_000); runCurrent()
        assertThat(failure).isNull()
        assertThat(deliveredAt.size).isAtLeast(30)
        // 1 Hz pushes reach the session as they arrive, also while the background temperature poll hangs
        // (it used to block the stream for its 3 s timeout every ~10 s, then deliver a burst).
        val gaps = deliveredAt.zipWithNext { a, b -> b - a }
        assertThat(gaps.max()).isAtMost(1_100L)
        assertThat(stamps.zipWithNext { a, b -> b - a }.max()).isAtMost(1_100L)
    }

    @Test
    fun temperatureCapabilityIsDroppedWhenHardwareStatsAreUnreadable() = runTest {
        val r = Rig(this)
        r.fake.hwStatsReadable = false
        val h = r.connection.handshake()
        // Honest claim: no readable HW_STATS -> no TEMPERATURE capability, but the session lives on.
        assertThat(Capability.TEMPERATURE in h.capabilities.supported).isFalse()
        r.collect()
        r.advance(5_000)
        assertThat(r.events.filterIsInstance<DetectorEvent.Reading>().size).isAtLeast(3)
        assertThat(r.events.filterIsInstance<DetectorEvent.Status>().all { it.temperatureC == null }).isTrue()
        assertThat(r.failure).isNull()
    }

    @Test
    fun negativeEnergyOffsetRestoreIsSkippedNotClamped() = runTest {
        val r = Rig(this)
        // Give the unit a non-zero offset first, so "not clamped to 0" is observable.
        r.transport.write(
            ScintiCoreWim.encodeDetectorConfig(r.fake.detConfig.copy(energyOffsetKeV = 30)),
            app.fieldtick.detector.Channel.Gatt(ScintiCoreWim.DET_CONFIG),
        )
        r.connection.handshake() // caches offset 30
        val cal = DeviceSettingsSnapshot(
            r.connection.identity!!, 0,
            mapOf("calibration.a0" to "-30", "calibration.a1" to "0.5"),
        )
        val report = r.connection.execute(DetectorCommand.RestoreSettings(cal, includeCalibration = true, confirmCalibration = true))
        val a0 = report.results.first { it.key == app.fieldtick.detector.SettingKeys.calibration(0) }
        assertThat(a0.status).isEqualTo(RestoreStatus.SKIPPED)
        assertThat(a0.message).contains("65535")
        val a1 = report.results.first { it.key == app.fieldtick.detector.SettingKeys.calibration(1) }
        assertThat(a1.status).isEqualTo(RestoreStatus.WRITTEN)
        // The stored offset is untouched (not silently clamped to 0); the multiplier was written.
        assertThat(r.fake.detConfig.energyOffsetKeV).isEqualTo(30)
        assertThat(r.fake.detConfig.energyMultKeVPerChannel).isWithin(1e-6).of(0.5)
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
        assertThat(r.fake.uiConfig.bleClicksEnabled).isFalse() // untouched by the sound write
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
        assertThat(settings.vendorValues["ble_clicks"]).isEqualTo("false")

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
    fun clickFloodCannotEvictTelemetryOrThePowerOffSignal() = runTest {
        val r = Rig(this, cps = 2_000.0)
        enableClickStream(r)
        r.connection.handshake()
        // Nobody collects for a minute: >1000 click notifications pile up next to ~60 telemetry pushes.
        r.advance(60_000)
        assertThat(r.fake.clicksSent).isGreaterThan(1_100)
        assertThat(r.connection.execute(DetectorCommand.PowerOff(confirm = true)).acknowledged).isTrue()
        r.advance(5_000)
        r.collect()
        r.advance(1_000)
        assertThat(r.failure).isNull()
        assertThat(r.events.filterIsInstance<DetectorEvent.Reading>().size).isAtLeast(55) // telemetry survived the flood
        assertThat(r.events.last()).isInstanceOf(DetectorEvent.PoweredOffByUser::class.java) // so did the power-off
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
        // the WIM never reports a bias: say so instead of presenting 0.0 V as a reading
        val bias = d.section(DiagnosticSectionId.LIVE)!!.entries.first { it.key == app.fieldtick.detector.DiagnosticKeys.LIVE_SIPM_BIAS }
        assertThat(bias.value).contains("not reported")
        assertThat(bias.unit).isNull()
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
package app.fieldtick.ui.calibration

import app.fieldtick.detector.Capabilities
import app.fieldtick.detector.Capability
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorIdentity
import app.fieldtick.detector.DeviceSettingsSnapshot
import app.fieldtick.detector.FirmwareComponent
import app.fieldtick.detector.RestoreFieldResult
import app.fieldtick.detector.RestoreReport
import app.fieldtick.detector.RestoreStatus
import app.fieldtick.detector.SettingGroup
import app.fieldtick.detector.calibration.CalibrationOrigin
import app.fieldtick.detector.calibration.CalibrationStorage
import app.fieldtick.detector.calibration.CalibrationStore
import app.fieldtick.engine.DeviceInfo
import app.fieldtick.engine.Spectrum
import app.fieldtick.engine.SurveyPhase
import app.fieldtick.engine.SurveyState
import app.fieldtick.engine.LinkInfo
import app.fieldtick.model.LinkState
import app.fieldtick.signal.calibration.ReferenceSource
import app.fieldtick.signal.spectrum.EnergyCalibration
import app.fieldtick.signal.spectrum.EnergyResolution
import app.fieldtick.spectrum.calibration.CalibrationPage
import app.fieldtick.spectrum.calibration.WriteDialog
import app.fieldtick.spectrum.calibration.WriteProblem
import app.fieldtick.spectrum.calibration.WriteResult
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt
import kotlin.random.Random

@OptIn(ExperimentalCoroutinesApi::class)
class CalibrationControllerTest {
    /** The detector's true axis in the analysis' channel-centre form (channel i's counts at truth.energyKeV(i)). */
    private val truth = EnergyCalibration(-6.0, 2.95, 2.0e-5)
    private val wrongDevice = listOf(-3.0, 3.1, 0.0) // what the detector reports before calibration

    private class MemoryStorage : CalibrationStorage {
        var text: String? = null
        override fun read() = text
        override fun write(text: String) { this.text = text }
    }

    /** A detector accumulating the lines of the source in front of it; every read adds [secondsPerRead]. */
    private inner class FakeDevice(val store: CalibrationStore, caps: Capabilities, val serial: String = "RC-110-000001") : CalibrationDevice {
        val identity = DetectorIdentity("radiacode", "Scientific Instruments", "RC-110", serial, listOf(FirmwareComponent("application", "4.15")), storageKey = serial)
        override val state: StateFlow<SurveyState> = MutableStateFlow(
            SurveyState(
                phase = SurveyPhase.RUNNING, link = LinkInfo(state = LinkState.CONNECTED),
                device = DeviceInfo(serial = serial, model = "RC-110", firmware = "4.15", firmwareBuild = "1", cpsPerMicroSvH = 77.0, capabilities = caps),
            ),
        )
        var deviceCalibration = wrongDevice
        var source: ReferenceSource? = null
        var secondsPerRead = 20.0
        var failWrites = false
        /** Report this many channels instead of 1024 (the detector's spectrum resolution was changed). */
        var channelsOverride: Int? = null
        val written = ArrayList<DetectorCommand.RestoreSettings>()
        /** Spectrum reads that reached the detector. */
        var reads = 0
        /**
         * The link drops during the next calibration write: the detector takes the values first when [applyBeforeDrop],
         * and the command ends without an answer either way.
         */
        var dropDuringWrite = false
        var applyBeforeDrop = true
        private val rnd = Random(42)
        private val counts = LongArray(1024)
        private var duration = 0L
        private val res = EnergyResolution()

        private fun linked() = state.value.link.state == LinkState.CONNECTED && state.value.device != null

        /** The detector restarted its spectrum (power cycle, or a driver that accumulates per connection). */
        fun resetSpectrum() { counts.fill(0); duration = 0 }

        override suspend fun readAccumulated(): Result<Spectrum> {
            if (!linked()) return Result.failure(IllegalStateException("not connected"))
            reads++
            val s = source
            for (ch in counts.indices) {
                var mean = 0.4 * exp(-(truth.energyKeV(ch) - 100) / 600.0)
                if (s != null) for (l in s.lines) {
                    val centre = truth.channel(l.energyKeV)!!
                    val sigma = res.sigmaKeV(l.energyKeV) / truth.keVPerChannel(centre)
                    val z = (ch - centre) / sigma
                    if (z * z < 60) mean += 5.0 * exp(-0.5 * z * z) / (sigma * 2.5066)
                }
                counts[ch] += poisson(mean * secondsPerRead)
            }
            duration += secondsPerRead.toLong()
            val n = channelsOverride ?: counts.size
            val cal = store.override(serial, n) ?: deviceCalibration
            return Result.success(Spectrum(duration, cal[0], cal[1], cal.getOrElse(2) { 0.0 }, counts.copyOf(n)))
        }

        private fun poisson(mean: Double): Long {
            if (mean > 30) return maxOf(0L, Math.round(mean + sqrt(mean) * rnd.nextDouble(-1.7, 1.7)))
            var k = 0L; var p = 1.0; val l = exp(-mean)
            do { k++; p *= rnd.nextDouble() } while (p > l)
            return k - 1
        }

        @Suppress("UNCHECKED_CAST")
        override suspend fun <R> execute(command: DetectorCommand<R>): Result<R> = if (!linked()) Result.failure(IllegalStateException("not connected")) else when (command) {
            is DetectorCommand.ReadSettingsSnapshot -> Result.success(
                DeviceSettingsSnapshot(identity, 0, deviceCalibration.withIndex().associate { (i, v) -> "calibration.a$i" to v.toString() }) as R,
            )
            is DetectorCommand.RestoreSettings -> {
                written += command
                val values = command.snapshot.settings.energyCalibration!!
                if (dropDuringWrite) {
                    dropDuringWrite = false
                    if (applyBeforeDrop) deviceCalibration = values
                    link(LinkState.RECONNECTING)
                    Result.failure(IllegalStateException("link lost"))
                } else if (failWrites) {
                    Result.success(RestoreReport(listOf(RestoreFieldResult("calibration.a0", SettingGroup.CALIBRATION, null, "x", null, RestoreStatus.FAILED))) as R)
                } else {
                    deviceCalibration = values
                    Result.success(RestoreReport(values.indices.map { RestoreFieldResult("calibration.a$it", SettingGroup.CALIBRATION, null, "x", "x", RestoreStatus.WRITTEN) }) as R)
                }
            }
            else -> Result.failure(IllegalStateException("unexpected ${command.name}"))
        }
    }

    private val full = Capabilities(
        setOf(Capability.SPECTRUM, Capability.SPECTRUM_ACCUMULATED, Capability.DIAGNOSTICS, Capability.SETTINGS_BACKUP, Capability.ENERGY_CALIBRATION_WRITE),
        500, spectrum = app.fieldtick.detector.SpectrumInfo(1024, 2),
    )
    private val readOnly = Capabilities(setOf(Capability.SPECTRUM, Capability.SPECTRUM_ACCUMULATED, Capability.DIAGNOSTICS), 500, spectrum = app.fieldtick.detector.SpectrumInfo(1024, 2))

    private suspend fun kotlinx.coroutines.test.TestScope.measure(c: CalibrationController, d: FakeDevice, vararg sources: ReferenceSource) {
        for (s in sources) c.onToggleSource(s)
        c.onContinueToMeasure()
        // The wizard measures the chosen sources in their list order.
        for (s in ReferenceSource.entries.filter { it in sources }) {
            d.source = s
            c.onStartCapture(); runCurrent()
            advanceTimeBy(60_000); runCurrent()
            c.onStopCapture(); runCurrent()
        }
    }

    private fun TestScopeController(scope: kotlinx.coroutines.CoroutineScope, d: FakeDevice, store: CalibrationStore, now: Long = 1_000_000L) =
        CalibrationController(scope, d, store, { now }, pollMs = 1_000)

    /** Sets the detector's link state as the engine publishes it (NO_DATA after 5 s without a reading, RECONNECTING …). */
    private fun FakeDevice.link(state: LinkState) {
        val f = this.state as MutableStateFlow<SurveyState>
        f.value = f.value.copy(link = LinkInfo(state = state))
    }

    @Test fun `a short link loss on the peaks page keeps the page, captures and peaks`() = runTest {
        val store = CalibrationStore(MemoryStorage())
        val d = FakeDevice(store, readOnly)
        val c = TestScopeController(backgroundScope, d, store)
        runCurrent()
        measure(c, d, ReferenceSource.CS137, ReferenceSource.TH232)
        assertThat(c.ui.value.page).isEqualTo(CalibrationPage.PEAKS)
        val peaks = c.ui.value.peaks
        for (blip in listOf(LinkState.NO_DATA, LinkState.RECONNECTING)) {
            d.link(blip); runCurrent()
            assertThat(c.ui.value.page).isEqualTo(CalibrationPage.PEAKS)
            d.link(LinkState.CONNECTED); runCurrent()
            assertThat(c.ui.value.page).isEqualTo(CalibrationPage.PEAKS)
            assertThat(c.ui.value.peaks).isEqualTo(peaks)
            assertThat(c.ui.value.sources.filter { it.captured }.map { it.source }).containsExactly(ReferenceSource.CS137, ReferenceSource.TH232)
        }
    }

    @Test fun `measuring sources, confirming peaks and applying gives the true calibration in the app and can be undone`() = runTest {
        val store = CalibrationStore(MemoryStorage())
        val d = FakeDevice(store, readOnly)
        val c = TestScopeController(backgroundScope, d, store)
        runCurrent()
        assertThat(c.ui.value.connected).isTrue()
        assertThat(c.ui.value.oldCoefficients).containsExactly(-3.0, 3.1, 0.0).inOrder()
        measure(c, d, ReferenceSource.CS137, ReferenceSource.TH232, ReferenceSource.RA226)
        assertThat(c.ui.value.page).isEqualTo(CalibrationPage.PEAKS)
        assertThat(c.ui.value.selectedCount).isAtLeast(5)
        c.onGoToPage(CalibrationPage.FIT)
        val fit = c.ui.value.fit!!
        assertThat(fit.degree.name).isEqualTo("QUADRATIC")
        // The shown (and stored) coefficients are in the detector's lower-edge convention: read at a channel's centre
        // they give the true energy. Read at the index they would be half a channel (≈ 1.5 keV) low.
        val shown = EnergyCalibration.fromStored(fit.coefficients)
        val probes = listOf(100.0, 300.0, 600.0, 790.0)
        for (ch in probes) assertThat(abs(shown.energyKeV(ch) - truth.energyKeV(ch))).isLessThan(3.0)
        val meanOffset = probes.map { shown.energyKeV(it) - truth.energyKeV(it) }.average()
        assertThat(abs(meanOffset)).isLessThan(0.75)
        val raw = probes.map { ch -> fit.coefficients[0] + fit.coefficients[1] * ch + fit.coefficients[2] * ch * ch - truth.energyKeV(ch) }.average()
        assertThat(raw).isLessThan(-0.7)
        c.onApply()
        runCurrent()
        assertThat(c.ui.value.appliedVersion).isEqualTo(1)
        assertThat(store.override(d.serial, 1024)).isNotNull()
        assertThat(d.written).isEmpty() // applying in the app never touches the detector
        // The detector's next spectrum is shown with the new axis.
        d.source = null
        val sp = d.readAccumulated().getOrThrow()
        assertThat(abs(sp.energyKeV(300) - truth.energyKeV(300.0))).isLessThan(3.0)
        c.onUndo()
        assertThat(store.override(d.serial, 1024)).isNull()
        assertThat(c.ui.value.current!!.version).isEqualTo(0)
    }

    @Test fun `a detector without calibration write offers no write and never sends one`() = runTest {
        val store = CalibrationStore(MemoryStorage())
        val d = FakeDevice(store, readOnly)
        val c = TestScopeController(backgroundScope, d, store)
        runCurrent()
        measure(c, d, ReferenceSource.CS137, ReferenceSource.TH232)
        c.onGoToPage(CalibrationPage.FIT)
        assertThat(c.ui.value.device.supported).isFalse()
        c.onAskWrite()
        assertThat(c.ui.value.device.dialog).isNull()
        c.onConfirmWrite()
        runCurrent()
        assertThat(d.written).isEmpty()
    }

    @Test fun `writing needs the dialog, sends one confirmed calibration-only restore and keeps the original`() = runTest {
        val store = CalibrationStore(MemoryStorage())
        val d = FakeDevice(store, full)
        val c = TestScopeController(backgroundScope, d, store)
        runCurrent()
        measure(c, d, ReferenceSource.CS137, ReferenceSource.TH232, ReferenceSource.RA226)
        c.onGoToPage(CalibrationPage.FIT)
        assertThat(c.ui.value.device.supported).isTrue()
        assertThat(c.ui.value.device.problem).isNull()
        c.onAskWrite()
        assertThat(c.ui.value.device.dialog).isEqualTo(WriteDialog.WRITE)
        assertThat(d.written).isEmpty() // asking is not writing
        c.onConfirmWrite()
        runCurrent()
        val cmd = d.written.single()
        assertThat(cmd.includeCalibration).isTrue()
        assertThat(cmd.confirmCalibration).isTrue()
        assertThat(cmd.effectiveGroups).containsExactly(SettingGroup.CALIBRATION)
        assertThat(cmd.snapshot.identity.serial).isEqualTo(d.serial)
        assertThat(c.ui.value.device.result).isEqualTo(WriteResult.WRITTEN)
        assertThat(store.of(d.serial).deviceOriginal).containsExactly(*wrongDevice.toTypedArray()).inOrder()
        assertThat(store.of(d.serial).history.last().origin).isEqualTo(CalibrationOrigin.DEVICE_WRITE)
        assertThat(store.override(d.serial, 1024)).isNull() // the detector holds it now
        assertThat(abs(d.deviceCalibration[1] - 2.95)).isLessThan(0.02)

        // Restore original.
        c.onAskRestore()
        assertThat(c.ui.value.device.dialog).isEqualTo(WriteDialog.RESTORE)
        c.onConfirmRestore()
        runCurrent()
        assertThat(d.deviceCalibration).containsExactly(-3.0, 3.1, 0.0).inOrder()
        assertThat(c.ui.value.device.result).isEqualTo(WriteResult.RESTORED)
        assertThat(store.of(d.serial).deviceOriginal).isNull()
        assertThat(store.of(d.serial).history.last().origin).isEqualTo(CalibrationOrigin.DEVICE_RESTORE)
    }

    @Test fun `a write happens only from the open dialog and only once`() = runTest {
        val store = CalibrationStore(MemoryStorage())
        val d = FakeDevice(store, full)
        val c = TestScopeController(backgroundScope, d, store)
        runCurrent()
        measure(c, d, ReferenceSource.CS137, ReferenceSource.TH232, ReferenceSource.RA226)
        c.onGoToPage(CalibrationPage.FIT)
        c.onConfirmWrite(); runCurrent() // no dialog shown
        assertThat(d.written).isEmpty()
        c.onConfirmRestore(); runCurrent() // nothing to restore, no dialog
        assertThat(d.written).isEmpty()
        c.onAskWrite()
        c.onConfirmWrite(); c.onConfirmWrite(); runCurrent() // double tap
        assertThat(d.written).hasSize(1)
        c.onConfirmRestore(); runCurrent() // restore not asked for
        assertThat(d.written).hasSize(1)
    }

    @Test fun `a refit that barely moves the offset raises neither the shift nor the uncertainty warning`() = runTest {
        val store = CalibrationStore(MemoryStorage())
        val d = FakeDevice(store, readOnly)
        val c = TestScopeController(backgroundScope, d, store)
        runCurrent()
        measure(c, d, ReferenceSource.CS137, ReferenceSource.TH232, ReferenceSource.RA226)
        c.onGoToPage(CalibrationPage.FIT)
        val fit = c.ui.value.fit!!
        assertThat(abs(fit.coefficients[0] - c.ui.value.oldCoefficients[0])).isLessThan(5.0)
        assertThat(fit.largeOffsetShift).isFalse()
        assertThat(fit.uncertainOffset).isFalse()
    }

    @Test fun `a refit that moves the offset by far more than 5 keV is flagged as a large shift`() = runTest {
        val store = CalibrationStore(MemoryStorage())
        val d = FakeDevice(store, readOnly)
        d.deviceCalibration = listOf(9.0, 3.1, 0.0) // the detector's offset is ~15 keV above the truth (-6)
        val c = TestScopeController(backgroundScope, d, store)
        runCurrent()
        measure(c, d, ReferenceSource.CS137, ReferenceSource.TH232, ReferenceSource.RA226)
        c.onGoToPage(CalibrationPage.FIT)
        val fit = c.ui.value.fit!!
        assertThat(abs(fit.coefficients[0] - 9.0)).isGreaterThan(5.0)
        assertThat(fit.largeOffsetShift).isTrue()
    }

    @Test fun `a fit whose residuals point to a wrong peak is applied only after asking and never written to the detector`() = runTest {
        val store = CalibrationStore(MemoryStorage())
        val d = FakeDevice(store, full)
        val c = TestScopeController(backgroundScope, d, store)
        runCurrent()
        measure(c, d, ReferenceSource.CS137, ReferenceSource.TH232, ReferenceSource.RA226)
        // The user drags the Tl-208 2614.5 keV marker onto the Ac-228 911 keV peak.
        c.onChartSource(ReferenceSource.TH232)
        c.onSelectPeak(2614.5)
        c.onPlacePeak(truth.channel(911.2)!!)
        c.onGoToPage(CalibrationPage.FIT)
        c.onDegree(app.fieldtick.signal.calibration.FitDegree.LINEAR) // stays increasing, so only the residuals speak
        val fit = c.ui.value.fit!!
        assertThat(fit.blocked).isFalse()
        assertThat(fit.suspect).isTrue()
        assertThat(c.ui.value.device.problem).isEqualTo(WriteProblem.POOR_FIT)
        c.onAskWrite()
        assertThat(c.ui.value.device.dialog).isNull()
        c.onConfirmWrite(); runCurrent()
        assertThat(d.written).isEmpty()
        c.onApply()
        assertThat(c.ui.value.confirmPoorApply).isTrue()
        assertThat(store.override(d.serial, 1024)).isNull()
    }

    @Test fun `nothing is written when the backup cannot be saved or the detector changed since the dialog`() = runTest {
        val storage = object : CalibrationStorage {
            var fail = true
            var text: String? = null
            override fun read() = text
            override fun write(text: String) { if (fail) throw java.io.IOException("disk full") else this.text = text }
        }
        val store = CalibrationStore(storage)
        val d = FakeDevice(store, full)
        val c = TestScopeController(backgroundScope, d, store)
        runCurrent()
        measure(c, d, ReferenceSource.CS137, ReferenceSource.TH232, ReferenceSource.RA226)
        c.onGoToPage(CalibrationPage.FIT)
        c.onAskWrite(); c.onConfirmWrite(); runCurrent()
        assertThat(d.written).isEmpty()
        assertThat(c.ui.value.device.result).isEqualTo(WriteResult.FAILED)
        assertThat(c.ui.value.device.busy).isFalse()
        // Storage works again, but someone changed the detector's calibration after the dialog showed it.
        storage.fail = false
        d.deviceCalibration = listOf(-2.0, 3.0, 0.0)
        c.onAskWrite(); c.onConfirmWrite(); runCurrent()
        assertThat(d.written).isEmpty()
        assertThat(c.ui.value.device.deviceCoefficients).containsExactly(-2.0, 3.0, 0.0).inOrder()
        // Now the dialog shows the current values: the write goes through and backs up exactly those.
        c.onAskWrite(); c.onConfirmWrite(); runCurrent()
        assertThat(d.written).hasSize(1)
        assertThat(store.of(d.serial).deviceOriginal).containsExactly(-2.0, 3.0, 0.0).inOrder()
    }

    @Test fun `a failed write leaves no backup behind and reports the failure`() = runTest {
        val store = CalibrationStore(MemoryStorage())
        val d = FakeDevice(store, full).also { it.failWrites = true }
        val c = TestScopeController(backgroundScope, d, store)
        runCurrent()
        measure(c, d, ReferenceSource.CS137, ReferenceSource.TH232, ReferenceSource.RA226)
        c.onGoToPage(CalibrationPage.FIT)
        c.onAskWrite(); c.onConfirmWrite(); runCurrent()
        assertThat(c.ui.value.device.result).isEqualTo(WriteResult.FAILED)
        assertThat(store.of(d.serial).deviceOriginal).isNull()
        assertThat(store.of(d.serial).history).isEmpty()
        assertThat(d.deviceCalibration).containsExactly(*wrongDevice.toTypedArray()).inOrder()
    }

    @Test fun `a linear-only detector cannot be given a quadratic calibration`() = runTest {
        val store = CalibrationStore(MemoryStorage())
        val linearCaps = full.copy(spectrum = app.fieldtick.detector.SpectrumInfo(1024, 1))
        val d = FakeDevice(store, linearCaps)
        val c = TestScopeController(backgroundScope, d, store)
        runCurrent()
        measure(c, d, ReferenceSource.CS137, ReferenceSource.TH232, ReferenceSource.RA226)
        c.onGoToPage(CalibrationPage.FIT)
        assertThat(c.ui.value.canQuadratic).isFalse()
        assertThat(c.ui.value.fit!!.degree.name).isEqualTo("LINEAR")
        assertThat(c.ui.value.device.problem).isNull() // the linear fit fits
    }

    @Test fun `back steps through the wizard and leaves from the first page`() = runTest {
        val store = CalibrationStore(MemoryStorage())
        val d = FakeDevice(store, readOnly)
        val c = TestScopeController(backgroundScope, d, store)
        runCurrent()
        measure(c, d, ReferenceSource.CS137, ReferenceSource.TH232)
        c.onGoToPage(CalibrationPage.FIT)
        assertThat(c.back()).isTrue()
        assertThat(c.ui.value.page).isEqualTo(CalibrationPage.PEAKS)
        assertThat(c.back()).isTrue()
        assertThat(c.ui.value.page).isEqualTo(CalibrationPage.SOURCES)
        assertThat(c.back()).isFalse()
    }

    @Test fun `drift check reads the potassium peak with the calibration in effect and logs it`() = runTest {
        val store = CalibrationStore(MemoryStorage())
        val d = FakeDevice(store, readOnly).also { it.deviceCalibration = truth.toStored() }
        d.source = ReferenceSource.K40
        d.secondsPerRead = 600.0
        val c = TestScopeController(backgroundScope, d, store)
        runCurrent()
        c.onDriftCheck(); runCurrent()
        val drift = c.ui.value.drift
        assertThat(drift.noPeak).isFalse()
        assertThat(abs(drift.offsetKeV!!)).isLessThan(8.0)
        assertThat(store.of(d.serial).drift).hasSize(1)
        assertThat(drift.log).hasSize(1)
    }

    @Test fun `without a connected detector the wizard asks to connect`() = runTest {
        val store = CalibrationStore(MemoryStorage())
        val d = FakeDevice(store, readOnly)
        (d.state as MutableStateFlow<SurveyState>).value = SurveyState()
        val c = TestScopeController(backgroundScope, d, store)
        runCurrent()
        assertThat(c.ui.value.connected).isFalse()
        c.onToggleSource(ReferenceSource.CS137)
        c.onContinueToMeasure(); c.onStartCapture(); runCurrent()
        assertThat(c.ui.value.capture?.running ?: false).isFalse()
        assertThat(c.ui.value.device.problem).isNull()
        assertThat(WriteProblem.entries).isNotEmpty()
    }

    @Test fun `a channel count change during a capture stops it with a message and restart starts over with the new size`() = runTest {
        val store = CalibrationStore(MemoryStorage())
        val d = FakeDevice(store, readOnly)
        val c = TestScopeController(backgroundScope, d, store)
        runCurrent()
        c.onToggleSource(ReferenceSource.CS137)
        c.onContinueToMeasure()
        d.source = ReferenceSource.CS137
        c.onStartCapture(); runCurrent()
        advanceTimeBy(5_000); runCurrent()
        assertThat(c.ui.value.capture!!.running).isTrue()
        assertThat(c.ui.value.capture!!.channelsChangedTo).isNull()
        // The detector is switched to 256 channels mid-capture: no silent stall, a clear state instead.
        d.channelsOverride = 256
        advanceTimeBy(5_000); runCurrent()
        val cap = c.ui.value.capture!!
        assertThat(cap.channelsChangedTo).isEqualTo(256)
        assertThat(cap.channels).isEqualTo(1024)
        assertThat(cap.running).isFalse()
        // Stopping cannot turn the broken capture into peaks.
        c.onStopCapture(); runCurrent()
        assertThat(c.ui.value.page).isEqualTo(CalibrationPage.MEASURE)
        // Restart: the wizard reads the detector again and measures with the new size.
        c.onRestartCapture(); runCurrent()
        assertThat(c.ui.value.channels).isEqualTo(256)
        assertThat(c.ui.value.page).isEqualTo(CalibrationPage.MEASURE)
        assertThat(c.ui.value.capture!!.channelsChangedTo).isNull()
        c.onStartCapture(); runCurrent()
        advanceTimeBy(3_000); runCurrent()
        assertThat(c.ui.value.capture!!.running).isTrue()
        assertThat(c.ui.value.capture!!.channelsChangedTo).isNull()
    }

    @Test fun `a calibration file that cannot be saved is shown and can be saved again`() = runTest {
        val storage = object : CalibrationStorage {
            var fail = true
            var text: String? = null
            override fun read() = text
            override fun write(text: String) { if (fail) throw java.io.IOException("no space"); this.text = text }
        }
        val store = CalibrationStore(storage)
        val d = FakeDevice(store, readOnly)
        val c = TestScopeController(backgroundScope, d, store)
        runCurrent()
        measure(c, d, ReferenceSource.CS137, ReferenceSource.TH232, ReferenceSource.RA226)
        c.onGoToPage(CalibrationPage.FIT)
        c.onApply(anyway = true); runCurrent()
        assertThat(store.override(d.serial, 1024)).isNotNull() // in effect for now…
        assertThat(c.ui.value.saveFailed).isTrue() // …but the user is told it is not saved
        c.onRetrySave(); runCurrent()
        assertThat(c.ui.value.saveFailed).isTrue() // still failing: the banner stays
        storage.fail = false
        c.onRetrySave(); runCurrent()
        assertThat(c.ui.value.saveFailed).isFalse()
        assertThat(CalibrationStore(storage).of(d.serial).active).isNotNull()
    }

    @Test fun `a detector with a cubic calibration keeps the wizard quadratic and is never offered a write`() = runTest {
        val store = CalibrationStore(MemoryStorage())
        val cubicCaps = full.copy(spectrum = app.fieldtick.detector.SpectrumInfo(1024, 3))
        val d = FakeDevice(store, cubicCaps)
        val c = TestScopeController(backgroundScope, d, store)
        runCurrent()
        assertThat(c.ui.value.cubicDetector).isTrue()
        measure(c, d, ReferenceSource.CS137, ReferenceSource.TH232, ReferenceSource.RA226)
        c.onGoToPage(CalibrationPage.FIT)
        assertThat(c.ui.value.fit!!.degree.degree).isAtMost(2)
        assertThat(c.ui.value.device.supported).isFalse()
        c.onAskWrite(); c.onConfirmWrite(); runCurrent()
        assertThat(d.written).isEmpty()
    }

    // ---- link losses -------------------------------------------------------------------------------------

    private fun FakeDevice.surveyStopped() {
        (state as MutableStateFlow<SurveyState>).value = SurveyState()
    }

    private fun FakeDevice.connectAs(serial: String) {
        val f = state as MutableStateFlow<SurveyState>
        f.value = SurveyState(
            phase = SurveyPhase.RUNNING, link = LinkInfo(state = LinkState.CONNECTED),
            device = DeviceInfo(serial = serial, model = "RC-110", firmware = "4.15", firmwareBuild = "1", cpsPerMicroSvH = 77.0, capabilities = full),
        )
    }

    @Test fun `a link loss during a capture pauses it without reads and it goes on when the detector is back`() = runTest {
        val store = CalibrationStore(MemoryStorage())
        val d = FakeDevice(store, readOnly)
        val c = TestScopeController(backgroundScope, d, store)
        runCurrent()
        c.onToggleSource(ReferenceSource.CS137)
        c.onContinueToMeasure()
        d.source = ReferenceSource.CS137
        c.onStartCapture(); runCurrent()
        advanceTimeBy(5_000); runCurrent()
        val before = c.ui.value.capture!!
        assertThat(before.running).isTrue()
        d.link(LinkState.RECONNECTING); runCurrent()
        val reads = d.reads
        advanceTimeBy(30_000); runCurrent()
        val paused = c.ui.value.capture!!
        assertThat(c.ui.value.page).isEqualTo(CalibrationPage.MEASURE)
        assertThat(c.ui.value.linkLost).isTrue()
        assertThat(paused.running).isTrue()
        assertThat(paused.paused).isTrue()
        assertThat(paused.elapsedS).isEqualTo(before.elapsedS) // time does not run while away
        assertThat(paused.totalCounts).isEqualTo(before.totalCounts)
        assertThat(d.reads).isEqualTo(reads) // nothing is asked of a detector that is not there
        // Starting, restarting or a drift check do nothing without the detector.
        c.onDriftCheck(); runCurrent()
        assertThat(d.reads).isEqualTo(reads)
        d.link(LinkState.CONNECTED); runCurrent()
        advanceTimeBy(3_000); runCurrent()
        val after = c.ui.value.capture!!
        assertThat(c.ui.value.linkLost).isFalse()
        assertThat(after.paused).isFalse()
        assertThat(after.restarted).isFalse()
        assertThat(after.totalCounts).isGreaterThan(before.totalCounts)
        c.onStopCapture(); runCurrent()
        assertThat(c.ui.value.page).isEqualTo(CalibrationPage.PEAKS)
        assertThat(c.ui.value.peaks.any { it.energyKeV == 661.7 && it.channel != null }).isTrue()
    }

    @Test fun `a detector that restarted its spectrum while away keeps what was gathered and says so`() = runTest {
        val store = CalibrationStore(MemoryStorage())
        val d = FakeDevice(store, readOnly)
        val c = TestScopeController(backgroundScope, d, store)
        runCurrent()
        c.onToggleSource(ReferenceSource.CS137)
        c.onContinueToMeasure()
        d.source = ReferenceSource.CS137
        c.onStartCapture(); runCurrent()
        advanceTimeBy(10_000); runCurrent()
        val before = c.ui.value.capture!!
        d.link(LinkState.NO_DATA); runCurrent()
        d.resetSpectrum()
        d.link(LinkState.CONNECTED); runCurrent()
        advanceTimeBy(2_000); runCurrent()
        val after = c.ui.value.capture!!
        assertThat(after.restarted).isTrue()
        assertThat(after.totalCounts).isGreaterThan(before.totalCounts)
        assertThat(after.elapsedS).isGreaterThan(before.elapsedS)
    }

    @Test fun `a stopped survey keeps the run and the same detector continues it`() = runTest {
        val store = CalibrationStore(MemoryStorage())
        val d = FakeDevice(store, readOnly)
        val c = TestScopeController(backgroundScope, d, store)
        runCurrent()
        measure(c, d, ReferenceSource.CS137)
        val peaks = c.ui.value.peaks
        d.surveyStopped(); runCurrent()
        assertThat(c.ui.value.page).isEqualTo(CalibrationPage.PEAKS)
        assertThat(c.ui.value.linkLost).isTrue()
        assertThat(c.ui.value.deviceLabel).isEqualTo("RC-110 · ${d.serial}")
        d.connectAs(d.serial); runCurrent()
        assertThat(c.ui.value.linkLost).isFalse()
        assertThat(c.ui.value.peaks).isEqualTo(peaks)
    }

    @Test fun `another detector never feeds the run and can replace it only on request`() = runTest {
        val store = CalibrationStore(MemoryStorage())
        val d = FakeDevice(store, readOnly)
        val c = TestScopeController(backgroundScope, d, store)
        runCurrent()
        c.onToggleSource(ReferenceSource.CS137)
        c.onContinueToMeasure()
        d.source = ReferenceSource.CS137
        c.onStartCapture(); runCurrent()
        advanceTimeBy(5_000); runCurrent()
        val before = c.ui.value.capture!!
        d.surveyStopped(); runCurrent()
        d.connectAs("RC-110-000999"); runCurrent()
        val reads = d.reads
        advanceTimeBy(20_000); runCurrent()
        assertThat(c.ui.value.otherUnit).isEqualTo("RC-110 · RC-110-000999")
        assertThat(c.ui.value.linkLost).isFalse()
        assertThat(c.ui.value.deviceLabel).isEqualTo("RC-110 · ${d.serial}") // the run's detector
        assertThat(c.ui.value.page).isEqualTo(CalibrationPage.MEASURE)
        assertThat(c.ui.value.capture!!.totalCounts).isEqualTo(before.totalCounts)
        assertThat(d.reads).isEqualTo(reads) // not one spectrum of the other unit
        // The first detector comes back: the run continues.
        d.connectAs(d.serial); runCurrent()
        assertThat(c.ui.value.otherUnit).isNull()
        advanceTimeBy(2_000); runCurrent()
        assertThat(c.ui.value.capture!!.totalCounts).isGreaterThan(before.totalCounts)
        // The other one again, and the user starts over with it.
        d.connectAs("RC-110-000999"); runCurrent()
        c.onStartOver(); runCurrent()
        assertThat(c.ui.value.otherUnit).isNull()
        assertThat(c.ui.value.page).isEqualTo(CalibrationPage.SOURCES)
        assertThat(c.ui.value.capturedAny).isFalse()
        assertThat(c.ui.value.deviceLabel).isEqualTo("RC-110 · RC-110-000999")
        assertThat(c.ui.value.connected).isTrue()
        c.onContinueToMeasure(); c.onStartCapture(); runCurrent()
        advanceTimeBy(3_000); runCurrent()
        assertThat(c.ui.value.capture!!.running).isTrue()
        assertThat(c.ui.value.capture!!.paused).isFalse()
    }

    // ---- writes and link losses ----------------------------------------------------------------------------

    private suspend fun kotlinx.coroutines.test.TestScope.fitted(d: FakeDevice, store: CalibrationStore): CalibrationController {
        val c = TestScopeController(backgroundScope, d, store)
        runCurrent()
        measure(c, d, ReferenceSource.CS137, ReferenceSource.TH232, ReferenceSource.RA226)
        c.onGoToPage(CalibrationPage.FIT)
        return c
    }

    @Test fun `nothing is written while the detector is away, even from a dialog left open`() = runTest {
        val store = CalibrationStore(MemoryStorage())
        val d = FakeDevice(store, full)
        val c = fitted(d, store)
        c.onAskWrite()
        assertThat(c.ui.value.device.dialog).isEqualTo(WriteDialog.WRITE)
        d.link(LinkState.RECONNECTING); runCurrent()
        assertThat(c.ui.value.device.problem).isEqualTo(WriteProblem.DISCONNECTED)
        assertThat(c.ui.value.device.supported).isTrue()
        c.onConfirmWrite(); runCurrent()
        assertThat(d.written).isEmpty()
        assertThat(c.ui.value.device.dialog).isNull()
        c.onAskWrite()
        assertThat(c.ui.value.device.dialog).isNull()
        d.link(LinkState.CONNECTED); runCurrent()
        assertThat(c.ui.value.device.problem).isNull()
        assertThat(c.ui.value.page).isEqualTo(CalibrationPage.FIT)
    }

    @Test fun `a write whose link drops is unconfirmed, keeps the backup and is recorded once the detector shows it`() = runTest {
        val store = CalibrationStore(MemoryStorage())
        val d = FakeDevice(store, full)
        val c = fitted(d, store)
        d.dropDuringWrite = true; d.applyBeforeDrop = true
        c.onAskWrite(); c.onConfirmWrite(); runCurrent()
        assertThat(d.written).hasSize(1)
        assertThat(c.ui.value.device.result).isEqualTo(WriteResult.UNCONFIRMED)
        assertThat(c.ui.value.device.busy).isFalse()
        assertThat(store.of(d.serial).deviceOriginal).containsExactly(*wrongDevice.toTypedArray()).inOrder() // backup kept
        assertThat(store.of(d.serial).history).isEmpty() // nothing believed yet
        c.onClearResult()
        assertThat(c.ui.value.device.result).isEqualTo(WriteResult.UNCONFIRMED) // not dismissible
        c.onAskWrite(); c.onConfirmWrite(); runCurrent()
        assertThat(d.written).hasSize(1) // no second write on top of an unknown one
        assertThat(c.ui.value.page).isEqualTo(CalibrationPage.FIT)
        d.link(LinkState.CONNECTED); runCurrent()
        assertThat(c.ui.value.device.result).isEqualTo(WriteResult.WRITTEN)
        assertThat(store.of(d.serial).history.last().origin).isEqualTo(CalibrationOrigin.DEVICE_WRITE)
        assertThat(store.of(d.serial).deviceOriginal).containsExactly(*wrongDevice.toTypedArray()).inOrder()
        assertThat(c.ui.value.device.deviceCoefficients).isEqualTo(d.deviceCalibration)
    }

    @Test fun `an unconfirmed write the detector did not take drops its backup and reports no change`() = runTest {
        val store = CalibrationStore(MemoryStorage())
        val d = FakeDevice(store, full)
        val c = fitted(d, store)
        d.dropDuringWrite = true; d.applyBeforeDrop = false
        c.onAskWrite(); c.onConfirmWrite(); runCurrent()
        assertThat(c.ui.value.device.result).isEqualTo(WriteResult.UNCONFIRMED)
        assertThat(store.of(d.serial).deviceOriginal).isNotNull()
        d.link(LinkState.CONNECTED); runCurrent()
        assertThat(c.ui.value.device.result).isEqualTo(WriteResult.FAILED)
        assertThat(store.of(d.serial).deviceOriginal).isNull()
        assertThat(store.of(d.serial).history).isEmpty()
        // The write can be tried again now.
        c.onAskWrite()
        assertThat(c.ui.value.device.dialog).isEqualTo(WriteDialog.WRITE)
    }

    @Test fun `an unconfirmed write that finds other values reports a mismatch and keeps the backup`() = runTest {
        val store = CalibrationStore(MemoryStorage())
        val d = FakeDevice(store, full)
        val c = fitted(d, store)
        d.dropDuringWrite = true; d.applyBeforeDrop = false
        c.onAskWrite(); c.onConfirmWrite(); runCurrent()
        d.deviceCalibration = listOf(1.0, 2.0, 0.0) // changed elsewhere meanwhile
        d.link(LinkState.CONNECTED); runCurrent()
        assertThat(c.ui.value.device.result).isEqualTo(WriteResult.MISMATCH)
        assertThat(store.of(d.serial).deviceOriginal).containsExactly(*wrongDevice.toTypedArray()).inOrder()
        assertThat(store.of(d.serial).history).isEmpty()
    }

    @Test fun `a restore whose link drops is settled by reading the detector`() = runTest {
        val store = CalibrationStore(MemoryStorage())
        val d = FakeDevice(store, full)
        val c = fitted(d, store)
        c.onAskWrite(); c.onConfirmWrite(); runCurrent()
        assertThat(c.ui.value.device.result).isEqualTo(WriteResult.WRITTEN)
        d.dropDuringWrite = true; d.applyBeforeDrop = true
        c.onAskRestore(); c.onConfirmRestore(); runCurrent()
        assertThat(c.ui.value.device.result).isEqualTo(WriteResult.UNCONFIRMED)
        assertThat(store.of(d.serial).history.last().origin).isEqualTo(CalibrationOrigin.DEVICE_WRITE)
        d.link(LinkState.CONNECTED); runCurrent()
        assertThat(c.ui.value.device.result).isEqualTo(WriteResult.RESTORED)
        assertThat(store.of(d.serial).history.last().origin).isEqualTo(CalibrationOrigin.DEVICE_RESTORE)
        assertThat(store.of(d.serial).deviceOriginal).isNull()
    }

    // ---- saved run ---------------------------------------------------------------------------------------

    @Test fun `a run survives the app being closed mid-capture and continues with the same detector`() = runTest {
        val store = CalibrationStore(MemoryStorage())
        val draft = MemoryStorage()
        val d = FakeDevice(store, readOnly)
        val scopeA = kotlinx.coroutines.CoroutineScope(backgroundScope.coroutineContext + kotlinx.coroutines.Job())
        val a = CalibrationController(scopeA, d, store, { 1_000_000L }, pollMs = 1_000, draftStorage = draft, draftEveryMs = 0)
        runCurrent()
        for (s in listOf(ReferenceSource.CS137, ReferenceSource.TH232)) a.onToggleSource(s)
        a.onContinueToMeasure()
        d.source = ReferenceSource.TH232
        a.onStartCapture(); runCurrent()
        advanceTimeBy(60_000); runCurrent()
        a.onStopCapture(); runCurrent() // Th-232 is first in list order
        a.onChartSource(ReferenceSource.TH232)
        a.onSelectPeak(583.2)
        a.onPlacePeak(truth.channel(583.2)!! + 1.0); runCurrent()
        d.source = ReferenceSource.CS137
        a.onStartCapture(); runCurrent()
        advanceTimeBy(20_000); runCurrent()
        val was = a.ui.value
        assertThat(was.capture!!.running).isTrue()
        scopeA.cancel() // FieldTick closed by the system
        assertThat(draft.text).isNotEmpty()

        val b = CalibrationController(backgroundScope, d, store, { 1_000_000L + 60_000 }, pollMs = 1_000, draftStorage = draft)
        assertThat(b.ui.value.page).isEqualTo(CalibrationPage.MEASURE)
        assertThat(b.ui.value.resumedFromMs).isEqualTo(1_000_000L)
        assertThat(b.ui.value.capture!!.source).isEqualTo(ReferenceSource.CS137)
        assertThat(b.ui.value.capture!!.totalCounts).isAtLeast(1L)
        assertThat(b.ui.value.sources.filter { it.selected }.map { it.source }).containsExactly(ReferenceSource.CS137, ReferenceSource.TH232)
        runCurrent()
        advanceTimeBy(3_000); runCurrent()
        assertThat(b.ui.value.linkLost).isFalse()
        assertThat(b.ui.value.capture!!.totalCounts).isGreaterThan(was.capture!!.totalCounts)
        b.onStopCapture(); runCurrent()
        assertThat(b.ui.value.page).isEqualTo(CalibrationPage.PEAKS)
        assertThat(b.ui.value.sources.filter { it.captured }.map { it.source }).containsExactly(ReferenceSource.CS137, ReferenceSource.TH232)
        val placed = b.ui.value.peaks.single { it.energyKeV == 583.2 }
        assertThat(placed.manual).isTrue()
        // Leaving on purpose drops it.
        while (b.back()) Unit
        b.leave(); runCurrent()
        assertThat(draft.text).isEmpty()
    }

    @Test fun `a saved run of another detector waits for its own and can be dropped`() = runTest {
        val store = CalibrationStore(MemoryStorage())
        val draft = MemoryStorage()
        val d = FakeDevice(store, readOnly)
        val scopeA = kotlinx.coroutines.CoroutineScope(backgroundScope.coroutineContext + kotlinx.coroutines.Job())
        val a = CalibrationController(scopeA, d, store, { 1_000_000L }, pollMs = 1_000, draftStorage = draft)
        runCurrent()
        measure(a, d, ReferenceSource.CS137)
        runCurrent()
        scopeA.cancel()
        d.connectAs("RC-110-000999")
        val b = CalibrationController(backgroundScope, d, store, { 1_000_000L }, pollMs = 1_000, draftStorage = draft)
        runCurrent()
        assertThat(b.ui.value.otherUnit).isEqualTo("RC-110 · RC-110-000999")
        assertThat(b.ui.value.page).isEqualTo(CalibrationPage.PEAKS)
        val saved = draft.text
        b.onStartOver(); runCurrent()
        assertThat(b.ui.value.capturedAny).isFalse()
        assertThat(draft.text).isEmpty()
        // A run saved more than a day ago is not offered.
        draft.text = saved
        val c2 = CalibrationController(backgroundScope, d, store, { 1_000_000L + 25 * 3_600_000L }, pollMs = 1_000, draftStorage = draft)
        runCurrent()
        assertThat(c2.ui.value.resumedFromMs).isNull()
        assertThat(c2.ui.value.capturedAny).isFalse()
        assertThat(c2.ui.value.otherUnit).isNull()
    }

    @Test fun `switching detectors before anything was measured just follows the new one`() = runTest {
        val store = CalibrationStore(MemoryStorage())
        val draft = MemoryStorage()
        val d = FakeDevice(store, readOnly)
        val c = CalibrationController(backgroundScope, d, store, { 1_000_000L }, pollMs = 1_000, draftStorage = draft)
        runCurrent()
        c.onToggleSource(ReferenceSource.CS137)
        c.onGoToPage(CalibrationPage.HISTORY); c.back(); runCurrent()
        assertThat(draft.text.isNullOrEmpty()).isTrue() // nothing worth keeping is saved
        d.surveyStopped(); runCurrent()
        assertThat(c.ui.value.linkLost).isFalse()
        assertThat(c.ui.value.connected).isFalse()
        d.deviceCalibration = listOf(1.0, 2.5, 0.0)
        d.connectAs("RC-110-000999"); runCurrent()
        assertThat(c.ui.value.otherUnit).isNull()
        assertThat(c.ui.value.detectorReady).isTrue()
        assertThat(c.ui.value.deviceLabel).isEqualTo("RC-110 · RC-110-000999")
        assertThat(c.ui.value.oldCoefficients).containsExactly(1.0, 2.5, 0.0).inOrder()
        c.onContinueToMeasure(); d.source = ReferenceSource.CS137
        c.onStartCapture(); runCurrent()
        advanceTimeBy(2_000); runCurrent()
        assertThat(c.ui.value.capture!!.running).isTrue()
    }

    @Test fun `leaving with a write still unconfirmed keeps it, and the next visit settles it`() = runTest {
        val store = CalibrationStore(MemoryStorage())
        val draft = MemoryStorage()
        val d = FakeDevice(store, full)
        val scopeA = kotlinx.coroutines.CoroutineScope(backgroundScope.coroutineContext + kotlinx.coroutines.Job())
        val a = CalibrationController(scopeA, d, store, { 1_000_000L }, pollMs = 1_000, draftStorage = draft)
        runCurrent()
        measure(a, d, ReferenceSource.CS137, ReferenceSource.TH232, ReferenceSource.RA226)
        a.onGoToPage(CalibrationPage.FIT)
        d.dropDuringWrite = true; d.applyBeforeDrop = true
        a.onAskWrite(); a.onConfirmWrite(); runCurrent()
        assertThat(a.ui.value.device.result).isEqualTo(WriteResult.UNCONFIRMED)
        while (a.back()) Unit
        a.leave(); scopeA.cancel(); runCurrent()
        assertThat(draft.text).isNotEmpty()
        d.link(LinkState.CONNECTED)
        val b = CalibrationController(backgroundScope, d, store, { 1_000_000L }, pollMs = 1_000, draftStorage = draft)
        assertThat(b.ui.value.device.result).isEqualTo(WriteResult.UNCONFIRMED)
        b.onStartOver() // refused until settled
        assertThat(b.ui.value.capturedAny).isTrue()
        runCurrent()
        assertThat(b.ui.value.device.result).isEqualTo(WriteResult.WRITTEN)
        assertThat(store.of(d.serial).history.last().origin).isEqualTo(CalibrationOrigin.DEVICE_WRITE)
    }
}

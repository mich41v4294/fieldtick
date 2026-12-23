package app.fieldtick.audiopulse.android

import app.fieldtick.audiopulse.AudioPulseConfig
import app.fieldtick.audiopulse.Codec
import app.fieldtick.audiopulse.InputMode
import app.fieldtick.audiopulse.SyntheticSignal
import app.fieldtick.audiopulse.TubePresets
import app.fieldtick.detector.DetectorClock
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.LinkDiagnosticKind
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AudioInputConnectionTest {
    private fun TestScope.clock() = object : DetectorClock {
        override fun elapsedMs() = testScheduler.currentTime
        override fun wallMs() = 1_798_027_200_000L + testScheduler.currentTime
    }

    private fun TestScope.collectFor(det: AudioSimulatedDetector, ms: Long): Pair<AudioInputConnection, List<DetectorEvent>> {
        val conn = AudioInputDriver().create(det.transport, DriverEnvironment(clock())) as AudioInputConnection
        val out = mutableListOf<DetectorEvent>()
        backgroundScope.launch { conn.handshake(); conn.events().collect { out += it } }
        advanceTimeBy(ms); runCurrent()
        return conn to out
    }

    @Test
    fun countsReachTheReadings() = runTest {
        val det = AudioSimulatedDetector(backgroundScope, InputMode.WIRED_PULSES, cps = 30.0, seed = 9)
        val (_, events) = collectFor(det, 60_000)
        val readings = events.filterIsInstance<DetectorEvent.Reading>()
        val pulses = events.filterIsInstance<DetectorEvent.Pulses>()
        assertThat(readings.size).isAtLeast(55)
        val counted = readings.sumOf { it.counts!! }
        assertThat(pulses.sumOf { it.offsetsNs.size }.toLong()).isEqualTo(counted)
        assertThat(counted.toDouble() / (readings.size)).isWithin(30.0 * 0.15).of(30.0)
        assertThat(readings.all { it.doseRateMicroSvH == null }).isTrue() // derived by the app, labelled estimated
    }

    @Test
    fun silentInputGivesNoReadingsOnlyADiagnostic() = runTest {
        val zeroSource = FakePcmSource(backgroundScope, SyntheticSignal(48_000, 1, Codec(noiseRms = 0.0)))
        val transport = AudioInputTransport(zeroSource)
        val conn = AudioInputDriver().create(transport, DriverEnvironment(clock()))
        val out = mutableListOf<DetectorEvent>()
        backgroundScope.launch { conn.handshake(); conn.events().collect { out += it } }
        advanceTimeBy(10_000); runCurrent()
        assertThat(out.filterIsInstance<DetectorEvent.Reading>().size).isAtMost(2) // before the 1.5 s hold
        assertThat(out.filterIsInstance<DetectorEvent.LinkDiagnostic>().any { it.kind == LinkDiagnosticKind.POLL_FAILED }).isTrue()
    }

    @Test
    fun spectrumModeAccumulatesAndResets() = runTest {
        val det = AudioSimulatedDetector(backgroundScope, InputMode.PULSE_HEIGHT_SPECTRUM, cps = 200.0, seed = 4)
        val (conn, _) = collectFor(det, 20_000)
        val s = conn.execute(DetectorCommand.ReadSpectrum())
        assertThat(s.channels).isEqualTo(1024)
        assertThat(s.totalCounts).isGreaterThan(2_000)
        assertThat(conn.capabilities!!.spectrum!!.channels).isEqualTo(1024)
        conn.execute(DetectorCommand.ResetSpectrum)
        assertThat(conn.execute(DetectorCommand.ReadSpectrum()).totalCounts).isLessThan(100)
    }

    @Test
    fun diagnosticsShowTheAudioChain() = runTest {
        val det = AudioSimulatedDetector(backgroundScope, InputMode.ACOUSTIC, cps = 2.0)
        val (conn, _) = collectFor(det, 5_000)
        val d = conn.execute(DetectorCommand.ReadDiagnostics())
        val keys = d.sections.flatMap { it.entries }.map { it.key }
        assertThat(keys).containsAtLeast("audio.sample_rate", "audio.threshold", "audio.noise", "audio.level_peak")
        assertThat(conn.scope()).isNotNull()
        val snap = conn.execute(DetectorCommand.ReadSettingsSnapshot)
        assertThat(snap.values["mode"]).isEqualTo("ACOUSTIC")
    }

    @Test
    fun serialIsStableSanitisedAndPerCounter() {
        val a = AudioInputDriver.serialOf("usb-headset", AudioInputSettings(AudioPulseConfig.defaults(InputMode.WIRED_PULSES), TubePresets.SBM_20))
        val b = AudioInputDriver.serialOf("usb-headset", AudioInputSettings(AudioPulseConfig.defaults(InputMode.WIRED_PULSES), TubePresets.LND_7317))
        val c = AudioInputDriver.serialOf("usb-headset", AudioInputSettings(label = "My Kit #2 (desk)"))
        assertThat(a).isEqualTo("usb-headset:wired_pulses:sbm20")
        assertThat(a).isNotEqualTo(b)
        assertThat(c).isEqualTo("usb-headset:wired_pulses:my-kit-2-desk")
    }

    @Test
    fun spectrumModeNeedsAScintillatorSensitivityAndNeverUsesATubeFactor() = runTest {
        val src = FakePcmSource(backgroundScope, SyntheticSignal(48_000, 1, Codec()))
        val noSens = AudioInputTransport(src, AudioInputSettings(AudioPulseConfig.defaults(InputMode.PULSE_HEIGHT_SPECTRUM), TubePresets.SBM_20))
        val e = runCatching { AudioInputDriver().create(noSens, DriverEnvironment(clock())).handshake() }.exceptionOrNull()
        assertThat(e).isInstanceOf(app.fieldtick.detector.DetectorRejectedException::class.java)
        val ok = AudioInputTransport(src, AudioInputSettings(AudioPulseConfig.defaults(InputMode.PULSE_HEIGHT_SPECTRUM), TubePresets.SBM_20, scintillatorSensitivity = 150.0))
        val h = AudioInputDriver().create(ok, DriverEnvironment(clock())).handshake()
        assertThat(h.profile.cpsPerMicroSvH).isEqualTo(150.0)
        assertThat(h.profile.sensor).doesNotContain("SBM")
        assertThat(h.identity.serial).isEqualTo("synthetic:pulse_height_spectrum:scintillator")
        assertThat(h.capabilities.spectrum!!.calibrationDegree).isEqualTo(1)
        src.stop()
    }

    @Test(expected = IllegalArgumentException::class)
    fun refusesOtherTransports() {
        val dummyProfile = app.fieldtick.detector.GattProfile(
            name = "Dummy",
            serviceUuid = java.util.UUID.fromString("00000000-0000-0000-0000-00000000a0d1"),
            characteristics = listOf(
                app.fieldtick.detector.CharacteristicSpec(java.util.UUID.fromString("00000000-0000-0000-0000-00000000a0d2"), setOf(app.fieldtick.detector.CharacteristicRole.WRITE), writeType = app.fieldtick.detector.WriteType.WITHOUT_RESPONSE, label = "unused"),
                app.fieldtick.detector.CharacteristicSpec(java.util.UUID.fromString("00000000-0000-0000-0000-00000000a0d3"), setOf(app.fieldtick.detector.CharacteristicRole.INBOUND), subscribe = app.fieldtick.detector.SubscribeMode.NOTIFY, label = "unused"),
            ),
        )
        AudioInputDriver().create(app.fieldtick.detector.LoopbackGattTransport(dummyProfile, object : app.fieldtick.detector.SimulatedPeripheral {
            override fun attach(link: app.fieldtick.detector.PeripheralLink) {}
            override suspend fun onWrite(characteristic: java.util.UUID, chunk: ByteArray) {}
        }), DriverEnvironment())
    }
}
